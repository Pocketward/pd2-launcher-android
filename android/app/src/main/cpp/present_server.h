// The game's direct present (present_server.cpp): the app's side of Mesa patch 0004.
#pragma once

#include <android/native_window.h>
#include "present_timing.h"

#ifdef __cplusplus
extern "C" {
#endif

struct ASurfaceTransaction;

// The last buffer posted to this Android surface sets both children's coordinate space.
// A surface with no posted parent buffer uses the view's dimensions.
struct present_parent_buffer { int width, height; };

// Whether the Game view shows the game's own buffers now: 0 no (the X screen's copy shows the
// game), 1 over the whole view (the copy rests), 2 over the game's window only, a windowed game's
// (the copy keeps the X screen around it current).
int present_server_showing(void);

// The currently attached X copy owns request until it detaches. Read it atomically before
// copying: a nonzero ticket requests fresh pixels before a direct layer can be withdrawn.
void present_server_attach_copy(ANativeWindow *window, uint64_t *request, struct present_parent_buffer parent);
void present_server_detach_copy(uint64_t *request);
// A plain ANativeWindow buffer scales its whole subtree to the view. The presenter's child
// must be positioned in its logical pixel coordinates, independently of storage rotation and surface size.
void present_server_copy_geometry(uint64_t *request, struct present_parent_buffer parent);
// Apply the fresh X child's transaction, adding the matching direct withdrawal if still due.
// On the ANativeWindow path, call with NULL only after a successful unlockAndPost.
void present_server_post_copy(uint64_t request, struct ASurfaceTransaction *transaction);

// Returns nonzero while the game layer is visible. Otherwise its period identifies the
// current uninterrupted interval in which X supplies the game image.
int present_server_display(struct present_display *out);

// The app's clock ticked or stopped (frame_clock.c): while a frame with vsync off waits for a tick,
// this wakes the server's thread, which shows it; nothing else on the clock's thread.
void present_server_tick(void);

#ifdef __cplusplus
}
#endif
