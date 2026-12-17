// The Game view's child layer (frame_layer.cpp): the frame copy's buffers set on a
// child of the window's surface by transactions, not queued through the window, whose
// queueBuffer some vendors pace below the display's rate.
#pragma once

#include "present_timing.h"

#include <android/native_window.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

struct ASurfaceTransaction;

struct frame_layer;

// A child layer of [window] showing [buffer_w]x[buffer_h] RGBX buffers stored turned by
// [transform] (ANATIVEWINDOW_TRANSFORM_*), scaled to the window's size, asking the display for
// [frame_rate] frames a second (0: no vote); NULL when there is none. One buffer is allocated
// now, the others when they are first locked.
struct frame_layer *frame_layer_create(ANativeWindow *window, int buffer_w, int buffer_h, int transform, float frame_rate);

enum frame_layer_result {
    FRAME_LAYER_FAILED = -2, // ownership is uncertain: retire the layer and use the window
    FRAME_LAYER_NO_BUFFER = -1, // allocator or transaction setup refused a frame; retry on redraw
    FRAME_LAYER_BUSY = 0, // the compositor still holds the next slot
    FRAME_LAYER_OK = 1
};

// Acquire the next buffer for CPU writes. The pixels and stride are valid on FRAME_LAYER_OK.
enum frame_layer_result frame_layer_lock(struct frame_layer *layer, uint32_t **pixels, int *stride);

// The layer asks the display for [frame_rate] frames a second from now on (0: no vote): at once
// by a transaction of its own, and with its first frame if none showed yet. Any thread.
void frame_layer_set_rate(struct frame_layer *layer, float frame_rate);

// Unlock the filled buffer and submit its transaction. An optional submitter can include
// other layers in that same atomic composition. It must apply the transaction before returning.
typedef void (*frame_layer_submit)(struct ASurfaceTransaction *transaction, void *context);
enum frame_layer_result frame_layer_post(struct frame_layer *layer, frame_layer_submit submit, void *context);

// The window has a new size, [dest_w]x[dest_h]: the layer keeps its buffers and shows them scaled
// to it, at once by a transaction of its own (the copy may rest), and again with the next frame.
// A frame that read the older size applies its transaction first, so the new size is the last one
// set. Any thread but the copy's.
void frame_layer_resize(struct frame_layer *layer, int dest_w, int dest_h);

// Call on every display frame ([frame_ns]): [resting] while the copy shows nothing, the game's
// own buffers covering the whole view. After 5 s of rest without a break, the buffers that are not
// on the screen go once the compositor no longer holds them (the one on the screen stays under the
// game's); frame_layer_lock allocates them again. A released buffer, refused allocation, or busy
// slot requests redraw until the next frame_layer_post, whatever changed on the X screen.
int frame_layer_rest(struct frame_layer *layer, int64_t frame_ns, int resting);

// When X supplies the game image, return this layer's compositor-confirmed buffer posts.
// On entry sample->period identifies the X route. NULL ends sampling (HUD off or direct visible).
void frame_layer_display(struct frame_layer *layer, struct present_display *sample);

// Detaches the layer and drops the copy's buffer and fence references. Outstanding callbacks
// retain only their bookkeeping until the last one returns.
void frame_layer_destroy(struct frame_layer *layer);

#ifdef __cplusplus
}
#endif
