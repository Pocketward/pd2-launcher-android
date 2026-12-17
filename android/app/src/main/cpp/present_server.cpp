// Direct presentation above the Game view's X copy. The producer requests a pool of
// Android hardware buffers for its X window. The relay supplies visibility and geometry.
// A candidate takes over on its first valid, eligible frame. An outstanding transaction
// can keep the last buffer from the previous pool alive across a switch or detach.
//
// One transaction is in flight. The newest queued frame supersedes its predecessor,
// which goes back with the acquire fence it came with, if any: the producers wait for the
// GPU before a PRESENT and send no fence. A displayed buffer goes back with Android's
// release fence. Picture sampling may briefly retain a retired buffer. The app clock
// paces the game and wakes the server when a capped, unsynchronized frame is due.
//
// pd2_present.h defines the producer protocol and the shared window grants.
// pd2_window_observer.h defines the relay's generation-tagged observations.
//
// It also counts, for the service log (nativeCounts, FrameWatch.kt's PresentWatch): the PRESENTs
// by their present mode; each frame's time on the screen, from its present fence to the next
// one's, in refreshes of the display (refreshes_on_screen: 1, 2, 3, 4, 5 or more; the Game view
// gives the display's rate, nativeSetRefreshRate), never across a time the layer was off the
// screen; how long the layer showed; a number for each swapchain that becomes the active one; and
// the numbers of the last 5 s line.
//
// With Detailed logging it also splits the pointer's delay after the app's write into the relay
// (pointer_split.h; nativeSplit, nativePointerMoved): Mesa times each frame while the word at byte
// 384 of the present counter's page is set, and the app adds when it applied the frame's
// transaction, when the compositor latched it and when its present fence signalled.
//
#include "present_server.h"
#include "present_admission.h"
#include "../../../../userland/pd2_present.h"
#include "../../../../userland/pd2_present_layout.h"
#include "../../../../userland/pd2_window_observer.h"
#include "buffer_layout.h"
#include "sync_file_status.h"
#include "surface_release.h"

#include "frame_pacing.h"
#include "pointer_split.h"
#include "frame_split.h"

#include <android/hardware_buffer.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#include <atomic>

