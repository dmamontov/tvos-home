#pragma once
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include "storage/filenames.h"

namespace storage {
// Short private JSON files. Read into the upper half of the UTF-16 scratch
// array. After consuming k bytes the decoder writes at most 2*k bytes, so
// the unread tail starting at TextLimit+k is never overwritten.
constexpr int TextLimit = 8192;
template<class Read>
int smallText(uint16_t* text, int expected, Read input) {
    if (!text || expected < 1 || expected > TextLimit) return -1;
    char* raw = reinterpret_cast<char*>(text) + TextLimit;
    for (int at = 0; at < expected;) {
        int n = input(raw + at, expected - at);
        if (n <= 0 || n > expected - at) return -1;
        at += n;
    }
    char extra;
    if (input(&extra, 1) != 0) return -1;
    // Let Java handle replacement characters and malformed sequences.
    return filenames::decode(raw, expected, text);
}

// Only enumerate direct children of the already validated directory. Never
// descend into a symlink. Android rechecks canonical names before use.
template<class Visit, class Cancelled>
bool list(const char* path, Visit visit, Cancelled cancelled, bool retrySymlinks = false) {
    int fd = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return false;
    DIR* dir = fdopendir(fd);
    if (!dir) { close(fd); return false; }
    bool success = false;
    unsigned batch = 0;
    while (true) {
        if ((batch++ & 31) == 0 && cancelled()) break;
        errno = 0;
        dirent* item = readdir(dir);
        if (!item) { success = errno == 0; break; }
        const char* name = item->d_name;
        if (name[0] == '.') continue;
#ifdef __ANDROID__
        struct stat64 st{};
        int status = fstatat64(fd, name, &st, AT_SYMLINK_NOFOLLOW);
#else
        struct stat st{};
        int status = fstatat(fd, name, &st, AT_SYMLINK_NOFOLLOW);
#endif
        if (status < 0) {
            if (errno == ENOENT) continue;
            break; // A volume may require Android's path-based storage APIs.
        }
        bool folder = S_ISDIR(st.st_mode);
        if (retrySymlinks && S_ISLNK(st.st_mode)) break;
        if (!folder && !S_ISREG(st.st_mode)) continue;
        if (!visit(name, folder, folder ? 0 : int64_t(st.st_size))) break;
    }
    closedir(dir);
    return success;
}

enum CopyResult { Complete, Changed, Failed, Cancelled };

enum Picker { All = 0, Folders, Photos, Icons, Backups };

// Folders are handled by the caller. Test only the last 4 or 5 bytes.
inline bool pickerFile(const char* name, size_t length, int mode) {
    if (mode == Folders) return false;
    if (length < 4) return false;
    const char* dot = name + length - 4;
    if (*dot != '.' && length >= 5) --dot;
    if (*dot != '.') return false;
    char ext[5]{};
    for (int i = 0; dot + i + 1 < name + length; ++i) {
        char c = dot[i + 1];
        ext[i] = char(c >= 'A' && c <= 'Z' ? c + 32 : c);
    }
    if (mode == Backups) return !strcmp(ext, "json");
    return !strcmp(ext, "jpg") || !strcmp(ext, "jpeg") || !strcmp(ext, "png") ||
           (mode == Icons && !strcmp(ext, "ico"));
}

inline bool wallpaper(const char* name, size_t length) {
    return pickerFile(name, length, Photos);
}

// Preserve the existing cap after each top-level entry, including the
// remainder of an album that crosses 500. Only one subdirectory is visited.
template<class Emit>
int wallpapers(const char* root, bool first, Emit emit) {
    size_t prefix = strlen(root);
    if (prefix < 1 || prefix >= 4095) return -1;
    char path[4096];
    memcpy(path, root, prefix);
    if (path[prefix - 1] != '/') path[prefix++] = '/';
    int count = 0;
    bool done = false;
    auto add = [&](const char* album, const char* name) {
        if (!wallpaper(name, strlen(name))) return true;
        if (count == INT32_MAX || !emit(album, name)) return false;
        ++count;
        done = first;
        return !done;
    };
    auto never = [] { return false; };
    bool ok = list(root, [&](const char* name, bool folder, int64_t) {
        if (folder) {
            size_t n = strlen(name);
            if (n >= sizeof(path) - prefix) return false;
            memcpy(path + prefix, name, n + 1);
            if (!list(path, [&](const char* leaf, bool sub, int64_t) {
                    return sub || add(name, leaf);
                }, never, true)) return false;
        } else if (!add(nullptr, name)) return false;
        done = count >= 500;
        return !done;
    }, never, true);
    return ok || done ? count : -1;
}

// Borrow the descriptors for the duration of this call. The caller owns
// fsync, final metadata checks, destination reservation and publication.
template<class Notify>
CopyResult copy(int input, int output, int64_t expected, Notify notify) {
    if (input < 0 || output < 0 || input == output || expected < 0) return Failed;
    uint8_t bytes[16384];
    int64_t total = 0, next = 65536;
    int last = -1;
    for (;;) {
        ssize_t n = read(input, bytes, sizeof(bytes));
        if (n < 0 && errno == EINTR) continue;
        if (n < 0) return Failed;
        if (!n) return expected == total ? Complete : Changed;
        if (n > expected - total) return Changed;
        for (ssize_t pos = 0; pos < n;) {
            ssize_t written = write(output, bytes + pos, size_t(n - pos));
            if (written < 0 && errno == EINTR) continue;
            if (written <= 0) return Failed;
            pos += written;
        }
        total += n;
        if (total >= next || total == expected) {
            int percent = int(100.0 * total / expected);
            if (!notify(percent == last ? -1 : percent)) return Cancelled;
            last = percent;
            next = total > INT64_MAX - 65536 ? INT64_MAX : total + 65536;
        }
    }
}

// Only the five trailing code units can match a supported extension.
// Non-ASCII suffixes are handled by the platform's Unicode case mapping.
inline int kind(const uint16_t* tail, int n, bool entire) {
    if (!tail || n < 0 || n > 5) return -1;
    int dot = n - 1;
    while (dot >= 0 && tail[dot] != '.') --dot;
    if (dot < 0 || (!dot && entire)) return 0;
    char ext[5]{};
    for (int i = dot + 1; i < n; ++i) {
        int c = tail[i];
        if (!c || c > 127) return -1;
        ext[i - dot - 1] = char(c >= 'A' && c <= 'Z' ? c + 32 : c);
    }
    if (!strcmp(ext, "apk")) return 2;
    constexpr const char* photos[] = {"jpg","jpeg","png","webp","bmp","heic","heif","avif","gif"};
    for (const char* photo : photos) if (!strcmp(ext, photo)) return 1;
    return 0;
}

// Decimal byte counts allow 18 digits. Chunk extensions follow a semicolon.
inline int64_t number(const uint16_t* value, int length, bool chunk) {
    int base = chunk ? 16 : 10;
    int max = chunk ? 15 : 18;
    int64_t result = 0;
    if (!length) return -1;
    for (int i = 0; i < length; ++i) {
        uint16_t c = value[i];
        if (chunk && c == ';' && i) return result;
        if (i >= max) return -1;
        int digit = c >= '0' && c <= '9' ? c - '0' :
                    c >= 'a' && c <= 'f' ? c - 'a' + 10 :
                    c >= 'A' && c <= 'F' ? c - 'A' + 10 : 16;
        if (digit >= base) return -1;
        result = result * base + digit;
    }
    return result;
}
} // namespace storage

