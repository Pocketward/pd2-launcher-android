#include <android/choreographer.h>
#include <android/log.h>
#include <android/looper.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <linux/futex.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

#include "frame_clock.h"
#include "frame_layer.h"
#include "frame_pacing.h"
#include "present_server.h"
#include "x_frame.h"

#define TAG "pd2-gameview"
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define STATS_INTERVAL_NS 5000000000LL
#define MAX_SIDE 16384
#define PRESENTS_QUIET_NS 250000000LL
#define SLOW_CHECK_NS 100000000LL

enum coverage { X_ONLY = 0, DIRECT_FULLSCREEN = 1, DIRECT_WINDOW = 2 };
enum copy_work { COPY_IDLE, COPY_IF_CHANGED, COPY_REDRAW, COPY_GAME_PRESENT };

struct copy_totals {
    uint64_t ticks, hashed, probes, probe_ns;
    uint64_t posts, copy_ns, changed, repeats, unseen;
};

struct copy {
    ANativeWindow *window;
    uint64_t x_request;
    struct present_parent_buffer parent;
    uint8_t *map;
    size_t map_len;
    struct x_frame screen;
    int transform;
    struct frame_layer *layer;
    enum coverage last_direct;
    enum copy_work pending;
    bool window_configured;
    pthread_t thread;
    pthread_mutex_t lock;
    pthread_cond_t ready;
    ALooper *looper;
    int started;
    atomic_bool stop;
    int64_t start_ns, last_ns;
    struct copy_totals totals, baseline;
    _Atomic uint64_t published_posts;
    uint64_t copy_max_ns, previous_hash;
    int64_t last_hash_ns, last_present_ns;
    uint32_t *presents;
    uint32_t *pacing;
    size_t presents_len;
    uint32_t seen_presents, last_presents;
};

static int64_t now_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000LL + t.tv_nsec;
}

static uint32_t presents_now(const struct copy *c) {
    return c->presents != NULL ? __atomic_load_n(c->presents, __ATOMIC_ACQUIRE) : 0;
}

static void wake_presenter(uint32_t *word) {
    syscall(__NR_futex, word, FUTEX_WAKE, INT_MAX, NULL, NULL, 0);
}

static void taken(struct copy *c, uint32_t presents) {
    if (c->pacing == NULL || __atomic_load_n(&c->pacing[TAKEN_WORD], __ATOMIC_RELAXED) == presents) return;
    __atomic_store_n(&c->pacing[TAKEN_WORD], presents, __ATOMIC_RELEASE);
    wake_presenter(&c->pacing[TAKEN_WORD]);
}

static void set_paced(struct copy *c, int on) {
    if (on) pacing_copy_started(c->pacing);
    else pacing_copy_stopped(c->pacing);
}

static void stats(struct copy *c, int64_t now) {
    const struct copy_totals *total = &c->totals, *last = &c->baseline;
    double seconds = (double)(now - c->last_ns) / 1e9;
    if (seconds <= 0) return;
    uint64_t posts = total->posts - last->posts;
    uint64_t probes = total->probes - last->probes;
    double changed_rate = (total->changed - last->changed) / seconds;
    double copy_ms = posts ? (double)(total->copy_ns - last->copy_ns) / posts / 1e6 : 0;
    double check_ms = probes ? (double)(total->probe_ns - last->probe_ns) / probes / 1e6 : 0;
    if (c->presents) {
        uint32_t presents = presents_now(c);
        LOG("%dx%d: game %.1f presents/s; copy %.1f display frames/s, "
            "%.1f new/s, %.1f presented/s, unseen %.1f/s, repeats %.1f/s, hashed %.1f/s, %s",
            c->screen.width, c->screen.height, (uint32_t)(presents - c->last_presents) / seconds,
            (total->ticks - last->ticks) / seconds, changed_rate, posts / seconds,
            (total->unseen - last->unseen) / seconds, (total->repeats - last->repeats) / seconds,
            (total->hashed - last->hashed) / seconds, c->pacing ? "taking" : "not taking");
        c->last_presents = presents;
    }
    LOG("%dx%d: %.1f presented/s, %.1f new/s, copy %.2f ms avg; totals: %llu presented, %llu new, "
        "copy %.2f ms avg, %.2f ms max, %.1f s; check %.2f ms avg",
        c->screen.width, c->screen.height, posts / seconds, changed_rate, copy_ms,
        (unsigned long long)total->posts, (unsigned long long)total->changed,
        total->posts ? (double)total->copy_ns / total->posts / 1e6 : 0, (double)c->copy_max_ns / 1e6,
        (double)(now - c->start_ns) / 1e9, check_ms);
    c->last_ns = now;
    c->baseline = c->totals;
}