#define TAG "pd2-present"
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace {

constexpr int MAX_BUFFERS = PD2_PRESENT_MAX_SLOTS;
constexpr size_t PAGE = 4096;
constexpr size_t WANTED_WORD = 192 / 4;
constexpr int64_t STATS_NS = 5000000000LL;
constexpr int64_t ACCEPT_REST_NS = 200000000LL;
// The off-thread picture reader can skip a sample if no buffer retires in time.
constexpr int SAMPLE_WAIT_MS = 50;
// One overdue completion abandons direct presentation for this server. Its slots never go back.
constexpr int64_t COMPLETION_TIMEOUT_NS = 1000000000LL;
// Normally one copy tick. A paused X producer must never leave the game over a dialog.
constexpr int64_t X_HANDOFF_TIMEOUT_NS = 250000000LL;
constexpr int MAX_FENCES = 1024;

std::atomic<int> showing{0};

// Why direct presentation stopped for this server: it does not start again until the next server
// (the next Android game environment). NONE: it is on. The service log names the cause (counts();
// PresentServer.kt's PresentCounts.OFF has the same words in the same order).
enum class DirectOff : int {
    NONE,
    NO_OBSERVER,
    OBSERVER_LOST,
    NO_FRAME_TRANSACTION,
    NO_HANDOFF_TRANSACTION,
    NO_COMPLETION_SLOT,
    COMPLETION_TIMEOUT,
    STOPPED,
};
const char *const OFF[] = {
    "",
    "no socket to observe the X windows",
    "the X window observer has gone",
    "no surface transaction for a frame",
    "no surface transaction to give the game back to the X screen",
    "no free completion slot",
    "the compositor did not complete a frame in 1 s",
    "the server stopped",
};

int64_t now_ns() {
    timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000LL + t.tv_nsec;
}

// References belong to the client, layer, transactions, and CPU reader.
struct BufferSet {
    int refs = 0;
    int fd = -1; // the client's socket; -1 once it has gone
    int count = 0;
    uint32_t xid = 0, width = 0, height = 0;
    pd2_window_rect rect{};
    AHardwareBuffer *buffers[MAX_BUFFERS] = {};
    bool failed = false;
    bool at_compositor[MAX_BUFFERS] = {}; // sent to the screen, not yet given back
};

void unref(BufferSet *set) {
    if (set == nullptr || --set->refs > 0) return;
    for (int i = 0; i < set->count; i++) {
        if (set->buffers[i] != nullptr) AHardwareBuffer_release(set->buffers[i]);
    }
    delete set;
}

struct Server;

// The platform retains a reference to each submitted buffer. The server owns the information
// needed to send RELEASE. A callback received after shutdown has only an opaque, expired ID.
struct Completion {
    uintptr_t id;
    int64_t deadline;
    Server *s;
    uint64_t generation;
    int64_t display_period;
    BufferSet *set;
    BufferSet *replaced_set;
    int replaced;
    split_frame frame;
};

// A change that uncovers part or all of the X framebuffer. A zero destination withdraws direct.
struct XExposure {
    ARect source{}, destination{};
    bool moves() const { return destination.right > destination.left; }
};

struct Server {
    pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
    pthread_cond_t answered;
    char path[108] = {};
    int listener = -1;
    int wake[2] = {-1, -1};
    pthread_t thread{};
    BufferSet *active = nullptr;
    // A newer swapchain, until its first frame: one whose setup fails (a refused import) or that
    // never presents (a hidden window's) leaves the active one in place.
    BufferSet *pending = nullptr;
    uint32_t *page = nullptr;
    // One inherited socket for the X relay, independent of the input/clipboard stream.
    int observer = -1;
    int relay = -1;
    uint32_t watch_generation = 1;
    bool watch_dirty = true;
    // The Game view's surface while it has one ([view], attach to detach), and the layer on it
    // (null when it could not be made: the X screen shows the game then).
    bool view = false;
    ANativeWindow *window = nullptr;
    ASurfaceControl *control = nullptr;
    int dest_w = 0, dest_h = 0; // Android view dimensions
    present_parent_buffer parent{};
    float frame_rate = 0;
    bool configured = false;
    ARect configured_source{}, configured_destination{};
    bool visible = false;
    struct {
        uint64_t ticket = 0;
        int64_t deadline = 0;
        XExposure exposure;
    } handoff;
    uint64_t generation = 0;
    // One submission on the current layer. Switching layers can leave older completions pending.
    Completion callbacks[2 * MAX_BUFFERS] = {};
    int inflight_current = 0;
    DirectOff off = DirectOff::NONE;
    std::atomic<bool> poll_without_deadline{false};
    BufferSet *shown_set = nullptr;
    int shown = -1;
    // At most one retired slot, released on producer demand. A reader may finish across detach.
    struct {
        BufferSet *set = nullptr;
        int index = -1;
        int fence = -1;
        bool reading = false;
        bool reusable_sample = false;
    } sample;
    bool waiting = false;
    std::atomic<unsigned> references{1}; // the running server, callbacks in progress and Java readers
    bool stopped = false;
    // Stats since the last line.
    int64_t last_ns = 0;
    uint64_t presents = 0, back_at_once = 0, completes = 0, shown_frames = 0;
    struct PresentFence {
        int fd;
        int64_t period;
        split_frame frame;
    } fences[MAX_FENCES] = {};
    // HUD counts for the current uninterrupted run of direct, observable presentation.
    PresentTiming display = {};
    int nfences = 0;
    int64_t last_present_time = 0, gap_max_ns = 0;
    // The counts for the service log (nativeCounts), since the server started: the PRESENTs by
    // their mode (IMMEDIATE, MAILBOX, FIFO, FIFO_RELAXED, none sent); the frames by their time on
    // the screen in refreshes of [refresh_ns] (1 to 5 or more) and the sum of those times; how long
    // the layer showed (and since when it shows now), and when it last went off the screen (a gap
    // across that is no frame's time on the screen); the swapchains that became the active one,
    // the mode of the active one's last PRESENT and its PRESENTs; the last 5 s line's numbers.
    uint64_t presents_by_mode[5] = {};
    uint64_t on_screen[ON_SCREEN_GROUPS] = {};
    int64_t on_screen_ns = 0, refresh_ns = 0;
    int64_t visible_ns = 0, visible_since = 0, hidden_at = 0;
    uint64_t swapchains = 0, swapchain_presents = 0;
    uint32_t last_mode = 0;
    struct {
        uint64_t serial;
        double presents, shown, gap_ms, back;
        int where;
    } last_stats = {};
    // The newest frame Mesa sent that is not shown yet (with its acquire fence and a reference to
    // its set): while a transaction is on its way to the compositor, while no Game view shows, or
    // until the app's clock ticks again.
    newest_frame next = {};
    // The clock's tick word when the last frame went to the screen ([tick_due]); the last tick seen
    // and when (a clock still for STALL_NS counts as none, as in Mesa patch 0008); whether the frame
    // that waits came with vsync on ([next] goes on its completion) or off (it waits for a tick,
    // [waits_tick]: the clock thread then wakes this server through [tick_fd]).
    uint32_t shown_tick = 0, seen_tick = 0;
    bool shown_any = false;
    int64_t seen_tick_ns = 0;
    bool next_vsync = true;
    // A Frame rate below the rate asked of the display: frames with vsync off wait for the clock's tick.
    bool capped = true;
    std::atomic<bool> waits_tick{false};
    int tick_fd = -1;
    // Detailed logging's pointer split (pointer_split.h): the times of the frame of each present
    // fence in [fences] (acquired 0: none); and under [split_lock], whether it runs (Mesa times its
    // frames while it does), its moves and window, and the last window's summary and its number.
    pthread_mutex_t split_lock = PTHREAD_MUTEX_INITIALIZER;
    bool split_on = false;
    pointer_split split = {};
    uint64_t split_serial = 0;
    split_summary split_last = {};
    // The frame split (frame_split.h), under [split_lock] too: whether it runs, its window, its
    // state, and the last window's summary and its number.
    bool frames_on = false;
    int64_t frames_window_ns = 0;
    frame_split frames = {};
    uint64_t frames_serial = 0;
    frame_summary frames_last = {};

    Server() {
        pthread_condattr_t attr;
        pthread_condattr_init(&attr);
        pthread_condattr_setclock(&attr, CLOCK_MONOTONIC);
        pthread_cond_init(&answered, &attr);
        pthread_condattr_destroy(&attr);
    }

    ~Server() {
        if (observer >= 0) close(observer);
        if (relay >= 0) close(relay);
        for (int i = 0; i < nfences; i++) close(fences[i].fd);
        pthread_mutex_destroy(&split_lock);
        pthread_cond_destroy(&answered);
        pthread_mutex_destroy(&lock);
    }
};

// The server the clock's ticks reach (present_server_tick): the one running.
pthread_mutex_t current_lock = PTHREAD_MUTEX_INITIALIZER;
Server *current = nullptr;
std::atomic<int64_t> x_period{0}; // persists when the server stops between two HUD samples
std::atomic<uintptr_t> next_completion{1};

// The X copy can attach before the service and outlive it. Requests belong to that copy's
// native window. Hold this lock only for registration and ticket publication, never for pixels.
class XCopyTarget {
    pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
    ANativeWindow *window = nullptr;
    uint64_t *request = nullptr;
    present_parent_buffer buffer{};
    uint64_t next_ticket = 1;

public:
    // The returned ticket, if any, belonged to the displaced copy.
    uint64_t bind(ANativeWindow *target, uint64_t *owner, present_parent_buffer parent) {
        uint64_t old = 0;
        pthread_mutex_lock(&lock);
        if (target || request == owner) {
            if (request) old = __atomic_exchange_n(request, 0, __ATOMIC_ACQ_REL);
            window = target;
            request = target ? owner : nullptr;
            buffer = parent;
        }
        pthread_mutex_unlock(&lock);
        return old;
    }

    bool configure(uint64_t *owner, present_parent_buffer geometry) {
        pthread_mutex_lock(&lock);
        bool current = request == owner;
        if (current) buffer = geometry;
        pthread_mutex_unlock(&lock);
        return current;
    }

    bool geometry(ANativeWindow *target, present_parent_buffer *out) {
        pthread_mutex_lock(&lock);
        bool attached = target && window == target;
        if (attached) *out = buffer;
        pthread_mutex_unlock(&lock);
        return attached;
    }

    uint64_t request_frame(ANativeWindow *target) {
        uint64_t ticket = 0;
        pthread_mutex_lock(&lock);
        if (request && window == target) {
            ticket = next_ticket++;
            __atomic_store_n(request, ticket, __ATOMIC_RELEASE);
        }
        pthread_mutex_unlock(&lock);
        return ticket;
    }

    bool owns(uint64_t ticket) {
        pthread_mutex_lock(&lock);
        bool current = request && __atomic_load_n(request, __ATOMIC_RELAXED) == ticket;
        pthread_mutex_unlock(&lock);
        return current;
    }

    void cancel(uint64_t ticket) {
        pthread_mutex_lock(&lock);
        if (request) __atomic_compare_exchange_n(request, &ticket, 0, false, __ATOMIC_RELEASE, __ATOMIC_RELAXED);
        pthread_mutex_unlock(&lock);
    }
};

XCopyTarget x_copy;

// A clock that has not ticked for this long counts as none (Mesa patch 0008 waits no longer).
constexpr int64_t STALL_NS = 100000000LL;

// Under lock: whether the app's clock lets a frame with vsync off go to the screen now: at most
// one a tick; any frame while the clock does not run or is still.
bool tick_allows(Server *s) {
    if (!s->capped || s->page == nullptr || __atomic_load_n(&s->page[CLOCK_WORD], __ATOMIC_ACQUIRE) == 0) return true;
    uint32_t tick = __atomic_load_n(&s->page[TICK_WORD], __ATOMIC_ACQUIRE);
    int64_t now = now_ns();
    if (tick != s->seen_tick || s->seen_tick_ns == 0) {
        s->seen_tick = tick;
        s->seen_tick_ns = now;
    } else if (now - s->seen_tick_ns > STALL_NS) {
        return true;
    }
    return tick_due(tick, s->shown_tick, s->shown_any, 1);
}

// Whether a PRESENT's mode ([Msg::count]: the VkPresentModeKHR + 1; 0 from a Mesa that does not
// send it) is FIFO or FIFO_RELAXED: vsync on.
bool vsync_mode(uint32_t mode) {
    return mode == 0 || mode == 2 + 1 || mode == 3 + 1;
}

// Under lock: the app showed [frame] (screen 0: no time of its present fence); its moves go into
// the pointer split.
void split_done(Server *s, const split_frame &frame) {
    if (frame.acquired == 0) return;
    pthread_mutex_lock(&s->split_lock);
    split_summary ended;
    if (s->split_on && split_shown(&s->split, &frame, &ended)) {
        s->split_last = ended;
        s->split_serial++;
    }
    frame_summary frames_ended;
    if (s->frames_on && frame_split_shown(&s->frames, &frame, s->frames_window_ns, &frames_ended)) {
        s->frames_last = frames_ended;
        s->frames_serial++;
    }
    pthread_mutex_unlock(&s->split_lock);
}

// Under split_lock: Mesa times the game's frames (the word at byte 384) while either split runs.
void update_stamps(Server *s) {
    if (s->page != nullptr) __atomic_store_n(&s->page[STAMPS_WORD], s->split_on || s->frames_on ? 1u : 0u, __ATOMIC_RELEASE);
}

ARect layer_bounds(const Server *s) {
    return {0, 0, s->parent.width ? s->parent.width : s->dest_w, s->parent.height ? s->parent.height : s->dest_h};
}

// A swapchain can cover its X drawable only at the extent X actually uses.
bool eligible(const Server *s, const BufferSet *set) {
    if (set == nullptr || set->failed || s->off != DirectOff::NONE || (s->view && (!s->control || s->dest_w <= 0 || s->dest_h <= 0))) return false;
    const pd2_window_rect &r = set->rect;
    return set->xid != 0 && r.width > 0 && r.height > 0 && r.screen_width > 0 && r.screen_height > 0 &&
           (uint32_t)r.width == set->width && (uint32_t)r.height == set->height &&
           r.x < r.screen_width && r.y < r.screen_height && (int64_t)r.x + r.width > 0 && (int64_t)r.y + r.height > 0;
}

void update_wanted(Server *s) {
    if (s->page == nullptr) return;
    const BufferSet *a = eligible(s, s->active) ? s->active : nullptr;
    const BufferSet *b = eligible(s, s->pending) ? s->pending : nullptr;
    pd2_present_publish_windows(s->page, a ? a->xid : 0, a ? pd2_present_extent(a->width, a->height) : 0,
                               b ? b->xid : 0, b ? pd2_present_extent(b->width, b->height) : 0);
    __atomic_store_n(&s->page[WANTED_WORD], a || b ? 1u : 0u, __ATOMIC_RELEASE);
}

pd2_window_watch watch(const Server *s) {
    return {s->watch_generation, s->active ? s->active->xid : 0, s->pending ? s->pending->xid : 0};
}

// Called on the socket thread while holding the lock. A fresh watch makes any replies still in
// transit for the old sets obsolete, including replacements with the same XID.
void clients_changed(Server *s) {
    ++s->watch_generation;
    s->watch_dirty = true;
    update_wanted(s);
}

void fail_set(BufferSet *set) {
    if (set == nullptr || set->failed) return;
    set->failed = true;
    if (set->fd >= 0) shutdown(set->fd, SHUT_RDWR);
}

void send_release(BufferSet *set, int index, int fence) {
    if (set->fd < 0 || set->failed) return;
    pd2_present_msg m = {PD2_PRESENT_MAGIC, PD2_PRESENT_VERSION, PD2_MSG_RELEASE, (uint32_t)index, set->width, set->height, 0, 0};
    iovec iov = {&m, sizeof(m)};
    union {
        char buf[CMSG_SPACE(sizeof(int))];
        cmsghdr align;
    } control;
    msghdr msg = {};
    msg.msg_iov = &iov;
    msg.msg_iovlen = 1;
    if (fence >= 0) {
        msg.msg_control = control.buf;
        msg.msg_controllen = sizeof(control.buf);
        cmsghdr *c = CMSG_FIRSTHDR(&msg);
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(c), &fence, sizeof(int));
    }
    ssize_t sent;
    do sent = sendmsg(set->fd, &msg, MSG_NOSIGNAL | MSG_DONTWAIT); while (sent < 0 && errno == EINTR);
    if (sent != sizeof(m)) fail_set(set);
}

// Under lock: buffer [index] of [set] goes back to Mesa, once [fence] (taken) signals.
void give_back(BufferSet *set, int index, int fence) {
    if (set != nullptr && index >= 0 && index < set->count && set->at_compositor[index]) {
        set->at_compositor[index] = false;
        send_release(set, index, fence);
    }
    if (fence >= 0) close(fence);
}

// Under lock. Returning a retired slot always preserves the compositor's fence.
void forget_sample(Server *s) {
    s->sample.reusable_sample = false;
    if (s->sample.reading || s->sample.set == nullptr) return;
    give_back(s->sample.set, s->sample.index, s->sample.fence);
    unref(s->sample.set);
    s->sample = {};
}

void finish_read(Server *s, bool unlocked) {
    pthread_mutex_lock(&s->lock);
    s->sample.reading = false;
    if (!unlocked) fail_set(s->sample.set);
    if (!unlocked || !s->sample.reusable_sample) forget_sample(s);
    pthread_mutex_unlock(&s->lock);
}

void release_server(Server *s) {
    if (s->references.fetch_sub(1, std::memory_order_acq_rel) == 1) delete s;
}

// Under lock: [frame] goes back to Mesa unshown with its acquire fence, which Mesa waits for before
// it writes the buffer again.
void give_back_frame(const sent_frame &frame) {
    give_back((BufferSet *)frame.set, frame.index, frame.fence);
    unref((BufferSet *)frame.set);
}

// Under lock: the frame that waits to be shown goes back.
void give_back_next(Server *s) {
    s->waits_tick.store(false);
    sent_frame frame;
    if (take_newest(&s->next, &frame)) give_back_frame(frame);
}

// Under lock: the layer, which shows, goes off the screen now: its time on the screen counts, and
// a gap between two present fences across this moment is no frame's time on the screen.
void went_off(Server *s) {
    if (!s->visible) return;
    int64_t now = now_ns();
    s->visible_ns += now - s->visible_since;
    s->hidden_at = now;
    x_period.store(-now, std::memory_order_relaxed);
    pthread_cond_broadcast(&s->answered);
}

