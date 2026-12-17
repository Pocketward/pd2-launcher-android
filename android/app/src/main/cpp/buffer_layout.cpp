// The proof of a display buffer's linear layout (pd2_present_layout.h). The app gets the fds of
// the buffer's own handle through a socket pair, as a producer gets them. For each fd that is a
// dma-buf at least as large as the picture, it writes the pattern of linear_layout.h at linear
// offsets, reads it back through gralloc's CPU lock, and then writes back what was there before.
// The proof holds when gralloc's CPU view has one plane of 4-byte pixels with the row pitch of the
// buffer's stride and shows the pattern at each sample. Every other result gives no proof, and
// the producer then shows the game through the X screen.
#include "buffer_layout.h"
#include "linear_layout.h"
#include "../../../../userland/pd2_present.h"

#include <errno.h>
#include <linux/dma-buf.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>

namespace {

constexpr int MAX_FDS = 16;
const char *const TOO_SMALL = "no dma-buf as large as the picture";

struct HandleFds {
    int fds[MAX_FDS];
    int count = 0;
    ~HandleFds() {
        for (int i = 0; i < count; i++) close(fds[i]);
    }
};

// The handle's fds, as a producer receives them.
bool handle_fds(AHardwareBuffer *buffer, HandleFds &out) {
    int pair[2];
    if (socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, pair) != 0) return false;
    bool ok = AHardwareBuffer_sendHandleToUnixSocket(buffer, pair[0]) == 0;
    if (ok) {
        int32_t words[1024];
        ok = pd2_recv_packet(pair[1], words, sizeof(words), MSG_DONTWAIT, out.fds, MAX_FDS, &out.count) > 0;
    }
    close(pair[0]);
    close(pair[1]);
    return ok;
}

bool sync_dma_buf(int fd, uint64_t flags) {
    struct dma_buf_sync sync = {flags};
    int result;
    do {
        result = ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync);
    } while (result < 0 && errno == EINTR);
    return result == 0;
}

// Null when the pattern written through [fd] comes back through gralloc's lock.
const char *try_fd(AHardwareBuffer *buffer, int fd, uint32_t width, uint32_t height, uint32_t row_pitch) {
    size_t length = (size_t)row_pitch * height;
    off_t size = lseek(fd, 0, SEEK_END);
    if (size < 0 || (uint64_t)size < length) return TOO_SMALL;
    void *map = mmap(nullptr, length, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) return "the dma-buf map was refused";
    auto *raw = (uint8_t *)map;
    auto *saved = (uint32_t *)malloc((size_t)height * PD2_LINEAR_SAMPLES * sizeof(uint32_t));
    const char *why = nullptr;
    // The sync is the dma-buf API: an fd that refuses it is no dma-buf, and nothing is written.
    if (saved == nullptr) {
        why = "no memory";
    } else if (!sync_dma_buf(fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_RW)) {
        why = "the dma-buf sync was refused";
    } else {
        pd2_linear_save_samples(raw, width, height, row_pitch, saved);
        pd2_linear_put_samples(raw, width, height, row_pitch, nullptr);
        sync_dma_buf(fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_RW);
        AHardwareBuffer_Planes planes;
        if (AHardwareBuffer_lockPlanes(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_RARELY, -1, nullptr, &planes) != 0) {
            why = "gralloc's lock was refused";
        } else {
            const AHardwareBuffer_Plane &plane = planes.planes[0];
            if (planes.planeCount != 1 || plane.pixelStride != 4 || plane.rowStride != row_pitch)
                why = "gralloc's CPU view has another row pitch";
            else if (!pd2_linear_samples_match((const uint8_t *)plane.data, width, height, plane.rowStride, plane.pixelStride))
                why = "the pattern did not come back at linear offsets";
            AHardwareBuffer_unlock(buffer, nullptr);
        }
        bool restored = sync_dma_buf(fd, DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE);
        pd2_linear_put_samples(raw, width, height, row_pitch, saved);
        if (restored) sync_dma_buf(fd, DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE);
    }
    free(saved);
    munmap(map, length);
    return why;
}

} // namespace

BufferLayout prove_linear_layout(AHardwareBuffer *buffer) {
    AHardwareBuffer_Desc desc = {};
    AHardwareBuffer_describe(buffer, &desc);
    if (desc.format != AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM || desc.layers != 1 || desc.width == 0 || desc.height == 0 ||
        desc.width > PD2_LINEAR_MAX_SIDE || desc.height > PD2_LINEAR_MAX_SIDE || desc.stride < desc.width ||
        desc.stride > PD2_LINEAR_MAX_SIDE)
        return {-1, 0, "not a single RGBA8 picture"};
    const uint32_t row_pitch = desc.stride * 4;
    HandleFds fds;
    if (!handle_fds(buffer, fds)) return {-1, 0, "the handle could not be read"};
    const char *why = TOO_SMALL;
    for (int f = 0; f < fds.count; f++) {
        const char *result = try_fd(buffer, fds.fds[f], desc.width, desc.height, row_pitch);
        if (result == nullptr) return {f, row_pitch, nullptr};
        if (result != TOO_SMALL) why = result;
    }
    return {-1, 0, why};
}
