/* SPDX-License-Identifier: MIT */
#ifndef PD2_VENUS_DISPLAY_H
#define PD2_VENUS_DISPLAY_H

#include <stdint.h>

#define PD2_VENUS_DISPLAY_PARAM 68u
#define PD2_VENUS_DISPLAY_IMPORT 68u
#define PD2_VENUS_DISPLAY_VERSION 1u

/* One connected display socket follows as SCM_RIGHTS. The worker consumes
 * one native buffer on it and replies with the signed VkResult. */
struct pd2_venus_display_import {
    uint32_t device_id[2];
    uint32_t image_id[2];
    uint32_t width;
    uint32_t height;
    uint32_t format;
};

static inline uint64_t pd2_venus_display_get_id(const uint32_t words[2])
{
    return words[0] | ((uint64_t)words[1] << 32);
}

static inline void pd2_venus_display_put_id(uint32_t words[2], uint64_t id)
{
    words[0] = (uint32_t)id;
    words[1] = (uint32_t)(id >> 32);
}

#endif
