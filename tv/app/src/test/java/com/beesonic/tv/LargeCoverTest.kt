package com.beesonic.tv

import com.beesonic.tv.ui.largeCover
import org.junit.Assert.assertEquals
import org.junit.Test

class LargeCoverTest {
    @Test fun asksForTheLargeOne() {
        assertEquals("http://s/rest/getCoverArt?id=tr_1&size=1024&u=a", largeCover("http://s/rest/getCoverArt?id=tr_1&size=360&u=a"))
        assertEquals("https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg", largeCover("https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg?sqp=x"))
        assertEquals("https://lh3.googleusercontent.com/x=w1024-h1024-l90", largeCover("https://lh3.googleusercontent.com/x=w120-h120-l90"))
        assertEquals("http://radio/logo.png", largeCover("http://radio/logo.png"))
    }
}