void disable_direct(Server *s, DirectOff cause);

bool same(const ARect &a, const ARect &b) {
    return a.left == b.left && a.top == b.top && a.right == b.right && a.bottom == b.bottom;
}

bool exposes(const ARect &old, const ARect &next) {
    return next.left > old.left || next.top > old.top || next.right < old.right || next.bottom < old.bottom;
}

void set_position(Server *s, ASurfaceTransaction *t, const ARect &source, const ARect &destination) {
    ASurfaceTransaction_setGeometry(t, s->control, source, destination, 0);
    s->configured_source = source;
    s->configured_destination = destination;
}

void record_coverage(Server *s) {
    bool whole = same(s->configured_destination, layer_bounds(s));
    showing.store(whole ? 1 : 2);
}

void cancel_x_request(Server *s) {
    if (s->handoff.ticket) x_copy.cancel(s->handoff.ticket);
    s->handoff = {};
}

void apply_x_change(Server *s, ASurfaceTransaction *t) {
    XExposure exposure = s->handoff.exposure;
    cancel_x_request(s);
    if (exposure.moves()) {
        set_position(s, t, exposure.source, exposure.destination);
        record_coverage(s);
    } else {
        ASurfaceTransaction_setVisibility(t, s->control, ASURFACE_TRANSACTION_VISIBILITY_HIDE);
        went_off(s);
        s->visible = false;
        showing.store(0);
    }
}

void apply_x_change_now(Server *s) {
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (!t) {
        disable_direct(s, DirectOff::NO_HANDOFF_TRANSACTION);
        return;
    }
    apply_x_change(s, t);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
}

// A changed target gets a new ticket. Keep the original deadline through a burst of moves
// or producer replacements. Without a matching copy, the caller applies the exposure now.
bool publish_x_request(Server *s, XExposure exposure) {
    if (!s->handoff.ticket) s->handoff.deadline = now_ns() + X_HANDOFF_TIMEOUT_NS;
    s->handoff.exposure = exposure;
    s->handoff.ticket = x_copy.request_frame(s->window);
    if (!s->handoff.ticket) return false;
    // This deadline can be earlier than a pending compositor callback's.
    uint64_t one = 1;
    ssize_t n;
    do n = write(s->tick_fd, &one, sizeof(one)); while (n < 0 && errno == EINTR);
    return true;
}

bool request_x(Server *s, XExposure exposure = {}) {
    const XExposure &pending = s->handoff.exposure;
    if (s->handoff.ticket && same(exposure.source, pending.source) && same(exposure.destination, pending.destination)) return true;
    return publish_x_request(s, exposure);
}

// Withdraw the layer without discarding a valid newer frame queued behind its last transaction.
void hide_layer(Server *s) {
    if (!s->visible || !s->control) return;
    if (!request_x(s)) apply_x_change_now(s);
}

void hide(Server *s) {
    forget_sample(s);
    give_back_next(s);
    hide_layer(s);
}

void show(Server *s, BufferSet *set, int index, int fence, const ARect &source, const ARect &destination, uint32_t serial, bool vsync);
void show_next(Server *s);
void resume_after_x(Server *s);

// A hidden interval or an unobservable frame cannot contribute a rate. Fences already on
// their way still feed the service diagnostics, but cannot credit a later HUD period.
void start_display_period(Server *s) {
    s->display.start(now_ns());
}

void observe_display(Server *s, int64_t period, int64_t presented) {
    if (!s->visible || period != s->display.period) return;
    if (presented < 0) {
        start_display_period(s);
    } else {
        s->display.observe(presented);
    }
}

// Under lock: the present fences that have signalled count as shown frames (their times give the
// longest gap) and are closed; only those still pending stay open.
bool collect_fences(Server *s) {
    int kept = 0;
    bool waiting = false;
    for (int i = 0; i < s->nfences; i++) {
        const Server::PresentFence &fence = s->fences[i];
        bool current_period = s->visible && fence.period == s->display.period;
        // Read one visible period in submission order. A newer fence can become readable first.
        // Counting it immediately would discard the older frame or count a shared refresh twice.
        int64_t presented = current_period && waiting ? 0 : sync_file_timestamp(fence.fd);
        if (presented == 0) {
            s->fences[kept++] = fence;
            if (current_period) waiting = true;
            continue;
        }
        close(fence.fd);
        observe_display(s, fence.period, presented);
        split_frame frame = fence.frame;
        frame.screen = presented > 0 ? presented : 0;
        split_done(s, frame);
        if (presented <= s->last_present_time) continue;
        if (s->last_present_time > 0 && presented - s->last_present_time > s->gap_max_ns) {
            s->gap_max_ns = presented - s->last_present_time;
        }
        // The frame before stayed on the screen until this one, unless the layer was off the
        // screen between them.
        bool across_hide = s->hidden_at > s->last_present_time && s->hidden_at < presented;
        if (s->last_present_time > 0 && presented > s->last_present_time && !across_hide) {
            int refreshes = refreshes_on_screen(presented - s->last_present_time, s->refresh_ns);
            if (refreshes > 0) {
                s->on_screen[refreshes - 1]++;
                s->on_screen_ns += presented - s->last_present_time;
            }
        }
        s->shown_frames++;
        s->last_present_time = presented;
    }
    s->nfences = kept;
    return waiting;
}

// Only buffer submissions contribute to the display timing statistics.
void record_present(Completion *done, ASurfaceTransactionStats *stats) {
    Server *s = done->s;
    int present_fence = ASurfaceTransactionStats_getPresentFenceFd(stats);
    // The compositor's own time of the latch, for the pointer split.
    if (done->frame.acquired != 0) {
        int64_t latched = ASurfaceTransactionStats_getLatchTime(stats);
        done->frame.latched = latched > 0 ? latched : 0;
    }
    if (present_fence >= 0 && s->nfences < MAX_FENCES) {
        s->fences[s->nfences++] = {present_fence, done->display_period, done->frame};
    } else {
        if (present_fence >= 0) close(present_fence);
        observe_display(s, done->display_period, -1);
        // No time on the screen for this frame: its moves are not counted.
        split_done(s, done->frame);
    }
    // Each completion closes the fences that have signalled since, not the next stats line.
    collect_fences(s);
    s->completes++;
}

void retire(Completion *done, ASurfaceTransactionStats *stats) {
    Server *s = done->s;
    BufferSet *set = done->replaced_set;
    int release;
    if (surface_release_fence(stats, nullptr, &release) != 0) {
        fail_set(set);
        return;
    }
    // An idle sample goes back when replaced. Keep the newest retirement even before
    // the first picture request, only when the producer still has another slot.
    bool spare = s->sample.set == set && !s->sample.reading;
    for (int i = 0; i < set->count; ++i) spare |= !set->at_compositor[i];
    if (!s->sample.reading && done->generation == s->generation &&
        s->visible && set == s->active && set == s->shown_set && !set->failed && (spare || s->waiting)) {
        forget_sample(s);
        set->refs++;
        s->sample = {set, done->replaced, release, false, spare};
    } else {
        give_back(set, done->replaced, release);
    }
}

// Under lock. The usual case has one pending callback. A burst of surface changes must not
// keep allocating old generations while the compositor is unresponsive.
Completion *new_completion(Server *s) {
    for (Completion &slot : s->callbacks) {
        if (slot.id == 0) {
            slot = {};
            slot.id = next_completion.fetch_add(1, std::memory_order_relaxed);
            slot.s = s;
            slot.generation = s->generation;
            slot.deadline = now_ns() + COMPLETION_TIMEOUT_NS;
            // An attach or removal can arm the first deadline while serve sleeps in poll.
            if (s->poll_without_deadline.exchange(false, std::memory_order_relaxed)) {
                uint64_t one = 1;
                ssize_t n;
                do n = write(s->tick_fd, &one, sizeof(one)); while (n < 0 && errno == EINTR);
            }
            return &slot;
        }
    }
    return nullptr;
}

void on_complete(void *context, ASurfaceTransactionStats *stats) {
    pthread_mutex_lock(&current_lock);
    Server *s = current;
    if (s != nullptr) s->references.fetch_add(1, std::memory_order_relaxed);
    pthread_mutex_unlock(&current_lock);
    if (s == nullptr) return;
    pthread_mutex_lock(&s->lock);
    uintptr_t id = reinterpret_cast<uintptr_t>(context);
    for (Completion &slot : s->callbacks) {
        if (slot.id != id) continue;
        Completion done = slot;
        slot = {};
        if (done.set != nullptr) record_present(&done, stats);
        if (done.replaced_set != nullptr) retire(&done, stats);
        unref(done.set);
        unref(done.replaced_set);
        if (done.generation == s->generation) {
            s->inflight_current--;
            if (s->view && (s->next_vsync || tick_allows(s))) show_next(s);
        }
        pthread_cond_broadcast(&s->answered);
        break;
    }
    pthread_mutex_unlock(&s->lock);
    release_server(s);
}

// Under lock: where a buffer of [set] shows: the game's window on the X screen scaled to the
// Game view, the part of it off the X screen cut ([source] in the buffer, [destination] in the
// view). False when nothing of it is on the X screen.
bool place(const Server *s, const BufferSet *set, ARect *source, ARect *destination) {
    if (!eligible(s, set)) return false;
    ARect bounds = layer_bounds(s);
    int64_t screen_w = set->rect.screen_width, screen_h = set->rect.screen_height;
    int64_t x = set->rect.x, y = set->rect.y;
    int64_t left = x < 0 ? -x : 0, top = y < 0 ? -y : 0;
    int64_t right = (int64_t)set->width < screen_w - x ? (int64_t)set->width : screen_w - x;
    int64_t bottom = (int64_t)set->height < screen_h - y ? (int64_t)set->height : screen_h - y;
    if (right <= left || bottom <= top) return false;
    *source = {(int32_t)left, (int32_t)top, (int32_t)right, (int32_t)bottom};
    // The far edges rounded up: no strip of the X screen's stale copy of the window beside it.
    *destination = {(int32_t)((x + left) * bounds.right / screen_w), (int32_t)((y + top) * bounds.bottom / screen_h),
                    (int32_t)(((x + right) * bounds.right + screen_w - 1) / screen_w),
                    (int32_t)(((y + bottom) * bounds.bottom + screen_h - 1) / screen_h)};
    return destination->right > destination->left && destination->bottom > destination->top;
}