static enum x_rotation storage_rotation(int transform) {
    if (transform == ANATIVEWINDOW_TRANSFORM_ROTATE_90) return X_COUNTERCLOCKWISE;
    if (transform == ANATIVEWINDOW_TRANSFORM_ROTATE_270) return X_CLOCKWISE;
    return X_UPRIGHT;
}

static struct rgba_buffer layer_buffer(const struct copy *c) {
    int width = c->transform ? c->screen.height : c->screen.width;
    int height = c->transform ? c->screen.width : c->screen.height;
    return (struct rgba_buffer){NULL, width, height, 0, storage_rotation(c->transform)};
}

static bool configure_window(struct copy *c) {
    if (c->transform != 0) {
        if (ANativeWindow_setBuffersGeometry(c->window, c->screen.height, c->screen.width, WINDOW_FORMAT_RGBX_8888) == 0 &&
            ANativeWindow_setBuffersTransform(c->window, c->transform) == 0) {
            return true;
        }
        LOG("buffer transform %d refused; copying as is", c->transform);
        ANativeWindow_setBuffersTransform(c->window, 0);
        c->transform = 0;
    }
    return ANativeWindow_setBuffersGeometry(c->window, c->screen.width, c->screen.height, WINDOW_FORMAT_RGBX_8888) == 0;
}

static void attach_copy(struct copy *c, float frame_rate, struct present_parent_buffer parent) {
    c->parent = parent;
    struct rgba_buffer buffer = layer_buffer(c);
    c->layer = frame_layer_create(c->window, buffer.width, buffer.height, c->transform, frame_rate);
    if (c->layer && parent.width > 0) frame_layer_resize(c->layer, parent.width, parent.height);
    present_server_attach_copy(c->window, &c->x_request, parent);
}

static void retire_layer(struct copy *c) {
    pthread_mutex_lock(&c->lock);
    struct frame_layer *layer = c->layer;
    c->layer = NULL;
    pthread_mutex_unlock(&c->lock);
    frame_layer_destroy(layer);
    LOG("copy layer unavailable; continuing through the window");
}

static void submit_handoff(struct ASurfaceTransaction *t, void *context) {
    present_server_post_copy(*(const uint64_t *)context, t);
}

static enum frame_layer_result post_layer(struct copy *c, uint64_t request, uint64_t *hash) {
    struct rgba_buffer buffer = layer_buffer(c);
    enum frame_layer_result result = frame_layer_lock(c->layer, &buffer.pixels, &buffer.stride);
    if (result != FRAME_LAYER_OK) return result;
    *hash = x_frame_copy(c->screen, buffer);
    return frame_layer_post(c->layer, request ? submit_handoff : NULL, &request);
}

static enum frame_layer_result post_window(struct copy *c, uint64_t request, uint64_t *hash) {
    if (!c->window_configured && !configure_window(c)) return FRAME_LAYER_NO_BUFFER;
    ANativeWindow_Buffer buffer;
    c->window_configured = false;
    if (ANativeWindow_lock(c->window, &buffer, NULL) != 0) return FRAME_LAYER_NO_BUFFER;
    if (buffer.format != WINDOW_FORMAT_RGBX_8888 && buffer.format != WINDOW_FORMAT_RGBA_8888) {
        LOG("window format %d is not RGBX/RGBA; not copying", buffer.format);
        ANativeWindow_unlockAndPost(c->window);
        return FRAME_LAYER_FAILED;
    }
    struct rgba_buffer target = {buffer.bits, buffer.width, buffer.height, buffer.stride, storage_rotation(c->transform)};
    *hash = x_frame_copy(c->screen, target);
    if (ANativeWindow_unlockAndPost(c->window) != 0) return FRAME_LAYER_NO_BUFFER;

