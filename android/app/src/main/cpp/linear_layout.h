// The pattern of the linear-layout proof (buffer_layout.cpp). The app writes it into the raw
// dma-buf at linear offsets, row y at y x row pitch, and reads it back through gralloc's CPU lock.
// Each row has 10 sample pixels: its first, its last and 8 spread pixels that move from row to row,
// so a tiled or swizzled layout, another row pitch or an offset moves samples away. Each value is
// unique for its position (x and y are below 8192). A test of every pixel took about 30 ms for
// each 1068 x 600 buffer on the OnePlus Pad (uncached reads); the samples take far less.
#ifndef PD2_LINEAR_LAYOUT_H
#define PD2_LINEAR_LAYOUT_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

#define PD2_LINEAR_SAMPLES 10u
#define PD2_LINEAR_MAX_SIDE 8192u

static inline uint32_t pd2_linear_sample_x(uint32_t y, uint32_t sample, uint32_t width) {
    if (sample == 0) return 0;
    if (sample == 1) return width - 1;
    return (uint32_t)(((uint64_t)(sample - 2) * width / (PD2_LINEAR_SAMPLES - 2) + (uint64_t)y * 13u) % width);
}

static inline uint32_t pd2_linear_sample_value(uint32_t x, uint32_t y) {
    return (y << 13 | x) ^ 0x9e3779b9u;
}

static inline size_t pd2_linear_sample_offset(uint32_t y, uint32_t sample, uint32_t width, uint32_t row_pitch) {
    return (size_t)y * row_pitch + (size_t)pd2_linear_sample_x(y, sample, width) * 4;
}

// The values at the sample positions of [raw] into [saved] (height x PD2_LINEAR_SAMPLES values).
static inline void pd2_linear_save_samples(const uint8_t *raw, uint32_t width, uint32_t height, uint32_t row_pitch,
                                           uint32_t *saved) {
    for (uint32_t y = 0; y < height; y++)
        for (uint32_t s = 0; s < PD2_LINEAR_SAMPLES; s++)
            memcpy(&saved[(size_t)y * PD2_LINEAR_SAMPLES + s], raw + pd2_linear_sample_offset(y, s, width, row_pitch), 4);
}

// Writes the pattern into [raw], or with [saved] the values that pd2_linear_save_samples took.
static inline void pd2_linear_put_samples(uint8_t *raw, uint32_t width, uint32_t height, uint32_t row_pitch,
                                          const uint32_t *saved) {
    for (uint32_t y = 0; y < height; y++) {
        for (uint32_t s = 0; s < PD2_LINEAR_SAMPLES; s++) {
            uint32_t v = saved ? saved[(size_t)y * PD2_LINEAR_SAMPLES + s]
                               : pd2_linear_sample_value(pd2_linear_sample_x(y, s, width), y);
            memcpy(raw + pd2_linear_sample_offset(y, s, width, row_pitch), &v, 4);
        }
    }
}

// The CPU view [cpu] (gralloc's lock: its row stride and pixel stride in bytes) has the pattern.
static inline bool pd2_linear_samples_match(const uint8_t *cpu, uint32_t width, uint32_t height, uint32_t row_stride,
                                            uint32_t pixel_stride) {
    for (uint32_t y = 0; y < height; y++) {
        for (uint32_t s = 0; s < PD2_LINEAR_SAMPLES; s++) {
            uint32_t x = pd2_linear_sample_x(y, s, width), v;
            memcpy(&v, cpu + (size_t)y * row_stride + (size_t)x * pixel_stride, 4);
            if (v != pd2_linear_sample_value(x, y)) return false;
        }
    }
    return true;
}

#endif
