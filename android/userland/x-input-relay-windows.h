#ifndef X_INPUT_RELAY_WINDOWS_H
#define X_INPUT_RELAY_WINDOWS_H

#include "pd2_window_observer.h"
#include <errno.h>
#include <poll.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>
#include <X11/Xlib.h>

struct window_observer {
    int fd;
    int watching, dirty;
    struct pd2_window_watch watch;
    struct pd2_window_report report;
};

struct box {
    int left, top, right, bottom;
};

/* The part of a [w] x [h] window at [x], [y] on the [width] x [height] X screen. */
static struct box on_screen(int x, int y, int w, int h, int width, int height) {
    struct box b = {x < 0 ? 0 : x, y < 0 ? 0 : y, x + w > width ? width : x + w, y + h > height ? height : y + h};
    return b;
}

static int empty(struct box b) {
    return b.right <= b.left || b.bottom <= b.top;
}

/* Whether [a] lies within [b]. */
static int inside(struct box a, struct box b) {
    return a.left >= b.left && a.top >= b.top && a.right <= b.right && a.bottom <= b.bottom;
}

/* Whether [a] and [b] overlap. */
static int overlap(struct box a, struct box b) {
    return a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom;
}

/* The part on the screen of a viewable InputOutput window more than one pixel wide and high
 * (Wine's helpers are 1x1); an empty box for any other. */
static struct box shows(Display *display, Window window, int width, int height) {
    XWindowAttributes a;
    int x, y;
    Window child;
    struct box none = {0, 0, 0, 0};
    if (!XGetWindowAttributes(display, window, &a) || a.map_state != IsViewable || a.class != InputOutput || a.width <= 1 ||
        a.height <= 1 || !XTranslateCoordinates(display, window, DefaultRootWindow(display), 0, 0, &x, &y, &child)) {
        return none;
    }
    return on_screen(x - a.border_width, y - a.border_width, a.width + 2 * a.border_width, a.height + 2 * a.border_width, width,
                     height);
}

/* [window] and the windows it is in, up to the root window's child: their moves, resizes, maps
 * and children, which no root listener hears of, come to the relay too. */
static void follow(Display *display, Window window) {
    Window root = DefaultRootWindow(display);
    while (window != None && window != root) {
        XSelectInput(display, window, StructureNotifyMask | SubstructureNotifyMask);
        Window root_return, parent, *children = NULL;
        unsigned int count = 0;
        if (!XQueryTree(display, window, &root_return, &parent, &children, &count)) return;
        if (children != NULL) XFree(children);
        window = parent;
    }
}

/* [window]'s ancestor among the root window's children (itself when it is one); None when a
 * window it is in cuts off part of [box], the window's part of the screen (Wine parks a GL window
 * it hides in a 1x1 window at -1,-1: mapped, but nothing of it shows), or a window above it in one
 * of them shows over it. */
static Window top_level(Display *display, Window window, struct box box, int width, int height) {
    Window root = DefaultRootWindow(display);
    while (window != None && window != root) {
        Window root_return, parent, *children = NULL;
        unsigned int count = 0;
        if (!XQueryTree(display, window, &root_return, &parent, &children, &count)) return None;
        if (children != NULL) XFree(children);
        if (parent == root) return window;
        XWindowAttributes a;
        int x, y;
        Window child;
        if (!XGetWindowAttributes(display, parent, &a) || !XTranslateCoordinates(display, parent, root, 0, 0, &x, &y, &child) ||
            !inside(box, on_screen(x, y, a.width, a.height, width, height))) {
            return None;
        }
        /* Its siblings above it, bottom to top after it. */
        if (!XQueryTree(display, parent, &root_return, &child, &children, &count)) return None;
        int above = 0, covered = 0;
        for (unsigned int i = 0; i < count && !covered; i++) {
            if (children[i] == window) above = 1;
            else if (above && overlap(shows(display, children[i], width, height), box)) covered = 1;
        }
        if (children != NULL) XFree(children);
        if (covered) return None;
        window = parent;
    }
    return None;
}

