package com.audiomaster.studio.domain.editor

import com.audiomaster.studio.domain.model.AudioClip
import com.audiomaster.studio.domain.model.FadeCurve
import com.audiomaster.studio.domain.model.MasterDspChainState
import com.audiomaster.studio.domain.model.TimeSelection
import com.audiomaster.studio.domain.model.TimelineState
import java.util.UUID

/**
 * Pure non-destructive Edit Decision List (EDL) manipulation engine.
 * Every edit operates strictly on frame offsets and clip metadata without mutating source PCM WAV files.
 */
object TimelineEngine {

    private const val MIN_CLIP_FRAMES = 480L // 10 ms at 48 kHz

    fun splitAtFrame(state: TimelineState, frame: Long): TimelineState {
        val result = mutableListOf<AudioClip>()
        var didSplit = false
        var newSelectedId = state.selectedClipId

        for (clip in state.clips) {
            if (frame > clip.timelineStartFrame + MIN_CLIP_FRAMES &&
                frame < clip.timelineEndFrame - MIN_CLIP_FRAMES
            ) {
                val leftLen = frame - clip.timelineStartFrame
                val rightLen = clip.frameCount - leftLen
                val leftClip = clip.copy(
                    frameCount = leftLen,
                    fadeInFrames = clip.fadeInFrames.coerceAtMost(leftLen),
                    fadeOutFrames = 0L
                )
                val rightClip = clip.copy(
                    id = UUID.randomUUID().toString(),
                    sourceStartFrame = clip.sourceStartFrame + leftLen,
                    frameCount = rightLen,
                    timelineStartFrame = frame,
                    fadeInFrames = 0L,
                    fadeOutFrames = clip.fadeOutFrames.coerceAtMost(rightLen)
                )
                result.add(leftClip)
                result.add(rightClip)
                newSelectedId = rightClip.id
                didSplit = true
            } else {
                result.add(clip)
            }
        }
        return if (didSplit) {
            state.copy(clips = result.sortedBy { it.timelineStartFrame }, selectedClipId = newSelectedId)
        } else {
            state
        }
    }

    fun trimClip(
        state: TimelineState,
        clipId: String,
        newStartDeltaFrames: Long = 0L,
        newEndDeltaFrames: Long = 0L
    ): TimelineState {
        val updated = state.clips.map { clip ->
            if (clip.id != clipId) {
                clip
            } else {
                val maxTrimStart = (clip.frameCount - MIN_CLIP_FRAMES).coerceAtLeast(0L)
                val safeStartDelta = newStartDeltaFrames.coerceIn(-clip.sourceStartFrame, maxTrimStart)
                val afterStartFrames = clip.frameCount - safeStartDelta
                val safeEndDelta = newEndDeltaFrames.coerceIn(-(afterStartFrames - MIN_CLIP_FRAMES), Long.MAX_VALUE / 4)
                val finalFrames = (afterStartFrames + safeEndDelta).coerceAtLeast(MIN_CLIP_FRAMES)
                clip.copy(
                    sourceStartFrame = (clip.sourceStartFrame + safeStartDelta).coerceAtLeast(0L),
                    timelineStartFrame = (clip.timelineStartFrame + safeStartDelta).coerceAtLeast(0L),
                    frameCount = finalFrames,
                    fadeInFrames = clip.fadeInFrames.coerceAtMost(finalFrames / 2),
                    fadeOutFrames = clip.fadeOutFrames.coerceAtMost(finalFrames / 2)
                )
            }
        }
        return state.copy(clips = updated.sortedBy { it.timelineStartFrame })
    }

