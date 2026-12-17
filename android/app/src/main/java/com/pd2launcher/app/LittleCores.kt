package com.pd2launcher.app

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The CPUs of the slowest cluster: those whose highest frequency is the lowest of the device's
 * (`cpufreq/cpuinfo_max_freq`). Helper programs that stream frames through memory (Xvfb) run
 * there, off the big cores whose shared cache the game's main thread depends on.
 * None on a device with one cluster or unreadable frequencies.
 */
object LittleCores {
    /** [maxFrequencies]: CPU number to its highest frequency. */
    fun of(maxFrequencies: Map<Int, Long>): List<Int> {
        val lowest = maxFrequencies.values.minOrNull() ?: return emptyList()
        if (maxFrequencies.values.all { it == lowest }) return emptyList()
        return maxFrequencies.filterValues { it == lowest }.keys.sorted()
    }

    /**
     * The CPUs outside the slowest cluster ([of]): on a phone with a big cluster (and a prime
     * core), those. Empty where [of] is (one cluster, or unreadable frequencies).
     */
    fun others(maxFrequencies: Map<Int, Long>): List<Int> {
        val little = of(maxFrequencies)
        return if (little.isEmpty()) emptyList() else maxFrequencies.keys.filter { it !in little }.sorted()
    }

    /** `taskset`'s hexadecimal mask for [cpus], or null for none. */
    fun mask(cpus: List<Int>): String? =
        if (cpus.isEmpty() || cpus.any { it !in 0..62 }) null
        else cpus.fold(0L) { mask, cpu -> mask or (1L shl cpu) }.toString(16)

    /** This device's little cores. */
    fun ofDevice(): List<Int> = of(deviceFrequencies())

    /** This device's CPUs outside the little cores ([others]). */
    fun othersOfDevice(): List<Int> = others(deviceFrequencies())

    /** Android's taskset, which the app may run on its own processes. */
    const val TASKSET = "/system/bin/taskset"

    /** Each CPU's highest frequency; empty when one of them cannot be read. */
    private fun deviceFrequencies(): Map<Int, Long> {
        val cpus = File("/sys/devices/system/cpu").listFiles().orEmpty()
            .mapNotNull { Regex("cpu([0-9]+)").matchEntire(it.name)?.groupValues?.get(1)?.toInt() }
        return cpus.associateWith { cpu ->
            try {
                File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            } catch (_: Exception) {
                return emptyMap()
            }
        }
    }
}

/**
 * Programs started through taskset on a set of CPUs. The engine runs on the CPUs outside the
 * little cores ([LittleCores.others]), so that the wineserver, Game.exe and every other program
 * the engine starts inherit them; Xvfb runs on the little cores. The game's main thread hands its
 * work to its other threads one item at a time, each a wineserver round trip and a wake-up of
 * another thread; with all of them on the fast cores a game entry's loading phase took 576 ms
 * instead of 637 ms on a phone with an SM6115 chip (5 entries each, 2026-11-13), with the same
 * frame rate in town.
 *
 * Some firmware refuses taskset's own `sched_setaffinity` (issue #13, a Xiaomi POCO on HyperOS 3:
 * "taskset: failed to set pid ...'s affinity: Operation not permitted", status 1), and the
 * program never runs. `taskset <mask> true` finds that once for each mask and app process
 * ([accepts]); a program then starts without taskset. A program that ends early through an
 * accepted taskset failed on its own, and is not started again without it.
 */
object Taskset {
    private val checked = ConcurrentHashMap<String, Boolean>()
    /** The longest wait for one check. */
    private const val CHECK_MS = 2_000L

    /**
     * [command] (its program first) through taskset with [mask], or [command] as it is when there
     * is no mask or taskset with it was refused.
     */
    fun command(mask: String?, accepted: Boolean, command: List<String>): Pair<String, List<String>> =
        if (mask != null && accepted) LittleCores.TASKSET to listOf("taskset", mask) + command
        else command.first() to command

    /** Whether taskset with [mask] runs a program here: [check] runs once per mask and app process. */
    fun accepts(mask: String, check: (String) -> Boolean): Boolean = checked.getOrPut(mask) { check(mask) }

    /**
     * Whether `taskset <mask> true` ends with status 0 within [CHECK_MS]; [log] gets why not.
     * [refusedForTest] (debug builds' switch, [SessionPaths.tasksetFailsForTest]) refuses it, as
     * on that firmware.
     */
    fun runs(mask: String, refusedForTest: Boolean, log: (String) -> Unit): Boolean {
        if (refusedForTest) {
            log("taskset check: refused by the debug switch")
            return false
        }
        return try {
            val check = ProcessBuilder(LittleCores.TASKSET, mask, "/system/bin/true").redirectErrorStream(true).start()
            val ended = check.waitFor(CHECK_MS, TimeUnit.MILLISECONDS)
            if (!ended) check.destroyForcibly()
            val output = check.inputStream.bufferedReader().readText().trim()
            (ended && check.exitValue() == 0).also { ok ->
                if (!ok) log("taskset check ($mask): ${if (ended) "status ${check.exitValue()}" else "no end in $CHECK_MS ms"}${if (output.isEmpty()) "" else ": $output"}")
            }
        } catch (error: IOException) {
            log("taskset check ($mask): $error")
            false
        }
    }
}

/** A process ended before it was ready ([GameEnvironment.start]). */
class EndedEarly(message: String) : IOException(message)