    c->window_configured = true;
    int width = c->transform ? buffer.height : buffer.width;
    int height = c->transform ? buffer.width : buffer.height;
    if (width != c->parent.width || height != c->parent.height) {
        c->parent = (struct present_parent_buffer){width, height};
        present_server_copy_geometry(&c->x_request, c->parent);
    }
    if (request) present_server_post_copy(request, NULL);
    return FRAME_LAYER_OK;
}

static enum frame_layer_result post(struct copy *c, uint64_t request, uint64_t *hash) {
    if (c->layer) {
        enum frame_layer_result result = post_layer(c, request, hash);
        if (result != FRAME_LAYER_FAILED) return result;
        retire_layer(c);
    }
    return post_window(c, request, hash);
}

static enum copy_work plan_copy(struct copy *c, enum coverage direct, bool requested, uint32_t since,
                                int64_t frame_ns, int64_t now) {
    bool exposed = c->last_direct != X_ONLY && c->last_direct != direct;
    c->last_direct = direct;
    bool redraw = c->layer ? frame_layer_rest(c->layer, frame_ns, direct == DIRECT_FULLSCREEN) : !c->window_configured;
    if (direct == DIRECT_FULLSCREEN) return COPY_IDLE;
    if (direct == X_ONLY && (since || c->pending == COPY_GAME_PRESENT)) return COPY_GAME_PRESENT;
    if (requested || exposed || redraw || c->pending != COPY_IDLE || !c->last_hash_ns) return COPY_REDRAW;
    bool quiet = !c->presents || now - c->last_present_ns > PRESENTS_QUIET_NS;
    if (direct == X_ONLY && quiet) return COPY_IF_CHANGED;
    return now - c->last_hash_ns >= SLOW_CHECK_NS ? COPY_IF_CHANGED : COPY_IDLE;
}

static bool refresh_x(struct copy *c, enum copy_work work, uint64_t request, int64_t now) {
    int64_t begin = now;
    uint64_t hash;
    bool probe = work == COPY_IF_CHANGED;
    if (probe) {
        hash = x_frame_hash(c->screen);
        begin = now_ns();
        c->totals.probes++;
        c->totals.probe_ns += begin - now;
        c->totals.hashed++;
        c->last_hash_ns = now;
        if (hash == c->previous_hash) return true;
        work = COPY_REDRAW;
    }

    enum frame_layer_result result = post(c, request, &hash);
    c->pending = result == FRAME_LAYER_BUSY ? work : COPY_IDLE;
    if (result != FRAME_LAYER_OK) return result != FRAME_LAYER_FAILED;

    uint64_t elapsed = now_ns() - begin;
    c->totals.copy_ns += elapsed;
    if (elapsed > c->copy_max_ns) c->copy_max_ns = elapsed;
    if (!c->last_hash_ns || hash != c->previous_hash) c->totals.changed++;
    else if (work == COPY_GAME_PRESENT) c->totals.repeats++;
    c->previous_hash = hash;
    c->last_hash_ns = now;
    if (!probe) c->totals.hashed++;
    c->totals.posts++;
    atomic_store_explicit(&c->published_posts, c->totals.posts, memory_order_relaxed);
    return true;
}

static void on_frame(int64_t frame_ns, void *data) {
    struct copy *c = data;
    if (atomic_load(&c->stop)) return;
    int64_t now = now_ns();
    uint32_t presents = presents_now(c);
    uint32_t since = presents - c->seen_presents;
    if (since) c->last_present_ns = now;
    uint64_t request = __atomic_load_n(&c->x_request, __ATOMIC_ACQUIRE);
    enum coverage direct = request ? X_ONLY : present_server_showing();
    enum copy_work work = plan_copy(c, direct, request != 0, since, frame_ns, now);

    if (direct != X_ONLY) {
        taken(c, presents);
        c->pending = COPY_IDLE;
    } else if (c->totals.ticks && since > 1) {
        c->totals.unseen += since - 1;
    }
    c->seen_presents = presents;
    c->totals.ticks++;

    if (work != COPY_IDLE && !refresh_x(c, work, request, now)) return;
    if (direct == X_ONLY && c->pending == COPY_IDLE) taken(c, presents);
    if (now - c->last_ns >= STATS_INTERVAL_NS) stats(c, now);
    AChoreographer_postFrameCallback64(AChoreographer_getInstance(), on_frame, c);
}

