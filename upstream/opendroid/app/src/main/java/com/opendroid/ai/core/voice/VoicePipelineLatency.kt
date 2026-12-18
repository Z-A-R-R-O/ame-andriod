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
 * and interval metrics). Separately distinguishes cached reaction startup from the first real
 * synthesized spoken content (Operation VELOCITY Section 13). Never stores transcripts or text.
 */
data class VoiceLatencySnapshot(
    val turnId: Long,
    val asrColdLoad: Boolean,
    val ttsColdLoad: Boolean,
    val wakeToMicMs: Long? = null,
    val micToFirstSpeechMs: Long? = null,
    val lastSpeechToEndpointMs: Long? = null,
    val speechEndpointWaitMs: Long? = null,
    val asrInitMs: Long? = null,
    val asrDecodeMs: Long? = null,
    val understandingAndContextMs: Long? = null,
    val memoryRetrievalMs: Long? = null,
    val promptBuildMs: Long? = null,
    val providerConnectMs: Long? = null,
    val aiSubmitToFirstTokenMs: Long? = null,
    val aiSubmitToFirstClauseMs: Long? = null,
    val ttsInitMs: Long? = null,
    val ttsSynthStartToFirstPcmMs: Long? = null,
    val clauseToFirstAudioMs: Long? = null,
    val cachedReactionPlaybackMs: Long? = null,
    val clauseToPlaybackStartMs: Long? = null,
    val firstMeaningfulSpeechPlaybackMs: Long? = null,
    val endOfSpeechToPlaybackStartMs: Long? = null,
    val playbackDurationMs: Long? = null,
    val cancellationResponseMs: Long? = null,
    val underrunCount: Int = 0,
    val maxInterClauseGapMs: Long = 0L,
    val clauseCount: Int = 0
)

