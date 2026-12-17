/* The swapchain's present queue, with its count of the images that wait for the app's clock
 * (pc_clock_holds). pd2hybris_icd.c includes it once, after put_image and dp_present. The host test
 * app/src/test/cpp/hybris_clock_test.c includes it too, with a small swapchain of its own and stubs
 * of the GPU, the X server and the app, and runs it with real threads on a real page and futex. */

/* Under [lock]: the present thread's next job. One image more waits for the app's clock. */
static void present_queued(struct swapchain *sc, struct job job)
{
    sc->q[(sc->qhead + sc->qn) % MAX_IMAGES] = job;
    sc->qn++;
    sc->clock_waiting++;
    sc->img[job.index].state = IMG_QUEUED;
    sc->img[job.index].submitted = true;
}

/* An image whose present is done, in *index (VK_SUCCESS), VK_NOT_READY at [timeout] 0, or
 * VK_TIMEOUT; the present thread frees them in order. */
static VkResult acquire_image(struct swapchain *sc, uint64_t timeout, uint32_t *index)
{
    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    int forever = timeout == UINT64_MAX || timeout / 1000000000ULL > 86400;
    if (!forever) {
        deadline.tv_sec += (time_t)(timeout / 1000000000ULL);
        deadline.tv_nsec += (long)(timeout % 1000000000ULL);
        deadline.tv_sec += deadline.tv_nsec / 1000000000L;
        deadline.tv_nsec %= 1000000000L;
    }
    pthread_mutex_lock(&sc->lock);
    for (;;) {
        if (sc->error != VK_SUCCESS) {
            VkResult error = sc->error;
            pthread_mutex_unlock(&sc->lock);
            return error;
        }
        /* At most one presented image waits for the app's clock (present_counter.h). */
        int held = pc_clock_holds(sc->clock_waiting, timeout);
        for (uint32_t k = 0; !held && k < sc->count; k++) {
            uint32_t i = (sc->next + k) % sc->count;
            if (sc->img[i].state != IMG_FREE)
                continue;
            sc->img[i].state = IMG_ACQUIRED;
            sc->next = (i + 1) % sc->count;
            pthread_mutex_unlock(&sc->lock);
            *index = i;
            return VK_SUCCESS;
        }
        if (timeout == 0) {
            pthread_mutex_unlock(&sc->lock);
            return VK_NOT_READY;
        }
        int r = forever ? pthread_cond_wait(&sc->cond, &sc->lock)
                        : pthread_cond_timedwait(&sc->cond, &sc->lock, &deadline);
        if (r == ETIMEDOUT) {
            pthread_mutex_unlock(&sc->lock);
            return VK_TIMEOUT;
        }
    }
}

/* A failed GPU or X operation stops further submissions on this swapchain and
 * wakes both acquire and direct-display waiters. Called with the lock held. */
static void present_failed_locked(struct swapchain *sc, VkResult error)
{
    if (sc->error == VK_SUCCESS)
        sc->error = error;
    dp_retire_locked(sc);
    pthread_cond_broadcast(&sc->cond);
}

/* Once the worker has stopped, a failed wait may still leave an accepted submission
 * using both its source image and the imported display buffer. */
static void drain_present(struct swapchain *sc)
{
    for (uint32_t i = 0; i < sc->count; i++) {
        struct img *im = &sc->img[i];
        while (im->submitted) {
            VkResult status = sc->d->GetFenceStatus(sc->d->h, im->fence);
            if (status == VK_SUCCESS || status == VK_ERROR_DEVICE_LOST)
                im->submitted = false;
            else {
                const struct timespec delay = { 0, 1000000L };
                nanosleep(&delay, NULL);
            }
        }
    }
}

/* The present's image has passed the app's clock: an acquire that waits for that goes on. */
static VkResult clock_passed(struct swapchain *sc, VkResult result)
{
    pthread_mutex_lock(&sc->lock);
    sc->clock_waiting--;
    if (result != VK_SUCCESS)
        present_failed_locked(sc, result);
    result = sc->error;
    pthread_cond_broadcast(&sc->cond);
    pthread_mutex_unlock(&sc->lock);
    return result;
}

/* One present on the present thread: the GPU's copy or blit, the app's clock, then the frame to
 * the app (the direct present) or onto the X screen. */
static VkResult present_one(struct swapchain *sc, const struct job *j)
{
    struct dev *d = sc->d;
    struct img *im = &sc->img[j->index];
    VkResult r = d->WaitForFences(d->h, 1, &im->fence, VK_TRUE, UINT64_MAX);
    if (r == VK_SUCCESS || r == VK_ERROR_DEVICE_LOST)
        im->submitted = false;
    if (r == VK_SUCCESS)
        r = d->ResetFences(d->h, 1, &im->fence);
    if (r == VK_SUCCESS && j->buffer < 0 && !sc->coherent) {
        VkMappedMemoryRange mr = { .sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE, .memory = im->bufmem,
                                   .size = VK_WHOLE_SIZE };
        r = d->InvalidateMappedMemoryRanges(d->h, 1, &mr);
    }
    if (r == VK_SUCCESS)
        pc_present_clock(&sc->clock);
    r = clock_passed(sc, r);
    if (r != VK_SUCCESS)
        return r;
    if (j->buffer >= 0) {
        /* A retired socket drops this completed frame. Its successor renders to X. */
        if (!dp_present(sc, j->buffer, j->mode))
            return VK_SUCCESS;
        sc->direct_presents++;
    } else {
        r = put_image(sc, im);
        if (r != VK_SUCCESS)
            return r;
    }
    pc_present_counted();
    sc->presents++;
    /* The driver loads more of its libraries with its first pipelines: the fault watch's table again. */
    if (sc->presents == 1 || sc->presents == 120 || sc->presents == 1200)
        fault_watch_refresh();
    if (sc->presents == 1 || sc->presents == 1200)
        LOGD("presents %" PRIu64 ", %" PRIu64 " of them direct", sc->presents, sc->direct_presents);
    return VK_SUCCESS;
}

static void *present_thread(void *arg)
{
    struct swapchain *sc = arg;
    pthread_setname_np(pthread_self(), "pd2hybris-present");
    pthread_mutex_lock(&sc->lock);
    for (;;) {
        while (!sc->qn && !sc->stop)
            pthread_cond_wait(&sc->cond, &sc->lock);
        if (!sc->qn)
            break;
        struct job j = sc->q[sc->qhead];
        pthread_mutex_unlock(&sc->lock);
        VkResult r = present_one(sc, &j);
        pthread_mutex_lock(&sc->lock);
        sc->qhead = (sc->qhead + 1) % MAX_IMAGES;
        sc->qn--;
        if (r == VK_SUCCESS)
            sc->img[j.index].state = IMG_FREE;
        else
            present_failed_locked(sc, r);
        pthread_cond_broadcast(&sc->cond);
    }
    pthread_mutex_unlock(&sc->lock);
    return NULL;
}
