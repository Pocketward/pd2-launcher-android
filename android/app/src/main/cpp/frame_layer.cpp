#include "frame_layer.h"
#include "copy_present_timing.h"
#include "sync_file_status.h"
#include "surface_release.h"

#include <android/hardware_buffer.h>
#include <android/log.h>
#include <android/surface_control.h>
#include <assert.h>
#include <atomic>
#include <pthread.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

#define TAG "pd2-gameview"
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

constexpr int BUFFERS = 3;
constexpr int64_t REST_RELEASE_NS = 5000000000LL;
constexpr int64_t ALLOCATE_AGAIN_NS = 100000000LL;
constexpr int64_t HELD_TIMEOUT_NS = 1000000000LL;

struct completion {
    frame_layer *layer;
    int replaced;
    uint64_t timing_ticket;
};

struct frame_slot {
    AHardwareBuffer *buffer;
    int stride;
    bool busy;
    int release_fence;
    completion on_replacement;

    void release_after(int fence) {
        assert(busy && release_fence == -1);
        release_fence = fence;
        busy = false;
    }
};

struct frame_layer {
    ASurfaceControl *control;
    AHardwareBuffer_Desc desc;
    frame_slot slots[BUFFERS];
    completion first_post;
    int next, shown, locked;
    int refusals;
    int64_t refused_ns, held_since;
    bool resting, rest_done, redraw;
    int64_t rest_since;

    pthread_mutex_t geometry_lock;
    int buffer_w, buffer_h;
    int dest_w, dest_h, transform;
    bool geometry_due;
    float frame_rate;

    pthread_mutex_t lock;
    pthread_cond_t answered;
    int inflight;
    CopyPresentTiming timing;
    bool failed, abandoned;
};

static std::atomic<unsigned> unanswered_layers{0};

static int64_t now_ns() {
    timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000LL + t.tv_nsec;
}

static void release_buffers(frame_layer *l) {
    for (frame_slot &slot : l->slots) {
        if (slot.buffer) AHardwareBuffer_release(slot.buffer);
        if (slot.release_fence >= 0) close(slot.release_fence);
        slot.buffer = nullptr;
        slot.release_fence = -1;
    }
}

static void free_layer(frame_layer *l) {
    release_buffers(l);
    if (l->control != nullptr) ASurfaceControl_release(l->control);
    pthread_mutex_destroy(&l->lock);
    pthread_mutex_destroy(&l->geometry_lock);
    pthread_cond_destroy(&l->answered);
    free(l);
}

static bool allocate(frame_layer *l, int i, int64_t now) {
    frame_slot &slot = l->slots[i];
    if (AHardwareBuffer_allocate(&l->desc, &slot.buffer) != 0) {
        slot.buffer = nullptr;
        if (l->refusals++ == 0) LOG("cannot allocate a %dx%d buffer", l->buffer_w, l->buffer_h);
        l->refused_ns = now;
        return false;
    }
    if (l->refusals > 0) LOG("buffer %d allocated after %d refusals", i, l->refusals);
    l->refusals = 0;
    AHardwareBuffer_Desc got = {};
    AHardwareBuffer_describe(slot.buffer, &got);
    slot.stride = (int)got.stride;
    return true;
}

