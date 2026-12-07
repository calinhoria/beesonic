package com.tvdlna.app.cast

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * The Java calls NewPipeExtractor makes that older Android versions lack. The patched jar in localrepo calls this class
 * by this exact name (see newpipe-patch), which is why it keeps tv-dlna's package.
 */
object Compat {
    @JvmStatic
    fun decode(value: String, charset: Charset): String = URLDecoder.decode(value, charset.name())

    @JvmStatic
    fun encode(value: String, charset: Charset): String = URLEncoder.encode(value, charset.name())
}
