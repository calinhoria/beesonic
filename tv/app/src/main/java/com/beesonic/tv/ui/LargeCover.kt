package com.beesonic.tv.ui

private val serverSize = Regex("([?&]size=)\\d+")
private val youtubeThumb = Regex("(i\\d?\\.ytimg\\.com/vi(?:_webp)?/[A-Za-z0-9_-]{11}/)[a-z0-9]+(\\.(?:jpg|webp)).*")
private val googleSize = Regex("=w\\d+-h\\d+")

/**
 * The address of the same cover large enough for a whole TV screen. The lists ask for small ones; the server cuts up
 * to 1024 px, and YouTube has a 1280 x 720 thumbnail of most videos.
 */
fun largeCover(url: String): String = when {
    "getCoverArt" in url -> serverSize.replace(url, "$11024")
    youtubeThumb.containsMatchIn(url) -> youtubeThumb.replace(url, "$1maxresdefault$2")
    "googleusercontent.com" in url || "ggpht.com" in url -> googleSize.replace(url, "=w1024-h1024")
    else -> url
}