void frame_layer_set_rate(frame_layer *l, float frame_rate) {
    pthread_mutex_lock(&l->geometry_lock);
    l->frame_rate = frame_rate;
    ASurfaceTransaction *t = l->control != nullptr && frame_rate > 0 ? ASurfaceTransaction_create() : nullptr;
    if (t != nullptr) {
        ASurfaceTransaction_setFrameRate(t, l->control, frame_rate, ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
    }
    pthread_mutex_unlock(&l->geometry_lock);
}

frame_layer *frame_layer_create(ANativeWindow *window, int buffer_w, int buffer_h, int transform, float frame_rate) {
    if (unanswered_layers.load(std::memory_order_relaxed) != 0) return nullptr;
    int dest_w = ANativeWindow_getWidth(window), dest_h = ANativeWindow_getHeight(window);
    if (dest_w <= 0 || dest_h <= 0) return nullptr;
    auto *l = (frame_layer *)calloc(1, sizeof(frame_layer));
    if (l == nullptr) return nullptr;
    pthread_mutex_init(&l->lock, nullptr);
    pthread_mutex_init(&l->geometry_lock, nullptr);
    pthread_condattr_t attr;
    pthread_condattr_init(&attr);
    pthread_condattr_setclock(&attr, CLOCK_MONOTONIC);
    pthread_cond_init(&l->answered, &attr);
    pthread_condattr_destroy(&attr);
    l->first_post = {l, -1, 0};
    for (int i = 0; i < BUFFERS; ++i) {
        l->slots[i].release_fence = -1;
        l->slots[i].on_replacement = {l, i, 0};
    }
    l->buffer_w = buffer_w;
    l->buffer_h = buffer_h;
    l->dest_w = dest_w;
    l->dest_h = dest_h;
    l->transform = transform;
    l->frame_rate = frame_rate;
    l->shown = -1;
    l->locked = -1;
    l->desc.width = (uint32_t)buffer_w;
    l->desc.height = (uint32_t)buffer_h;
    l->desc.layers = 1;
    l->desc.format = AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM;
    l->desc.usage = AHARDWAREBUFFER_USAGE_CPU_WRITE_RARELY | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                    AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY;
    if (!allocate(l, 0, now_ns())) {
        free_layer(l);
        return nullptr;
    }
    l->control = ASurfaceControl_createFromWindow(window, "pd2-game");
    if (l->control == nullptr) {
        free_layer(l);
        return nullptr;
    }
    return l;
}

static frame_layer_result buffer_failure(frame_layer *l, int i, const char *operation, int error) {
    LOG("buffer %d %s failed (%d)", i, operation, error);
    pthread_mutex_lock(&l->lock);
    l->failed = true;
    pthread_mutex_unlock(&l->lock);
    return FRAME_LAYER_FAILED;
}

static bool released(frame_layer *l, int i) {
    frame_slot &slot = l->slots[i];
    if (l->failed || slot.busy) return false;
    int fd = slot.release_fence;
    if (fd < 0) return true;
    int status = sync_file_status(fd);
    if (status < 0) {
        LOG("buffer %d release fence failed (%d)", i, status);
        l->failed = true;
    }
    if (status <= 0) return false;
    close(fd);
    slot.release_fence = -1;
    return true;
}

frame_layer_result frame_layer_lock(frame_layer *l, uint32_t **pixels, int *stride) {
    int i = l->next;
    int64_t now = now_ns();
    pthread_mutex_lock(&l->lock);
    if (!released(l, i)) {
        if (l->held_since == 0) l->held_since = now;
        if (now - l->held_since >= HELD_TIMEOUT_NS) {
            LOG("buffer %d still held by the compositor", i);
            l->failed = true;
        }
        bool failed = l->failed;
        pthread_mutex_unlock(&l->lock);
        l->redraw = true;
        return failed ? FRAME_LAYER_FAILED : FRAME_LAYER_BUSY;
    }
    frame_slot &slot = l->slots[i];
    slot.busy = true;
    pthread_mutex_unlock(&l->lock);
    l->held_since = 0;
    if (!slot.buffer) {
        bool backoff = l->refusals > 0 && now - l->refused_ns < ALLOCATE_AGAIN_NS;
        if (backoff || !allocate(l, i, now)) {
            pthread_mutex_lock(&l->lock);
            slot.release_after(-1);
            pthread_mutex_unlock(&l->lock);
            l->redraw = true;
            return FRAME_LAYER_NO_BUFFER;
        }
        LOG("buffer %d allocated", i);
    }
    void *bits = nullptr;
    int error = AHardwareBuffer_lock(slot.buffer, AHARDWAREBUFFER_USAGE_CPU_WRITE_RARELY, -1, nullptr, &bits);
    if (error != 0) return buffer_failure(l, i, "lock", error);
    l->locked = i;
    *pixels = (uint32_t *)bits;
    *stride = slot.stride;
    return FRAME_LAYER_OK;
}

static void on_complete(void *context, ASurfaceTransactionStats *stats) {
    auto *done = (completion *)context;
    frame_layer *l = done->layer;
    pthread_mutex_lock(&l->lock);
    if (done->replaced >= 0 && l->control != nullptr) {
        int release;
        int error = surface_release_fence(stats, l->control, &release);
        if (error == 0) {
            l->slots[done->replaced].release_after(release);
        } else {
            LOG("buffer %d has no compositor release information (%d)", done->replaced, error);
            l->failed = true;
        }
    }
    if (l->timing.awaits(done->timing_ticket)) {
        int fd = stats != nullptr ? ASurfaceTransactionStats_getPresentFenceFd(stats) : -1;
        l->timing.complete(done->timing_ticket, fd);
    }
    assert(l->inflight > 0);
    l->inflight--;
    bool orphan = l->abandoned && l->inflight == 0;
    pthread_cond_broadcast(&l->answered);
    pthread_mutex_unlock(&l->lock);
    if (orphan) {
        free_layer(l);
        unanswered_layers.fetch_sub(1, std::memory_order_relaxed);
        LOG("the compositor answered every frame late; the layer is freed");
    }
}

frame_layer_result frame_layer_post(frame_layer *l, frame_layer_submit submit, void *context) {
    int i = l->locked;
    if (i < 0) return FRAME_LAYER_FAILED;
    l->locked = -1;
    int ready = -1;
    frame_slot &slot = l->slots[i];
    int error = AHardwareBuffer_unlock(slot.buffer, &ready);
    if (error != 0) {
        if (ready >= 0) close(ready);
        return buffer_failure(l, i, "unlock", error);
    }
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (t == nullptr) {
        pthread_mutex_lock(&l->lock);
        slot.release_after(ready);
        pthread_mutex_unlock(&l->lock);
        l->redraw = true;
        return FRAME_LAYER_NO_BUFFER;
    }
    ASurfaceTransaction_setBuffer(t, l->control, slot.buffer, ready);
    pthread_mutex_lock(&l->geometry_lock);
    bool first = l->shown < 0;
    if (first || l->geometry_due) {
        ARect source = {0, 0, l->buffer_w, l->buffer_h};
        ARect destination = {0, 0, l->dest_w, l->dest_h};
        ASurfaceTransaction_setGeometry(t, l->control, source, destination, l->transform);
        l->geometry_due = false;
    }
    if (first) {
        ASurfaceTransaction_setBufferTransparency(t, l->control, ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
        ASurfaceTransaction_setVisibility(t, l->control, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
        if (l->frame_rate > 0) {
            ASurfaceTransaction_setFrameRate(t, l->control, l->frame_rate, ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
        }
    }
    completion &done = first ? l->first_post : l->slots[l->shown].on_replacement;
    pthread_mutex_lock(&l->lock);
    assert(l->shown != i && l->inflight < BUFFERS);
    done.timing_ticket = l->timing.submit();
    l->inflight++;
    l->shown = i;
    pthread_mutex_unlock(&l->lock);
    ASurfaceTransaction_setOnComplete(t, &done, on_complete);
    if (submit) submit(t, context);
    else ASurfaceTransaction_apply(t);
    pthread_mutex_unlock(&l->geometry_lock);
    ASurfaceTransaction_delete(t);
    l->next = (i + 1) % BUFFERS;
    l->redraw = false;
    return FRAME_LAYER_OK;
}

void frame_layer_display(frame_layer *l, present_display *sample) {
    pthread_mutex_lock(&l->lock);
    l->timing.set_route(sample != nullptr, sample != nullptr ? sample->period : 0);
    if (sample != nullptr) *sample = l->timing.sample();
    pthread_mutex_unlock(&l->lock);
}

void frame_layer_resize(frame_layer *l, int dest_w, int dest_h) {
    if (dest_w <= 0 || dest_h <= 0) return;
    pthread_mutex_lock(&l->geometry_lock);
    l->dest_w = dest_w;
    l->dest_h = dest_h;
    l->geometry_due = true;
    bool shown = l->shown >= 0;
    ASurfaceTransaction *t = shown ? ASurfaceTransaction_create() : nullptr;
    if (t != nullptr) {
        ARect source = {0, 0, l->buffer_w, l->buffer_h};
        ARect destination = {0, 0, dest_w, dest_h};
        ASurfaceTransaction_setGeometry(t, l->control, source, destination, l->transform);
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
    }
    pthread_mutex_unlock(&l->geometry_lock);
}

static bool release_unused(frame_layer *l) {
    AHardwareBuffer *gone[BUFFERS];
    int count = 0, kept = 0;
    bool left = false;
    pthread_mutex_lock(&l->lock);
    for (int i = 0; i < BUFFERS; i++) {
        frame_slot &slot = l->slots[i];
        if (!slot.buffer) continue;
        if (i == l->shown || i == l->locked || !released(l, i)) {
            kept++;
            left = left || i != l->shown;
            continue;
        }
        gone[count++] = slot.buffer;
        slot.buffer = nullptr;
    }
    pthread_mutex_unlock(&l->lock);
    for (int i = 0; i < count; i++) AHardwareBuffer_release(gone[i]);
    if (count > 0) {
        l->redraw = true;
        LOG("the copy rests: %d buffers released, %d kept", count, kept);
    }
    return !left;
}

int frame_layer_rest(frame_layer *l, int64_t frame_ns, int resting) {
    if (!resting) {
        l->resting = false;
        l->rest_done = false;
    } else if (!l->resting) {
        l->held_since = 0;
        l->resting = true;
        l->rest_since = frame_ns;
    } else if (!l->rest_done && frame_ns - l->rest_since >= REST_RELEASE_NS) {
        l->rest_done = release_unused(l);
    }
    if (l->redraw) return true;
    pthread_mutex_lock(&l->lock);
    bool due = l->failed;
    pthread_mutex_unlock(&l->lock);
    return due;
}

void frame_layer_destroy(frame_layer *l) {
    if (l == nullptr) return;
    if (l->locked >= 0) {
        AHardwareBuffer_unlock(l->slots[l->locked].buffer, nullptr);
        l->locked = -1;
    }
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (t != nullptr) {
        ASurfaceTransaction_reparent(t, l->control, nullptr);
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
    }
    pthread_mutex_lock(&l->lock);
    ASurfaceControl *control = l->control;
    l->control = nullptr;
    l->timing.set_route(false, 0);
    pthread_mutex_unlock(&l->lock);
    ASurfaceControl_release(control);
    timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_sec += 1;
    pthread_mutex_lock(&l->lock);
    release_buffers(l);
    while (!l->failed && l->inflight > 0 && pthread_cond_timedwait(&l->answered, &l->lock, &deadline) == 0) {
    }
    bool answered = l->inflight == 0;
    if (!answered) {
        l->abandoned = true;
        unanswered_layers.fetch_add(1, std::memory_order_relaxed);
    }
    pthread_mutex_unlock(&l->lock);
    if (answered) {
        free_layer(l);
    } else {
        LOG("the compositor did not answer every frame; the last answer frees the layer");
    }
}