    /**
     * Trim timeline to keep ONLY the active [TimeSelection], rippling to timeline frame 0.
     */
    fun trimToSelection(state: TimelineState, selection: TimeSelection): TimelineState {
        if (!selection.isValid) return state
        val kept = extractClipsInRange(state.clips, selection.startFrame, selection.endFrame)
            .map { it.copy(timelineStartFrame = (it.timelineStartFrame - selection.startFrame).coerceAtLeast(0L)) }
        if (kept.isEmpty()) return state
        return state.copy(
            clips = kept.sortedBy { it.timelineStartFrame },
            selectedClipId = kept.first().id,
            selection = null
        )
    }

    fun copySelection(state: TimelineState, selection: TimeSelection): List<AudioClip> {
        if (!selection.isValid) return emptyList()
        return extractClipsInRange(state.clips, selection.startFrame, selection.endFrame).map {
            it.copy(
                id = UUID.randomUUID().toString(),
                timelineStartFrame = it.timelineStartFrame - selection.startFrame
            )
        }
    }

    /**
     * Ripple-delete (cut) the time range [selection.startFrame, selection.endFrame), closing the gap.
     */
    fun deleteSelection(state: TimelineState, selection: TimeSelection): TimelineState {
        if (!selection.isValid) return state
        val cutStart = selection.startFrame
        val cutEnd = selection.endFrame
        val cutLen = cutEnd - cutStart

        val result = mutableListOf<AudioClip>()
        for (clip in state.clips) {
            when {
                clip.timelineEndFrame <= cutStart -> {
                    result.add(clip)
                }
                clip.timelineStartFrame >= cutEnd -> {
                    result.add(clip.copy(timelineStartFrame = clip.timelineStartFrame - cutLen))
                }
                else -> {
                    // Left surviving slice
                    if (clip.timelineStartFrame < cutStart) {
                        val leftLen = cutStart - clip.timelineStartFrame
                        if (leftLen >= MIN_CLIP_FRAMES) {
                            result.add(
                                clip.copy(
                                    frameCount = leftLen,
                                    fadeInFrames = clip.fadeInFrames.coerceAtMost(leftLen),
                                    fadeOutFrames = 0L
                                )
                            )
                        }
                    }
                    // Right surviving slice shifted left by cutLen
                    if (clip.timelineEndFrame > cutEnd) {
                        val rightOffset = cutEnd - clip.timelineStartFrame
                        val rightLen = clip.timelineEndFrame - cutEnd
                        if (rightLen >= MIN_CLIP_FRAMES) {
                            result.add(
                                clip.copy(
                                    id = UUID.randomUUID().toString(),
                                    sourceStartFrame = clip.sourceStartFrame + rightOffset,
                                    frameCount = rightLen,
                                    timelineStartFrame = cutStart,
                                    fadeInFrames = 0L,
                                    fadeOutFrames = clip.fadeOutFrames.coerceAtMost(rightLen)
                                )
                            )
                        }
                    }
                }
            }
        }
        return state.copy(
            clips = result.sortedBy { it.timelineStartFrame },
            selectedClipId = result.firstOrNull()?.id,
            selection = null
        )
    }

    /**
     * Insert-paste clipboard clips at `insertFrame`, shifting downstream audio right.
     */
    fun pasteAtFrame(state: TimelineState, clipboard: List<AudioClip>, insertFrame: Long): TimelineState {
        if (clipboard.isEmpty()) return state
        val pasteLen = clipboard.maxOfOrNull { it.timelineEndFrame } ?: return state
        val safeInsert = insertFrame.coerceIn(0L, state.totalFrames)

        // Split existing clip at insertFrame if needed
        val preSplit = splitAtFrame(state, safeInsert)
        val shifted = preSplit.clips.map { clip ->
            if (clip.timelineStartFrame >= safeInsert) {
                clip.copy(timelineStartFrame = clip.timelineStartFrame + pasteLen)
            } else {
                clip
            }
        }
        val pasted = clipboard.map { clip ->
            clip.copy(
                id = UUID.randomUUID().toString(),
                timelineStartFrame = clip.timelineStartFrame + safeInsert
            )
        }
        return preSplit.copy(
            clips = (shifted + pasted).sortedBy { it.timelineStartFrame },
            selectedClipId = pasted.first().id
        )
    }