static void *run(void *data) {
    struct copy *c = data;
    ALooper *looper = ALooper_prepare(0);
    ALooper_acquire(looper);
    pthread_mutex_lock(&c->lock);
    c->looper = looper;
    c->started = 1;
    pthread_cond_signal(&c->ready);
    pthread_mutex_unlock(&c->lock);
    c->start_ns = c->last_ns = now_ns();
    c->last_presents = c->seen_presents = presents_now(c);
    set_paced(c, 1);
    AChoreographer_postFrameCallback64(AChoreographer_getInstance(), on_frame, c);
    while (!atomic_load(&c->stop)) ALooper_pollOnce(-1, NULL, NULL, NULL);
    stats(c, now_ns());
    return NULL;
}

static void release(struct copy *c) {
    present_server_detach_copy(&c->x_request);
    frame_layer_destroy(c->layer);
    if (c->presents != NULL) munmap(c->presents, c->presents_len);
    if (c->map != NULL && c->map != MAP_FAILED) munmap(c->map, c->map_len);
    if (c->window != NULL) ANativeWindow_release(c->window);
    pthread_mutex_destroy(&c->lock);
    pthread_cond_destroy(&c->ready);
    free(c);
}

static void map_presents(JNIEnv *env, jstring path, struct copy *c) {
    if (path == NULL) return;
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (file == NULL) return;
    int fd = open(file, O_RDWR | O_CLOEXEC);
    struct stat st;
    if (fd >= 0 && fstat(fd, &st) == 0 && st.st_size >= (off_t)sizeof(uint32_t)) {
        size_t len = st.st_size >= PACING_PAGE ? PACING_PAGE : sizeof(uint32_t);
        void *map = mmap(NULL, len, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (map != MAP_FAILED) {
            c->presents = map;
            c->presents_len = len;
            if (len == PACING_PAGE) c->pacing = map;
        }
    }
    if (c->presents == NULL) LOG("no present counter at %s: %s", file, fd < 0 ? strerror(errno) : "too small");
    if (fd >= 0) close(fd);
    (*env)->ReleaseStringUTFChars(env, path, file);
}

JNIEXPORT jlong JNICALL Java_com_pd2launcher_app_FrameCopy_nativeStart(
    JNIEnv *env, jclass cls, jobject surface, jint fd, jlong offset, jint width, jint height, jint stride,
    jint transform, jstring presents, jfloat frame_rate, jint parent_width, jint parent_height) {
    (void)cls;
    struct copy *c = calloc(1, sizeof(*c));
    if (c == NULL) {
        if (fd >= 0) close(fd);
        return 0;
    }
    pthread_mutex_init(&c->lock, NULL);
    pthread_cond_init(&c->ready, NULL);

    if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE || stride <= 0 || stride % 4 != 0 ||
        (int64_t)stride < (int64_t)width * 4 || offset < 0) {
        LOG("framebuffer header refused: %dx%d, %d bytes a line at offset %lld", width, height, stride, (long long)offset);
        if (fd >= 0) close(fd);
        release(c);
        return 0;
    }

    struct stat st;
    if (fd < 0 || fstat(fd, &st) != 0) {
        LOG("no framebuffer: %s", fd < 0 ? "no descriptor" : strerror(errno));
        if (fd >= 0) close(fd);
        release(c);
        return 0;
    }
    if ((uint64_t)offset + (uint64_t)stride * (uint64_t)height > (uint64_t)st.st_size) {
        LOG("framebuffer of %lld bytes is smaller than %dx%d at offset %lld", (long long)st.st_size, width, height, (long long)offset);
        close(fd);
        release(c);
        return 0;
    }
    c->map_len = (size_t)st.st_size;
    c->map = mmap(NULL, c->map_len, PROT_READ, MAP_SHARED, fd, 0);
    close(fd);
    if (c->map == MAP_FAILED) {
        LOG("mmap failed: %s", strerror(errno));
        release(c);
        return 0;
    }
    c->screen = (struct x_frame){c->map + offset, width, height, (size_t)stride};
    map_presents(env, presents, c);

    c->window = ANativeWindow_fromSurface(env, surface);
    if (c->window == NULL) {
        LOG("no window for the surface");
        release(c);
        return 0;
    }
    int turned = transform == ANATIVEWINDOW_TRANSFORM_ROTATE_90 || transform == ANATIVEWINDOW_TRANSFORM_ROTATE_270;
    c->transform = turned ? transform : 0;
    struct present_parent_buffer parent = {0, 0};
    if (parent_width > 0 && parent_height > 0) parent = (struct present_parent_buffer){parent_width, parent_height};
    attach_copy(c, frame_rate, parent);
    if (c->layer == NULL) {
        c->window_configured = configure_window(c);
        if (!c->window_configured) {
            LOG("setBuffersGeometry %dx%d failed", width, height);
            release(c);
            return 0;
        }
    }
    int initial_transform = c->transform;
    const char *initial_path = c->layer != NULL ? "child layer" : "window";
    if (pthread_create(&c->thread, NULL, run, c) != 0) {
        LOG("cannot start the copy thread");
        release(c);
        return 0;
    }
    pthread_mutex_lock(&c->lock);
    while (!c->started) pthread_cond_wait(&c->ready, &c->lock);
    pthread_mutex_unlock(&c->lock);
    LOG("copy started: %dx%d, %d bytes per line, pixels at %lld, buffer transform %d, %s, frame rate %.0f, %s",
        width, height, stride, (long long)offset, initial_transform, initial_path, frame_rate,
        c->pacing != NULL ? "taking the X screen's frames" : "no present counter page");
    return (jlong)(intptr_t)c;
}

