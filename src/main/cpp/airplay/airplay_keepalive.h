#pragma once

#if defined(__linux__) || defined(__APPLE__)
#include <arpa/inet.h>
#include <dirent.h>
#include <fcntl.h>
#include <netinet/tcp.h>
#ifdef __APPLE__
#include <netinet/tcp_fsm.h>
#endif
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

namespace airplay {
// The pinned receiver owns its sockets and exposes neither descriptor through
// JNI. Match accepted streams to the control peer in the private :airplay
// process once per first frame. Never use a lack of video as a disconnect.
struct Endpoint {
    sockaddr_storage addr{};
    bool read(int fd, bool remote) {
        socklen_t len = sizeof(addr);
        auto* p = reinterpret_cast<sockaddr*>(&addr);
        return (remote ? getpeername(fd, p, &len) : getsockname(fd, p, &len)) == 0 &&
               (addr.ss_family == AF_INET || addr.ss_family == AF_INET6);
    }
    const sockaddr_in& v4() const { return *reinterpret_cast<const sockaddr_in*>(&addr); }
    const sockaddr_in6& v6() const { return *reinterpret_cast<const sockaddr_in6*>(&addr); }
    int port() const { return ntohs(addr.ss_family == AF_INET ? v4().sin_port : v6().sin6_port); }
    bool sameHost(const Endpoint& b) const {
        if (addr.ss_family != b.addr.ss_family) return false;
        if (addr.ss_family == AF_INET) return v4().sin_addr.s_addr == b.v4().sin_addr.s_addr;
        return v6().sin6_scope_id == b.v6().sin6_scope_id &&
               !memcmp(&v6().sin6_addr, &b.v6().sin6_addr, sizeof(in6_addr));
    }
};

inline bool tcpOption(int fd, int key, int value) {
    return setsockopt(fd, IPPROTO_TCP, key, &value, sizeof(value)) == 0;
}

inline bool protectStream(int fd) {
#ifdef __APPLE__
    const int idle = TCP_KEEPALIVE;
#else
    const int idle = TCP_KEEPIDLE;
#endif
    // A quiet but reachable desktop ACKs the probes. A lost Wi-Fi path
    // normally takes about 3 + 4 seconds to fail. Bound unacked writes too.
    const int yes = 1;
    if (!tcpOption(fd, idle, 3) || !tcpOption(fd, TCP_KEEPINTVL, 1) ||
        !tcpOption(fd, TCP_KEEPCNT, 4) ||
        setsockopt(fd, SOL_SOCKET, SO_KEEPALIVE, &yes, sizeof(yes))) return false;
#if defined(__linux__) && defined(TCP_USER_TIMEOUT)
    tcpOption(fd, TCP_USER_TIMEOUT, 7000);
#endif
    return true;
}

struct ReceiverSockets {
    struct Stream { int fd; int port; Endpoint peer; };
    Stream streams[24];
    int listeners[24];
    int count = 0, listening = 0;
    ReceiverSockets() = default;
    ReceiverSockets(const ReceiverSockets&) = delete;
    ReceiverSockets& operator=(const ReceiverSockets&) = delete;
    ~ReceiverSockets() {
        for (int i = 0; i < count; ++i) close(streams[i].fd);
    }
    void inspect(int original) {
        int type = 0;
        socklen_t len = sizeof(type);
        if (getsockopt(original, SOL_SOCKET, SO_TYPE, &type, &len) || type != SOCK_STREAM) return;
        // Pin the socket against fd reuse while inspecting and tuning it.
        int fd = fcntl(original, F_DUPFD_CLOEXEC, 0);
        if (fd < 0) return;
        Endpoint local, peer;
        int accepting = 0;
#ifdef __APPLE__
        tcp_connection_info info{};
        len = sizeof(info);
        bool known = !getsockopt(fd, IPPROTO_TCP, TCP_CONNECTION_INFO, &info, &len);
        accepting = info.tcpi_state == TCPS_LISTEN;
#else
        len = sizeof(accepting);
        bool known = !getsockopt(fd, SOL_SOCKET, SO_ACCEPTCONN, &accepting, &len);
#endif
        if (known && local.read(fd, false)) {
            if (accepting && listening < 24) listeners[listening++] = local.port();
            else if (!accepting && count < 24 && peer.read(fd, true)) {
                streams[count++] = {fd, local.port(), peer};
                return;
            }
        }
        close(fd);
    }
    int configure(int control) const {
        int tuned = 0;
        for (int i = 0; i < count; ++i) {
            const auto& s = streams[i];
            bool accepted = false, matched = false;
            for (int j = 0; j < listening; ++j) accepted |= listeners[j] == s.port;
            for (int j = 0; j < count; ++j)
                matched |= streams[j].port == control && s.peer.sameHost(streams[j].peer);
            if (accepted && matched && protectStream(s.fd)) ++tuned;
        }
        return tuned;
    }
};

inline int armMirror(int port) {
    if (port <= 0 || port > 65535) return 0;
    DIR* dir = opendir("/proc/self/fd");
    if (!dir) return 0;
    // Snapshot numbers before duplicating sockets so the scan never visits
    // its own copies. No descriptors are retained after this call.
    int fds[1024], n = 0;
    while (n < 1024) {
        dirent* entry = readdir(dir);
        if (!entry) break;
        char* end = nullptr;
        long value = strtol(entry->d_name, &end, 10);
        if (end != entry->d_name && !*end && value >= 0 && value <= 0x7fffffff)
            fds[n++] = static_cast<int>(value);
    }
    closedir(dir);
    ReceiverSockets sockets;
    for (int i = 0; i < n; ++i) sockets.inspect(fds[i]);
    return sockets.configure(port);
}
} // namespace airplay
#endif
