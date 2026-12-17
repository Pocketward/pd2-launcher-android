#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

struct x_frame {
    const uint8_t *data;
    int width, height;
    size_t row_bytes;
};

enum x_rotation { X_UPRIGHT, X_CLOCKWISE, X_COUNTERCLOCKWISE };

struct rgba_buffer {
    uint32_t *pixels;
    int width, height, stride;
    enum x_rotation rotation;
};

struct x_output {
    uint32_t *origin;
    ptrdiff_t dx, dy;
};

typedef uint32_t x_quad __attribute__((vector_size(16)));

struct x_block {
    x_quad row[4];
};

static inline x_quad x_rgba(x_quad bgrx) {
    typedef uint8_t bytes __attribute__((vector_size(16)));
    bytes p = (bytes)bgrx;
    return (x_quad)__builtin_shufflevector(p, p, 2, 1, 0, 3, 6, 5, 4, 7, 10, 9, 8, 11, 14, 13, 12, 15) | 0xff000000u;
}

static inline struct x_block x_transpose(x_quad a, x_quad b, x_quad c, x_quad d) {
    x_quad ab0 = __builtin_shufflevector(a, b, 0, 4, 1, 5);
    x_quad ab1 = __builtin_shufflevector(a, b, 2, 6, 3, 7);
    x_quad cd0 = __builtin_shufflevector(c, d, 0, 4, 1, 5);
    x_quad cd1 = __builtin_shufflevector(c, d, 2, 6, 3, 7);
    return (struct x_block){{
        __builtin_shufflevector(ab0, cd0, 0, 1, 4, 5),
        __builtin_shufflevector(ab0, cd0, 2, 3, 6, 7),
        __builtin_shufflevector(ab1, cd1, 0, 1, 4, 5),
        __builtin_shufflevector(ab1, cd1, 2, 3, 6, 7),
    }};
}

static inline void x_write_block(struct x_output dst, struct x_block block, int x, int y) {
    uint32_t *out = dst.origin + y * dst.dy + x * dst.dx;
    ptrdiff_t stride = dst.dy;
    const x_quad *p = block.row;
    if (dst.dx < 0) {
        block = x_transpose(p[0], p[1], p[2], p[3]);
        stride = dst.dx;
    } else if (dst.dy < 0) {
        block = x_transpose(p[3], p[2], p[1], p[0]);
        stride = dst.dx;
        out -= 3;
    }
    for (int i = 0; i < 4; ++i) memcpy(out + i * stride, &block.row[i], sizeof(x_quad));
}

static inline void x_scan_block(struct x_frame src, struct x_output dst, int x, int y, struct x_block *hash) {
    const uint8_t *start = src.data + (size_t)y * src.row_bytes + (size_t)x * 4;
    struct x_block block;
    for (int i = 0; i < 4; ++i) {
        x_quad pixels;
        memcpy(&pixels, start + i * src.row_bytes, sizeof(pixels));
        x_quad prev = hash->row[i];
        hash->row[i] = (prev ^ (prev >> 16)) * 0x9e3779b1u + pixels;
        if (dst.origin) block.row[i] = x_rgba(pixels);
    }
    if (dst.origin) x_write_block(dst, block, x, y);
}

static inline uint64_t x_hash_word(uint64_t hash, uint32_t word) {
    return (hash ^ word) * UINT64_C(1099511628211);
}

static inline uint64_t x_scan_edge(struct x_frame src, struct x_output dst, int x, int y, uint64_t hash) {
    uint32_t p;
    memcpy(&p, src.data + (size_t)y * src.row_bytes + (size_t)x * 4, sizeof(p));
    if (dst.origin) {
        dst.origin[y * dst.dy + x * dst.dx] =
            0xff000000u | (p & 0xff00u) | ((p >> 16) & 0xffu) | ((p & 0xffu) << 16);
    }
    return x_hash_word(hash, p);
}

static inline __attribute__((always_inline)) uint64_t x_scan(struct x_frame src, struct x_output dst) {
    enum { TILE = 32 };
    struct x_block hash = {0};
    int w = src.width & ~3, h = src.height & ~3;
    for (int top = 0; top < h; top += TILE) {
        int bottom = top + TILE < h ? top + TILE : h;
        for (int left = 0; left < w; left += TILE) {
            int right = left + TILE < w ? left + TILE : w;
            for (int y = top; y < bottom; y += 4) {
                for (int x = left; x < right; x += 4) x_scan_block(src, dst, x, y, &hash);
            }
        }
    }
    uint64_t result = UINT64_C(14695981039346656037);
    for (int i = 0; i < 4; ++i) {
        for (int j = 0; j < 4; ++j) result = x_hash_word(result, hash.row[i][j]);
    }
    for (int y = 0; y < src.height; ++y) {
        for (int x = y < h ? w : 0; x < src.width; ++x) result = x_scan_edge(src, dst, x, y, result);
    }
    return result;
}

static uint64_t x_frame_hash(struct x_frame src) {
    return x_scan(src, (struct x_output){0});
}

static uint64_t x_frame_copy(struct x_frame src, struct rgba_buffer dst) {
    int w = dst.rotation == X_UPRIGHT ? dst.width : dst.height;
    int h = dst.rotation == X_UPRIGHT ? dst.height : dst.width;
    if (w <= 0 || h <= 0) return x_frame_hash(src);
    int clipped = w < src.width || h < src.height;
    uint64_t full_hash = clipped ? x_frame_hash(src) : 0;
    if (w < src.width) src.width = w;
    if (h < src.height) src.height = h;

    uint64_t hash;
    if (dst.rotation == X_COUNTERCLOCKWISE) {
        uint32_t *origin = dst.pixels + (size_t)(src.width - 1) * dst.stride;
        hash = x_scan(src, (struct x_output){origin, -dst.stride, 1});
    } else if (dst.rotation == X_CLOCKWISE) {
        uint32_t *origin = dst.pixels + src.height - 1;
        hash = x_scan(src, (struct x_output){origin, dst.stride, -1});
    } else {
        hash = x_scan(src, (struct x_output){dst.pixels, 1, dst.stride});
    }
    return clipped ? full_hash : hash;
}