namespace storage {
// Read one range through a duplicate descriptor. pread leaves Java's shared
// file offset intact and supports presentation videos larger than 2 GiB on ARM.
template<class Consumer>
bool range(int fd, int64_t begin, int64_t end, Consumer consume) {
    if (fd < 0 || begin < 0 || end < begin) return false;
    uint8_t buffer[16384];
    while (begin < end) {
        size_t want = end - begin < int64_t(sizeof(buffer)) ? size_t(end - begin) : sizeof(buffer);
#ifdef __ANDROID__
        ssize_t n = pread64(fd, buffer, want, begin);
#else
        ssize_t n = pread(fd, buffer, want, begin);
#endif
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        if (!consume(buffer, int(n), begin)) return true;
        begin += n;
    }
    return true;
}

constexpr int MaxBoundary = 4096;

// Keep the matched prefix across reads, including boundaries with repeated
// prefixes. Return -1 for no match and -2 if the file could not be read.
inline int64_t find(int fd, int64_t begin, int64_t end, const uint8_t* needle, int length) {
    if (!needle || length < 1 || length > MaxBoundary) return -2;
    uint16_t prefix[MaxBoundary];
    prefix[0] = 0;
    for (int i = 1, j = 0; i < length; ++i) {
        while (j && needle[i] != needle[j]) j = prefix[j-1];
        if (needle[i] == needle[j]) ++j;
        prefix[i] = uint16_t(j);
    }
    int matched = 0;
    int64_t result = -1;
    bool ok = range(fd, begin, end, [&](const uint8_t* data, int n, int64_t offset) {
        for (int i = 0; i < n; ++i) {
            if (!matched) {
                auto p = static_cast<const uint8_t*>(memchr(data + i, needle[0], size_t(n - i)));
                if (!p) break;
                i = int(p - data);
            }
            while (matched && data[i] != needle[matched]) matched = prefix[matched-1];
            if (data[i] == needle[matched] && ++matched == length) {
                result = offset + i + 1 - length;
                return false;
            }
        }
        return true;
    });
    return ok ? result : -2;
}

inline bool extract(int input, int output, int64_t start, int64_t end) {
    if (output < 0 || input == output) return false;
    bool ok = true;
    return range(input, start, end, [&](const uint8_t* data, int count, int64_t) {
        while (count) {
            ssize_t n = write(output, data, size_t(count));
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) { ok = false; return false; }
            data += n;
            count -= int(n);
        }
        return true;
    }) && ok;
}
} // namespace storage
