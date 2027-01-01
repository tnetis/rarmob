#pragma once

#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <string>

std::string rm_hex_encode(const char* data, size_t len);
std::string rm_wide_to_utf8(const wchar_t* data);
bool rm_utf8_to_wide(const char* data, size_t len, std::wstring& out);
void rm_wipe_string(std::string& value);
void rm_throw_io(JNIEnv* env, const std::string& message);
bool rm_read_password(JNIEnv* env, jbyteArray array, std::string& out);

int64_t rm_now_ms();

class JavaLineList {
public:
    bool init(JNIEnv* env);
    bool add(int type, uint64_t size, bool encrypted, const char* path, size_t pathLen);
    jobjectArray finish();
    void cleanup();

private:
    JNIEnv* env_ = nullptr;
    jclass listClass_ = nullptr;
    jclass stringClass_ = nullptr;
    jobject list_ = nullptr;
    jmethodID addMethod_ = nullptr;
    jmethodID toArrayMethod_ = nullptr;
};

class JavaExtractCallback {
public:
    bool init(JNIEnv* env, jobject callback, jlong maxTotalBytes, jint maxEntries);
    void finish(JNIEnv* env); // releases global refs; does not throw
    void rethrowPending(JNIEnv* env); // cleans up and throws the pending Java exception, if any

    bool captureException(JNIEnv* env);
    bool hasPendingException() const { return pendingException_ != nullptr; }
    void setError(const std::string& message);
    bool hasError() const { return !errorMessage_.empty(); }
    const std::string& errorMessage() const { return errorMessage_; }

    // 1 = cancelled, -1 = Java exception or failed, 0 = continue
    int pollCancel(bool force = false);

    // Returns fd, or -1 when skipped/unsuccessful. Check hasPendingException()/hasError().
    int openFile(const std::string& path, uint64_t size);
    bool makeDirectory(const std::string& path);
    bool checkBeforeWrite(int64_t bytes);
    void addWritten(int64_t bytes);
    bool checkRatio(int64_t compressedBytesRead);
    bool reportProgress(int64_t totalBytes, bool force);

    int64_t totalWritten = 0;
    int entriesSeen = 0;
    jlong maxTotalBytes = 0;
    jint maxEntries = 0;
    bool cancelled = false;
    bool failed = false;

private:
    JNIEnv* acquire(bool& attached) const;
    void release(JNIEnv* env, bool attached) const;
    bool callVoidProgress(JNIEnv* env, jlong total);
    bool callBooleanWithString(JNIEnv* env, jmethodID method, const std::string& path, jboolean* result);
    int callOpenFile(JNIEnv* env, const std::string& path, jlong size);

    JavaVM* vm_ = nullptr;
    jobject callbackRef_ = nullptr;
    jthrowable pendingException_ = nullptr;
    jmethodID midIsCancelled_ = nullptr;
    jmethodID midMakeDirectory_ = nullptr;
    jmethodID midOpenFile_ = nullptr;
    jmethodID midOnProgress_ = nullptr;
    std::string errorMessage_;
    int64_t lastProgressBytes_ = 0;
    int64_t lastProgressMs_ = 0;
    int64_t lastCancelCheckMs_ = 0;
};

