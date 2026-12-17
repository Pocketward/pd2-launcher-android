#include "sync_file_status.h"

#include <errno.h>
#include <linux/sync_file.h>
#include <stdlib.h>
#include <sys/ioctl.h>

static int file_info(int fd, struct sync_file_info *info) {
    int result;
    do {
        result = ioctl(fd, SYNC_IOC_FILE_INFO, info);
    } while (result < 0 && errno == EINTR);
    return result;
}

int sync_file_status(int fd) {
    struct sync_file_info info = {0};
    return file_info(fd, &info) < 0 ? -errno : info.status;
}

int64_t sync_file_timestamp(int fd) {
    struct sync_fence_info local[4] = {0};
    struct sync_fence_info *fences = local;
    struct sync_file_info info = {.num_fences = 4, .sync_fence_info = (uintptr_t)local};
    if (file_info(fd, &info) < 0) {
        if (errno != EINVAL) return -1;
        // The usual small fence needs a single ioctl. A composite fence needs all its entries.
        info = (struct sync_file_info){0};
        if (file_info(fd, &info) < 0 || info.num_fences <= 4) return -1;
        if (info.status <= 0) return info.status;
        fences = calloc(info.num_fences, sizeof(*fences));
        if (fences == NULL) return -1;
        info.sync_fence_info = (uintptr_t)fences;
        if (file_info(fd, &info) < 0) info.status = -1;
    }
    int64_t time = info.status;
    if (info.status > 0) {
        time = -1;
        for (uint32_t i = 0; i < info.num_fences; ++i) {
            int64_t signal = (int64_t)fences[i].timestamp_ns;
            if (signal > 0 && signal > time) time = signal;
        }
    }
    if (fences != local) free(fences);
    return time;
}
