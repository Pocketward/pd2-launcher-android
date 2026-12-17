#ifndef PD2_WINDOW_OBSERVER_H
#define PD2_WINDOW_OBSERVER_H

#include <stdint.h>

/* One packet in each direction on the relay's inherited SOCK_SEQPACKET socket.
 * A new generation identifies a change of buffer sets even when X reuses an ID. */
struct pd2_window_watch {
    uint32_t generation, active, pending;
};

struct pd2_window_rect {
    int32_t x, y, width, height, screen_width, screen_height;
};

struct pd2_window_report {
    struct pd2_window_watch watch;
    /* All zero when hidden, covered, or away. */
    struct pd2_window_rect active, pending;
};

#endif