// Moving a window can uncover parts of the old X picture even when the game stops presenting.
void reposition(Server *s) {
    if (!s->visible || !s->shown_set || !s->control || (s->handoff.ticket && !s->handoff.exposure.moves())) return;
    ARect source, destination;
    if (!place(s, s->shown_set, &source, &destination)) {
        hide_layer(s);
        return;
    }
    if (exposes(s->configured_destination, destination) && request_x(s, {source, destination})) return;
    bool waiting = s->handoff.ticket != 0;
    cancel_x_request(s);
    if (same(source, s->configured_source) && same(destination, s->configured_destination)) {
        if (waiting) resume_after_x(s);
        return;
    }
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (!t) {
        hide_layer(s);
        return;
    }
    set_position(s, t, source, destination);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    record_coverage(s);
    if (waiting) resume_after_x(s);
}

// Under lock: the frame (its times' [serial]) waits to be shown ([vsync]: it came with vsync on); a
// newer frame replaces one that waited, which goes back.
void keep(Server *s, BufferSet *set, int index, int fence, uint32_t serial, bool vsync = true) {
    sent_frame replaced;
    s->next_vsync = vsync;
    s->waits_tick.store(!vsync && s->view && s->capped);
    set->refs++;
    if (keep_newest(&s->next, {set, index, fence, serial}, &replaced)) {
        s->back_at_once++;
        give_back_frame(replaced);
    }
}

// Under lock: Mesa presents buffer [index] of [set] (its acquire [fence], taken; the [serial] of its
// times, 0: none).
void present(Server *s, BufferSet *set, int index, int fence, bool vsync, uint32_t serial = 0) {
    if (s->off != DirectOff::NONE || set->failed || index < 0 || index >= set->count || set->at_compositor[index]) {
        if (fence >= 0) close(fence);
        return;
    }
    // A fresh submission needs the producer's spare more than we need an older sample.
    forget_sample(s);
    set->at_compositor[index] = true;
    s->presents++;
    // No Game view: the newest frame waits unshown for its return.
    if (!s->view && eligible(s, set)) {
        keep(s, set, index, fence, serial, vsync);
        return;
    }
    ARect source, destination;
    if (s->control == nullptr || !place(s, set, &source, &destination)) {
        // Nowhere to show it: straight back, so the game never waits for an absent view.
        s->back_at_once++;
        give_back(set, index, fence);
        return;
    }
    // Elapsed time cannot release compositor ownership.
    if (s->inflight_current > 0) {
        keep(s, set, index, fence, serial, vsync);
        return;
    }
    // Vsync off: one frame a tick of the app's clock on the screen; a newer one waits for the next
    // tick (handle_tick) and replaces this one meanwhile. The wake is asked for before the tick is
    // read, so a tick between the two still wakes the server.
    if (!vsync) s->waits_tick.store(s->view && s->capped);
    if (!vsync && !tick_allows(s)) {
        keep(s, set, index, fence, serial, vsync);
        return;
    }
    give_back_next(s);
    show(s, set, index, fence, source, destination, serial, vsync);
}

// Under lock: the frame that waits shows, where the frames show now (else it goes back).
void show_next(Server *s) {
    sent_frame frame;
    if (!take_newest(&s->next, &frame)) return;
    s->waits_tick.store(false);
    BufferSet *set = (BufferSet *)frame.set;
    ARect source, destination;
    if (!set->failed && s->control != nullptr && set == s->active && place(s, set, &source, &destination)) {
        show(s, set, frame.index, frame.fence, source, destination, frame.serial, s->next_vsync);
    } else {
        s->back_at_once++;
        give_back(set, frame.index, frame.fence);
    }
    unref(set);
}

void resume_after_x(Server *s) {
    if (!s->inflight_current && s->next.kept && (s->next_vsync || tick_allows(s))) show_next(s);
}

