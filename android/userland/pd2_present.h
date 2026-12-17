/* PD2's direct-present socket, shared by the Android display and its Linux and bionic producers. */
#ifndef PD2_PRESENT_H
#define PD2_PRESENT_H

#include <errno.h>
#include <linux/sync_file.h>
#include <poll.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>

#define PD2_PRESENT_MAGIC 0x50443250u
#define PD2_PRESENT_VERSION 2u
#define PD2_PRESENT_RGBA8 1u /* AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM */
#define PD2_PRESENT_MAX_SLOTS 5u
#define PD2_PRESENT_WAIT_NS 100000000LL
#define PD2_PRESENT_ACTIVE_XID_WORD (196 / sizeof(uint32_t))
#define PD2_PRESENT_PENDING_XID_WORD (200 / sizeof(uint32_t))
#define PD2_PRESENT_ACTIVE_EXTENT_WORD (204 / sizeof(uint32_t))
#define PD2_PRESENT_PENDING_EXTENT_WORD (208 / sizeof(uint32_t))
#define PD2_PRESENT_ELIGIBILITY_SEQ_WORD (212 / sizeof(uint32_t))

enum pd2_present_type { PD2_MSG_HELLO = 1, PD2_MSG_BUFFERS, PD2_MSG_PRESENT, PD2_MSG_RELEASE };

/* HELLO and BUFFERS name the X window in index. PRESENT and RELEASE name a slot.
 * PRESENT.count is the VkPresentModeKHR + 1; format is an optional frame timing serial. */
struct pd2_present_msg {
    uint32_t magic, version, type, index, width, height, count, format;
};

static inline uint32_t pd2_present_extent(uint32_t width, uint32_t height)
{
    return width && height && width <= UINT16_MAX && height <= UINT16_MAX ? (width << 16) | height : 0;
}

/* All publishers for one page hold the display's lock. Recover if the previous
 * display process exited between the start and end of its update. */
static inline void pd2_present_publish_windows(uint32_t *page, uint32_t active_xid, uint32_t active_extent,
                                               uint32_t pending_xid, uint32_t pending_extent)
{
    uint32_t seq = __atomic_load_n(&page[PD2_PRESENT_ELIGIBILITY_SEQ_WORD], __ATOMIC_RELAXED);
    if (!(seq & 1u) &&
        __atomic_load_n(&page[PD2_PRESENT_ACTIVE_XID_WORD], __ATOMIC_RELAXED) == active_xid &&
        __atomic_load_n(&page[PD2_PRESENT_ACTIVE_EXTENT_WORD], __ATOMIC_RELAXED) == active_extent &&
        __atomic_load_n(&page[PD2_PRESENT_PENDING_XID_WORD], __ATOMIC_RELAXED) == pending_xid &&
        __atomic_load_n(&page[PD2_PRESENT_PENDING_EXTENT_WORD], __ATOMIC_RELAXED) == pending_extent)
        return;
    uint32_t writing = seq | 1u;
    __atomic_store_n(&page[PD2_PRESENT_ELIGIBILITY_SEQ_WORD], writing, __ATOMIC_RELAXED);
    __atomic_thread_fence(__ATOMIC_RELEASE);
    __atomic_store_n(&page[PD2_PRESENT_ACTIVE_XID_WORD], active_xid, __ATOMIC_RELAXED);
    __atomic_store_n(&page[PD2_PRESENT_ACTIVE_EXTENT_WORD], active_extent, __ATOMIC_RELAXED);
    __atomic_store_n(&page[PD2_PRESENT_PENDING_XID_WORD], pending_xid, __ATOMIC_RELAXED);
    __atomic_store_n(&page[PD2_PRESENT_PENDING_EXTENT_WORD], pending_extent, __ATOMIC_RELAXED);
    __atomic_store_n(&page[PD2_PRESENT_ELIGIBILITY_SEQ_WORD], writing + 1u, __ATOMIC_RELEASE);
}

/* A window or extent change may race a present. Withhold direct output until the
 * display has published a complete pair in one of its two eligibility slots. */
static inline bool pd2_present_window_wanted(const uint32_t *page, uint32_t window, uint32_t width, uint32_t height)
{
    uint32_t extent = pd2_present_extent(width, height);
    if (!page || !window || !extent)
        return false;
    uint32_t seq = __atomic_load_n(&page[PD2_PRESENT_ELIGIBILITY_SEQ_WORD], __ATOMIC_ACQUIRE);
    if (seq & 1u)
        return false;
    bool active = __atomic_load_n(&page[PD2_PRESENT_ACTIVE_XID_WORD], __ATOMIC_RELAXED) == window &&
                  __atomic_load_n(&page[PD2_PRESENT_ACTIVE_EXTENT_WORD], __ATOMIC_RELAXED) == extent;
    bool pending = __atomic_load_n(&page[PD2_PRESENT_PENDING_XID_WORD], __ATOMIC_RELAXED) == window &&
                   __atomic_load_n(&page[PD2_PRESENT_PENDING_EXTENT_WORD], __ATOMIC_RELAXED) == extent;
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    return (active || pending) && __atomic_load_n(&page[PD2_PRESENT_ELIGIBILITY_SEQ_WORD], __ATOMIC_RELAXED) == seq;
}

