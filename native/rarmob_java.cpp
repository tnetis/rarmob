#include "rarmob_java.hpp"

#include <cerrno>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <vector>

namespace {

void appendUtf8(std::string& out, uint32_t cp) {
    if (cp <= 0x7F) {
        out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FF) {
        out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else if (cp <= 0xFFFF) {
        out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else if (cp <= 0x10FFFF) {
        out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else {
        appendUtf8(out, 0xFFFD);
    }
}

} // namespace

int64_t rm_now_ms() {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return static_cast<int64_t>(ts.tv_sec) * 1000LL +
           static_cast<int64_t>(ts.tv_nsec / 1000000L);
}

void rm_wipe_string(std::string& value) {
    if (!value.empty()) {
        volatile char* ptr = &value[0];
        for (size_t i = 0; i < value.size(); ++i) ptr[i] = 0;
        value.clear();
    }
}

std::string rm_hex_encode(const char* data, size_t len) {
    static const char HEX[] = "0123456789abcdef";
    std::string out;
    out.resize(len * 2);
    for (size_t i = 0; i < len; ++i) {
        unsigned char value = static_cast<unsigned char>(data[i]);
        out[i * 2] = HEX[value >> 4];
        out[i * 2 + 1] = HEX[value & 0x0F];
    }
    return out;
}

std::string rm_wide_to_utf8(const wchar_t* data) {
    std::string out;
    if (data == nullptr) return out;
    for (size_t i = 0; data[i] != 0; ++i) {
        uint32_t cp = static_cast<uint32_t>(data[i]);
        if (sizeof(wchar_t) == 2 && cp >= 0xD800 && cp <= 0xDBFF) {
            uint32_t low = static_cast<uint32_t>(data[i + 1]);
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            } else {
                cp = 0xFFFD;
            }
        }
        appendUtf8(out, cp);
    }
    return out;
}

bool rm_utf8_to_wide(const char* data, size_t len, std::wstring& out) {
    out.clear();
    if (data == nullptr) return true;
    size_t i = 0;
    while (i < len) {
        unsigned char first = static_cast<unsigned char>(data[i]);
        uint32_t cp = 0;
        size_t extra = 0;
        if (first < 0x80) {
            cp = first;
        } else if ((first & 0xE0) == 0xC0) {
            cp = first & 0x1F;
            extra = 1;
        } else if ((first & 0xF0) == 0xE0) {
            cp = first & 0x0F;
            extra = 2;
        } else if ((first & 0xF8) == 0xF0) {
            cp = first & 0x07;
            extra = 3;
        } else {
            out.push_back(static_cast<wchar_t>(0xFFFD));
            ++i;
            continue;
        }
        if (extra > 0 && i + extra >= len) {
            out.push_back(static_cast<wchar_t>(0xFFFD));
            break;
        }
        bool valid = true;
        for (size_t j = 1; j <= extra; ++j) {
            unsigned char next = static_cast<unsigned char>(data[i + j]);
            if ((next & 0xC0) != 0x80) {
                valid = false;
                break;
            }
            cp = (cp << 6) | (next & 0x3F);
        }
        if (!valid) {
            out.push_back(static_cast<wchar_t>(0xFFFD));
            ++i;
            continue;
        }
        if (sizeof(wchar_t) == 2 && cp > 0xFFFF) {
            cp -= 0x10000;
            out.push_back(static_cast<wchar_t>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<wchar_t>(0xDC00 + (cp & 0x3FF)));
        } else {
            out.push_back(static_cast<wchar_t>(cp));
        }
        i += extra + 1;
    }
    return true;
}

void rm_throw_io(JNIEnv* env, const std::string& message) {
    if (env == nullptr || env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/io/IOException");
    if (cls == nullptr) return;
    env->ThrowNew(cls, message.c_str());
    env->DeleteLocalRef(cls);
}

bool rm_read_password(JNIEnv* env, jbyteArray array, std::string& out) {
    out.clear();
    if (array == nullptr) return true;
    jsize length = env->GetArrayLength(array);
    if (length <= 0) return true;
    if (length > 4096) return false;
    out.assign(static_cast<size_t>(length), '\0');
    env->GetByteArrayRegion(array, 0, length, reinterpret_cast<jbyte*>(&out[0]));
    for (char c : out) {
        if (c == '\0') {
            rm_wipe_string(out);
            return false;
        }
    }
    return true;
}

bool JavaLineList::init(JNIEnv* env) {
    env_ = env;
    listClass_ = env_->FindClass("java/util/ArrayList");
    if (listClass_ == nullptr) return false;
    stringClass_ = env_->FindClass("java/lang/String");
    if (stringClass_ == nullptr) return false;
    jmethodID ctor = env_->GetMethodID(listClass_, "<init>", "()V");
    addMethod_ = env_->GetMethodID(listClass_, "add", "(Ljava/lang/Object;)Z");
    toArrayMethod_ = env_->GetMethodID(
        listClass_, "toArray", "([Ljava/lang/Object;)[Ljava/lang/Object;");
    if (ctor == nullptr || addMethod_ == nullptr || toArrayMethod_ == nullptr) return false;
    list_ = env_->NewObject(listClass_, ctor);
    return list_ != nullptr && !env_->ExceptionCheck();
}

bool JavaLineList::add(int type, uint64_t size, bool encrypted, const char* path, size_t pathLen) {
    if (env_ == nullptr || list_ == nullptr) return false;
    std::string hex = rm_hex_encode(path != nullptr ? path : "", pathLen);
    char prefix[96];
    int prefixLen = snprintf(
        prefix, sizeof(prefix), "%d|%llu|%d|", type,
        static_cast<unsigned long long>(size), encrypted ? 1 : 0);
    if (prefixLen <= 0) return false;
    std::string line;
    line.reserve(static_cast<size_t>(prefixLen) + hex.size());
    line.append(prefix, static_cast<size_t>(prefixLen));
    line.append(hex);
    jstring javaLine = env_->NewStringUTF(line.c_str());
    if (javaLine == nullptr) return false;
    env_->CallBooleanMethod(list_, addMethod_, javaLine);
    env_->DeleteLocalRef(javaLine);
    return !env_->ExceptionCheck();
}

jobjectArray JavaLineList::finish() {
    if (env_ == nullptr || list_ == nullptr || stringClass_ == nullptr) return nullptr;
    jobjectArray empty = env_->NewObjectArray(0, stringClass_, nullptr);
    if (empty == nullptr) return nullptr;
    jobject result = env_->CallObjectMethod(list_, toArrayMethod_, empty);
    env_->DeleteLocalRef(empty);
    if (env_->ExceptionCheck()) return nullptr;
    return static_cast<jobjectArray>(result);
}

void JavaLineList::cleanup() {
    if (env_ == nullptr) return;
    if (list_ != nullptr) env_->DeleteLocalRef(list_);
    if (stringClass_ != nullptr) env_->DeleteLocalRef(stringClass_);
    if (listClass_ != nullptr) env_->DeleteLocalRef(listClass_);
    env_ = nullptr;
    list_ = nullptr;
    stringClass_ = nullptr;
    listClass_ = nullptr;
}

bool JavaExtractCallback::init(JNIEnv* env, jobject callback, jlong maxTotalBytesArg, jint maxEntriesArg) {
    if (env == nullptr || callback == nullptr) return false;
    if (env->GetJavaVM(&vm_) != JNI_OK) return false;
    maxTotalBytes = maxTotalBytesArg;
    maxEntries = maxEntriesArg;
    callbackRef_ = env->NewGlobalRef(callback);
    if (callbackRef_ == nullptr) return false;
    jclass cls = env->GetObjectClass(callback);
    if (cls == nullptr) return false;
    midIsCancelled_ = env->GetMethodID(cls, "isCancelled", "()Z");
    midMakeDirectory_ = env->GetMethodID(cls, "makeDirectory", "(Ljava/lang/String;)Z");
    midOpenFile_ = env->GetMethodID(cls, "openFile", "(Ljava/lang/String;J)I");
    midOnProgress_ = env->GetMethodID(cls, "onProgress", "(J)V");
    env->DeleteLocalRef(cls);
    if (midIsCancelled_ == nullptr || midMakeDirectory_ == nullptr ||
        midOpenFile_ == nullptr || midOnProgress_ == nullptr) {
        return false;
    }
    return !env->ExceptionCheck();
}

void JavaExtractCallback::finish(JNIEnv* env) {
    if (env == nullptr) return;
    if (callbackRef_ != nullptr) {
        env->DeleteGlobalRef(callbackRef_);
        callbackRef_ = nullptr;
    }
    if (pendingException_ != nullptr) {
        env->DeleteGlobalRef(pendingException_);
        pendingException_ = nullptr;
    }
}

JNIEnv* JavaExtractCallback::acquire(bool& attached) const {
    attached = false;
    JNIEnv* env = nullptr;
    if (vm_ == nullptr) return nullptr;
    jint result = vm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (result == JNI_EDETACHED) {
        if (vm_->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        } else {
            return nullptr;
        }
    } else if (result != JNI_OK) {
        return nullptr;
    }
    return env;
}

void JavaExtractCallback::release(JNIEnv*, bool attached) const {
    if (attached && vm_ != nullptr) {
        vm_->DetachCurrentThread();
    }
}

void JavaExtractCallback::setError(const std::string& message) {
    if (errorMessage_.empty()) errorMessage_ = message;
    failed = true;
}

bool JavaExtractCallback::captureException(JNIEnv* env) {
    if (env == nullptr || !env->ExceptionCheck()) return false;
    if (pendingException_ == nullptr) {
        jthrowable local = env->ExceptionOccurred();
        env->ExceptionClear();
        if (local != nullptr) {
            pendingException_ = static_cast<jthrowable>(env->NewGlobalRef(local));
            env->DeleteLocalRef(local);
        }
    } else {
        env->ExceptionClear();
    }
    failed = true;
    return true;
}

int JavaExtractCallback::pollCancel(bool force) {
    if (cancelled) return 1;
    if (pendingException_ != nullptr || failed) return -1;
    int64_t now = rm_now_ms();
    if (!force && now - lastCancelCheckMs_ < 50) return 0;
    lastCancelCheckMs_ = now;
    bool attached = false;
    JNIEnv* env = acquire(attached);
    if (env == nullptr) {
        setError("Cannot attach to JVM");
        return -1;
    }
    jboolean result = env->CallBooleanMethod(callbackRef_, midIsCancelled_);
    if (captureException(env)) {
        release(env, attached);
        return -1;
    }
    release(env, attached);
    if (result) {
        cancelled = true;
        return 1;
    }
    return 0;
}

int JavaExtractCallback::openFile(const std::string& path, uint64_t size) {
    if (pendingException_ != nullptr || failed) return -1;
    bool attached = false;
    JNIEnv* env = acquire(attached);
    if (env == nullptr) {
        setError("Cannot attach to JVM");
        return -1;
    }
    int result = callOpenFile(env, path, static_cast<jlong>(size));
    release(env, attached);
    return result;
}

bool JavaExtractCallback::makeDirectory(const std::string& path) {
    if (pendingException_ != nullptr || failed) return false;
    bool attached = false;
    JNIEnv* env = acquire(attached);
    if (env == nullptr) {
        setError("Cannot attach to JVM");
        return false;
    }
    jboolean result = JNI_FALSE;
    callBooleanWithString(env, midMakeDirectory_, path, &result);
    release(env, attached);
    return result == JNI_TRUE;
}

bool JavaExtractCallback::checkBeforeWrite(int64_t bytes) {
    if (bytes < 0) {
        setError("Invalid write size");
        return false;
    }
    if (maxTotalBytes > 0 && totalWritten > maxTotalBytes - bytes) {
        setError("Extraction size limit exceeded");
        return false;
    }
    return true;
}

void JavaExtractCallback::addWritten(int64_t bytes) {
    totalWritten += bytes;
}

bool JavaExtractCallback::checkRatio(int64_t compressedBytesRead) {
    if (totalWritten < 64LL * 1024LL * 1024LL) return true;
    if (compressedBytesRead <= 0) return true;
    if (totalWritten / compressedBytesRead > 1000LL) {
        setError("Suspicious compression ratio");
        return false;
    }
    return true;
}

bool JavaExtractCallback::reportProgress(int64_t totalBytes, bool force) {
    if (pendingException_ != nullptr || failed) return false;
    int64_t now = rm_now_ms();
    if (!force &&
        totalBytes - lastProgressBytes_ < 256LL * 1024LL &&
        now - lastProgressMs_ < 100) {
        return true;
    }
    lastProgressBytes_ = totalBytes;
    lastProgressMs_ = now;
    bool attached = false;
    JNIEnv* env = acquire(attached);
    if (env == nullptr) {
        setError("Cannot attach to JVM");
        return false;
    }
    bool ok = callVoidProgress(env, static_cast<jlong>(totalBytes));
    release(env, attached);
    return ok;
}

bool JavaExtractCallback::callVoidProgress(JNIEnv* env, jlong total) {
    env->CallVoidMethod(callbackRef_, midOnProgress_, total);
    return !captureException(env);
}

bool JavaExtractCallback::callBooleanWithString(
    JNIEnv* env, jmethodID method, const std::string& path, jboolean* result) {
    std::string hex = rm_hex_encode(path.data(), path.size());
    jstring argument = env->NewStringUTF(hex.c_str());
    if (argument == nullptr) {
        captureException(env);
        return false;
    }
    jboolean value = env->CallBooleanMethod(callbackRef_, method, argument);
    env->DeleteLocalRef(argument);
    if (captureException(env)) return false;
    if (result != nullptr) *result = value;
    return true;
}

int JavaExtractCallback::callOpenFile(JNIEnv* env, const std::string& path, jlong size) {
    std::string hex = rm_hex_encode(path.data(), path.size());
    jstring argument = env->NewStringUTF(hex.c_str());
    if (argument == nullptr) {
        captureException(env);
        return -1;
    }
    jint fd = env->CallIntMethod(callbackRef_, midOpenFile_, argument, size);
    env->DeleteLocalRef(argument);
    if (captureException(env)) return -1;
    return static_cast<int>(fd);
}

void JavaExtractCallback::rethrowPending(JNIEnv* env) {
    if (env == nullptr) return;
    jobject localThrowable = nullptr;
    if (pendingException_ != nullptr) {
        localThrowable = env->NewLocalRef(pendingException_);
    }
    finish(env);
    if (localThrowable != nullptr) {
        env->Throw(env, static_cast<jthrowable>(localThrowable));
        env->DeleteLocalRef(localThrowable);
    }
}
