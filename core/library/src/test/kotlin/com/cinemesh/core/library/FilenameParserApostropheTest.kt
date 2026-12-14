package com.cinemesh.core.library

import kotlin.test.Test
import kotlin.test.assertEquals

class FilenameParserApostropheTest {
    @Test
    fun `a typographic apostrophe becomes a plain one`() {
        assertEquals("I'm Still Standing by the Harbour", FilenameParser.parse("I’m Still Standing by the Harbour").title)
    }

    @Test
    fun `a straight apostrophe stays in the title`() {
        assertEquals("Ocean's Eleven", FilenameParser.parse("Ocean's.Eleven.2001.1080p.mkv").title)
    }
}
