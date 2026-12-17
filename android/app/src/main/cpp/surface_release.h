// The expected layer's release fence. On success the caller owns *fence (-1 if already released).
#pragma once

#include <android/surface_control.h>
#include <errno.h>

// Direct replacements and removals change one layer, even after its local handle is gone.
// A handoff can also move or hide the game in the X child's buffer transaction. Only query a
// control reported in these stats: the NDK aborts for any other.
static inline int surface_release_fence(ASurfaceTransactionStats *stats, ASurfaceControl *expected, int *fence) {
    if (!fence) return -EINVAL;
    *fence = -1;
    if (!stats) return -ENOENT;
    ASurfaceControl **controls = nullptr;
    size_t count = 0;
    ASurfaceTransactionStats_getASurfaceControls(stats, &controls, &count);
    int result = -ENOENT;
    ASurfaceControl *owner = nullptr;
    if (controls && expected) {
        for (size_t i = 0; i < count; ++i) {
            if (controls[i] == expected) {
                owner = expected;
                break;
            }
        }
    } else if (controls && count == 1) {
        owner = controls[0];
    }
    if (owner) {
        // The NDK returns -1 for NO_FENCE, either directly or via dup(-1) with EBADF.
        // Any other duplication error can hide a fence the compositor still owns.
        int fd;
        do {
            errno = 0;
            fd = ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, owner);
        } while (fd < 0 && errno == EINTR);
        if (fd < 0 && errno != 0 && errno != EBADF) {
            result = -errno;
        } else {
            *fence = fd;
            result = 0;
        }
    }
    if (controls != nullptr) ASurfaceTransactionStats_releaseASurfaceControls(controls);
    return result;
}
