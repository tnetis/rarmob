#include <jni.h>

#include "rarmob_java.hpp"

#ifndef _UNIX
#define _UNIX 1
#endif

#include "dll.hpp"

#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <mutex>
#include <string>
#include <unistd.h>

namespace {

constexpr int MAX_LIST_ENTRIES = 100000;
constexpr size_t MAX_PATH_BYTES = 16384;
constexpr uint64_t MAX_RAR_DICT_KB = 512ULL * 1024ULL; // 512 MiB

std::mutex g_unrar_mutex;

struct RarState {
    const std::string* password = nullptr;
    JavaExtractCallback* java = nullptr;
    int outputFd = -1;
    bool outputActive = false;
    std::string error;
};

const char* HOST_PATH_PREFIX = "/proc/self/fd/";

std::string unrar_error_message(int code) {
    switch (code) {
        case ERAR_NO_MEMORY: return "Out of memory";
        case ERAR_BAD_DATA: return "Corrupt RAR archive entry";
        case ERAR_BAD_ARCHIVE: return "Invalid or corrupt RAR archive";
        case ERAR_UNKNOWN_FORMAT: return "Unsupported RAR archive format";
        case ERAR_EOPEN: return "Cannot open archive";
        case ERAR_ECREATE: return "Cannot create output file";
        case ERAR_ECLOSE: return "Cannot close archive";
        case ERAR_EREAD: return "Cannot read archive";
        case ERAR_EWRITE: return "Cannot write output file";
        case ERAR_SMALL_BUF: return "Buffer too small";
        case ERAR_MISSING_PASSWORD: return "Password required";
        case ERAR_EREFERENCE: return "Unsupported RAR reference entry";
        case ERAR_BAD_PASSWORD: return "Incorrect password";
        case ERAR_LARGE_DICT: return "RAR dictionary is too large";
        case ERAR_USER_LIMIT: return "Extraction aborted";
        default: return "RAR error " + std::to_string(code);
    }
}

int write_all(int fd, const unsigned char* data, size_t len) {
    size_t written = 0;
    while (written < len) {
        ssize_t result = write(fd, data + written, len - written);
        if (result < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (result == 0) {
            errno = EIO;
            return -1;
        }
        written += static_cast<size_t>(result);
    }
    return 0;
}

int CALLBACK unrar_callback(UINT msg, LPARAM userData, LPARAM p1, LPARAM p2) {
    auto* state = reinterpret_cast<RarState*>(userData);
    if (state == nullptr) return -1;

    switch (msg) {
        case UCM_NEEDPASSWORDW: {
            if (state->password == nullptr || state->password->empty()) return -1;
            wchar_t* buffer = reinterpret_cast<wchar_t*>(p1);
            size_t capacity = static_cast<size_t>(p2);
            if (buffer == nullptr || capacity == 0) return -1;
            std::wstring wide;
            if (!rm_utf8_to_wide(
                    state->password->c_str(), state->password->size(), wide)) {
                return -1;
            }
            if (wide.size() + 1 > capacity) return -1;
            std::wmemcpy(buffer, wide.c_str(), wide.size() + 1);
            for (size_t i = 0; i < wide.size(); ++i) wide[i] = 0;
            return 0;
        }
        case UCM_NEEDPASSWORD: {
            if (state->password == nullptr || state->password->empty()) return -1;
            char* buffer = reinterpret_cast<char*>(p1);
            size_t capacity = static_cast<size_t>(p2);
            if (buffer == nullptr || capacity == 0) return -1;
            if (state->password->size() + 1 > capacity) return -1;
            std::memcpy(buffer, state->password->data(), state->password->size());
            buffer[state->password->size()] = '\0';
            return 0;
        }
        case UCM_PROCESSDATA: {
            if (state->java == nullptr) return 0;
            if (!state->outputActive || state->outputFd < 0) return -1;
            int cancel = state->java->pollCancel(false);
            if (cancel != 0) return -1;
            size_t len = static_cast<size_t>(p2);
            if (len == 0) return 0;
            if (!state->java->checkBeforeWrite(static_cast<int64_t>(len))) return -1;
            const auto* data = reinterpret_cast<const unsigned char*>(p1);
            if (write_all(state->outputFd, data, len) != 0) {
                state->java->setError(
                    std::string("Cannot write file: ") + std::strerror(errno));
                return -1;
            }
            state->java->addWritten(static_cast<int64_t>(len));
            if (!state->java->reportProgress(state->java->totalWritten, false)) return -1;
            return 0;
        }
        case UCM_LARGEDICT: {
            uint64_t dictKb = static_cast<uint64_t>(p1);
            return dictKb <= MAX_RAR_DICT_KB ? 1 : 0;
        }
        case UCM_CHANGEVOLUME:
        case UCM_CHANGEVOLUMEW:
            if (state->java != nullptr) {
                state->java->setError("Multi-volume RAR archives are not supported yet");
            } else if (state->error.empty()) {
                state->error = "Multi-volume RAR archives are not supported yet";
            }
            return -1;
        default:
            return 0;
    }
}

} // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_rarmob_nativebridge_NativeArchive_listRar(
    JNIEnv* env, jobject thiz, jint fd, jbyteArray passwordArray) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_unrar_mutex);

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
    struct FdCloser {
        int fd;
        ~FdCloser() {
            if (fd >= 0) close(fd);
        }
    } closer{dupFd};

    char fdPath[64];
    snprintf(fdPath, sizeof(fdPath), "/proc/self/fd/%d", dupFd);
    std::wstring pathWide;
    if (!rm_utf8_to_wide(fdPath, std::strlen(fdPath), pathWide)) {
        rm_throw_io(env, "Cannot build archive path");
        return nullptr;
    }

    RarState state;
    state.password = &password;

    RAROpenArchiveDataEx openData{};
    openData.ArcName = fdPath;
    openData.ArcNameW = &pathWide[0];
    openData.OpenMode = RAR_OM_LIST;
    openData.Callback = unrar_callback;
    openData.UserData = reinterpret_cast<LPARAM>(&state);

    HANDLE handle = RAROpenArchiveEx(&openData);
    if (handle == nullptr) {
        std::string message = !state.error.empty()
            ? state.error
            : unrar_error_message(static_cast<int>(openData.OpenResult));
        rm_throw_io(env, message);
        return nullptr;
    }
    RARSetCallback(handle, unrar_callback, reinterpret_cast<LPARAM>(&state));

    JavaLineList lines;
    if (!lines.init(env)) {
        RARCloseArchive(handle);
        return nullptr;
    }

    std::string error;
    int entries = 0;
    while (true) {
        RARHeaderDataEx header{};
        int rc = RARReadHeaderEx(handle, &header);
        if (rc == ERAR_END_ARCHIVE) break;
        if (rc != ERAR_SUCCESS) {
            error = !state.error.empty() ? state.error : unrar_error_message(rc);
            break;
        }
        if (++entries > MAX_LIST_ENTRIES) {
            error = "Too many entries";
            break;
        }

        std::string path = rm_wide_to_utf8(header.FileNameW);
        if (path.size() > MAX_PATH_BYTES) {
            error = "Entry path is too long";
            break;
        }

        bool isDirectory = (header.Flags & RHDF_DIRECTORY) != 0;
        bool unsupported = header.RedirType != 0;
        int type = unsupported ? 0 : (isDirectory ? 2 : 1);

        uint64_t size =
            (static_cast<uint64_t>(header.UnpSizeHigh) << 32) |
            static_cast<uint64_t>(header.UnpSize);
        if (size > static_cast<uint64_t>(INT64_MAX)) {
            size = static_cast<uint64_t>(INT64_MAX);
        }
        bool encrypted = (header.Flags & RHDF_ENCRYPTED) != 0 ||
            (openData.Flags & ROADF_ENCHEADERS) != 0;

        if (!lines.add(
                type, size, encrypted, path.data(), path.size())) {
            error = "Out of memory";
            break;
        }

        int skip = RARProcessFile(handle, RAR_SKIP, nullptr, nullptr);
        if (skip != ERAR_SUCCESS) {
            error = !state.error.empty() ? state.error : unrar_error_message(skip);
            break;
        }
    }

    RARCloseArchive(handle);
    if (!error.empty()) {
        lines.cleanup();
        rm_throw_io(env, error);
        return nullptr;
    }
    jobjectArray result = lines.finish();
    lines.cleanup();
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_app_rarmob_nativebridge_NativeArchive_extractRar(
    JNIEnv* env,
    jobject thiz,
    jint fd,
    jbyteArray passwordArray,
    jlong maxTotalBytes,
    jint maxEntries,
    jobject callback) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_unrar_mutex);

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
    struct FdCloser {
        int fd;
        ~FdCloser() {
            if (fd >= 0) close(fd);
        }
    } closer{dupFd};

    char fdPath[64];
    snprintf(fdPath, sizeof(fdPath), "/proc/self/fd/%d", dupFd);
    std::wstring pathWide;
    if (!rm_utf8_to_wide(fdPath, std::strlen(fdPath), pathWide)) {
        java.finish(env);
        rm_throw_io(env, "Cannot build archive path");
        return -1;
    }

    RarState state;
    state.password = &password;
    state.java = &java;

    RAROpenArchiveDataEx openData{};
    openData.ArcName = fdPath;
    openData.ArcNameW = &pathWide[0];
    openData.OpenMode = RAR_OM_EXTRACT;
    openData.Callback = unrar_callback;
    openData.UserData = reinterpret_cast<LPARAM>(&state);

    HANDLE handle = RAROpenArchiveEx(&openData);
    if (handle == nullptr) {
        std::string message = !state.error.empty()
            ? state.error
            : unrar_error_message(static_cast<int>(openData.OpenResult));
        if (java.hasPendingException()) {
            java.rethrowPending(env);
            return -1;
        }
        java.finish(env);
        rm_throw_io(env, message);
        return -1;
    }
    RARSetCallback(handle, unrar_callback, reinterpret_cast<LPARAM>(&state));

    int result = 0;
    std::string error;
    int entries = 0;
    const int maxEntriesValue = maxEntries > 0 ? static_cast<int>(maxEntries) : 0;

    while (result == 0) {
        int cancel = java.pollCancel(false);
        if (cancel < 0) {
            result = -1;
            break;
        }
        if (cancel == 1) {
            result = 1;
            break;
        }

        RARHeaderDataEx header{};
        int rc = RARReadHeaderEx(handle, &header);
        if (rc == ERAR_END_ARCHIVE) break;
        if (rc != ERAR_SUCCESS) {
            error = !state.error.empty() ? state.error : unrar_error_message(rc);
            result = -1;
            break;
        }
        if (++entries > MAX_LIST_ENTRIES ||
            (maxEntriesValue > 0 && entries > maxEntriesValue)) {
            error = "Too many entries";
            result = -1;
            break;
        }

        std::string path = rm_wide_to_utf8(header.FileNameW);
        if (path.size() > MAX_PATH_BYTES) {
            error = "Entry path is too long";
            result = -1;
            break;
        }

        bool isDirectory = (header.Flags & RHDF_DIRECTORY) != 0;
        bool unsupported = header.RedirType != 0;
        if (unsupported) {
            RARProcessFile(handle, RAR_SKIP, nullptr, nullptr);
            continue;
        }
        if (isDirectory) {
            java.makeDirectory(path);
            if (java.hasPendingException()) {
                result = -1;
                break;
            }
            RARProcessFile(handle, RAR_SKIP, nullptr, nullptr);
            continue;
        }

        uint64_t unpackedSize =
            (static_cast<uint64_t>(header.UnpSizeHigh) << 32) |
            static_cast<uint64_t>(header.UnpSize);
        if (unpackedSize > static_cast<uint64_t>(INT64_MAX)) {
            unpackedSize = static_cast<uint64_t>(INT64_MAX);
        }
        uint64_t packedSize =
            (static_cast<uint64_t>(header.PackSizeHigh) << 32) |
            static_cast<uint64_t>(header.PackSize);
        if (unpackedSize >= 64ULL * 1024ULL * 1024ULL &&
            packedSize > 0 &&
            unpackedSize / packedSize > 1000ULL) {
            error = "Suspicious compression ratio";
            result = -1;
            break;
        }

        int outputFd = java.openFile(path, unpackedSize);
        if (java.hasPendingException()) {
            result = -1;
            break;
        }
        if (outputFd < 0) {
            int skip = RARProcessFile(handle, RAR_SKIP, nullptr, nullptr);
            if (skip != ERAR_SUCCESS) {
                error = !state.error.empty() ? state.error : unrar_error_message(skip);
                result = -1;
                break;
            }
            continue;
        }

        state.outputFd = outputFd;
        state.outputActive = true;
        rc = RARProcessFile(handle, RAR_TEST, nullptr, nullptr);
        state.outputActive = false;
        state.outputFd = -1;
        close(outputFd);

        if (java.hasPendingException()) {
            result = -1;
            break;
        }
        if (java.hasError()) {
            error = java.errorMessage();
            result = -1;
            break;
        }
        if (java.cancelled) {
            result = 1;
            break;
        }
        if (!state.error.empty()) {
            error = state.error;
            result = -1;
            break;
        }
        if (rc != ERAR_SUCCESS) {
            error = unrar_error_message(rc);
            result = -1;
            break;
        }
    }

    RARCloseArchive(handle);

    if (java.hasPendingException()) {
        java.rethrowPending(env);
        return -1;
    }
    if (result == 0) {
        if (!java.reportProgress(java.totalWritten, true)) {
            if (java.hasPendingException()) {
                java.rethrowPending(env);
                return -1;
            }
            error = java.errorMessage();
            result = -1;
        }
    }
    if (error.empty() && java.hasError()) error = java.errorMessage();
    if (env->ExceptionCheck()) {
        java.finish(env);
        return -1;
    }
    java.finish(env);
    if (result < 0 && !error.empty()) {
        rm_throw_io(env, error);
    } else if (result < 0) {
        rm_throw_io(env, "RAR extraction failed");
    }
    return result;
}
