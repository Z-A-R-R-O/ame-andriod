package com.opendroid.ai.core.voice

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Stage-by-stage monotonic voice pipeline latency report (milliseconds relative to turn start
 * and interval metrics). Never stores user speech transcripts or assistant response text.
 */
data class VoiceLatencySnapshot(
    val turnId: Long,
    val asrColdLoad: Boolean,
    val ttsColdLoad: Boolean,
    val wakeToMicMs: Long? = null,
    val micToFirstSpeechMs: Long? = null,
    val speechEndpointWaitMs: Long? = null,
    val asrInitMs: Long? = null,
    val asrDecodeMs: Long? = null,
    val promptBuildMs: Long? = null,
    val aiSubmitToFirstTokenMs: Long? = null,
    val aiSubmitToFirstClauseMs: Long? = null,
    val ttsInitMs: Long? = null,
    val clauseToFirstAudioMs: Long? = null,
    val clauseToPlaybackStartMs: Long? = null,
    val endOfSpeechToPlaybackStartMs: Long? = null,
    val playbackDurationMs: Long? = null,
    val underrunCount: Int = 0,
    val maxInterClauseGapMs: Long = 0L,
    val clauseCount: Int = 0
)

/**
 * Thread-safe monotonic tracer capturing all 14 stages of an end-to-end Ame voice turn.
 */
