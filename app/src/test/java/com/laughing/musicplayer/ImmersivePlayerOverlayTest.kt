package com.laughing.musicplayer

import com.laughing.musicplayer.core.model.LyricLine
import com.laughing.musicplayer.ui.components.resolveActiveLyricIndex
import com.laughing.musicplayer.ui.components.shouldAnimateVinylRotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImmersivePlayerOverlayTest {

    @Test
    fun `vinyl rotation honors playback lifecycle and reduced motion flags`() {
        assertTrue(
            shouldAnimateVinylRotation(
                isPlaying = true,
                isLifecycleResumed = true,
                reducedMotion = false,
                vinylMode = true
            )
        )
        assertFalse(
            shouldAnimateVinylRotation(
                isPlaying = false,
                isLifecycleResumed = true,
                reducedMotion = false,
                vinylMode = true
            )
        )
        assertFalse(
            shouldAnimateVinylRotation(
                isPlaying = true,
                isLifecycleResumed = false,
                reducedMotion = false,
                vinylMode = true
            )
        )
        assertFalse(
            shouldAnimateVinylRotation(
                isPlaying = true,
                isLifecycleResumed = true,
                reducedMotion = true,
                vinylMode = true
            )
        )
        assertFalse(
            shouldAnimateVinylRotation(
                isPlaying = true,
                isLifecycleResumed = true,
                reducedMotion = false,
                vinylMode = false
            )
        )
    }

    @Test
    fun `resolveActiveLyricIndex tracks playback timestamp accurately`() {
        val lines = listOf(
            LyricLine(timestampMs = 1_000L, text = "Câu 1"),
            LyricLine(timestampMs = 5_000L, text = "Câu 2"),
            LyricLine(timestampMs = 9_500L, text = "Câu 3")
        )
        assertEquals(-1, resolveActiveLyricIndex(emptyList(), 5_000L))
        assertEquals(-1, resolveActiveLyricIndex(lines, 500L))
        assertEquals(0, resolveActiveLyricIndex(lines, 1_000L))
        assertEquals(0, resolveActiveLyricIndex(lines, 4_999L))
        assertEquals(1, resolveActiveLyricIndex(lines, 5_000L))
        assertEquals(2, resolveActiveLyricIndex(lines, 12_000L))
    }
}
