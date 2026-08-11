package com.personaltrack.ui.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointPhotoTest {
    @Test
    fun `relative path is nested under photos and named after the uuid`() {
        val uuid = "abc-123"
        assertEquals("photos/abc-123.jpg", WaypointPhoto.relativePathFor(uuid))
    }

    @Test
    fun `relative path never escapes the photos directory`() {
        val path = WaypointPhoto.relativePathFor("whatever")
        assertTrue(path.startsWith("photos/"))
        assertTrue(path.endsWith(".jpg"))
    }
}
