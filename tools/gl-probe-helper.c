typedef void *HWND;
typedef void *HDC;
typedef void *HGLRC;
typedef void *HANDLE;
typedef void *HINSTANCE;
typedef void *HMENU;
typedef unsigned short WCHAR;
typedef unsigned short WORD;
typedef unsigned char BYTE;
typedef unsigned int UINT;
typedef unsigned long DWORD;
typedef int BOOL;
typedef long HRESULT;
typedef int (__stdcall *FARPROC)(void);

typedef struct {
    unsigned int data1;
    WORD data2;
    WORD data3;
    BYTE data4[8];
} GUID;

typedef BOOL (__stdcall *DSENUMCALLBACKW)(GUID *, const WCHAR *, const WCHAR *, void *);
typedef HRESULT (__stdcall *GETDEVICEID)(const GUID *, GUID *);
typedef HRESULT (__stdcall *DIRECTSOUNDENUMERATEW)(DSENUMCALLBACKW, void *);

typedef struct {
    WORD nSize;
    WORD nVersion;
    DWORD dwFlags;
    BYTE iPixelType;
    BYTE cColorBits;
    BYTE cRedBits, cRedShift, cGreenBits, cGreenShift, cBlueBits, cBlueShift;
    BYTE cAlphaBits, cAlphaShift;
    BYTE cAccumBits, cAccumRedBits, cAccumGreenBits, cAccumBlueBits, cAccumAlphaBits;
    BYTE cDepthBits, cStencilBits, cAuxBuffers;
    BYTE iLayerType;
    BYTE bReserved;
    DWORD dwLayerMask, dwVisibleMask, dwDamageMask;
} PIXELFORMATDESCRIPTOR;

__declspec(dllimport) HANDLE __stdcall GetStdHandle(DWORD);
__declspec(dllimport) BOOL __stdcall WriteFile(HANDLE, const void *, DWORD, DWORD *, void *);
__declspec(dllimport) void __stdcall ExitProcess(UINT);
__declspec(dllimport) DWORD __stdcall GetEnvironmentVariableW(const WCHAR *, WCHAR *, DWORD);
__declspec(dllimport) HINSTANCE __stdcall LoadLibraryExW(const WCHAR *, HANDLE, DWORD);
__declspec(dllimport) FARPROC __stdcall GetProcAddress(HINSTANCE, const char *);
__declspec(dllimport) BOOL __stdcall FreeLibrary(HINSTANCE);
__declspec(dllimport) HWND __stdcall CreateWindowExW(DWORD, const WCHAR *, const WCHAR *, DWORD,
                                                     int, int, int, int, HWND, HMENU,
                                                     HINSTANCE, void *);
__declspec(dllimport) BOOL __stdcall DestroyWindow(HWND);
__declspec(dllimport) HDC __stdcall GetDC(HWND);
__declspec(dllimport) int __stdcall ReleaseDC(HWND, HDC);
__declspec(dllimport) int __stdcall ChoosePixelFormat(HDC, const PIXELFORMATDESCRIPTOR *);
__declspec(dllimport) BOOL __stdcall SetPixelFormat(HDC, int, const PIXELFORMATDESCRIPTOR *);
__declspec(dllimport) HGLRC __stdcall wglCreateContext(HDC);
__declspec(dllimport) BOOL __stdcall wglMakeCurrent(HDC, HGLRC);
__declspec(dllimport) BOOL __stdcall wglDeleteContext(HGLRC);
__declspec(dllimport) const BYTE *__stdcall glGetString(UINT);

/*
 * Report the OpenGL renderer the game would draw with. Diablo II draws
 * through D2GL (its Glide renderer), which is a 32-bit OpenGL client, so
 * this helper is a 32-bit program asking the same Wine opengl32 in the same
 * prefix and session: it creates a never-shown window, gives it a
 * double-buffered RGBA pixel format, makes a legacy context current, and
 * writes three lines to standard output:
 *
 *   renderer=<GL_RENDERER>
 *   vendor=<GL_VENDOR>
 *   version=<GL_VERSION>
 *
 * The portable Desktop launch profile opts into a separate playback line.
 * Wine's DirectSound resolves the default playback GUID and enumerates its
 * description. Only the classification is written, before creating a window:
 *
 *   playback=silent  (Wine selected the managed ALSA fallback)
 *   playback=device  (Wine selected another endpoint)
 *
 * The Launcher classifies the renderer (Mesa's llvmpipe, softpipe, or
 * swrast is software rendering).
 *
 * Exit codes: 0 the three lines were written; 31 no window; 32 no pixel
 * format; 33 no OpenGL context; 34 the context could not be made current;
 * 35 no renderer string; 36 the lines could not be written.
 */
#define STD_OUTPUT_HANDLE ((DWORD)-11)
#define WS_POPUP 0x80000000UL
#define PFD_DRAW_TO_WINDOW 0x04
#define PFD_SUPPORT_OPENGL 0x20
#define PFD_DOUBLEBUFFER 0x01
#define GL_VENDOR 0x1F00
#define GL_RENDERER 0x1F01
#define GL_VERSION 0x1F02
#define LOAD_LIBRARY_SEARCH_SYSTEM32 0x800

