// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.charging

internal data class SmartState(
    val enabled: Boolean,
    val wired: Boolean,
    val interactive: Boolean,
    val owner: Boolean,
    val unlocked: Boolean,
    val audioIdle: Boolean,
    val level: Int,
) {
    val eligible get() = enabled && wired && interactive && owner && unlocked && audioIdle && level in 40..90
    fun shouldLimit(game: () -> Boolean) = eligible && game()
}
