cmake_minimum_required(VERSION 3.22.1)
project(seccompprobe C CXX)

# Every library's LOAD segments are aligned for 16 KB memory pages, which is what Android's check of
# 16 KB compatibility reads. This is the alignment only: the app's Wine and Box64 still need 4 KB
# pages. NDK r27 aligns for 4 KB by default, so the option is explicit.
add_link_options("LINKER:-z,max-page-size=16384")

# minSdk is 30 (Android 11): an NDK function from a later API level is a weak reference, and each
# call of one must check the API level first (__builtin_available), or the build stops.
add_compile_options(-D__ANDROID_UNAVAILABLE_SYMBOLS_ARE_WEAK__ -Werror=unguarded-availability)

# Debug probe for the app's seccomp policy: which syscalls it lets through.
add_library(seccompprobe SHARED seccomp_probe.c)
target_compile_options(seccompprobe PRIVATE -Wall -Wextra -Werror)

# The process spawner.
add_library(spawner SHARED spawner.c)
target_compile_options(spawner PRIVATE -Wall -Wextra -Werror)

# The device check's KGSL chip id probe.
add_library(kgslprobe SHARED kgsl_probe.c)
target_compile_options(kgslprobe PRIVATE -Wall -Wextra -Werror)

# The device check's Mali GPU id probe (Arm's kbase).
add_library(maliprobe SHARED mali_probe.c)
target_compile_options(maliprobe PRIVATE -Wall -Wextra -Werror)

# The device check's probe of the phone's own Vulkan driver (the system-driver mode), for GPUs that
# Turnip and PanVK do not drive; it loads Android's libvulkan.so at run time.
add_library(systemdriverprobe SHARED system_driver_probe.c)
target_compile_options(systemdriverprobe PRIVATE -Wall -Wextra -Werror)
target_link_libraries(systemdriverprobe dl)

# The version of the phone's own Vulkan driver, for Turnip's UBWC flag hint on an Adreno 740
# (UbwcFlagHint.kt).
add_library(vulkandriverprobe SHARED vulkan_driver_probe.c)
target_compile_options(vulkandriverprobe PRIVATE -Wall -Wextra -Werror)
target_link_libraries(vulkandriverprobe dl)

# The Game view: the copy of the X screen (frame_copy.c, frame_layer.cpp), the game's direct present (present_server.cpp)
# with its proof of a buffer's linear layout (buffer_layout.cpp), and the app's clock, the virtual display's vertical
# blank (frame_clock.c); the rules of the clock and of the direct present's newest frame (frame_pacing.c); Detailed logging's pointer split (pointer_split.c) and the frame split (frame_split.c). Host programs check
# frame_pacing.c, pointer_split.c and the copy's layer (app/build.gradle.kts).
add_library(framecopy SHARED frame_copy.c frame_layer.cpp present_server.cpp buffer_layout.cpp sync_file_status.c frame_pacing.c frame_clock.c pointer_split.c frame_split.c)
target_compile_options(framecopy PRIVATE -Wall -Wextra -Werror -O3)
target_link_libraries(framecopy android nativewindow log)

# The gamepad file's seqlock fence (input/Gamepad.kt).
add_library(inputfence SHARED input_fence.c)
target_compile_options(inputfence PRIVATE -Wall -Wextra -Werror)

# The game's sound (GameAudio.kt): the ring that the game's Wine writes through ALSA (the runtime's
# pd2-audio/pcm_pd2.c, which shares pd2_audio_ring.h), resampled to the phone's rate and played on a
# low-latency AAudio stream. A host program checks the ring and the resampler (app/build.gradle.kts).
add_library(gameaudio SHARED game_audio.c game_audio_resampler.c)
target_include_directories(gameaudio PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../../../runtime/pd2-audio)
target_compile_options(gameaudio PRIVATE -Wall -Wextra -Werror -O3)
target_link_libraries(gameaudio aaudio log m)
