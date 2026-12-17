// Present fences for X buffer transactions. All calls hold the frame layer's lock.
#pragma once
#include "present_timing.h"
#include "sync_file_status.h"

#include <atomic>
#include <unistd.h>

struct CopyPresentTiming {
    // Callbacks and fences can arrive out of order. A ticket identifies the buffer post
    // even after intervening route changes. Bounds the fds held if one refresh never signals.
    static constexpr unsigned LIMIT = 32;
    static constexpr int AWAITING_CALLBACK = -2;
    uint64_t submitted;
    unsigned pending;
    int fences[LIMIT];
    bool enabled;
    int64_t route;
    PresentTiming display;

    void discard() {
        while (pending) {
            int fd = fences[(submitted - pending + 1) % LIMIT];
            --pending;
            if (fd >= 0) close(fd);
        }
    }

    void restart() {
        // Negative periods distinguish X from direct and survive destruction of this layer.
        static std::atomic<int64_t> periods{0};
        display.start(--periods);
    }

    void collect() {
        while (pending) {
            int fd = fences[(submitted - pending + 1) % LIMIT];
            if (fd == AWAITING_CALLBACK) break;
            int64_t timestamp = fd < 0 ? -1 : sync_file_timestamp(fd);
            if (timestamp == 0) break;
            if (fd >= 0) close(fd);
            --pending;
            if (timestamp < 0) restart();
            else display.observe(timestamp);
        }
    }

    void set_route(bool visible, int64_t id) {
        if (visible != enabled || (visible && id != route)) {
            discard();
            enabled = visible;
            route = id;
            if (visible) restart();
        }
    }

    uint64_t submit() {
        if (!enabled) return 0;
        if (pending == LIMIT) {
            collect();
            if (pending == LIMIT) {
                discard();
                restart();
            }
        }
        ++pending;
        ++submitted;
        fences[submitted % LIMIT] = AWAITING_CALLBACK;
        return submitted;
    }

    bool awaits(uint64_t ticket) const {
        return ticket > submitted - pending && ticket <= submitted && fences[ticket % LIMIT] == AWAITING_CALLBACK;
    }

    void complete(uint64_t ticket, int fd) {
        fences[ticket % LIMIT] = fd;
        collect();
    }

    present_display sample() {
        collect();
        return display.sample(pending != 0);
    }
};
