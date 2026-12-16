package com.xiaomi.settings.charging

fun main() {
    for (mask in 0..63) {
        for (level in -1..101) {
            val state = SmartState(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0,
                mask and 8 != 0, mask and 16 != 0, mask and 32 != 0, level)
            check(state.shouldLimit { true } == (mask == 63 && level in 40..90))
            check(!state.shouldLimit { false })
            if (mask != 63 || level !in 40..90) check(!state.shouldLimit { error("unnecessary app query") })
        }
    }
    println("PASS Smart charging gates across preference, power, screen, user, lock, calls, level and app")
}