/* Return one complete seqpacket. Transfer at most capacity descriptors on success. On a
 * truncated, empty or oversized packet, close every descriptor delivered by the kernel. */
static inline ssize_t pd2_recv_packet(int sock, void *buf, size_t len, int flags,
                                      int *fds, int capacity, int *nfds)
{
    struct iovec iov = { buf, len };
    union {
        struct cmsghdr align;
        char buf[CMSG_SPACE(16 * sizeof(int))]; /* also used for flattened GraphicBuffer handles */
    } control;
    struct msghdr msg;
    memset(&msg, 0, sizeof(msg));
    msg.msg_iov = &iov;
    msg.msg_iovlen = 1;
    msg.msg_control = control.buf;
    msg.msg_controllen = sizeof(control.buf);
    ssize_t n;
    do {
        n = recvmsg(sock, &msg, flags | MSG_CMSG_CLOEXEC);
    } while (n < 0 && errno == EINTR);
    *nfds = 0;
    if (n < 0)
        return -1;
    bool valid = n > 0 && !(msg.msg_flags & (MSG_TRUNC | MSG_CTRUNC));
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
        if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS)
            continue;
        size_t count = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
        const int *got = (const int *)CMSG_DATA(c);
        for (size_t i = 0; i < count; i++) {
            if (*nfds < capacity) {
                fds[(*nfds)++] = got[i];
            } else {
                close(got[i]);
                valid = false;
            }
        }
    }
    if (!valid) {
        for (int i = 0; i < *nfds; i++)
            close(fds[i]);
        *nfds = 0;
        errno = EPROTO;
        return -1;
    }
    return n;
}

/* poll also reports POLLIN for an errored sync_file. Only successful GPU completion
 * transfers write ownership back to the producer. */
static inline bool pd2_release_signalled(int fd, short events)
{
    if (events != POLLIN)
        return false;
    struct sync_file_info info;
    memset(&info, 0, sizeof(info));
    int rc;
    do {
        rc = ioctl(fd, SYNC_IOC_FILE_INFO, &info);
    } while (rc < 0 && errno == EINTR);
    return rc == 0 && info.status == 1;
}

struct pd2_release_ops {
    bool (*held)(void *client, uint32_t slot);
    void (*released)(void *client, uint32_t slot);
};

/* One reader per socket owns fences[], initialized to -1. A peer may return a held slot
 * once, either immediately or with a sync_file. A duplicate cannot displace its fence.
 * A negative result retires this connection and its pool; zero means no progress. */
static inline int pd2_wait_releases(int sock, uint32_t count, int *fences, int timeout_ms,
                                    const struct pd2_release_ops *ops, void *client)
{
    if (count == 0 || count > PD2_PRESENT_MAX_SLOTS)
        return -1;
    struct pollfd p[1 + PD2_PRESENT_MAX_SLOTS];
    p[0].fd = sock;
    p[0].events = POLLIN;
    for (uint32_t b = 0; b < count; b++) {
        p[b + 1].fd = fences[b];
        p[b + 1].events = POLLIN;
    }
    int ready = poll(p, count + 1, timeout_ms);
    if (ready < 0 && errno == EINTR)
        return 0;
    if (ready <= 0)
        return ready;
    if (p[0].revents) {
        if (p[0].revents != POLLIN)
            return -1;
        struct pd2_present_msg m;
        int fd = -1, nfds;
        ssize_t n = pd2_recv_packet(sock, &m, sizeof(m), MSG_DONTWAIT, &fd, 1, &nfds);
        if (n != (ssize_t)sizeof(m) || m.magic != PD2_PRESENT_MAGIC || m.version != PD2_PRESENT_VERSION ||
            m.type != PD2_MSG_RELEASE || m.index >= count) {
            if (fd >= 0 && nfds)
                close(fd);
            return -1;
        }
        if (fences[m.index] >= 0 || !ops->held(client, m.index)) {
            if (fd >= 0)
                close(fd);
        } else if (fd < 0) {
            ops->released(client, m.index);
        } else {
            fences[m.index] = fd;
        }
    }
    for (uint32_t b = 0; b < count; b++) {
        if (!p[b + 1].revents)
            continue;
        if (!pd2_release_signalled(fences[b], p[b + 1].revents))
            return -1;
        close(fences[b]);
        fences[b] = -1;
        ops->released(client, b);
    }
    return 1;
}

#endif
