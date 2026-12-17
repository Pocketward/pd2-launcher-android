#pragma once

#include <poll.h>
#include <stdint.h>
#include <unistd.h>

// Sockets that connected but have not sent HELLO. They share the frame poll and hold no buffers.
// Ownership transfers to the buffer allocator only once a complete packet is readable.
class PendingHellos {
public:
    static constexpr unsigned capacity = 4;

    ~PendingHellos() {
        for (auto &peer : peers) if (peer.fd >= 0) close(peer.fd);
    }

    void add(int fd, int64_t now) {
        for (auto &peer : peers) {
            if (peer.fd >= 0) continue;
            peer = {fd, now + 1000000000LL};
            return;
        }
        close(fd);
    }

    void prepare(pollfd *out, int64_t now, int *timeout) {
        for (unsigned i = 0; i < capacity; i++) {
            auto &peer = peers[i];
            if (peer.fd >= 0 && now >= peer.deadline) {
                close(peer.fd);
                peer.fd = -1;
            }
            out[i] = {peer.fd, POLLIN, 0};
            if (peer.fd < 0) continue;
            int left = (int)((peer.deadline - now + 999999) / 1000000);
            if (*timeout < 0 || left < *timeout) *timeout = left;
        }
    }

    int take(const pollfd *ready) {
        for (unsigned offset = 0; offset < capacity; offset++) {
            unsigned i = (next + offset) % capacity;
            if (!ready[i].revents || peers[i].fd < 0) continue;
            int fd = peers[i].fd;
            peers[i].fd = -1;
            next = (i + 1) % capacity;
            return fd;
        }
        return -1;
    }

private:
    struct Peer { int fd = -1; int64_t deadline = 0; };
    Peer peers[capacity]{};
    unsigned next = 0;
};