/**
 * Thread-safe monotonic tracer capturing all end-to-end voice turn timestamps, distinguishing
 * cached emotional reactions from meaningful neural speech playback.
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
    private var lastSpeechSampleNs = 0L
    private var speechEndpointNs = 0L
    private var asrInitStartNs = 0L
    private var asrInitDoneNs = 0L
    private var asrColdLoad = false
    private var finalTranscriptNs = 0L
    private var promptBuildStartNs = 0L
    private var understandingDoneNs = 0L
    private var memoryRetrievalMsRecorded: Long? = null
    private var providerConnectDoneNs = 0L
    private var aiSubmitNs = 0L
    private var firstAiTokenNs = 0L
    private var firstSpeakableClauseNs = 0L
    private var ttsInitStartNs = 0L
    private var ttsInitDoneNs = 0L
    private var ttsColdLoad = false
    private var ttsSynthStartNs = 0L
    private var firstGeneratedAudioNs = 0L
    private var cachedReactionPlaybackNs = 0L
    private var audioTrackStartNs = 0L
    private var firstMeaningfulSpeechPlaybackNs = 0L
    private var playbackCompletedNs = 0L
    private var lastAudioChunkEndNs = 0L
    private var lastCancellationMs: Long? = null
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
        lastSpeechSampleNs = 0L
        speechEndpointNs = 0L
        asrInitStartNs = 0L
        asrInitDoneNs = 0L
        asrColdLoad = false
        finalTranscriptNs = 0L
        promptBuildStartNs = 0L
        understandingDoneNs = 0L
        memoryRetrievalMsRecorded = null
        providerConnectDoneNs = 0L
        aiSubmitNs = 0L
        firstAiTokenNs = 0L
        firstSpeakableClauseNs = 0L
        ttsInitStartNs = 0L
        ttsInitDoneNs = 0L
        ttsColdLoad = false
        ttsSynthStartNs = 0L
        firstGeneratedAudioNs = 0L
        cachedReactionPlaybackNs = 0L
        audioTrackStartNs = 0L
        firstMeaningfulSpeechPlaybackNs = 0L
        playbackCompletedNs = 0L
        lastAudioChunkEndNs = 0L
        lastCancellationMs = null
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
        if (turnId == activeTurnId) {
            val now = nanoClock()
            if (firstSpeechSampleNs == 0L) {
                firstSpeechSampleNs = now
            }
            lastSpeechSampleNs = now
        }
    }

    fun markLastUserSpeech(turnId: Long = activeTurnId) = synchronized(lock) {
        if (turnId == activeTurnId) {
            lastSpeechSampleNs = nanoClock()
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

    fun markPromptBuildStart(isVoiceTurn: Boolean = false) = synchronized(lock) {
        if (!isVoiceTurn && (activeTurnId == 0L || aiSubmitNs > 0L || promptBuildStartNs > 0L)) {
            beginTurn(fromWake = false)
        }
        if (promptBuildStartNs == 0L) {
            promptBuildStartNs = nanoClock()
        }
    }

    fun markUnderstandingAndContextDone() = synchronized(lock) {
        if (promptBuildStartNs == 0L) {
            promptBuildStartNs = nanoClock()
        }
        understandingDoneNs = nanoClock()
    }

    fun markMemoryRetrievalDuration(durationMs: Long) = synchronized(lock) {
        memoryRetrievalMsRecorded = durationMs.coerceAtLeast(0L)
    }

    fun markProviderConnected() = synchronized(lock) {
        if (aiSubmitNs > 0L && providerConnectDoneNs == 0L) {
            providerConnectDoneNs = nanoClock()
        }
    }

    fun markAiRequestSubmitted(turnId: Long = activeTurnId) = synchronized(lock) {
        if (activeTurnId == 0L || (turnId != activeTurnId && finalTranscriptNs == 0L)) {
            beginTurn(fromWake = false)
        }
        aiSubmitNs = nanoClock()
        providerConnectDoneNs = 0L
        firstAiTokenNs = 0L
        firstSpeakableClauseNs = 0L
        ttsSynthStartNs = 0L
        firstGeneratedAudioNs = 0L
        cachedReactionPlaybackNs = 0L
        audioTrackStartNs = 0L
        firstMeaningfulSpeechPlaybackNs = 0L
        playbackCompletedNs = 0L
        lastAudioChunkEndNs = 0L
        underrunCount.set(0)
        maxInterClauseGapMs = 0L
        clauseCount = 0
        publishLocked()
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

    fun markTtsSynthStart() = synchronized(lock) {
        if (ttsSynthStartNs == 0L) {
            ttsSynthStartNs = nanoClock()
        }
    }

    fun markFirstGeneratedAudio() = synchronized(lock) {
        if (firstGeneratedAudioNs == 0L) {
            firstGeneratedAudioNs = nanoClock()
        }
    }

    fun markCachedReactionPlaybackStart() = synchronized(lock) {
        val now = nanoClock()
        if (cachedReactionPlaybackNs == 0L) {
            cachedReactionPlaybackNs = now
        }
        if (audioTrackStartNs == 0L) {
            audioTrackStartNs = now
            publishLocked()
        }
    }

    /** Records API `AudioTrack.play()` start without conflating it with true audible hardware onset. */
    fun markAudioTrackApiStarted() = synchronized(lock) {
        val now = nanoClock()
        if (audioTrackStartNs == 0L) {
            audioTrackStartNs = now
        }
        publishLocked()
    }

    fun markAudioTrackStart() = synchronized(lock) {
        val now = nanoClock()
        if (audioTrackStartNs == 0L) {
            audioTrackStartNs = now
        }
        if (firstMeaningfulSpeechPlaybackNs == 0L) {
            firstMeaningfulSpeechPlaybackNs = now
        }
        publishLocked()
    }

    fun markMeaningfulSpeechPlaybackStart() = synchronized(lock) {
        val now = nanoClock()
        if (firstMeaningfulSpeechPlaybackNs == 0L) {
            firstMeaningfulSpeechPlaybackNs = now
        }
        if (audioTrackStartNs == 0L) {
            audioTrackStartNs = now
        }
        publishLocked()
    }

    fun recordCancellationMs(durationMs: Long) = synchronized(lock) {
        lastCancellationMs = durationMs.coerceAtLeast(0L)
        publishLocked()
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
                    "epWaitMs=${snap.lastSpeechToEndpointMs} asrMs=${snap.asrDecodeMs} " +
                    "ai1stTokMs=${snap.aiSubmitToFirstTokenMs} ai1stClauseMs=${snap.aiSubmitToFirstClauseMs} " +
                    "ttsInitMs=${snap.ttsInitMs} ttsSynth1stPcmMs=${snap.ttsSynthStartToFirstPcmMs} " +
                    "cachedReactMs=${snap.cachedReactionPlaybackMs} meaningfulPlayMs=${snap.firstMeaningfulSpeechPlaybackMs} " +
                    "e2eMeaningfulMs=${snap.endOfSpeechToPlaybackStartMs} playDurMs=${snap.playbackDurationMs} " +
                    "clauses=${snap.clauseCount} underruns=${snap.underrunCount} maxGapMs=${snap.maxInterClauseGapMs}"
            )
        }
    }

    fun snapshot(): VoiceLatencySnapshot? = synchronized(lock) {
        if (activeTurnId == 0L && _latestSnapshot.value == null) null else publishLocked()
    }

    private fun deltaMs(startNs: Long, endNs: Long): Long? =
        if (startNs > 0L && endNs >= startNs) (endNs - startNs) / 1_000_000L else null

    private fun publishLocked(): VoiceLatencySnapshot {
        val meaningfulPlaybackRefNs = if (firstMeaningfulSpeechPlaybackNs > 0L) {
            firstMeaningfulSpeechPlaybackNs
        } else {
            audioTrackStartNs
        }
        val snap = VoiceLatencySnapshot(
            turnId = activeTurnId,
            asrColdLoad = asrColdLoad,
            ttsColdLoad = ttsColdLoad,
            wakeToMicMs = deltaMs(wakeDetectedNs, micActivatedNs),
            micToFirstSpeechMs = deltaMs(micActivatedNs, firstSpeechSampleNs),
            lastSpeechToEndpointMs = deltaMs(lastSpeechSampleNs, speechEndpointNs),
            speechEndpointWaitMs = deltaMs(firstSpeechSampleNs, speechEndpointNs),
            asrInitMs = deltaMs(asrInitStartNs, asrInitDoneNs),
            asrDecodeMs = deltaMs(speechEndpointNs, finalTranscriptNs),
            understandingAndContextMs = deltaMs(promptBuildStartNs, understandingDoneNs),
            memoryRetrievalMs = memoryRetrievalMsRecorded,
            promptBuildMs = deltaMs(promptBuildStartNs, aiSubmitNs),
            providerConnectMs = deltaMs(aiSubmitNs, providerConnectDoneNs),
            aiSubmitToFirstTokenMs = deltaMs(aiSubmitNs, firstAiTokenNs),
            aiSubmitToFirstClauseMs = deltaMs(aiSubmitNs, firstSpeakableClauseNs),
            ttsInitMs = deltaMs(ttsInitStartNs, ttsInitDoneNs),
            ttsSynthStartToFirstPcmMs = deltaMs(ttsSynthStartNs, firstGeneratedAudioNs),
            clauseToFirstAudioMs = deltaMs(firstSpeakableClauseNs, firstGeneratedAudioNs),
            cachedReactionPlaybackMs = deltaMs(firstSpeakableClauseNs, cachedReactionPlaybackNs),
            clauseToPlaybackStartMs = deltaMs(firstSpeakableClauseNs, meaningfulPlaybackRefNs),
            firstMeaningfulSpeechPlaybackMs = deltaMs(speechEndpointNs, firstMeaningfulSpeechPlaybackNs),
            endOfSpeechToPlaybackStartMs = deltaMs(speechEndpointNs, meaningfulPlaybackRefNs),
            playbackDurationMs = deltaMs(audioTrackStartNs, playbackCompletedNs),
            cancellationResponseMs = lastCancellationMs,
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
