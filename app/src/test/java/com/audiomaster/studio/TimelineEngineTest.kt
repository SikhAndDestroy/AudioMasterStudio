package com.audiomaster.studio

import com.audiomaster.studio.domain.editor.EditHistoryManager
import com.audiomaster.studio.domain.editor.StudioSnapshot
import com.audiomaster.studio.domain.editor.TimelineEngine
import com.audiomaster.studio.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class TimelineEngineTest {

    private fun sampleTimeline(): TimelineState {
        val clip = AudioClip(
            id = "clip-1",
            sourcePath = "/data/take.wav",
            sourceStartFrame = 0L,
            frameCount = 48000L * 4, // 4 seconds @ 48 kHz
            timelineStartFrame = 0L
        )
        return TimelineState(sampleRate = 48000, clips = listOf(clip), selectedClipId = clip.id)
    }

    @Test
    fun splitAtFrameCreatesTwoContiguousNonDestructiveClips() {
        val initial = sampleTimeline()
        val split = TimelineEngine.splitAtFrame(initial, 48000L) // Split at 1.0s

        assertEquals(2, split.clips.size)
        assertEquals(0L, split.clips[0].timelineStartFrame)
        assertEquals(48000L, split.clips[0].frameCount)
        assertEquals(0L, split.clips[0].sourceStartFrame)

        assertEquals(48000L, split.clips[1].timelineStartFrame)
        assertEquals(48000L * 3, split.clips[1].frameCount)
        assertEquals(48000L, split.clips[1].sourceStartFrame)
        assertEquals(initial.totalFrames, split.totalFrames)
    }

    @Test
    fun trimToSelectionKeepsOnlySelectedRangeRippledToZero() {
        val initial = sampleTimeline()
        val trimmed = TimelineEngine.trimToSelection(initial, TimeSelection(48000L, 48000L * 3))

        assertEquals(1, trimmed.clips.size)
        assertEquals(0L, trimmed.clips[0].timelineStartFrame)
        assertEquals(48000L, trimmed.clips[0].sourceStartFrame)
        assertEquals(48000L * 2, trimmed.clips[0].frameCount)
        assertEquals(48000L * 2, trimmed.totalFrames)
    }

    @Test
    fun cutCopyPastePreservesNonDestructiveFrameCounts() {
        val initial = sampleTimeline()
        val sel = TimeSelection(48000L, 48000L * 2) // 1s middle slice

        val copied = TimelineEngine.copySelection(initial, sel)
        assertEquals(1, copied.size)
        assertEquals(48000L, copied[0].frameCount)

        val afterDelete = TimelineEngine.deleteSelection(initial, sel)
        assertEquals(48000L * 3, afterDelete.totalFrames)
        assertEquals(2, afterDelete.clips.size)

        val afterPaste = TimelineEngine.pasteAtFrame(afterDelete, copied, 48000L)
        assertEquals(48000L * 4, afterPaste.totalFrames)
    }

    @Test
    fun clipGainAndFadeCurvesClampSafely() {
        val initial = sampleTimeline()
        val gained = TimelineEngine.updateClipGain(initial, "clip-1", 40f)
        assertEquals(24f, gained.clips[0].gainDb, 0.001f)

        val faded = TimelineEngine.updateClipFades(
            state = gained,
            clipId = "clip-1",
            fadeInFrames = 24000L,
            fadeInCurve = FadeCurve.LOGARITHMIC,
            fadeOutFrames = 999999L, // Should clamp to half clip length
            fadeOutCurve = FadeCurve.LINEAR
        )
        assertEquals(24000L, faded.clips[0].fadeInFrames)
        assertEquals(FadeCurve.LOGARITHMIC, faded.clips[0].fadeInCurve)
        assertEquals(initial.clips[0].frameCount / 2, faded.clips[0].fadeOutFrames)
        assertEquals(FadeCurve.LINEAR, faded.clips[0].fadeOutCurve)
    }

    @Test
    fun editHistoryManagerSupportsUndoRedoAndBranching() {
        val history = EditHistoryManager()
        val t0 = sampleTimeline()
        val t1 = TimelineEngine.splitAtFrame(t0, 48000L)
        val t2 = TimelineEngine.updateClipGain(t1, t1.clips[0].id, -6f)

        history.reset(StudioSnapshot("Init", t0, MasterDspChainState()))
        history.push(StudioSnapshot("Split", t1, MasterDspChainState()))
        history.push(StudioSnapshot("Gain", t2, MasterDspChainState()))

        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        val undo1 = history.undo()
        assertEquals("Split", undo1?.actionLabel)
        assertTrue(history.canRedo)

        val undo2 = history.undo()
        assertEquals("Init", undo2?.actionLabel)
        assertFalse(history.canUndo)

        val redo1 = history.redo()
        assertEquals("Split", redo1?.actionLabel)

        // Branching from Split drops Gain
        history.push(StudioSnapshot("New Branch", t1, MasterDspChainState(abBypassActive = true)))
        assertFalse(history.canRedo)
        assertEquals("New Branch", history.current?.actionLabel)
    }
}
