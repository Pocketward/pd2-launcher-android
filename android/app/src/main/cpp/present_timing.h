// Display evidence for one uninterrupted presentation path. Kotlin samples counts within a period.
#pragma once
#include <stdint.h>

struct present_display {
    int64_t period, frames, confirmed_through_ns;
};

#ifdef __cplusplus
struct PresentTiming {
    int64_t period, frames, last_timestamp;

    void start(int64_t id) {
        period = id;
        frames = last_timestamp = 0;
    }

    void observe(int64_t timestamp) {
        if (timestamp > last_timestamp) {
            last_timestamp = timestamp;
            ++frames;
        }
    }

    present_display sample(bool waiting) const {
        return {period, frames > 0 ? frames : -1, waiting ? last_timestamp : 0};
    }
};
#endif