/* Whether the game's window, in the top-level window [top], is all the X screen shows but the
 * root window's background: [box] is the part of it on the screen. */
static int alone(Display *display, Window top, struct box box, int width, int height) {
    Window root_return, parent, *children = NULL;
    unsigned int count = 0;
    if (!XQueryTree(display, DefaultRootWindow(display), &root_return, &parent, &children, &count)) return 0;
    int over = 0, result = 1;
    /* Bottom to top. */
    for (unsigned int i = 0; i < count && result; i++) {
        XWindowAttributes a;
        if (children[i] == top) {
            /* Its own top-level window shows nothing beside the game's (a frame Wine drew itself). */
            if (!XGetWindowAttributes(display, top, &a) ||
                !inside(on_screen(a.x, a.y, a.width + 2 * a.border_width, a.height + 2 * a.border_width, width, height), box)) {
                result = 0;
            }
            over = 1;
            continue;
        }
        struct box b = shows(display, children[i], width, height);
        if (empty(b)) continue;
        /* Over the game's window it shows; under it, wherever the game's window does not hide it. */
        if (over || !inside(b, box)) result = 0;
    }
    if (children != NULL) XFree(children);
    return result && over;
}

static struct pd2_window_rect window_rect(Display *display, Window game, int width, int height) {
    struct pd2_window_rect hidden = {0};
    if (!game) return hidden;
    follow(display, game);
    XWindowAttributes g;
    int x, y;
    Window child;
    if (!XGetWindowAttributes(display, game, &g) || g.map_state != IsViewable || g.class != InputOutput ||
        !XTranslateCoordinates(display, game, DefaultRootWindow(display), 0, 0, &x, &y, &child)) return hidden;
    struct box box = on_screen(x, y, g.width, g.height, width, height);
    if (empty(box)) return hidden;
    Window top = top_level(display, game, box, width, height);
    if (!top || !alone(display, top, box, width, height)) return hidden;
    return (struct pd2_window_rect){x, y, g.width, g.height, width, height};
}

/* A fresh request changes the generation, even if two swapchains use the same drawable. */
static void measure_windows(struct window_observer *o, Display *display, int away) {
    if (!o->watching) return;
    struct pd2_window_report report = {.watch = o->watch};
    XWindowAttributes root;
    if (!away && (o->watch.active || o->watch.pending) && XGetWindowAttributes(display, DefaultRootWindow(display), &root)) {
        report.active = window_rect(display, o->watch.active, root.width, root.height);
        report.pending = o->watch.pending == o->watch.active ? report.active :
                         window_rect(display, o->watch.pending, root.width, root.height);
        /* X changed between our two queries. No two distinct drawables can both be alone. */
        if (o->watch.active != o->watch.pending && report.active.width && report.pending.width) {
            report.active = report.pending = (struct pd2_window_rect){0};
        }
    }
    if (memcmp(&report, &o->report, sizeof(report)) != 0) {
        o->report = report;
        o->dirty = 1;
    }
}

static void window_observer_io(struct window_observer *o, Display *display, int away, short events) {
    if (events & POLLIN) {
        struct pd2_window_watch watch;
        ssize_t n;
        do n = recv(o->fd, &watch, sizeof(watch), MSG_TRUNC | MSG_DONTWAIT); while (n < 0 && errno == EINTR);
        if (n == sizeof(watch)) {
            o->watching = 1;
            o->watch = watch;
            measure_windows(o, display, away);
        } else if (n >= 0 || errno != EAGAIN) events |= POLLERR;
    }
    if (o->dirty) {
        ssize_t n = send(o->fd, &o->report, sizeof(o->report), MSG_DONTWAIT | MSG_NOSIGNAL);
        if (n == sizeof(o->report)) o->dirty = 0;
        else if (n < 0 && errno != EINTR && errno != EAGAIN) events |= POLLERR;
    }
    if (events & (POLLERR | POLLHUP | POLLNVAL)) {
        close(o->fd);
        *o = (struct window_observer){.fd = -1};
    }
}

#endif
