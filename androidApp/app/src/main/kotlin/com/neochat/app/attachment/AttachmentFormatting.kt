package com.neochat.app.attachment

import java.util.Locale

/** 人类可读的字节数：`820 B` / `12.4 KB` / `1.2 MB`。小数一位，四舍五入交给 `Locale.ROOT` 自己算。 */
public fun formatByteSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB")
    var value = bytes.toDouble() / 1024.0
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit += 1
    }
    return String.format(Locale.ROOT, "%.1f %s", value, units[unit])
}
