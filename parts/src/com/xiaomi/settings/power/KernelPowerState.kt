// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.power

import java.io.File
import java.io.IOException

internal data class CpuLimits(val minKHz: Long, val maxKHz: Long)

internal data class KernelPowerState(val clusters: List<CpuLimits?>, val topAppClamp: Double?) {
    // The profiles share these nodes with thermal policy and temporary system boosts.
    // Compare the entire configured signature, including defaults released by other profiles.
    fun matches(profile: PowerProfile): Boolean? {
        if (clusters.size != 3 || clusters.any { it == null } || topAppClamp == null) return null
        val minimums = if (profile == PowerProfile.PERFORMANCE) performanceMin else standardMin
        val maximums = if (profile == PowerProfile.ECO) ecoMax else standardMax
        val clamp = if (profile == PowerProfile.PERFORMANCE) 40.0 else 0.0
        return topAppClamp == clamp && clusters.indices.all { i ->
            clusters[i]?.let { it.minKHz == minimums[i] && it.maxKHz == maximums[i] } == true
        }
    }

    companion object {
        private val standardMin = listOf(339_000L, 622_000L, 798_000L)
        private val standardMax = listOf(2_400_000L, 3_300_000L, 3_730_000L)
        private val performanceMin = listOf(600_000L, 900_000L, 1_000_000L)
        private val ecoMax = listOf(2_000_000L, 2_500_000L, 2_900_000L)

        fun read(readClamp: () -> String? = { ClampReadback.read() },
                 readNode: (String) -> String? = ::readFile): KernelPowerState {
            val clusters = listOf(0, 4, 7).map { policy ->
                val path = "/sys/devices/system/cpu/cpufreq/policy$policy"
                val min = readNode("$path/scaling_min_freq")?.trim()?.toLongOrNull()
                val max = readNode("$path/scaling_max_freq")?.trim()?.toLongOrNull()
                if (min != null && max != null && min > 0 && max >= min) CpuLimits(min, max) else null
            }
            val raw = readClamp()?.trim()
            val clamp = if (raw == "max") 100.0 else raw?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
            return KernelPowerState(clusters, clamp)
        }

        private fun readFile(path: String): String? = try {
            File(path).bufferedReader().use { it.readLine() }
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
    }
}
