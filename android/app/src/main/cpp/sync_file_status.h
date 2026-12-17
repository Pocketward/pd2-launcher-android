#pragma once

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// The kernel status of a sync_file descriptor: positive on success, zero while pending,
// negative on a fence or descriptor error. The caller keeps the descriptor.
int sync_file_status(int fd);

// Latest signal timestamp in a compositor present fence, zero while pending, negative if no
// timestamp can be established (including an errored fence). The caller keeps the descriptor.
int64_t sync_file_timestamp(int fd);

#ifdef __cplusplus
}
#endif
