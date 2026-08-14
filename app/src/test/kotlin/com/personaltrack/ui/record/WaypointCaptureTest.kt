package com.personaltrack.ui.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointCaptureTest {
    @Test
    fun `photo relative path is nested under photos and named after the uuid`() {
        val uuid = "abc-123"
        assertEquals("photos/abc-123.jpg", WaypointCapture.photoRelativePathFor(uuid))
    }

    @Test
    fun `photo relative path never escapes the photos directory`() {
        val path = WaypointCapture.photoRelativePathFor("whatever")
        assertTrue(path.startsWith("photos/"))
        assertTrue(path.endsWith(".jpg"))
    }

    @Test
    fun `video relative path is nested under videos and named after the uuid`() {
        val uuid = "abc-123"
        assertEquals("videos/abc-123.mp4", WaypointCapture.videoRelativePathFor(uuid))
    }

    @Test
    fun `video relative path never escapes the videos directory`() {
        val path = WaypointCapture.videoRelativePathFor("whatever")
        assertTrue(path.startsWith("videos/"))
        assertTrue(path.endsWith(".mp4"))
    }
}
