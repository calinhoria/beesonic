package com.beesonic.client.ui

fun fmtMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = s % 3600 / 60; val x = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, x) else "%d:%02d".format(m, x)
}

fun fmtLong(sec: Int): String {
    val h = sec / 3600; val m = sec % 3600 / 60
    return if (h > 0) "$h hr $m min" else "$m min"
}
