#include <jni.h>

#include "rarmob_java.hpp"
#include "libplzma.hpp"
#include "plzma_out_streams.hpp"

#include "CPP/Common/MyCom.h"

#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <unistd.h>
#include <utility>

namespace {

constexpr plzma_size_t MAX_LIST_ENTRIES = 100000;
constexpr size_t MAX_PATH_BYTES = 16384;
constexpr int64_t RATIO_MIN_BYTES = 64LL * 1024LL * 1024LL;

struct InputState {
    int fd = -1;
    std::atomic<int64_t> bytesRead{0};

    InputState() = default;
    InputState(const InputState&) = delete;
    InputState& operator=(const InputState&) = delete;
    ~InputState() {
        if (fd >= 0) {
            close(fd);
            fd = -1;
        }
    }
};

bool input_open(void* context) {
    auto* state = static_cast<InputState*>(context);
    if (state == nullptr || state->fd < 0) return false;
    (void) lseek(state->fd, 0, SEEK_SET);
    return true;
}

void input_close(void* context) {
    auto* state = static_cast<InputState*>(context);
    if (state != nullptr && state->fd >= 0) {
        close(state->fd);
        state->fd = -1;
    }
}

bool input_seek(
    void* context, int64_t offset, uint32_t origin, uint64_t* newPosition) {
    auto* state = static_cast<InputState*>(context);
    if (state == nullptr || state->fd < 0 || newPosition == nullptr) return false;
    off_t result = lseek(state->fd, static_cast<off_t>(offset), static_cast<int>(origin));
    if (result < 0) return false;
    *newPosition = static_cast<uint64_t>(result);
    return true;
}

bool input_read(
    void* context, void* data, uint32_t size, uint32_t* processed) {
    auto* state = static_cast<InputState*>(context);
    if (state == nullptr || state->fd < 0 || processed == nullptr) return false;
    if (size == 0) {
        *processed = 0;
        return true;
    }
    ssize_t result = 0;
    do {
        result = read(state->fd, data, size);
    } while (result < 0 && errno == EINTR);
    if (result < 0) return false;
    *processed = static_cast<uint32_t>(result);
    state->bytesRead.fetch_add(static_cast<int64_t>(result));
    return true;
}

std::string plzma_error(const plzma::Exception& exception) {
    std::string message;
    const char* what = exception.what();
    const char* reason = exception.reason();
    if (what != nullptr && what[0] != '\0') message.append(what);
    if (reason != nullptr && reason[0] != '\0') {
        if (!message.empty()) message.append(": ");
        message.append(reason);
    }
    if (message.empty()) message = "7z archive error";
    return message;
}

int write_all_fd(int fd, const void* data, size_t len) {
    const auto* cursor = static_cast<const unsigned char*>(data);
    size_t remaining = len;
    while (remaining > 0) {
        ssize_t result = write(fd, cursor, remaining);
        if (result < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (result == 0) {
            errno = EIO;
            return -1;
        }
        cursor += static_cast<size_t>(result);
        remaining -= static_cast<size_t>(result);
    }
    return 0;
}

class CallbackOutStream final : public plzma::OutStreamBase {
public:
    CallbackOutStream(
        JavaExtractCallback* java,
        std::string path,
        bool isDirectory,
        uint64_t size,
        InputState* input)
        : java_(java),
          path_(std::move(path)),
          isDirectory_(isDirectory),
          size_(size),
          input_(input) {}

    ~CallbackOutStream() noexcept override {
        if (fd_ >= 0) {
            ::close(fd_);
            fd_ = -1;
        }
    }

    Z7_COM_UNKNOWN_IMP_1(IOutStream)

    STDMETHOD(Write)(const void* data, UInt32 size, UInt32* processedSize) throw() override final {
        if (processedSize != nullptr) *processedSize = 0;
        if (java_ == nullptr) return E_FAIL;

        int cancel = java_->pollCancel(false);
        if (cancel < 0) return E_FAIL;
        if (cancel == 1) return E_ABORT;

        if (skipped_ || isDirectory_) {
            if (processedSize != nullptr) *processedSize = size;
            return S_OK;
        }
        if (fd_ < 0) return E_FAIL;
        if (!java_->checkBeforeWrite(static_cast<int64_t>(size))) return E_FAIL;

        if (size > 0 && write_all_fd(fd_, data, size) != 0) {
            java_->setError(std::string("Cannot write file: ") + std::strerror(errno));
            return E_FAIL;
        }
        java_->addWritten(static_cast<int64_t>(size));

        if (java_->totalWritten >= RATIO_MIN_BYTES) {
            int64_t compressed = input_ != nullptr ? input_->bytesRead.load() : 0;
            if (compressed > 0 && java_->totalWritten / compressed > 1000LL) {
                java_->setError("Suspicious compression ratio");
                return E_FAIL;
            }
        }

        if (!java_->reportProgress(java_->totalWritten, false)) return E_FAIL;
        if (processedSize != nullptr) *processedSize = size;
        return S_OK;
    }

    STDMETHOD(Seek)(Int64 offset, UInt32 seekOrigin, UInt64* newPosition) throw() override final {
        if (newPosition == nullptr) return E_FAIL;
        if (skipped_ || isDirectory_) {
            *newPosition = 0;
            return S_OK;
        }
        if (fd_ < 0) {
            *newPosition = 0;
            return S_FALSE;
        }
        off_t result = lseek(fd_, static_cast<off_t>(offset), static_cast<int>(seekOrigin));
        if (result < 0) {
            *newPosition = 0;
            return S_FALSE;
        }
        *newPosition = static_cast<UInt64>(result);
        return S_OK;
    }

    STDMETHOD(SetSize)(UInt64 newSize) throw() override final {
        if (skipped_ || isDirectory_) return S_OK;
        if (fd_ < 0) return S_FALSE;
        if (ftruncate(fd_, static_cast<off_t>(newSize)) != 0) return E_FAIL;
        return S_OK;
    }

    void setTimestamp(const plzma_path_timestamp&) override final {}

    void open() override final {
        if (opened_) return;
        if (isDirectory_) {
            skipped_ = true;
            opened_ = true;
            return;
        }
        if (java_ == nullptr) {
            throw plzma::Exception(
                plzma_error_code_io, "Missing Java callback", __FILE__, __LINE__);
        }
        int cancel = java_->pollCancel(true);
        if (cancel < 0) {
            throw plzma::Exception(
                plzma_error_code_io, "Java callback failed", __FILE__, __LINE__);
        }
        if (cancel == 1) {
            skipped_ = true;
            opened_ = true;
            return;
        }
        int fd = java_->openFile(path_, size_);
        if (java_->hasPendingException() || java_->hasError()) {
            throw plzma::Exception(
                plzma_error_code_io, "Java callback failed", __FILE__, __LINE__);
        }
        opened_ = true;
        if (fd < 0) {
            skipped_ = true;
            return;
        }
        fd_ = fd;
    }

    void close() override final {
        if (fd_ >= 0) {
            ::close(fd_);
            fd_ = -1;
        }
        opened_ = false;
    }

    bool opened() const final { return opened_; }

    bool erase(const plzma_erase) override final { return false; }

    plzma::RawHeapMemorySize copyContent() const override final {
        return plzma::RawHeapMemorySize(plzma::RawHeapMemory(), 0);
    }

private:
    JavaExtractCallback* java_ = nullptr;
    std::string path_;
    bool isDirectory_ = false;
    uint64_t size_ = 0;
    InputState* input_ = nullptr;
    int fd_ = -1;
    bool opened_ = false;
    bool skipped_ = false;
};

bool isDirectoryItem(const plzma::SharedPtr<plzma::Item>& item) {
    return item && item->isDir();
}

std::string itemPath(const plzma::SharedPtr<plzma::Item>& item) {
    if (!item) return std::string();
    const char* path = item->path().utf8();
    return path != nullptr ? std::string(path) : std::string();
}

} // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_rarmob_nativebridge_NativeArchive_list7z(
    JNIEnv* env, jobject thiz, jint fd, jbyteArray passwordArray) {
    (void)thiz;
    std::string password;
    if (!rm_read_password(env, passwordArray, password)) {
        rm_throw_io(env, "Invalid password");
        return nullptr;
    }
    struct PasswordWiper {
        std::string& value;
        ~PasswordWiper() { rm_wipe_string(value); }
    } wiper{password};

    if (fd < 0) {
        rm_throw_io(env, "Invalid archive descriptor");
        return nullptr;
    }
    int dupFd = dup(static_cast<int>(fd));
    if (dupFd < 0) {
        rm_throw_io(env, "Cannot duplicate archive descriptor");
        return nullptr;
    }

    JavaLineList lines;
    if (!lines.init(env)) {
        close(dupFd);
        return nullptr;
    }

    try {
        InputState input;
        input.fd = dupFd;
        dupFd = -1;

        plzma_context context{&input, nullptr};
        auto stream = plzma::makeSharedInStream(
            input_open, input_close, input_seek, input_read, context);
        auto decoder = plzma::makeSharedDecoder(stream, plzma_file_type_7z);
        if (!password.empty()) decoder->setPassword(password.c_str());
        if (!decoder->open()) {
            throw plzma::Exception(
                plzma_error_code_io,
                "Cannot open 7z archive (invalid password or unsupported format)",
                __FILE__,
                __LINE__);
        }

        auto items = decoder->items();
        if (!items) {
            throw plzma::Exception(
                plzma_error_code_io, "Cannot list 7z archive", __FILE__, __LINE__);
        }
        if (items->count() > MAX_LIST_ENTRIES) {
            rm_throw_io(env, "Too many entries");
            lines.cleanup();
            return nullptr;
        }

        for (plzma_size_t index = 0; index < items->count(); ++index) {
            auto item = items->at(index);
            if (!item) continue;
            std::string path = itemPath(item);
            if (path.size() > MAX_PATH_BYTES) {
                rm_throw_io(env, "Entry path is too long");
                lines.cleanup();
                return nullptr;
            }
            uint64_t size = item->size();
            if (size > static_cast<uint64_t>(INT64_MAX)) {
                size = static_cast<uint64_t>(INT64_MAX);
            }
            int type = item->isDir() ? 2 : 1;
            if (!lines.add(type, size, item->encrypted(), path.data(), path.size())) {
                if (env->ExceptionCheck()) {
                    lines.cleanup();
                    return nullptr;
                }
                rm_throw_io(env, "Out of memory");
                lines.cleanup();
                return nullptr;
            }
        }

        jobjectArray result = lines.finish();
        lines.cleanup();
        return result;
    } catch (const plzma::Exception& exception) {
        lines.cleanup();
        if (!env->ExceptionCheck()) rm_throw_io(env, plzma_error(exception));
        if (dupFd >= 0) close(dupFd);
        return nullptr;
    } catch (const std::exception& exception) {
        lines.cleanup();
        if (!env->ExceptionCheck()) rm_throw_io(env, exception.what());
        if (dupFd >= 0) close(dupFd);
        return nullptr;
    } catch (...) {
        lines.cleanup();
        if (!env->ExceptionCheck()) rm_throw_io(env, "7z archive error");
        if (dupFd >= 0) close(dupFd);
        return nullptr;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_app_rarmob_nativebridge_NativeArchive_extract7z(
    JNIEnv* env,
    jobject thiz,
    jint fd,
    jbyteArray passwordArray,
    jlong maxTotalBytes,
    jint maxEntries,
    jobject callback) {
    (void)thiz;
    std::string password;
    if (!rm_read_password(env, passwordArray, password)) {
        rm_throw_io(env, "Invalid password");
        return -1;
    }
    struct PasswordWiper {
        std::string& value;
        ~PasswordWiper() { rm_wipe_string(value); }
    } wiper{password};

    JavaExtractCallback java;
    if (!java.init(env, callback, maxTotalBytes, maxEntries)) {
        if (env->ExceptionCheck()) return -1;
        java.finish(env);
        rm_throw_io(env, "Invalid extraction callback");
        return -1;
    }
    if (fd < 0) {
        java.finish(env);
        rm_throw_io(env, "Invalid archive descriptor");
        return -1;
    }
    int dupFd = dup(static_cast<int>(fd));
    if (dupFd < 0) {
        java.finish(env);
        rm_throw_io(env, "Cannot duplicate archive descriptor");
        return -1;
    }

    int result = -1;
    std::string error;
    int maxEntriesValue = maxEntries > 0 ? static_cast<int>(maxEntries) : 200000;
    if (maxEntriesValue > static_cast<int>(MAX_LIST_ENTRIES)) {
        maxEntriesValue = static_cast<int>(MAX_LIST_ENTRIES);
    }

    try {
        InputState input;
        input.fd = dupFd;
        dupFd = -1;

        plzma_context context{&input, nullptr};
        auto stream = plzma::makeSharedInStream(
            input_open, input_close, input_seek, input_read, context);
        auto decoder = plzma::makeSharedDecoder(stream, plzma_file_type_7z);
        if (!password.empty()) decoder->setPassword(password.c_str());
        if (!decoder->open()) {
            throw plzma::Exception(
                plzma_error_code_io,
                "Cannot open 7z archive (invalid password or unsupported format)",
                __FILE__,
                __LINE__);
        }

        auto items = decoder->items();
        if (!items) {
            throw plzma::Exception(
                plzma_error_code_io, "Cannot list 7z archive", __FILE__, __LINE__);
        }
        if (items->count() > static_cast<plzma_size_t>(maxEntriesValue)) {
            java.finish(env);
            rm_throw_io(env, "Too many entries");
            return -1;
        }
        java.entriesSeen = static_cast<int>(items->count());

        for (plzma_size_t index = 0; index < items->count(); ++index) {
            auto item = items->at(index);
            if (!isDirectoryItem(item)) continue;
            std::string path = itemPath(item);
            if (path.size() > MAX_PATH_BYTES) {
                java.finish(env);
                rm_throw_io(env, "Entry path is too long");
                return -1;
            }
            int cancel = java.pollCancel(false);
            if (cancel < 0) break;
            if (cancel == 1) {
                result = 1;
                break;
            }
            java.makeDirectory(path);
            if (java.hasPendingException() || java.hasError()) break;
        }

        if (result != 1 && !java.hasPendingException() && !java.hasError()) {
            auto outMap = plzma::makeShared<plzma::ItemOutStreamArray>(items->count());
            for (plzma_size_t index = 0; index < items->count(); ++index) {
                auto item = items->at(index);
                if (!item) continue;
                std::string path = itemPath(item);
                if (path.size() > MAX_PATH_BYTES) {
                    java.finish(env);
                    rm_throw_io(env, "Entry path is too long");
                    return -1;
                }
                auto* rawStream = new CallbackOutStream(
                    &java, path, item->isDir(), item->size(), &input);
                plzma::SharedPtr<plzma::OutStream> outStream(
                    static_cast<plzma::OutStream*>(rawStream));
                plzma::SharedPtr<plzma::Item> itemPointer(item);
                outMap->push(
                    plzma::Pair<plzma::SharedPtr<plzma::Item>,
                                plzma::SharedPtr<plzma::OutStream>>(
                        itemPointer, outStream));
            }

            int cancel = java.pollCancel(false);
            if (cancel < 0) {
                result = -1;
            } else if (cancel == 1) {
                result = 1;
            } else {
                bool extracted = decoder->extract(outMap);
                if (java.hasPendingException() || java.hasError()) {
                    result = -1;
                } else if (java.cancelled) {
                    result = 1;
                } else if (!extracted) {
                    error = "7z extraction failed";
                    result = -1;
                } else {
                    result = 0;
                }
            }
        } else if (result == 1) {
            // Cancelled before extraction.
        } else {
            result = -1;
        }
    } catch (const plzma::Exception& exception) {
        if (!java.hasPendingException() && !java.hasError() && !java.cancelled) {
            error = plzma_error(exception);
        }
        result = java.cancelled ? 1 : -1;
    } catch (const std::exception& exception) {
        if (!java.hasPendingException() && !java.hasError()) error = exception.what();
        result = -1;
    } catch (...) {
        if (!java.hasPendingException() && !java.hasError()) {
            error = "7z extraction failed";
        }
        result = -1;
    }

    if (dupFd >= 0) close(dupFd);

    if (result == 0) {
        if (!java.reportProgress(java.totalWritten, true)) {
            if (java.hasPendingException()) {
                java.rethrowPending(env);
                return -1;
            }
            result = -1;
        }
    }
    if (error.empty() && java.hasError()) error = java.errorMessage();
    if (java.hasPendingException()) {
        java.rethrowPending(env);
        return -1;
    }
    java.finish(env);
    if (result < 0) {
        rm_throw_io(env, error.empty() ? "7z extraction failed" : error);
        return -1;
    }
    return result;
}