static void copy_display(struct copy *c, struct present_display *sample) {
    pthread_mutex_lock(&c->lock);
    if (c->layer != NULL) frame_layer_display(c->layer, sample);
    pthread_mutex_unlock(&c->lock);
}

#define HUD_COUNTS 6
static void frame_counts(struct copy *c, jlong out[HUD_COUNTS]) {
    struct present_display display;
    int direct = present_server_display(&display);
    int64_t route = display.period;
    copy_display(c, direct ? NULL : &display);
    out[0] = c->presents != NULL ? (jlong)presents_now(c) : -1;
    out[1] = display.frames;
    out[2] = direct ? -1 : (jlong)atomic_load_explicit(&c->published_posts, memory_order_relaxed);
    out[3] = display.period;
    out[4] = display.confirmed_through_ns;
    out[5] = route;
}

JNIEXPORT void JNICALL Java_com_pd2launcher_app_FrameCopy_nativeCounts(JNIEnv *env, jclass cls, jlong handle, jlongArray out) {
    (void)cls;
    struct copy *c = (struct copy *)(intptr_t)handle;
    if (out == NULL) {
        copy_display(c, NULL);
        return;
    }
    jlong values[HUD_COUNTS];
    frame_counts(c, values);
    (*env)->SetLongArrayRegion(env, out, 0, HUD_COUNTS, values);
}

JNIEXPORT void JNICALL Java_com_pd2launcher_app_FrameCopy_nativeSetFrameRate(JNIEnv *env, jclass cls, jlong handle, jfloat frame_rate) {
    (void)env;
    (void)cls;
    struct copy *c = (struct copy *)(intptr_t)handle;
    if (c == NULL) return;
    pthread_mutex_lock(&c->lock);
    if (c->layer != NULL) frame_layer_set_rate(c->layer, frame_rate);
    pthread_mutex_unlock(&c->lock);
}

JNIEXPORT void JNICALL Java_com_pd2launcher_app_FrameCopy_nativeResize(JNIEnv *env, jclass cls, jlong handle, jint width, jint height) {
    (void)env;
    (void)cls;
    struct copy *c = (struct copy *)(intptr_t)handle;
    if (c == NULL) return;
    pthread_mutex_lock(&c->lock);
    if (c->layer != NULL && c->parent.width == 0) frame_layer_resize(c->layer, width, height);
    pthread_mutex_unlock(&c->lock);
}

JNIEXPORT void JNICALL Java_com_pd2launcher_app_FrameCopy_nativeStop(JNIEnv *env, jclass cls, jlong handle, jintArray parent_size) {
    (void)cls;
    struct copy *c = (struct copy *)(intptr_t)handle;
    if (c == NULL) return;
    atomic_store(&c->stop, true);
    ALooper_wake(c->looper);
    pthread_join(c->thread, NULL);
    if (parent_size != NULL) {
        jint size[2] = {c->parent.width, c->parent.height};
        (*env)->SetIntArrayRegion(env, parent_size, 0, 2, size);
    }
    set_paced(c, 0);
    ALooper_release(c->looper);
    LOG("copy stopped");
    release(c);
}
