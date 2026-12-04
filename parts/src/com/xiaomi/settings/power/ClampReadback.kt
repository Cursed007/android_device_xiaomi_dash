// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.power

import android.os.SystemClock
import android.os.SystemProperties
import java.util.UUID

internal object ClampReadback {
    private const val REQUEST = "sys.dash.power_probe.request"
    private const val REPLY = "sys.dash.power_probe.reply"

    // Called on the profile worker only. Each observation needs its own response.
    fun read(
        request: (String) -> Unit = { SystemProperties.set(REQUEST, it) },
        reply: () -> String = { SystemProperties.get(REPLY) },
        sleep: (Long) -> Unit = SystemClock::sleep,
    ): String? {
        val token = UUID.randomUUID().toString().replace("-", "")
        return try {
            request(token)
            repeat(16) { attempt ->
                val value = reply()
                if (value.startsWith("$token ")) return value.substringAfter(' ')
                if (attempt < 15) sleep(25L)
            }
            null
        } catch (e: RuntimeException) {
            null
        }
    }
}