static const WCHAR STATIC_CLASS[] = L"STATIC";
static const PIXELFORMATDESCRIPTOR FORMAT = {
    sizeof(PIXELFORMATDESCRIPTOR), 1,
    PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER,
    0 /* PFD_TYPE_RGBA */, 32,
    0, 0, 0, 0, 0, 0, 8, 0,
    0, 0, 0, 0, 0,
    24, 8, 0,
    0 /* PFD_MAIN_PLANE */, 0,
    0, 0, 0,
};

static char output[1024];
static DWORD length;

static const GUID DEFAULT_PLAYBACK = {0xdef00000, 0x9c6d, 0x47ed, {
    0xaa, 0xf1, 0x4d, 0xda, 0x8f, 0x2b, 0x5c, 0x03,
}};

enum playback_route { PLAYBACK_UNKNOWN, PLAYBACK_DEVICE, PLAYBACK_SILENT };

struct playback_query {
    GUID selected;
    enum playback_route route;
};

static BOOL wide_equal(const WCHAR *left, const WCHAR *right) {
    while (*left && *left == *right) {
        ++left;
        ++right;
    }
    return *left == *right;
}

static BOOL guid_equal(const GUID *left, const GUID *right) {
    const BYTE *a = (const BYTE *)left;
    const BYTE *b = (const BYTE *)right;
    for (unsigned int i = 0; i < sizeof(GUID); ++i) {
        if (a[i] != b[i]) return 0;
    }
    return 1;
}

static BOOL __stdcall classify_playback(GUID *id, const WCHAR *name, const WCHAR *module,
                                         void *context) {
    (void)module;
    struct playback_query *query = context;
    if (!id || !guid_equal(id, &query->selected)) return 1;
    if (name && *name) {
        /* Wine's ALSA driver prefixes every render endpoint with "Out: ". */
        query->route = wide_equal(name, L"Out: PD2 Silent Playback") ?
            PLAYBACK_SILENT : PLAYBACK_DEVICE;
    }
    return 0;
}

static void report_playback(void) {
    WCHAR client[sizeof(L"Game.exe") / sizeof(WCHAR)];
    DWORD capacity = sizeof(client) / sizeof(client[0]);
    if (GetEnvironmentVariableW(L"PD2_WINE_PLAYBACK_CLIENT", client, capacity) != capacity - 1
        || !wide_equal(client, L"Game.exe")) return;

    /* Keep DirectSound optional so its absence cannot prevent the GL probe. */
    HINSTANCE library = LoadLibraryExW(L"dsound.dll", 0, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!library) return;
    GETDEVICEID default_device = (GETDEVICEID)GetProcAddress(library, "GetDeviceID");
    DIRECTSOUNDENUMERATEW enumerate =
        (DIRECTSOUNDENUMERATEW)GetProcAddress(library, "DirectSoundEnumerateW");
    struct playback_query query;
    query.route = PLAYBACK_UNKNOWN;
    HRESULT result = -1;
    if (default_device && enumerate && default_device(&DEFAULT_PLAYBACK, &query.selected) >= 0)
        result = enumerate(classify_playback, &query);
    FreeLibrary(library);

    if (result < 0 || query.route == PLAYBACK_UNKNOWN) return;
    static const char silent[] = "playback=silent\n";
    static const char device[] = "playback=device\n";
    DWORD written;
    if (query.route == PLAYBACK_SILENT)
        WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), silent, sizeof(silent) - 1, &written, 0);
    else
        WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), device, sizeof(device) - 1, &written, 0);
}

static void append(const char *text) {
    while (*text && length < sizeof(output) - 1) {
        char c = *text++;
        /* One line per value: a renderer string never ends a line early. */
        output[length++] = (c == '\n' || c == '\r') ? ' ' : c;
    }
}

static void line(const char *name, const BYTE *value) {
    append(name);
    append(value ? (const char *)value : "");
    if (length < sizeof(output) - 1) output[length++] = '\n';
}

void __stdcall entry(void) {
    report_playback();
    HWND window = CreateWindowExW(0, STATIC_CLASS, STATIC_CLASS, WS_POPUP, 0, 0, 16, 16, 0, 0,
                                  0, 0);
    if (!window) ExitProcess(31);
    HDC device = GetDC(window);
    int format = device ? ChoosePixelFormat(device, &FORMAT) : 0;
    if (!format || !SetPixelFormat(device, format, &FORMAT)) ExitProcess(32);
    HGLRC context = wglCreateContext(device);
    if (!context) ExitProcess(33);
    if (!wglMakeCurrent(device, context)) ExitProcess(34);
    const BYTE *renderer = glGetString(GL_RENDERER);
    if (!renderer || !*renderer) ExitProcess(35);
    line("renderer=", renderer);
    line("vendor=", glGetString(GL_VENDOR));
    line("version=", glGetString(GL_VERSION));
    wglMakeCurrent(0, 0);
    wglDeleteContext(context);
    ReleaseDC(window, device);
    DestroyWindow(window);
    DWORD written = 0;
    HANDLE out = GetStdHandle(STD_OUTPUT_HANDLE);
    if (!WriteFile(out, output, length, &written, 0) || written != length) ExitProcess(36);
    ExitProcess(0);
}