class VoicePipelineTracer(
    private val nanoClock: () -> Long = { SystemClock.elapsedRealtimeNanos() }
) {
    private val turnCounter = AtomicLong(0L)
    private val lock = Any()

    private var activeTurnId = 0L
    private var turnStartNs = 0L
    private var wakeDetectedNs = 0L
    private var micActivatedNs = 0L
    private var firstSpeechSampleNs = 0L
    private var speechEndpointNs = 0L
    private var asrInitStartNs = 0L
    private var asrInitDoneNs = 0L
    private var asrColdLoad = false
    private var finalTranscriptNs = 0L
    private var promptBuildStartNs = 0L
    private var aiSubmitNs = 0L
    private var firstAiTokenNs = 0L
    private var firstSpeakableClauseNs = 0L
    private var ttsInitStartNs = 0L
    private var ttsInitDoneNs = 0L
    private var ttsColdLoad = false
    private var firstGeneratedAudioNs = 0L
    private var audioTrackStartNs = 0L
    private var playbackCompletedNs = 0L
    private var lastAudioChunkEndNs = 0L
    private val underrunCount = AtomicInteger(0)
    private var maxInterClauseGapMs = 0L
    private var clauseCount = 0

    private val _latestSnapshot = MutableStateFlow<VoiceLatencySnapshot?>(null)
    val latestSnapshot: StateFlow<VoiceLatencySnapshot?> = _latestSnapshot.asStateFlow()

    fun beginTurn(fromWake: Boolean): Long = synchronized(lock) {
        val now = nanoClock()
        val id = turnCounter.incrementAndGet()
        activeTurnId = id
        turnStartNs = now
        wakeDetectedNs = if (fromWake) now else 0L
        micActivatedNs = 0L
        firstSpeechSampleNs = 0L
        speechEndpointNs = 0L
        asrInitStartNs = 0L
        asrInitDoneNs = 0L
        asrColdLoad = false
        finalTranscriptNs = 0L
        promptBuildStartNs = 0L
        aiSubmitNs = 0L
        firstAiTokenNs = 0L
        firstSpeakableClauseNs = 0L
        ttsInitStartNs = 0L
        ttsInitDoneNs = 0L
        ttsColdLoad = false
        firstGeneratedAudioNs = 0L
        audioTrackStartNs = 0L
        playbackCompletedNs = 0L
        lastAudioChunkEndNs = 0L
        underrunCount.set(0)
        maxInterClauseGapMs = 0L
        clauseCount = 0
        id
    }

    fun markMicActivated(turnId: Long = activeTurnId) = synchronized(lock) {
        if (turnId == activeTurnId && micActivatedNs == 0L) {
            micActivatedNs = nanoClock()
        }
    }

    fun markFirstSpeechSample(turnId: Long = activeTurnId) = synchronized(lock) {
        if (turnId == activeTurnId && firstSpeechSampleNs == 0L) {
            firstSpeechSampleNs = nanoClock()
        }
    }

    fun markSpeechEndpoint(turnId: Long = activeTurnId) = synchronized(lock) {
        if (turnId == activeTurnId && speechEndpointNs == 0L) {
            speechEndpointNs = nanoClock()
        }
    }

    fun markAsrInit(cold: Boolean, durationMs: Long, turnId: Long = activeTurnId) = synchronized(lock) {
        if (turnId != activeTurnId) return@synchronized
        val now = nanoClock()
        asrColdLoad = cold
        asrInitDoneNs = now
        asrInitStartNs = now - durationMs.coerceAtLeast(0L) * 1_000_000L
    }

    fun markFinalTranscript(turnId: Long = activeTurnId) = synchronized(lock) {
        if (turnId != activeTurnId) return@synchronized
        if (activeTurnId == 0L) beginTurn(fromWake = false)
        finalTranscriptNs = nanoClock()
        publishLocked()
    }

    fun markPromptBuildStart() = synchronized(lock) {
        if (promptBuildStartNs == 0L) {
            promptBuildStartNs = nanoClock()
        }
    }

    fun markAiRequestSubmitted(turnId: Long = activeTurnId) = synchronized(lock) {
        if (activeTurnId == 0L || (turnId != activeTurnId && finalTranscriptNs == 0L)) {
            beginTurn(fromWake = false)
        }
        aiSubmitNs = nanoClock()
        firstAiTokenNs = 0L
        firstSpeakableClauseNs = 0L
        ttsInitStartNs = 0L
        ttsInitDoneNs = 0L
        firstGeneratedAudioNs = 0L
        audioTrackStartNs = 0L
        playbackCompletedNs = 0L
        lastAudioChunkEndNs = 0L
        underrunCount.set(0)
        maxInterClauseGapMs = 0L
        clauseCount = 0
    }

    fun markFirstAiToken() = synchronized(lock) {
        if (firstAiTokenNs == 0L && aiSubmitNs > 0L) {
            firstAiTokenNs = nanoClock()
        }
    }

    fun markFirstSpeakableClause() = synchronized(lock) {
        if (firstSpeakableClauseNs == 0L) {
            firstSpeakableClauseNs = nanoClock()
        }
    }

    fun markClauseQueued() = synchronized(lock) {
        clauseCount += 1
    }

    fun markTtsInit(cold: Boolean, durationMs: Long) = synchronized(lock) {
        val now = nanoClock()
        ttsColdLoad = cold
        ttsInitDoneNs = now
        ttsInitStartNs = now - durationMs.coerceAtLeast(0L) * 1_000_000L
    }

    fun markFirstGeneratedAudio() = synchronized(lock) {
        if (firstGeneratedAudioNs == 0L) {
            firstGeneratedAudioNs = nanoClock()
        }
    }

    fun markAudioTrackStart() = synchronized(lock) {
        val now = nanoClock()
        if (audioTrackStartNs == 0L) {
            audioTrackStartNs = now
            publishLocked()
        }
    }

    fun recordInterClauseGapMs(gapMs: Long) = synchronized(lock) {
        if (gapMs > maxInterClauseGapMs) {
            maxInterClauseGapMs = gapMs
        }
    }

    fun markPlaybackCompleted(underruns: Int) = synchronized(lock) {
        playbackCompletedNs = nanoClock()
        underrunCount.set(underruns.coerceAtLeast(0))
        val snap = publishLocked()
        runCatching {
            Log.i(
                TAG,
                "VOICE_FLOW_TRACE turn=${snap.turnId} asrCold=${snap.asrColdLoad} ttsCold=${snap.ttsColdLoad} " +
                    "ai1stTokMs=${snap.aiSubmitToFirstTokenMs} ai1stClauseMs=${snap.aiSubmitToFirstClauseMs} " +
                    "ttsInitMs=${snap.ttsInitMs} clauseTo1stAudioMs=${snap.clauseToFirstAudioMs} " +
                    "clauseToPlayMs=${snap.clauseToPlaybackStartMs} playDurMs=${snap.playbackDurationMs} " +
                    "clauses=${snap.clauseCount} underruns=${snap.underrunCount} maxGapMs=${snap.maxInterClauseGapMs}"
            )
        }
    }

    fun snapshot(): VoiceLatencySnapshot? = _latestSnapshot.value

    private fun deltaMs(startNs: Long, endNs: Long): Long? =
        if (startNs > 0L && endNs >= startNs) (endNs - startNs) / 1_000_000L else null

    private fun publishLocked(): VoiceLatencySnapshot {
        val snap = VoiceLatencySnapshot(
            turnId = activeTurnId,
            asrColdLoad = asrColdLoad,
            ttsColdLoad = ttsColdLoad,
            wakeToMicMs = deltaMs(wakeDetectedNs, micActivatedNs),
            micToFirstSpeechMs = deltaMs(micActivatedNs, firstSpeechSampleNs),
            speechEndpointWaitMs = deltaMs(firstSpeechSampleNs, speechEndpointNs),
            asrInitMs = deltaMs(asrInitStartNs, asrInitDoneNs),
            asrDecodeMs = deltaMs(speechEndpointNs, finalTranscriptNs),
            promptBuildMs = deltaMs(promptBuildStartNs, aiSubmitNs),
            aiSubmitToFirstTokenMs = deltaMs(aiSubmitNs, firstAiTokenNs),
            aiSubmitToFirstClauseMs = deltaMs(aiSubmitNs, firstSpeakableClauseNs),
            ttsInitMs = deltaMs(ttsInitStartNs, ttsInitDoneNs),
            clauseToFirstAudioMs = deltaMs(firstSpeakableClauseNs, firstGeneratedAudioNs),
            clauseToPlaybackStartMs = deltaMs(firstSpeakableClauseNs, audioTrackStartNs),
            endOfSpeechToPlaybackStartMs = deltaMs(speechEndpointNs, audioTrackStartNs),
            playbackDurationMs = deltaMs(audioTrackStartNs, playbackCompletedNs),
            underrunCount = underrunCount.get(),
            maxInterClauseGapMs = maxInterClauseGapMs,
            clauseCount = clauseCount
        )
        _latestSnapshot.value = snap
        return snap
    }

    private companion object {
        const val TAG = "VoicePipelineTracer"
    }
}
