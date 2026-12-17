package com.pd2launcher.app

/**
 * The steps of a stop, in their order. Each step runs even if a step before it threw: a failed
 * step must not leave a process running or a reference held. After the last step, the first
 * failure is thrown again, with the later ones as suppressed exceptions, so the failure stays as
 * visible as it was without the other steps.
 */
object StopSteps {
    fun run(vararg steps: () -> Unit) {
        var failure: Throwable? = null
        for (step in steps) {
            try {
                step()
            } catch (error: Throwable) {
                val first = failure
                if (first == null) failure = error else if (error !== first) first.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }
}
