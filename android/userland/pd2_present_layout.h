/* An extension of pd2_present.h: the app's proof of where a buffer's pixels are.
 *
 * Mesa accepts an app buffer for its direct present only when it knows the buffer's layout. It
 * reads the layout from the gralloc handle of the allocators that it knows (Qualcomm's and
 * Google's). For any other allocator, a producer can ask the app for a proof: its HELLO has
 * PD2_PRESENT_WANTS_LAYOUT in format. Then the app sends one LAYOUT message after each buffer's
 * handle. A producer that does not ask gets no LAYOUT message, so the protocol bytes of the other
 * producers do not change.
 *
 * LAYOUT: index is the slot, width and height are the BUFFERS values, count is the position in
 * the handle of the fd that holds the pixels, and format is the row pitch in bytes. The pixels are
 * RGBA8 from byte 0 of that fd, one row each row pitch. count PD2_PRESENT_NO_LAYOUT: the app has
 * no proof, and the producer must not show the buffer directly.
 *
 * The app writes a position-coded pattern through the raw dma-buf at linear offsets and reads it
 * back through gralloc's own CPU lock (the app's buffer_layout.cpp). A tiled or compressed layout,
 * another row pitch or an fd without the pixels does not give the pattern back. */
#ifndef PD2_PRESENT_LAYOUT_H
#define PD2_PRESENT_LAYOUT_H

#include "pd2_present.h"

#define PD2_PRESENT_WANTS_LAYOUT 1u
#define PD2_MSG_LAYOUT 5u /* after PD2_MSG_RELEASE */
#define PD2_PRESENT_NO_LAYOUT 0xffffffffu

#endif
