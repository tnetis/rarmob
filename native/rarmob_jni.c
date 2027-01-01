#include <jni.h>
#include <archive.h>
#include <archive_entry.h>

#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#define MAX_LIST_ENTRIES 100000
#define MAX_PATH_BYTES 16384
#define MAX_PASSWORD_BYTES 4096
#define IO_BLOCK_SIZE (64 * 1024)
#define PROGRESS_BYTES_STEP (256 * 1024)
#define PROGRESS_INTERVAL_MS 100
#define RATIO_CHECK_MIN_BYTES (64LL * 1024LL * 1024LL)
#define RATIO_LIMIT 1000LL

typedef struct {
    JNIEnv *env;
    jobject callback;
    jmethodID is_cancelled;
    jmethodID make_directory;
    jmethodID open_file;
    jmethodID on_progress;
    int64_t last_progress_bytes;
    int64_t last_progress_time_ms;
} ExtractContext;

static void throw_io_exception(JNIEnv *env, const char *message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass cls = (*env)->FindClass(env, "java/io/IOException");
    if (cls == NULL) return;
    (*env)->ThrowNew(env, cls, message != NULL ? message : "I/O error");
    (*env)->DeleteLocalRef(env, cls);
}

static void throw_archive_error(JNIEnv *env, struct archive *a, const char *fallback) {
    const char *err = a != NULL ? archive_error_string(a) : NULL;
    if (err == NULL || err[0] == '\0') err = fallback;
    char message[512];
    snprintf(message, sizeof(message), "%s", err);
    throw_io_exception(env, message);
}

static int64_t now_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (int64_t)ts.tv_sec * 1000LL + (int64_t)(ts.tv_nsec / 1000000L);
}

static int entry_is_regular(struct archive_entry *entry) {
    if (archive_entry_filetype(entry) != AE_IFREG) return 0;
    if (archive_entry_hardlink(entry) != NULL) return 0;
    if (archive_entry_symlink(entry) != NULL) return 0;
    return 1;
}

static char *hex_encode(const char *data, size_t len) {
    static const char HEX[] = "0123456789abcdef";
    if (len > (SIZE_MAX - 1) / 2) return NULL;
    size_t out_len = len * 2;
    char *out = (char *)malloc(out_len + 1);
    if (out == NULL) return NULL;
    for (size_t i = 0; i < len; i++) {
        unsigned char value = (unsigned char)data[i];
        out[i * 2] = HEX[value >> 4];
        out[i * 2 + 1] = HEX[value & 0x0f];
    }
    out[out_len] = '\0';
    return out;
}

static struct archive *open_archive(JNIEnv *env, jint fd, jbyteArray password) {
    if (fd < 0) {
        throw_io_exception(env, "Invalid archive descriptor");
        return NULL;
    }

    int archive_fd = dup((int)fd);
    if (archive_fd < 0) {
        throw_io_exception(env, "Cannot duplicate archive descriptor");
        return NULL;
    }

    (void) lseek(archive_fd, 0, SEEK_SET);

    struct archive *a = archive_read_new();
    if (a == NULL) {
        close(archive_fd);
        throw_io_exception(env, "Out of memory");
        return NULL;
    }

    archive_read_support_filter_gzip(a);
    archive_read_support_filter_bzip2(a);
    archive_read_support_filter_lzma(a);
    archive_read_support_filter_xz(a);
    archive_read_support_filter_zstd(a);
    archive_read_support_format_zip(a);
    archive_read_support_format_tar(a);
    archive_read_support_format_raw(a);

