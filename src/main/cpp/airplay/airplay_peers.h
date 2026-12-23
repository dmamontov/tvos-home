#pragma once

#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <mutex>
#include <string>

namespace airplay {
// UxPlay supplies the base64 representation of an authenticated sender's
// public key. Registration, including the first PIN, stays inside UxPlay.
class Peers {
    static constexpr size_t width = 44;
    static constexpr size_t capacity = 16;
    static constexpr char magic[] = "AirPlayPeers1\n";
    std::string path;
    std::mutex lock;
    struct Records {
        char header[sizeof(magic)-1];
        char keys[capacity][width];
    };
    static bool valid(const char* key) {
        if (!key || key[width-1] != '=') return false;
        for (size_t i = 0; i < width-1; ++i) {
            char c = key[i];
            if (!(('0' <= c && c <= '9') || ('A' <= c && c <= 'Z') ||
                  ('a' <= c && c <= 'z') || c == '+' || c == '/')) return false;
        }
        return true;
    }
    size_t readAll(Records& records) const {
        int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (fd < 0) return 0;
        struct stat st{};
        bool ok = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_uid == geteuid() &&
                  !(st.st_mode & 0077) && st.st_size > off_t(sizeof(records.header)) &&
                  st.st_size <= off_t(sizeof(records)) &&
                  (st.st_size - sizeof(records.header)) % width == 0 &&
                  read(fd, &records, st.st_size) == st.st_size;
        close(fd);
        if (!ok || memcmp(records.header, magic, sizeof(records.header))) return 0;
        size_t count = (st.st_size - sizeof(records.header))/width;
        for (size_t i = 0; i < count; ++i) if (!valid(records.keys[i])) return 0;
        return count;
    }
    static bool contains(const Records& r, size_t n, const char* key) {
        for (size_t i = 0; i < n; ++i) if (!memcmp(r.keys[i], key, width)) return true;
        return false;
    }

public:
    void init(const char* identity) { path = std::string(identity) + ".peers"; }

    bool known(const char* key) {
        if (!key || strlen(key) != width || !valid(key)) return false;
        std::lock_guard<std::mutex> guard(lock);
        Records r{};
        size_t n = readAll(r);
        return contains(r, n, key);
    }

    bool remember(const char* key) {
        if (path.empty() || !key || strlen(key) != width || !valid(key)) return false;
        std::lock_guard<std::mutex> guard(lock);
        Records r{};
        size_t n = readAll(r);
        if (contains(r, n, key)) return true;
        if (n == capacity) return false;
        memcpy(r.header, magic, sizeof(r.header));
        memcpy(r.keys[n], key, width);
        std::string tmp = path + ".tmp";
        unlink(tmp.c_str());
        int fd = open(tmp.c_str(), O_CREAT | O_WRONLY | O_CLOEXEC | O_EXCL | O_NOFOLLOW, 0600);
        if (fd < 0) return false;
        ssize_t len = sizeof(r.header) + (n+1)*width;
        bool ok = write(fd, &r, len) == len && fsync(fd) == 0;
        if (close(fd) || !ok || rename(tmp.c_str(), path.c_str())) {
            unlink(tmp.c_str());
            return false;
        }
        return true;
    }
};
}