    fun updateClipGain(state: TimelineState, clipId: String, gainDb: Float): TimelineState {
        val clamped = gainDb.coerceIn(-24f, 24f)
        return state.copy(
            clips = state.clips.map { if (it.id == clipId) it.copy(gainDb = clamped) else it }
        )
    }

    fun updateClipFades(
        state: TimelineState,
        clipId: String,
        fadeInFrames: Long,
        fadeInCurve: FadeCurve,
        fadeOutFrames: Long,
        fadeOutCurve: FadeCurve
    ): TimelineState {
        return state.copy(
            clips = state.clips.map { clip ->
                if (clip.id != clipId) {
                    clip
                } else {
                    val maxFade = (clip.frameCount / 2).coerceAtLeast(0L)
                    clip.copy(
                        fadeInFrames = fadeInFrames.coerceIn(0L, maxFade),
                        fadeInCurve = fadeInCurve,
                        fadeOutFrames = fadeOutFrames.coerceIn(0L, maxFade),
                        fadeOutCurve = fadeOutCurve
                    )
                }
            }
        )
    }

    private fun extractClipsInRange(clips: List<AudioClip>, startFrame: Long, endFrame: Long): List<AudioClip> {
        val out = mutableListOf<AudioClip>()
        for (clip in clips) {
            val overlapStart = maxOf(clip.timelineStartFrame, startFrame)
            val overlapEnd = minOf(clip.timelineEndFrame, endFrame)
            val len = overlapEnd - overlapStart
            if (len >= MIN_CLIP_FRAMES) {
                val localOffset = overlapStart - clip.timelineStartFrame
                out.add(
                    clip.copy(
                        id = UUID.randomUUID().toString(),
                        sourceStartFrame = clip.sourceStartFrame + localOffset,
                        frameCount = len,
                        timelineStartFrame = overlapStart,
                        fadeInFrames = if (localOffset == 0L) clip.fadeInFrames.coerceAtMost(len) else 0L,
                        fadeOutFrames = if (overlapEnd == clip.timelineEndFrame) clip.fadeOutFrames.coerceAtMost(len) else 0L
                    )
                )
            }
        }
        return out
    }
}

data class StudioSnapshot(
    val actionLabel: String,
    val timeline: TimelineState,
    val dspChain: MasterDspChainState,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Full bounded Undo/Redo stack storing complete non-destructive Timeline + DSP snapshots.
 */
class EditHistoryManager(private val maxHistory: Int = 64) {
    private val history = ArrayDeque<StudioSnapshot>()
    private var cursor = -1

    val canUndo: Boolean get() = cursor > 0
    val canRedo: Boolean get() = cursor in 0 until (history.size - 1)
    val current: StudioSnapshot? get() = history.getOrNull(cursor)
    val entries: List<StudioSnapshot> get() = history.toList()
    val currentIndex: Int get() = cursor

    fun reset(initial: StudioSnapshot) {
        history.clear()
        history.addLast(initial)
        cursor = 0
    }

    fun restore(snapshots: List<StudioSnapshot>, activeIndex: Int) {
        history.clear()
        snapshots.takeLast(maxHistory).forEach { history.addLast(it) }
        cursor = activeIndex.coerceIn(-1, history.size - 1)
    }

    fun push(snapshot: StudioSnapshot) {
        // Drop redo tail when branching from an earlier state
        while (history.size - 1 > cursor) {
            history.removeLast()
        }
        history.addLast(snapshot)
        if (history.size > maxHistory) {
            history.removeFirst()
        }
        cursor = history.size - 1
    }

    fun undo(): StudioSnapshot? {
        if (!canUndo) return null
        cursor--
        return history[cursor]
    }

    fun redo(): StudioSnapshot? {
        if (!canRedo) return null
        cursor++
        return history[cursor]
    }
}