    if (password != NULL) {
        jsize length = (*env)->GetArrayLength(env, password);
        if (length < 0 || length > MAX_PASSWORD_BYTES) {
            archive_read_free(a);
            close(archive_fd);
            throw_io_exception(env, "Password is too long");
            return NULL;
        }
        if (length > 0) {
            size_t size = (size_t)length;
            char *buffer = (char *)malloc(size + 1);
            if (buffer == NULL) {
                archive_read_free(a);
                close(archive_fd);
                throw_io_exception(env, "Out of memory");
                return NULL;
            }
            (*env)->GetByteArrayRegion(env, password, 0, length, (jbyte *)buffer);
            buffer[size] = '\0';
            int add_result = archive_read_add_passphrase(a, buffer);
            memset(buffer, 0, size);
            free(buffer);
            if (add_result != ARCHIVE_OK) {
                throw_archive_error(env, a, "Cannot set password");
                archive_read_free(a);
                close(archive_fd);
                return NULL;
            }
        }
    }

    int open_result = archive_read_open_fd(a, archive_fd, IO_BLOCK_SIZE);
    if (open_result != ARCHIVE_OK) {
        throw_archive_error(env, a, "Cannot open archive");
        archive_read_free(a);
        return NULL;
    }
    return a;
}

static void close_archive(struct archive *a) {
    if (a == NULL) return;
    archive_read_close(a);
    archive_read_free(a);
}

