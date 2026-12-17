// The proof of a display buffer's linear layout for a producer that cannot read its allocator's
// gralloc handle (../../../../userland/pd2_present_layout.h).
#pragma once

#include <android/hardware_buffer.h>
#include <stdint.h>

struct BufferLayout {
    int fd_index;       // the fd of the buffer's handle that holds the pixels; -1: no proof
    uint32_t row_pitch; // bytes
    const char *why;    // with no proof: the first check that failed
};

// For an unused RGBA8 buffer with CPU read usage. It writes and then clears a pattern in the
// buffer. Each failure (no dma-buf, a refused map, sync or lock, another layout) gives no proof.
BufferLayout prove_linear_layout(AHardwareBuffer *buffer);