// Under lock: buffer [index] of [set] (its acquire [fence], taken; the [serial] of its times) on the
// layer, at [source] of the buffer and [destination] of the Game view.
void show(Server *s, BufferSet *set, int index, int fence, const ARect &source, const ARect &destination, uint32_t serial, bool vsync) {
    if (s->visible && exposes(s->configured_destination, destination)) {
        // Move the existing image with X when both use the same window and buffer extent.
        // Otherwise withdraw the old window with X, then present the newest eligible image.
        bool can_move = s->shown_set && s->shown_set->xid == set->xid &&
                        s->shown_set->width == set->width && s->shown_set->height == set->height;
        if (request_x(s, can_move ? XExposure{source, destination} : XExposure{})) {
            keep(s, set, index, fence, serial, vsync);
            return;
        }
    }
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (t == nullptr) {
        give_back(set, index, fence);
        disable_direct(s, DirectOff::NO_FRAME_TRANSACTION);
        return;
    }
    Completion *done = new_completion(s);
    if (done == nullptr) {
        ASurfaceTransaction_delete(t);
        give_back(set, index, fence);
        disable_direct(s, DirectOff::NO_COMPLETION_SLOT);
        return;
    }
    ASurfaceTransaction_setBuffer(t, s->control, set->buffers[index], fence);
    if (!s->configured || !same(source, s->configured_source) || !same(destination, s->configured_destination)) {
        // Not turned: the compositor turns the picture to the panel where it has to.
        set_position(s, t, source, destination);
    }
    if (!s->configured) {
        ASurfaceTransaction_setBufferTransparency(t, s->control, ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
        // Above the copy's layer of the X screen.
        ASurfaceTransaction_setZOrder(t, s->control, 1);
        if (s->frame_rate > 0) {
            ASurfaceTransaction_setFrameRate(t, s->control, s->frame_rate, ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
        }
        // The compositor takes this layer's buffers one after another: with one transaction at a
        // time (present, on_complete), the newest frame goes on each display frame. Android 11
        // has no back pressure (API 31); the one transaction at a time stays.
        if (__builtin_available(android 31, *)) {
            ASurfaceTransaction_setEnableBackPressure(t, s->control, true);
        }
        s->configured = true;
    }
    cancel_x_request(s); // only a new eligible frame supersedes the pending withdrawal
    if (!s->visible) {
        ASurfaceTransaction_setVisibility(t, s->control, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
        s->visible = true;
        start_display_period(s);
        s->visible_since = s->display.period;
    }
    done->display_period = s->display.period;
    // 2: the layer leaves part of the view to the copy (a windowed game's window).
    record_coverage(s);
    done->set = set;
    set->refs++;
    done->replaced_set = s->shown_set; // the layer's reference moves to the transaction
    done->replaced = s->shown;
    s->shown_set = set;
    set->refs++;
    s->shown = index;
    ASurfaceTransaction_setOnComplete(t, reinterpret_cast<void *>(done->id), on_complete);
    s->inflight_current++;
    // Mesa's times of this frame for the pointer split, and when its transaction goes.
    done->frame = {};
    if (split_read(s->page, serial, &done->frame)) done->frame.applied = now_ns();
    if (s->page != nullptr) s->shown_tick = __atomic_load_n(&s->page[TICK_WORD], __ATOMIC_ACQUIRE);
    s->shown_any = true;
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
}

// Under lock: where the frames show now, as the 5 s line says it (WHERE, nativeCounts).
int where(const Server *s) {
    return s->visible ? (showing.load() == 2 ? 2 : 1) : s->control != nullptr ? 3 : s->view ? 4 : 5;
}

// The words of where() for the 5 s line; the service log's copy names them the same (PresentServer.kt).
const char *const WHERE[] = {"", "showing", "showing in the game's window", "the X screen", "no layer: the X screen",
                             "no view: the newest frame kept"};

// Under lock.
void stats(Server *s, int64_t now) {
    collect_fences(s);
    double window = (now - s->last_ns) / 1e9;
    if (s->presents > 0) {
        LOG("%ux%u: %.1f presents/s, %.1f shown/s, longest gap %.1f ms, %.1f/s back at once, %s", s->active ? s->active->width : 0,
            s->active ? s->active->height : 0, s->presents / window, s->shown_frames / window, s->gap_max_ns / 1e6,
            s->back_at_once / window, WHERE[where(s)]);
        s->last_stats = {s->last_stats.serial + 1, s->presents / window, s->shown_frames / window, s->gap_max_ns / 1e6, s->back_at_once / window,
                         where(s)};
    }
    s->presents = s->back_at_once = s->completes = s->shown_frames = 0;
    s->gap_max_ns = 0;
    s->last_ns = now;
}

// A new client: its HELLO, its buffers allocated and sent. Null (and the socket closed) on failure.
BufferSet *welcome(int fd) {
    pd2_present_msg m;
    int fds[4], nfds;
    ssize_t n = pd2_recv_packet(fd, &m, sizeof(m), MSG_DONTWAIT, fds, 4, &nfds);
    for (int i = 0; i < nfds; i++) close(fds[i]);
    if (n != sizeof(m) || m.magic != PD2_PRESENT_MAGIC || m.version != PD2_PRESENT_VERSION || m.type != PD2_MSG_HELLO ||
        m.index == 0 || nfds != 0 || m.count < 2 || m.count > MAX_BUFFERS || !m.width || !m.height || m.width > 8192 || m.height > 8192) {
        LOG("a client without a proper HELLO");
        close(fd);
        return nullptr;
    }
    auto *set = new BufferSet();
    set->fd = fd;
    set->xid = m.index;
    set->count = (int)m.count;
    set->width = m.width;
    set->height = m.height;
    set->refs = 1; // the client's
    AHardwareBuffer_Desc desc = {};
    desc.width = m.width;
    desc.height = m.height;
    desc.layers = 1;
    desc.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    // A CPU usage bit rules out UBWC and AFBC on Qualcomm's and Google's grallocs, and it lets the
    // app read the buffer for the layout proof (buffer_layout.cpp) and the Game view's picture reader.
    desc.usage = AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY | AHARDWAREBUFFER_USAGE_CPU_READ_RARELY;
    for (int i = 0; i < set->count; i++) {
        if (AHardwareBuffer_allocate(&desc, &set->buffers[i]) != 0) {
            LOG("cannot allocate a %ux%u buffer", m.width, m.height);
            close(fd);
            set->fd = -1;
            unref(set);
            return nullptr;
        }
    }
    // A producer that cannot read the allocator's handle asks for a proof of each buffer's layout.
    const bool wants_layout = (m.format & PD2_PRESENT_WANTS_LAYOUT) != 0;
    BufferLayout layouts[MAX_BUFFERS] = {};
    int proven = 0;
    const char *unproven = nullptr;
    const int64_t proof_start = now_ns();
    for (int i = 0; wants_layout && i < set->count; i++) {
        layouts[i] = prove_linear_layout(set->buffers[i]);
        if (layouts[i].fd_index >= 0)
            proven++;
        else if (unproven == nullptr)
            unproven = layouts[i].why;
    }
    const double proof_ms = (now_ns() - proof_start) / 1e6;
    pd2_present_msg reply = {PD2_PRESENT_MAGIC, PD2_PRESENT_VERSION, PD2_MSG_BUFFERS, set->xid, set->width, set->height, (uint32_t)set->count, AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM};
    bool sent = send(fd, &reply, sizeof(reply), MSG_NOSIGNAL | MSG_DONTWAIT) == sizeof(reply);
    for (int i = 0; sent && i < set->count; i++) {
        sent = AHardwareBuffer_sendHandleToUnixSocket(set->buffers[i], fd) == 0;
        if (sent && wants_layout) {
            const BufferLayout &l = layouts[i];
            pd2_present_msg layout = {PD2_PRESENT_MAGIC, PD2_PRESENT_VERSION, PD2_MSG_LAYOUT, (uint32_t)i, set->width, set->height,
                                      l.fd_index >= 0 ? (uint32_t)l.fd_index : PD2_PRESENT_NO_LAYOUT, l.row_pitch};
            sent = send(fd, &layout, sizeof(layout), MSG_NOSIGNAL | MSG_DONTWAIT) == sizeof(layout);
        }
    }
    if (!sent) {
        LOG("cannot send the buffers: %s", strerror(errno));
        close(fd);
        set->fd = -1;
        unref(set);
        return nullptr;
    }
    AHardwareBuffer_Desc got = {};
    AHardwareBuffer_describe(set->buffers[0], &got);
    if (!wants_layout)
        LOG("the game's swapchain: %d buffers of %ux%u (stride %u)", set->count, set->width, set->height, got.stride);
    else if (proven == set->count)
        LOG("the game's swapchain: %d buffers of %ux%u (stride %u), linear layout proven in each (pixels in fd %d of the handle, %.1f ms)",
            set->count, set->width, set->height, got.stride, layouts[0].fd_index, proof_ms);
    else
        LOG("the game's swapchain: %d buffers of %ux%u (stride %u), linear layout proven in %d (%s, %.1f ms)", set->count,
            set->width, set->height, got.stride, proven, unproven, proof_ms);
    return set;
}

// Under lock: [set] becomes the swapchain whose frames show.
void activate(Server *s, BufferSet *set) {
    s->active = set;
    if (set != nullptr) {
        s->swapchains++;
        s->swapchain_presents = 0;
    }
    clients_changed(s);
}

void close_client(BufferSet *set) {
    if (set->fd >= 0) close(set->fd);
    set->fd = -1;
    unref(set); // the client's reference
}

// Under lock: the client has gone (or another replaced it). A pending newer one takes over from
// an active one that went first.
void farewell(Server *s, BufferSet *set) {
    if (set == nullptr) return;
    if (s->pending == set) {
        s->pending = nullptr;
        clients_changed(s);
    } else if (s->active == set) {
        hide(s);
        BufferSet *next = s->pending;
        s->pending = nullptr;
        activate(s, next);
    }
    close_client(set);
}

void register_client(Server *s, BufferSet *set) {
    if (s->off != DirectOff::NONE) {
        close_client(set);
    } else if (s->active == nullptr) {
        activate(s, set);
    } else {
        if (s->pending) close_client(s->pending);
        s->pending = set;
        clients_changed(s);
    }
}

// Under lock. Only an eligible, validated submission can replace the active client.
void message(Server *s, BufferSet *set, ssize_t n, const pd2_present_msg &m, int *fences, int nfences) {
    if (n != sizeof(m) || m.magic != PD2_PRESENT_MAGIC || m.version != PD2_PRESENT_VERSION || m.type != PD2_MSG_PRESENT ||
        m.width != set->width || m.height != set->height || m.count > 4 || m.index >= (uint32_t)set->count ||
        set->at_compositor[m.index] || nfences > 1 || (nfences == 1 && sync_file_status(fences[0]) < 0)) {
        for (int i = 0; i < nfences; i++) close(fences[i]);
        if (n > 0) LOG("invalid PRESENT for X window %#x: closing that swapchain", set->xid);
        farewell(s, set);
        return;
    }
    int fence = nfences ? fences[0] : -1;
    if (!eligible(s, set)) {
        // A window change can reach us between the producer checking its grant and sending.
        // Preserve its renderer fence on return. Its frame cannot displace the window on screen.
        set->at_compositor[m.index] = true;
        give_back(set, (int)m.index, fence);
        return;
    }
    if (set == s->pending) {
        forget_sample(s);
        give_back_next(s);
        BufferSet *old = s->active;
        s->pending = nullptr;
        activate(s, set);
        if (old) close_client(old);
    }
    s->presents_by_mode[m.count ? m.count - 1 : 4]++;
    s->last_mode = m.count;
    s->swapchain_presents++;
    present(s, set, (int)m.index, fence, vsync_mode(m.count), m.format);
}

void update_window_presentation(Server *s) {
    if (!eligible(s, s->active)) hide(s);
    else if (s->shown_set && s->shown_set->xid != s->active->xid) hide_layer(s);
    else reposition(s);
    update_wanted(s);
}

// Apply only the reply to the current pair of sets. One snapshot withdraws both grants when a
// dialog covers them. A watch for two sets of one XID still checks their extents independently.
void observe_windows(Server *s, const pd2_window_report &report) {
    pd2_window_watch wanted = watch(s);
    if (memcmp(&wanted, &report.watch, sizeof(wanted)) != 0) return;
    if (s->active) s->active->rect = report.active;
    if (s->pending) s->pending->rect = report.pending;
    // A handoff may have queued a same-XID replacement behind the prior layer transaction.
    if (s->shown_set && s->active && s->shown_set->xid == s->active->xid) s->shown_set->rect = report.active;
    update_window_presentation(s);
}

void observer_io(Server *s, short events) {
    pd2_window_watch wanted = watch(s);
    if ((events & POLLOUT) && s->watch_dirty) {
        ssize_t n = send(s->observer, &wanted, sizeof(wanted), MSG_DONTWAIT | MSG_NOSIGNAL);
        if (n == sizeof(wanted)) s->watch_dirty = false;
        else if (n < 0 && errno != EINTR && errno != EAGAIN) events |= POLLERR;
    }
    if (events & POLLIN) {
        // A rapid cover/move may queue several observations ahead of one PRESENT. Use the
        // latest complete report for this generation before servicing any producer.
        pd2_window_report latest{};
        bool observed = false;
        for (;;) {
            pd2_window_report report;
            int nfds;
            ssize_t n = pd2_recv_packet(s->observer, &report, sizeof(report), MSG_DONTWAIT, nullptr, 0, &nfds);
            if (n != sizeof(report)) {
                if (n >= 0 || errno != EAGAIN) events |= POLLERR;
                break;
            }
            if (memcmp(&wanted, &report.watch, sizeof(wanted)) == 0) {
                latest = report;
                observed = true;
            }
        }
        if (observed) observe_windows(s, latest);
    }
    if (events & (POLLERR | POLLHUP | POLLNVAL)) {
        close(s->observer);
        s->observer = -1;
        // There is no source of window identity until the next environment starts.
        disable_direct(s, DirectOff::OBSERVER_LOST);
    }
}

// On the server's thread, woken by the clock's tick (present_server_tick): a frame with vsync off
// that waits for a tick goes now if the clock allows and the previous transaction completed.
void handle_tick(Server *s) {
    uint64_t ticks;
    while (read(s->tick_fd, &ticks, sizeof(ticks)) == (ssize_t)sizeof(ticks)) {
    }
    pthread_mutex_lock(&s->lock);
    if (s->view && s->next.kept && !s->next_vsync && s->inflight_current == 0 && tick_allows(s)) show_next(s);
    pthread_mutex_unlock(&s->lock);
}

// The first overdue callback triggers fallback even when input, rendering and vsync have stopped.
int completion_timeout(Server *s, int64_t now) {
    int64_t remaining = INT64_MAX;
    if (s->handoff.ticket) {
        if (now >= s->handoff.deadline) {
            apply_x_change_now(s);
            resume_after_x(s);
        } else {
            remaining = s->handoff.deadline - now;
        }
    }
    for (const Completion &slot : s->callbacks) {
        if (!slot.id) continue;
        if (slot.deadline <= now) {
            disable_direct(s, DirectOff::COMPLETION_TIMEOUT);
            return -1;
        }
        if (slot.deadline - now < remaining) remaining = slot.deadline - now;
    }
    return remaining == INT64_MAX ? -1 : (int)((remaining + 999999) / 1000000);
}

void serve(Server *s) {
    // An accept that failed (out of descriptors, say) leaves the connection waiting, and poll
    // would report the listener again at once: it rests until then, the clients served meanwhile.
    // A run of failures logs once.
    int64_t accept_after = 0;
    bool accept_failing = false;
    PendingHellos hellos;
    constexpr unsigned first_hello = 6;
    for (;;) {
        pthread_mutex_lock(&s->lock);
        int64_t now = now_ns();
        int timeout = completion_timeout(s, now);
        s->poll_without_deadline.store(timeout < 0, std::memory_order_relaxed);
        BufferSet *clients[2] = {s->active, s->pending};
        int fds_of[2] = {clients[0] != nullptr ? clients[0]->fd : -1, clients[1] != nullptr ? clients[1]->fd : -1};
        pollfd observer_fd = {s->observer, (short)(POLLIN | (s->watch_dirty ? POLLOUT : 0)), 0};
        pthread_mutex_unlock(&s->lock);
        bool resting = now < accept_after;
        if (resting) {
            int retry = (int)((accept_after - now) / 1000000 + 1);
            if (timeout < 0 || retry < timeout) timeout = retry;
        }
        // A negative descriptor is not polled.
        pollfd fds[first_hello + PendingHellos::capacity] = {{s->wake[0], POLLIN, 0}, {resting ? -1 : s->listener, POLLIN, 0}, {fds_of[0], POLLIN, 0},
                         {fds_of[1], POLLIN, 0}, {s->tick_fd, POLLIN, 0}, observer_fd};
        hellos.prepare(fds + first_hello, now, &timeout);
        int ready = poll(fds, first_hello + PendingHellos::capacity, timeout);
        s->poll_without_deadline.store(false, std::memory_order_relaxed);
        if (ready < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (fds[0].revents) break;
        if (fds[5].revents) {
            pthread_mutex_lock(&s->lock);
            observer_io(s, fds[5].revents);
            pthread_mutex_unlock(&s->lock);
        }
        for (int c = 0; c < 2; c++) {
            if (fds_of[c] < 0 || !(fds[2 + c].revents & (POLLIN | POLLHUP | POLLERR))) continue;
            pd2_present_msg m;
            int fences[4], nfences;
            ssize_t n = pd2_recv_packet(fds_of[c], &m, sizeof(m), 0, fences, 4, &nfences);
            pthread_mutex_lock(&s->lock);
            BufferSet *set = s->active != nullptr && s->active->fd == fds_of[c] ? s->active
                             : s->pending != nullptr && s->pending->fd == fds_of[c] ? s->pending
                                                                                     : nullptr;
            if (set == nullptr) {
                for (int i = 0; i < nfences; i++) close(fences[i]);
            } else {
                message(s, set, n, m, fences, nfences);
            }
            int64_t now = now_ns();
            if (now - s->last_ns >= STATS_NS) stats(s, now);
            pthread_mutex_unlock(&s->lock);
        }
        // After the clients' messages: a PRESENT that came in the same wake is taken first.
        if (fds[4].revents & POLLIN) handle_tick(s);
        // Service live frames first. Reading and sending handles on a candidate fd is nonblocking.
        int hello = hellos.take(fds + first_hello);
        if (hello >= 0) {
            pthread_mutex_lock(&s->lock);
            bool disabled = s->off != DirectOff::NONE;
            pthread_mutex_unlock(&s->lock);
            if (disabled) close(hello);
            else if (BufferSet *set = welcome(hello)) {
                pthread_mutex_lock(&s->lock);
                register_client(s, set);
                pthread_mutex_unlock(&s->lock);
            }
        }
        if (fds[1].revents & POLLIN) {
            int fd = accept4(s->listener, nullptr, nullptr, SOCK_CLOEXEC | SOCK_NONBLOCK);
            if (fd < 0 && errno != EINTR && errno != EAGAIN && errno != ECONNABORTED) {
                if (!accept_failing) {
                    LOG("cannot accept a client: %s; the listener rests %lld ms between tries", strerror(errno),
                        (long long)(ACCEPT_REST_NS / 1000000));
                }
                accept_failing = true;
                accept_after = now_ns() + ACCEPT_REST_NS;
            } else if (fd >= 0) {
                accept_failing = false;
            }
            if (fd >= 0) hellos.add(fd, now_ns());
        }
    }
}

void *run(void *data) {
    serve((Server *)data);
    return nullptr;
}

// Under lock: remove the layer. A submitted buffer stays with its completion callback.
void drop_layer(Server *s) {
    cancel_x_request(s);
    forget_sample(s);
    give_back_next(s);
    if (s->control == nullptr) {
        // A surface without a layer (one could not be made): only the surface goes.
        if (s->window != nullptr) ANativeWindow_release(s->window);
        s->window = nullptr;
        return;
    }
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (t != nullptr) ASurfaceTransaction_reparent(t, s->control, nullptr);
    BufferSet *abandoned = nullptr;
    if (s->shown_set != nullptr) {
        // Removing the layer replaces its final buffer. Only this transaction's
        // OnComplete can supply its release fence, even after a new layer attaches.
        Completion *done = t != nullptr && s->off == DirectOff::NONE ? new_completion(s) : nullptr;
        if (done != nullptr) {
            done->replaced_set = s->shown_set;
            done->replaced = s->shown;
            ASurfaceTransaction_setOnComplete(t, reinterpret_cast<void *>(done->id), on_complete);
        } else {
            fail_set(s->shown_set);
            abandoned = s->shown_set;
        }
        s->shown_set = nullptr;
        s->shown = -1;
    }
    if (t != nullptr) {
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
    }
    s->generation++;
    s->inflight_current = 0;
    // Back pressure can delay callbacks until the application lets the layer go.
    ASurfaceControl_release(s->control);
    unref(abandoned);
    s->control = nullptr;
    ANativeWindow_release(s->window);
    s->window = nullptr;
    s->configured = false;
    went_off(s);
    s->visible = false;
    showing.store(0);
    update_wanted(s);
}

// Under lock. Close every affected transport before discarding its bookkeeping. SurfaceFlinger
// keeps its own refs to submitted buffers. A late callback cannot revive a slot for this client
// or match a callback on a later server. The first [cause] stays and gets one line; a stop is no
// fallback and gets none.
void disable_direct(Server *s, DirectOff cause) {
    if (s->off == DirectOff::NONE) {
        s->off = cause;
        if (cause != DirectOff::STOPPED) LOG("direct present off (%s): the X screen", OFF[(int)cause]);
    }
    update_wanted(s);
    fail_set(s->active);
    fail_set(s->pending);
    drop_layer(s);
    for (Completion &slot : s->callbacks) {
        if (!slot.id) continue;
        fail_set(slot.set);
        fail_set(slot.replaced_set);
        unref(slot.set);
        unref(slot.replaced_set);
        slot = {};
    }
}

Server *start(JNIEnv *env, jstring socket_path, jstring counter_path) {
    // A null from GetStringUTFChars leaves an OutOfMemoryError pending: no JNI call may follow.
    const char *chars = env->GetStringUTFChars(socket_path, nullptr);
    if (chars == nullptr) return nullptr;
    auto *s = new Server();
    snprintf(s->path, sizeof(s->path), "%s", chars);
    env->ReleaseStringUTFChars(socket_path, chars);
    if (counter_path != nullptr) {
        const char *file = env->GetStringUTFChars(counter_path, nullptr);
        if (file == nullptr) {
            delete s;
            return nullptr;
        }
        int fd = open(file, O_RDWR | O_CLOEXEC);
        struct stat st;
        if (fd >= 0 && fstat(fd, &st) == 0 && st.st_size >= (off_t)PAGE) {
            void *map = mmap(nullptr, PAGE, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
            if (map != MAP_FAILED) s->page = (uint32_t *)map;
        }
        if (fd >= 0) close(fd);
        env->ReleaseStringUTFChars(counter_path, file);
    }
    if (s->page == nullptr) {
        LOG("no present counter page: the X screen only");
        delete s;
        return nullptr;
    }
    // Mesa times no frame until a split runs (an earlier server's word may remain).
    __atomic_store_n(&s->page[STAMPS_WORD], 0u, __ATOMIC_RELEASE);
    update_wanted(s);
    unlink(s->path);
    s->listener = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    sockaddr_un addr = {};
    addr.sun_family = AF_UNIX;
    snprintf(addr.sun_path, sizeof(addr.sun_path), "%s", s->path);
    s->tick_fd = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (s->listener < 0 || bind(s->listener, (sockaddr *)&addr, sizeof(addr)) != 0 || listen(s->listener, 4) != 0 ||
        pipe2(s->wake, O_CLOEXEC) != 0 || s->tick_fd < 0) {
        LOG("cannot listen on %s: %s", s->path, strerror(errno));
        if (s->listener >= 0) close(s->listener);
        if (s->tick_fd >= 0) close(s->tick_fd);
        if (s->wake[0] >= 0) close(s->wake[0]);
        if (s->wake[1] >= 0) close(s->wake[1]);
        unlink(s->path);
        munmap(s->page, PAGE);
        delete s;
        return nullptr;
    }
    int pair[2];
    if (socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0, pair) == 0) {
        s->observer = pair[0];
        s->relay = pair[1];
    } else {
        LOG("cannot observe X windows: the X screen only");
        s->off = DirectOff::NO_OBSERVER;
    }
    s->last_ns = now_ns();
    if (pthread_create(&s->thread, nullptr, run, s) != 0) {
        LOG("cannot start the server thread");
        close(s->listener);
        close(s->wake[0]);
        close(s->wake[1]);
        close(s->tick_fd);
        unlink(s->path);
        munmap(s->page, PAGE);
        delete s;
        return nullptr;
    }
    LOG("listening on %s", s->path);
    pthread_mutex_lock(&current_lock);
    current = s;
    pthread_mutex_unlock(&current_lock);
    return s;
}

} // namespace

// On the clock's thread: only a wake of the server's thread (handle_tick) while a frame with
// vsync off waits for a tick; no compositor work here.
extern "C" void present_server_tick(void) {
    pthread_mutex_lock(&current_lock);
    Server *s = current;
    if (s != nullptr && s->waits_tick.load()) {
        uint64_t one = 1;
        if (write(s->tick_fd, &one, sizeof(one)) != (ssize_t)sizeof(one) && errno != EAGAIN) LOG("cannot wake the server for a tick");
    }
    pthread_mutex_unlock(&current_lock);
}

extern "C" int present_server_showing(void) {
    return showing.load(std::memory_order_relaxed);
}

namespace {
Server *retain_current() {
    pthread_mutex_lock(&current_lock);
    Server *s = current;
    if (s != nullptr) s->references.fetch_add(1, std::memory_order_relaxed);
    pthread_mutex_unlock(&current_lock);
    return s;
}

// Enter the service only after releasing the copy's registry lock. An attach on the UI
// thread and a fallback on the copy thread always read the current registration here.
void copy_target_changed(uint64_t old) {
    Server *s = retain_current();
    if (!s) return;
    pthread_mutex_lock(&s->lock);
    if (old && s->handoff.ticket == old && !publish_x_request(s, s->handoff.exposure)) {
        apply_x_change_now(s);
        resume_after_x(s);
    }
    present_parent_buffer parent;
    if (s->view && x_copy.geometry(s->window, &parent) &&
        (parent.width != s->parent.width || parent.height != s->parent.height)) {
        s->parent = parent;
        update_window_presentation(s);
    }
    pthread_mutex_unlock(&s->lock);
    release_server(s);
}
}

extern "C" void present_server_attach_copy(ANativeWindow *window, uint64_t *request, present_parent_buffer parent) {
    copy_target_changed(x_copy.bind(window, request, parent));
}

extern "C" void present_server_detach_copy(uint64_t *request) {
    copy_target_changed(x_copy.bind(nullptr, request, {}));
}

extern "C" void present_server_copy_geometry(uint64_t *request, present_parent_buffer parent) {
    if (x_copy.configure(request, parent)) copy_target_changed(0);
}

extern "C" void present_server_post_copy(uint64_t request, ASurfaceTransaction *t) {
    Server *s = retain_current();
    if (!s) {
        if (t) ASurfaceTransaction_apply(t);
        return;
    }
    pthread_mutex_lock(&s->lock);
    bool complete = request && s->handoff.ticket == request && x_copy.owns(request);
    if (complete) {
        if (t) apply_x_change(s, t);
        else apply_x_change_now(s); // the ANativeWindow producer has posted its new buffer
    }
    // Keep submission ordered with a newer direct frame from another thread.
    if (t) ASurfaceTransaction_apply(t);
    if (complete) resume_after_x(s);
    pthread_mutex_unlock(&s->lock);
    release_server(s);
}

extern "C" int present_server_display(present_display *out) {
    Server *s = retain_current();
    if (s == nullptr) {
        // stop() removes the service before retiring its visible layer. Keep X uncredited
        // until the hide has actually been submitted.
        bool retiring = showing.load() != 0;
        *out = {retiring ? 0 : x_period.load(std::memory_order_relaxed), -1, 0};
        return retiring;
    }

    pthread_mutex_lock(&s->lock);
    bool direct = s->visible;
    if (direct) {
        bool waiting = collect_fences(s);
        *out = s->display.sample(s->inflight_current > 0 || waiting);
    } else {
        *out = {x_period.load(std::memory_order_relaxed), -1, 0};
    }
    pthread_mutex_unlock(&s->lock);
    release_server(s);
    return direct;
}

// The same for the Game view, which draws the X screen's pointer only over the game's buffers.
extern "C" JNIEXPORT jlong JNICALL Java_com_pd2launcher_app_PresentServer_nativeStart(
    JNIEnv *env, jclass, jstring socket_path, jstring counter_path) {
    return (jlong)(intptr_t)start(env, socket_path, counter_path);
}

namespace {

void attach(Server *s, JNIEnv *env, jobject surface, jfloat frame_rate, bool capped = true) {
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (window == nullptr) return;
    pthread_mutex_lock(&s->lock);
    // The newest frame the game drew while it was not on the screen shows at once on the new
    // layer: the X screen under the copy has the picture from before.
    sent_frame newest = {nullptr, -1, -1, 0};
    if (!s->view) take_newest(&s->next, &newest);
    present_parent_buffer parent = s->window == window ? s->parent : present_parent_buffer{};
    drop_layer(s);
    // The surface stays the Game view's until detach, also when no layer can be made on it.
    s->window = window;
    x_copy.geometry(window, &parent);
    s->parent = parent;
    s->view = true;
    s->dest_w = ANativeWindow_getWidth(window);
    s->dest_h = ANativeWindow_getHeight(window);
    s->frame_rate = frame_rate;
    s->capped = capped;
    s->control = s->off != DirectOff::NONE ? nullptr : ASurfaceControl_createFromWindow(window, "pd2-game-direct");
    if (s->control == nullptr) LOG("no layer on the Game view: the game's frames go to the X screen");
    update_wanted(s);
    if (newest.set != nullptr) {
        keep(s, (BufferSet *)newest.set, newest.index, newest.fence, newest.serial);
        unref((BufferSet *)newest.set);
        show_next(s);
    }
    pthread_mutex_unlock(&s->lock);
    LOG("the Game view: %dx%d, frame rate %.0f", s->dest_w, s->dest_h, frame_rate);
}

// The layer on [surface] goes, and with it the Game view; one a newer surface was given in the
// meantime stays.
void detach(Server *s, JNIEnv *env, jobject surface) {
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    pthread_mutex_lock(&s->lock);
    if (window == nullptr || window == s->window) {
        // Without a Game view the newest frame that comes waits unshown for its return.
        s->view = false;
        drop_layer(s);
        update_wanted(s);
    }
    pthread_mutex_unlock(&s->lock);
    if (window != nullptr) ANativeWindow_release(window);
}

// The Game view's [surface] has a new size, [width] x [height]: the layer stays, and the frame on the
// screen moves to its new place at once (the next frames are placed at that size too).
void resize(Server *s, JNIEnv *env, jobject surface, int32_t width, int32_t height) {
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (window == nullptr) return;
    pthread_mutex_lock(&s->lock);
    if (window != s->window) {
        LOG("resize to %dx%d of a surface the game's layer is not on: ignored", width, height);
    } else if (width > 0 && height > 0) {
        s->dest_w = width;
        s->dest_h = height;
        reposition(s);
        update_wanted(s);
    }
    pthread_mutex_unlock(&s->lock);
    ANativeWindow_release(window);
}

// The game's layer asks the display for [frame_rate] from now on (the player changed the Frame
// rate): at once where a layer is, else when one is made (attach).
void set_frame_rate(Server *s, float frame_rate, bool capped) {
    pthread_mutex_lock(&s->lock);
    s->frame_rate = frame_rate;
    s->capped = capped;
    if (s->control != nullptr && frame_rate > 0) {
        ASurfaceTransaction *t = ASurfaceTransaction_create();
        ASurfaceTransaction_setFrameRate(t, s->control, frame_rate, ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
    }
    pthread_mutex_unlock(&s->lock);
}

// The display shows at [hertz] now (the Game view's reading): the frames' time on the screen
// counts in refreshes of it from now on; 0 while it is not known.
void set_refresh_rate(Server *s, float hertz) {
    pthread_mutex_lock(&s->lock);
    s->refresh_ns = hertz > 0 ? (int64_t)(1e9 / hertz + 0.5) : 0;
    pthread_mutex_unlock(&s->lock);
}

// The counts for the service log into [out] (COUNTS numbers; PresentServer.kt reads them in this order).
constexpr int COUNTS = 25;
void counts(Server *s, jlong *out) {
    pthread_mutex_lock(&s->lock);
    collect_fences(s);
    int64_t visible = s->visible_ns + (s->visible ? now_ns() - s->visible_since : 0);
    jlong values[COUNTS] = {
        (jlong)s->swapchains, s->active ? (jlong)s->active->width : 0, s->active ? (jlong)s->active->height : 0, (jlong)s->last_mode,
        (jlong)s->swapchain_presents,
        (jlong)s->presents_by_mode[0], (jlong)s->presents_by_mode[1], (jlong)s->presents_by_mode[2], (jlong)s->presents_by_mode[3],
        (jlong)s->presents_by_mode[4],
        (jlong)s->on_screen[0], (jlong)s->on_screen[1], (jlong)s->on_screen[2], (jlong)s->on_screen[3], (jlong)s->on_screen[4],
        s->on_screen_ns, visible, s->refresh_ns,
        (jlong)s->last_stats.serial, (jlong)(s->last_stats.presents * 1000 + 0.5), (jlong)(s->last_stats.shown * 1000 + 0.5),
        (jlong)(s->last_stats.gap_ms * 1000 + 0.5), (jlong)(s->last_stats.back * 1000 + 0.5), s->last_stats.where,
        (jlong)s->off,
    };
    pthread_mutex_unlock(&s->lock);
    memcpy(out, values, sizeof values);
}

// The pointer split for the service log into [out] (SPLIT_COUNTS numbers; PresentServer.kt reads
// them in this order): its last window's number (0: none yet), span, moves, frames and moves not
// counted, then each part's median and 95th percentile in microseconds. [on]: Detailed logging;
// a change starts or stops Mesa's times (the word at byte 384) and forgets the moves and window.
constexpr int SPLIT_COUNTS = 5 + 2 * SPLIT_PARTS;
void split_counts(Server *s, bool on, jlong *out) {
    pthread_mutex_lock(&s->split_lock);
    if (on != s->split_on) {
        s->split_on = on;
        split_reset(&s->split);
        update_stamps(s);
    }
    const split_summary &w = s->split_last;
    out[0] = (jlong)s->split_serial;
    out[1] = w.span_ns;
    out[2] = w.moves;
    out[3] = w.frames;
    out[4] = w.not_counted;
    for (int k = 0; k < SPLIT_PARTS; k++) {
        out[5 + k] = w.median_us[k];
        out[5 + SPLIT_PARTS + k] = w.p95_us[k];
    }
    pthread_mutex_unlock(&s->split_lock);
}

void stop(Server *s) {
    // The clock's ticks no longer reach it.
    pthread_mutex_lock(&current_lock);
    if (current == s) current = nullptr;
    pthread_mutex_unlock(&current_lock);
    char byte = 1;
    if (write(s->wake[1], &byte, 1) != 1) LOG("cannot wake the server");
    pthread_join(s->thread, nullptr);
    pthread_mutex_lock(&s->lock);
    s->stopped = true;
    if (s->observer >= 0) close(s->observer);
    if (s->relay >= 0) close(s->relay);
    s->observer = s->relay = -1;
    s->view = false;
    disable_direct(s, DirectOff::STOPPED);
    farewell(s, s->pending);
    farewell(s, s->active);
    if (s->page != nullptr) {
        __atomic_store_n(&s->page[WANTED_WORD], 0u, __ATOMIC_RELEASE);
        __atomic_store_n(&s->page[STAMPS_WORD], 0u, __ATOMIC_RELEASE);
    }
    for (int i = 0; i < s->nfences; i++) close(s->fences[i].fd);
    s->nfences = 0;
    pthread_mutex_unlock(&s->lock);
    close(s->listener);
    close(s->wake[0]);
    close(s->wake[1]);
    close(s->tick_fd);
    unlink(s->path);
    munmap(s->page, PAGE);
    release_server(s);
    LOG("stopped");
}

} // namespace

// The Game view's surface (a child layer goes on it), asking the display for [frame_rate];
// [capped]: a Frame rate below that rate, which frames with vsync off wait for.
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeAttach(
    JNIEnv *env, jclass, jlong handle, jobject surface, jfloat frame_rate, jboolean capped) {
    attach((Server *)(intptr_t)handle, env, surface, frame_rate, capped);
}

// The Game view's [surface] has a new size: the game's layer shows at it, with no new layer.
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeResize(
    JNIEnv *env, jclass, jlong handle, jobject surface, jint width, jint height) {
    resize((Server *)(intptr_t)handle, env, surface, width, height);
}

// The player changed the Frame rate: the game's layer asks the display for [frame_rate].
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeSetFrameRate(
    JNIEnv *, jclass, jlong handle, jfloat frame_rate, jboolean capped) {
    set_frame_rate((Server *)(intptr_t)handle, frame_rate, capped);
}

// The Game view's [surface] is going: its layer goes with it.
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeDetach(
    JNIEnv *env, jclass, jlong handle, jobject surface) {
    detach((Server *)(intptr_t)handle, env, surface);
}

// The display's rate now, for the frames' time on the screen in refreshes ([hertz]; 0: not known).
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeSetRefreshRate(JNIEnv *, jclass, jlong handle, jfloat hertz) {
    set_refresh_rate((Server *)(intptr_t)handle, hertz);
}

// The counts for the service log into [out], a long array of COUNTS numbers (counts()).
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeCounts(JNIEnv *env, jclass, jlong handle, jlongArray out) {
    jlong values[COUNTS];
    counts((Server *)(intptr_t)handle, values);
    env->SetLongArrayRegion(out, 0, COUNTS, values);
}

// Detailed logging: the pointer split's counts for the service log into [out], a long array of
// SPLIT_COUNTS numbers (split_counts); [on] starts or stops it.
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeSplit(JNIEnv *env, jclass, jlong handle, jboolean on,
                                                                                    jlongArray out) {
    jlong values[SPLIT_COUNTS];
    split_counts((Server *)(intptr_t)handle, on, values);
    env->SetLongArrayRegion(out, 0, SPLIT_COUNTS, values);
}

// The frame split for the service log into [out] (FRAME_COUNTS numbers; PresentServer.kt reads
// them in this order): its last window's number (0: none yet), span and frames, then each part's
// median and 95th percentile in microseconds. [on]: while the game runs; [window_ns]: its window
// (the logging level's). A change of either forgets the window.
constexpr int FRAME_COUNTS = 3 + 2 * FRAME_PARTS;
void frame_counts(Server *s, bool on, int64_t window_ns, jlong *out) {
    pthread_mutex_lock(&s->split_lock);
    if (on != s->frames_on || window_ns != s->frames_window_ns) {
        s->frames_on = on;
        s->frames_window_ns = window_ns;
        frame_split_reset(&s->frames);
        update_stamps(s);
    }
    const frame_summary &w = s->frames_last;
    out[0] = (jlong)s->frames_serial;
    out[1] = w.span_ns;
    out[2] = w.frames;
    for (int k = 0; k < FRAME_PARTS; k++) {
        out[3 + k] = w.median_us[k];
        out[3 + FRAME_PARTS + k] = w.p95_us[k];
    }
    pthread_mutex_unlock(&s->split_lock);
}

// The frame split's counts for the service log into [out], a long array of FRAME_COUNTS numbers
// (frame_counts); [on] and [window_ns] start, stop or change it.
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeFrameSplit(JNIEnv *env, jclass, jlong handle, jboolean on,
                                                                                         jlong window_ns, jlongArray out) {
    jlong values[FRAME_COUNTS];
    frame_counts((Server *)(intptr_t)handle, on, window_ns, values);
    env->SetLongArrayRegion(out, 0, FRAME_COUNTS, values);
}

// Detailed logging: the Game view wrote a pointer move into x-input-relay's socket at [nanos]
// (System.nanoTime, CLOCK_MONOTONIC), for the running server's pointer split. Not under the
// server's lock: the Game view's sending thread waits at most for the split's own short work.
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativePointerMoved(JNIEnv *, jclass, jlong nanos) {
    pthread_mutex_lock(&current_lock);
    Server *s = current;
    if (s != nullptr) {
        pthread_mutex_lock(&s->split_lock);
        if (s->split_on) split_move(&s->split, nanos);
        pthread_mutex_unlock(&s->split_lock);
    }
    pthread_mutex_unlock(&current_lock);
}

// The relay inherits the sole peer. If it exits, HUP withdraws both windows' grants.
extern "C" JNIEXPORT jint JNICALL Java_com_pd2launcher_app_PresentServer_nativeTakeObserver(JNIEnv *, jclass, jlong handle) {
    auto *s = (Server *)(intptr_t)handle;
    pthread_mutex_lock(&s->lock);
    int fd = s->relay;
    s->relay = -1;
    pthread_mutex_unlock(&s->lock);
    return fd;
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_pd2launcher_app_PresentServer_nativeShownWindow(
    JNIEnv *env, jclass, jlong handle, jintArray geometry) {
    auto *s = (Server *)(intptr_t)handle;
    pthread_mutex_lock(&s->lock);
    bool visible = s->visible && s->shown_set != nullptr;
    if (visible) {
        const pd2_window_rect &r = s->shown_set->rect;
        jint values[] = {r.x, r.y, r.width, r.height};
        env->SetIntArrayRegion(geometry, 0, 4, values);
    }
    pthread_mutex_unlock(&s->lock);
    return visible;
}

// nativeLockShown read no frame: [size]'s last number says why. SHOWN_NOT_READY: the game's buffer
// shows, but it cannot be read now (no frame has retired yet, its release fence is pending,
// or another read runs); the X screen does not show that frame either, so the caller takes no
// sample. 0: the X screen shows.
static constexpr jint SHOWN_NOT_READY = 1;

static jobject no_shown_frame(JNIEnv *env, jintArray size, jint why) {
    env->SetIntArrayRegion(size, 7, 1, &why);
    return nullptr;
}

// A frame just replaced on the screen, locked for reading: its pixels (R8G8B8A8 words), and [size] = width,
// height, bytes a row, then where its top-left corner is on the X screen (x, y) and the X
// screen's width and height; null while no frame is ready to read, [size][7] then saying why
// (no_shown_frame). The Java reader owns a server reference through nativeUnlockShown.
extern "C" JNIEXPORT jobject JNICALL Java_com_pd2launcher_app_PresentServer_nativeLockShown(
    JNIEnv *env, jclass, jlong handle, jintArray size) {
    auto *s = (Server *)(intptr_t)handle;
    pthread_mutex_lock(&s->lock);
    if (s->stopped || !s->visible || s->shown_set == nullptr) {
        pthread_mutex_unlock(&s->lock);
        return no_shown_frame(env, size, 0);
    }
    if (s->waiting || s->sample.reading) {
        pthread_mutex_unlock(&s->lock);
        return no_shown_frame(env, size, SHOWN_NOT_READY);
    }
    const uint64_t generation = s->generation;
    const int64_t until = now_ns() + SAMPLE_WAIT_MS * 1000000LL;
    timespec deadline = {(time_t)(until / 1000000000LL), (long)(until % 1000000000LL)};
    s->waiting = true;
    while (s->sample.set == nullptr && s->visible && generation == s->generation) {
        if (pthread_cond_timedwait(&s->answered, &s->lock, &deadline) != 0) break;
    }
    s->waiting = false;
    if (s->sample.set == nullptr || s->sample.set != s->active || !s->visible || generation != s->generation) {
        pthread_mutex_unlock(&s->lock);
        return no_shown_frame(env, size, SHOWN_NOT_READY);
    }
    s->sample.reading = true;
    AHardwareBuffer *buffer = s->sample.set->buffers[s->sample.index];
    int fence = s->sample.fence;
    const pd2_window_rect &r = s->sample.set->rect;
    jint place[4] = {r.x, r.y, r.screen_width, r.screen_height};
    pthread_mutex_unlock(&s->lock);
    if (fence >= 0) {
        int status = sync_file_status(fence);
        if (status == 0) {
            pollfd p = {fence, POLLIN, 0};
            int64_t left = until - now_ns();
            if (left > 0) {
                int ready = poll(&p, 1, (int)((left + 999999) / 1000000));
                if (ready > 0) status = p.revents == POLLIN ? sync_file_status(fence) : -EIO;
                else if (ready < 0 && errno != EINTR) status = -errno;
            }
        }
        if (status <= 0) {
            finish_read(s, status == 0);
            return no_shown_frame(env, size, SHOWN_NOT_READY);
        }
    }
    void *pixels = nullptr;
    if (AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_RARELY, -1, nullptr, &pixels) != 0) {
        finish_read(s, true);
        return no_shown_frame(env, size, SHOWN_NOT_READY);
    }
    AHardwareBuffer_Desc desc = {};
    AHardwareBuffer_describe(buffer, &desc);
    jint values[7] = {(jint)desc.width, (jint)desc.height, (jint)(desc.stride * 4), place[0], place[1],
                      place[2] > 0 ? place[2] : (jint)desc.width, place[3] > 0 ? place[3] : (jint)desc.height};
    env->SetIntArrayRegion(size, 0, 7, values);
    jobject direct = env->NewDirectByteBuffer(pixels, (jlong)desc.stride * 4 * desc.height);
    if (direct == nullptr) {
        // No buffer for Java (its exception pending): nothing stays locked for an unlock that never comes.
        finish_read(s, AHardwareBuffer_unlock(buffer, nullptr) == 0);
        return nullptr;
    }
    return direct;
}

extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeUnlockShown(JNIEnv *, jclass, jlong handle) {
    auto *s = (Server *)(intptr_t)handle;
    pthread_mutex_lock(&s->lock);
    AHardwareBuffer *buffer = s->sample.reading ? s->sample.set->buffers[s->sample.index] : nullptr;
    pthread_mutex_unlock(&s->lock);
    if (buffer == nullptr) return;
    finish_read(s, AHardwareBuffer_unlock(buffer, nullptr) == 0);
}

// Acquired under the Java lifecycle lock. Gralloc and the reader can then run independently of
// detach and stop. The last reference frees a stopped server.
extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeRetainReader(JNIEnv *, jclass, jlong handle) {
    auto *s = (Server *)(intptr_t)handle;
    s->references.fetch_add(1, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeReleaseReader(JNIEnv *, jclass, jlong handle) {
    release_server((Server *)(intptr_t)handle);
}

extern "C" JNIEXPORT void JNICALL Java_com_pd2launcher_app_PresentServer_nativeStop(JNIEnv *, jclass, jlong handle) {
    auto *s = (Server *)(intptr_t)handle;
    if (s == nullptr) return;
    stop(s);
}