static int write_all_at(int fd, const void *data, size_t length, off_t offset) {
    const unsigned char *cursor = (const unsigned char *)data;
    size_t remaining = length;
    while (remaining > 0) {
        ssize_t written = pwrite(fd, cursor, remaining, offset);
        if (written < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (written == 0) {
            errno = EIO;
            return -1;
        }
        cursor += (size_t)written;
        remaining -= (size_t)written;
        offset += written;
    }
    return 0;
}

static int callback_cancelled(ExtractContext *ctx) {
    jboolean cancelled = (*ctx->env)->CallBooleanMethod(ctx->env, ctx->callback, ctx->is_cancelled);
    if ((*ctx->env)->ExceptionCheck(ctx->env)) return -1;
    return cancelled ? 1 : 0;
}

static int report_progress(ExtractContext *ctx, int64_t total_bytes, int force) {
    int64_t now = now_ms();
    if (!force &&
        total_bytes - ctx->last_progress_bytes < PROGRESS_BYTES_STEP &&
        now - ctx->last_progress_time_ms < PROGRESS_INTERVAL_MS) {
        return 0;
    }
    ctx->last_progress_bytes = total_bytes;
    ctx->last_progress_time_ms = now;
    (*ctx->env)->CallVoidMethod(ctx->env, ctx->callback, ctx->on_progress, (jlong)total_bytes);
    if ((*ctx->env)->ExceptionCheck(ctx->env)) return -1;
    return 0;
}

JNIEXPORT jint JNICALL
Java_app_rarmob_nativebridge_NativeArchive_detectFormat(
    JNIEnv* env, jobject thiz, jint fd) {
    (void)env;
    (void)thiz;
    if (fd < 0) return 0;
    unsigned char magic[8];
    ssize_t count = 0;
    do {
        count = pread((int)fd, magic, sizeof(magic), 0);
    } while (count < 0 && errno == EINTR);
    if (count < 6) return 0;
    if (magic[0] == 0x37 && magic[1] == 0x7A && magic[2] == 0xBC &&
        magic[3] == 0xAF && magic[4] == 0x27 && magic[5] == 0x1C) {
        return 2;
    }
    if (count >= 7 && magic[0] == 0x52 && magic[1] == 0x61 && magic[2] == 0x72 &&
        magic[3] == 0x21 && magic[4] == 0x1A && magic[5] == 0x07) {
        return 1;
    }
    return 0;
}

JNIEXPORT jobjectArray JNICALL
Java_app_rarmob_nativebridge_NativeArchive_list(
    JNIEnv *env, jobject thiz, jint fd, jbyteArray password) {
    (void)thiz;
    struct archive *a = open_archive(env, fd, password);
    if (a == NULL) return NULL;

    jobject result_array = NULL;
    jobject list = NULL;
    jclass list_class = NULL;
    jclass string_class = NULL;
    jobject empty_array = NULL;
    struct archive_entry *entry = NULL;
    int entry_count = 0;

    list_class = (*env)->FindClass(env, "java/util/ArrayList");
    if (list_class == NULL) goto cleanup;
    jmethodID list_ctor = (*env)->GetMethodID(env, list_class, "<init>", "()V");
    jmethodID list_add = (*env)->GetMethodID(env, list_class, "add", "(Ljava/lang/Object;)Z");
    if (list_ctor == NULL || list_add == NULL) goto cleanup;

    list = (*env)->NewObject(env, list_class, list_ctor);
    if (list == NULL) goto cleanup;

    while (1) {
        int read_result = archive_read_next_header(a, &entry);
        if (read_result == ARCHIVE_EOF) break;
        if (read_result != ARCHIVE_OK && read_result != ARCHIVE_WARN) {
            throw_archive_error(env, a, "Cannot read archive entry");
            goto cleanup;
        }
        if (++entry_count > MAX_LIST_ENTRIES) {
            throw_io_exception(env, "Too many entries");
            goto cleanup;
        }

        const char *path = archive_entry_pathname(entry);
        size_t path_len = path != NULL ? strlen(path) : 0;
        if (path_len > MAX_PATH_BYTES) {
            throw_io_exception(env, "Entry path is too long");
            goto cleanup;
        }
        char *hex_path = hex_encode(path != NULL ? path : "", path_len);
        if (hex_path == NULL) {
            throw_io_exception(env, "Out of memory");
            goto cleanup;
        }

        int type = 0;
        mode_t file_type = archive_entry_filetype(entry);
        if (entry_is_regular(entry)) type = 1;
        else if (file_type == AE_IFDIR) type = 2;

        la_int64_t entry_size = archive_entry_size(entry);
        if (entry_size < 0) entry_size = 0;
        int encrypted = archive_entry_is_encrypted(entry) > 0 ? 1 : 0;

        char prefix[96];
        int prefix_len = snprintf(
            prefix, sizeof(prefix), "%d|%lld|%d|", type, (long long)entry_size, encrypted);
        size_t line_len = (size_t)prefix_len + path_len * 2;
        char *line = (char *)malloc(line_len + 1);
        if (line == NULL) {
            free(hex_path);
            throw_io_exception(env, "Out of memory");
            goto cleanup;
        }
        memcpy(line, prefix, (size_t)prefix_len);
        memcpy(line + prefix_len, hex_path, path_len * 2);
        line[line_len] = '\0';
        free(hex_path);

        jstring java_line = (*env)->NewStringUTF(env, line);
        free(line);
        if (java_line == NULL) goto cleanup;

        (*env)->CallBooleanMethod(env, list, list_add, java_line);
        (*env)->DeleteLocalRef(env, java_line);
        if ((*env)->ExceptionCheck(env)) goto cleanup;

        int skip_result = archive_read_data_skip(a);
        if (skip_result != ARCHIVE_OK && skip_result != ARCHIVE_WARN) {
            throw_archive_error(env, a, "Cannot read archive entry");
            goto cleanup;
        }
    }

    string_class = (*env)->FindClass(env, "java/lang/String");
    if (string_class == NULL) goto cleanup;
    empty_array = (*env)->NewObjectArray(env, 0, string_class, NULL);
    if (empty_array == NULL) goto cleanup;
    jmethodID to_array = (*env)->GetMethodID(
        env, list_class, "toArray", "([Ljava/lang/Object;)[Ljava/lang/Object;");
    if (to_array == NULL) goto cleanup;

    result_array = (*env)->CallObjectMethod(env, list, to_array, empty_array);
    if ((*env)->ExceptionCheck(env)) {
        result_array = NULL;
        goto cleanup;
    }

cleanup:
    if (empty_array != NULL) (*env)->DeleteLocalRef(env, empty_array);
    if (string_class != NULL) (*env)->DeleteLocalRef(env, string_class);
    if (list != NULL) (*env)->DeleteLocalRef(env, list);
    if (list_class != NULL) (*env)->DeleteLocalRef(env, list_class);
    close_archive(a);
    return (jobjectArray)result_array;
}

JNIEXPORT jint JNICALL
Java_app_rarmob_nativebridge_NativeArchive_extract(
    JNIEnv *env,
    jobject thiz,
    jint fd,
    jbyteArray password,
    jlong max_total_bytes,
    jint max_entries,
    jobject callback) {
    (void)thiz;
    if (callback == NULL) {
        throw_io_exception(env, "Missing extraction callback");
        return -1;
    }

    struct archive *a = open_archive(env, fd, password);
    if (a == NULL) return -1;

    jclass callback_class = (*env)->GetObjectClass(env, callback);
    if (callback_class == NULL) {
        close_archive(a);
        return -1;
    }

    ExtractContext ctx;
    memset(&ctx, 0, sizeof(ctx));
    ctx.env = env;
    ctx.callback = callback;
    ctx.is_cancelled = (*env)->GetMethodID(env, callback_class, "isCancelled", "()Z");
    ctx.make_directory = (*env)->GetMethodID(
        env, callback_class, "makeDirectory", "(Ljava/lang/String;)Z");
    ctx.open_file = (*env)->GetMethodID(
        env, callback_class, "openFile", "(Ljava/lang/String;J)I");
    ctx.on_progress = (*env)->GetMethodID(env, callback_class, "onProgress", "(J)V");
    if (ctx.is_cancelled == NULL || ctx.make_directory == NULL ||
        ctx.open_file == NULL || ctx.on_progress == NULL) {
        (*env)->DeleteLocalRef(env, callback_class);
        close_archive(a);
        return -1;
    }

    int result = 0; /* 0 = success, 1 = cancelled, -1 = error/exception */
    int64_t total_written = 0;
    int entries_seen = 0;
    int64_t byte_limit = max_total_bytes > 0 ? (int64_t)max_total_bytes : 0;
    int entry_limit = max_entries > 0 ? (int)max_entries : 0;

    while (result == 0) {
        int cancel_state = callback_cancelled(&ctx);
        if (cancel_state < 0) {
            result = -1;
            break;
        }
        if (cancel_state == 1) {
            result = 1;
            break;
        }

        struct archive_entry *entry = NULL;
        int read_result = archive_read_next_header(a, &entry);
        if (read_result == ARCHIVE_EOF) break;
        if (read_result != ARCHIVE_OK && read_result != ARCHIVE_WARN) {
            throw_archive_error(env, a, "Cannot read archive entry");
            result = -1;
            break;
        }
        if (entry_limit > 0 && ++entries_seen > entry_limit) {
            throw_io_exception(env, "Too many entries");
            result = -1;
            break;
        }

        const char *path = archive_entry_pathname(entry);
        if (path == NULL || path[0] == '\0') {
            int skip_result = archive_read_data_skip(a);
            if (skip_result != ARCHIVE_OK && skip_result != ARCHIVE_WARN) {
                throw_archive_error(env, a, "Cannot read archive entry");
                result = -1;
            }
            continue;
        }

        size_t path_len = strlen(path);
        if (path_len > MAX_PATH_BYTES) {
            throw_io_exception(env, "Entry path is too long");
            result = -1;
            break;
        }
        char *hex_path = hex_encode(path, path_len);
        if (hex_path == NULL) {
            throw_io_exception(env, "Out of memory");
            result = -1;
            break;
        }
        jstring java_path = (*env)->NewStringUTF(env, hex_path);
        free(hex_path);
        if (java_path == NULL) {
            result = -1;
            break;
        }

        mode_t file_type = archive_entry_filetype(entry);
        if (file_type == AE_IFDIR) {
            (*env)->CallBooleanMethod(env, callback, ctx.make_directory, java_path);
            (*env)->DeleteLocalRef(env, java_path);
            if ((*env)->ExceptionCheck(env)) {
                result = -1;
                break;
            }
            int skip_result = archive_read_data_skip(a);
            if (skip_result != ARCHIVE_OK && skip_result != ARCHIVE_WARN) {
                throw_archive_error(env, a, "Cannot read archive entry");
                result = -1;
                break;
            }
            continue;
        }

        if (!entry_is_regular(entry)) {
            /* Symlinks, hardlinks, devices and other special entries are skipped. */
            (*env)->DeleteLocalRef(env, java_path);
            int skip_result = archive_read_data_skip(a);
            if (skip_result != ARCHIVE_OK && skip_result != ARCHIVE_WARN) {
                throw_archive_error(env, a, "Cannot read archive entry");
                result = -1;
                break;
            }
            continue;
        }

        la_int64_t declared_size = archive_entry_size(entry);
        if (declared_size < 0) declared_size = 0;
        jint output_fd = (*env)->CallIntMethod(
            env, callback, ctx.open_file, java_path, (jlong)declared_size);
        (*env)->DeleteLocalRef(env, java_path);
        if ((*env)->ExceptionCheck(env)) {
            result = -1;
            break;
        }
        if (output_fd < 0) {
            int skip_result = archive_read_data_skip(a);
            if (skip_result != ARCHIVE_OK && skip_result != ARCHIVE_WARN) {
                throw_archive_error(env, a, "Cannot read archive entry");
                result = -1;
                break;
            }
            continue;
        }

        int64_t entry_start_input = archive_filter_bytes(a, -1);
        int64_t entry_written = 0;
        while (result == 0) {
            cancel_state = callback_cancelled(&ctx);
            if (cancel_state < 0) {
                result = -1;
                break;
            }
            if (cancel_state == 1) {
                result = 1;
                break;
            }

            const void *block = NULL;
            size_t block_size = 0;
            la_int64_t block_offset = 0;
            int block_result = archive_read_data_block(
                a, &block, &block_size, &block_offset);
            if (block_result == ARCHIVE_EOF) break;
            if (block_result != ARCHIVE_OK) {
                throw_archive_error(env, a, "Cannot extract archive entry");
                result = -1;
                break;
            }
            if (block_size == 0) continue;

            if (result == 0) {
                int64_t block_len = (int64_t)block_size;
                if (block_len < 0 ||
                    (byte_limit > 0 && total_written > byte_limit - block_len)) {
                    throw_io_exception(env, "Extraction size limit exceeded");
                    result = -1;
                    break;
                }
            }

            if (write_all_at(
                    (int)output_fd,
                    block,
                    block_size,
                    (off_t)block_offset) != 0) {
                char message[128];
                snprintf(message, sizeof(message), "Cannot write file: %s", strerror(errno));
                throw_io_exception(env, message);
                result = -1;
                break;
            }

            total_written += (int64_t)block_size;
            entry_written += (int64_t)block_size;

            int64_t input_delta = archive_filter_bytes(a, -1) - entry_start_input;
            if (entry_written >= RATIO_CHECK_MIN_BYTES &&
                input_delta > 0 &&
                entry_written / input_delta > RATIO_LIMIT) {
                throw_io_exception(env, "Suspicious compression ratio");
                result = -1;
                break;
            }

            if (report_progress(&ctx, total_written, 0) != 0) {
                result = -1;
                break;
            }
        }

        if (close((int)output_fd) != 0 && result == 0) {
            char message[128];
            snprintf(message, sizeof(message), "Cannot close file: %s", strerror(errno));
            throw_io_exception(env, message);
            result = -1;
        }
        if (result != 0) break;
    }

    if (result == 0) {
        report_progress(&ctx, total_written, 1);
        if ((*env)->ExceptionCheck(env)) {
            result = -1;
        }
    }

    (*env)->DeleteLocalRef(env, callback_class);
    close_archive(a);
    return (jint)result;
}
