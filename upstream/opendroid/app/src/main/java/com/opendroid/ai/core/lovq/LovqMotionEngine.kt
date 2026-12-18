package com.opendroid.ai.core.lovq

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Lock-free bridge emitting live hardware-played PCM RMS & playback head timestamp from
 * AudioTrack writers (`OmniVoice`, `LiteRT Kokoro`, `Sherpa Kokoro`) into [LovqSharedController]
 * and [AudioSessionCoordinator] for BLOOM × ANGELIC real-time lip sync.
 * No-ops in ~5ns when no listener is registered.
 */
object LovqOutputEnvelopeBridge {
    @Volatile
    var listener: ((positionMs: Long, rmsNormalized: Float) -> Unit)? = null

    fun emitPcmChunk(
        samples: FloatArray,
        offset: Int,
        count: Int,
        playbackHeadFrames: Int,
        sampleRateHz: Int
    ) {
        val cb = listener ?: return
        if (count <= 0 || offset < 0 || offset >= samples.size) return
        val end = (offset + count).coerceAtMost(samples.size)
        var sumSq = 0.0
        for (i in offset until end) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        val rms = sqrt(sumSq / (end - offset).coerceAtLeast(1)).toFloat()
        val norm = LovqMath.clamp(rms * 4.5f)
        val sr = sampleRateHz.coerceAtLeast(8000)
        val posMs = (playbackHeadFrames.coerceAtLeast(0).toLong() * 1000L) / sr
        cb(posMs, norm)
    }
}

/**
 * Session-scoped real-time audio clock driving lip sync strictly from played audio position and
 * amplitude, rejecting stale packets belonging to previous utterances.
 */
class LiveVoiceClock(private val clockMs: () -> Long = { SystemClock.elapsedRealtime() }) {

    private data class Session(
        val id: Long,
        val cues: MutableList<LovqSpeechCue>,
        var positionMs: Long,
        var anchorMs: Long,
        var receivedAtMs: Long,
        var sequence: Long,
        var amplitude: Float,
        var rate: Float,
        var status: String,
        var fallbackViseme: LovqViseme?
    )

    private var serial = 0L
    private var session: Session? = null

    @Synchronized
    fun begin(cues: List<LovqSpeechCue> = emptyList()): Long {
        serial += 1L
        val now = clockMs()
        session = Session(
            id = serial,
            cues = cues.toMutableList(),
            positionMs = 0L,
            anchorMs = 0L,
            receivedAtMs = now,
            sequence = -1L,
            amplitude = 0f,
            rate = 1f,
            status = "buffering",
            fallbackViseme = null
        )
        return serial
    }

    @Synchronized
    fun matches(sessionId: Long): Boolean = session?.id == sessionId

    @Synchronized
    fun update(
        sessionId: Long,
        positionMs: Long,
        sequence: Long,
        amplitude: Float,
        status: String = "playing",
        rate: Float = 1f,
        viseme: LovqViseme? = null
    ): Boolean {
        val s = session ?: return false
        if (s.id != sessionId || sequence <= s.sequence) return false
        val now = clockMs()
        val predicted = currentPositionMsLocked(s, now)
        s.anchorMs = if (s.status != "playing" || status != "playing" || abs(predicted - positionMs) > 90L) {
            positionMs
        } else {
            maxOf(positionMs, predicted - 12L)
        }
        s.positionMs = positionMs
        s.receivedAtMs = now
        s.sequence = sequence
        s.amplitude = LovqMath.clamp(amplitude)
        s.rate = rate.coerceIn(0.25f, 4f)
        s.status = status
        s.fallbackViseme = viseme
        return true
    }

    @Synchronized
    fun sample(offsetMs: Long = 0L): Triple<LovqViseme, Float, Long>? {
        val s = session ?: return null
        val now = clockMs()
        val age = (now - s.receivedAtMs).coerceAtLeast(0L)
        val stale = s.status == "playing" && age > 220L
        val pos = currentPositionMsLocked(s, now)
        if (s.status != "playing" || stale || s.amplitude <= 0.012f) {
            return Triple(LovqViseme.REST, 0f, pos)
        }
        val targetMs = (pos + offsetMs).coerceAtLeast(0L)
        val cue = s.cues.lastOrNull { it.startMs <= targetMs && targetMs < it.endMs }
        val v = cue?.viseme ?: s.fallbackViseme ?: LovqViseme.A
        return Triple(v, s.amplitude, pos)
    }

    @Synchronized
    fun end(sessionId: Long?): Boolean {
        if (sessionId == null || session?.id != sessionId) return false
        session = null
        return true
    }

    private fun currentPositionMsLocked(s: Session, nowMs: Long): Long =
        s.anchorMs + if (s.status == "playing") {
            ((nowMs - s.receivedAtMs).coerceIn(0L, 100L) * s.rate).toLong()
        } else {
            0L
        }
}

/**
 * Spring-damped 7-region hair inertia matching LOVQ 0.15.0 `HairMotion`.
 */
class HairMotionEngine(private val rng: Random = Random.Default) {
    var enabled: Boolean = true
    var strength: Float = 0.7f
    var wind: Float = 0f

    private val x = FloatArray(7)
    private val v = FloatArray(7)
    private val y = FloatArray(7)
    private val vy = FloatArray(7)
    private var lastTilt = 0f
    private var tiltSpeed = 0f
    private var time = 0f
    private var nextGust = 5f + rng.nextFloat() * 7f
    private var gustStart = -1f
    private var gustDuration = 1.6f
    private var gustDir = 1f

    fun reset(tilt: Float = 0f) {
        x.fill(0f)
        v.fill(0f)
        y.fill(0f)
        vy.fill(0f)
        lastTilt = tilt
        tiltSpeed = 0f
        gustStart = -1f
    }

    fun step(dtRaw: Float, tilt: Float, clock: Float, motion: Boolean, idle: Boolean, reaction: String?): LovqHairPose {
        val dt = LovqMath.clamp(dtRaw, 0f, 0.1f)
        if (!enabled || !motion) {
            reset(tilt)
            return LovqHairPose(enabled = enabled, strength = strength, wind = wind)
        }
        time += dt
        val speed = if (dt > 0f) LovqMath.clamp((tilt - lastTilt) / dt, -100f, 100f) else 0f
        lastTilt = tilt
        tiltSpeed = LovqMath.mix(tiltSpeed, speed, LovqMath.expDecay(dt, 14f))

        if (idle && time >= nextGust) {
            gustStart = time
            gustDuration = 1.4f + rng.nextFloat() * 1.2f
            gustDir = if (rng.nextFloat() > 0.5f) 1f else -1f
            nextGust = time + 7f + rng.nextFloat() * 9f
        }
        if (!idle) gustStart = -1f
        var breeze = 0f
        if (gustStart >= 0f) {
            val u = (time - gustStart) / gustDuration
            if (u >= 1f) gustStart = -1f
            else breeze = gustDir * sin(PI.toFloat() * LovqMath.clamp(u)) * 0.42f
        }
        val activeWind = LovqMath.clamp(wind + breeze, -1f, 1f)
        val laugh = if (reaction == "Giggle" || reaction == "Happy") sin(clock * 16f) * 0.20f else 0f

        for (i in 0 until 7) {
            val (omega, damping, mass) = LovqCatalog.HAIR_TUNING[i]
            val phase = i * 0.85f
            val ambient = if (idle) sin(clock * 1.5f + phase) * 0.12f + sin(clock * 0.69f + phase) * 0.06f else 0f
            val signed = activeWind + ambient + LovqMath.clamp(-tiltSpeed / 52f, -0.75f, 0.75f) + tilt * 0.018f + laugh
            val tx = LovqMath.clamp(signed, -1f, 1f) * 17f * mass * strength
            val ty = (abs(activeWind) * sin(clock * 2f + phase) * 2.4f + ambient * 2.5f + abs(laugh) * 4f) * mass * strength
            val subSteps = maxOf(1, (dt * 120f).toInt())
            val h = dt / subSteps
            for (s in 0 until subSteps) {
                v[i] += (omega * omega * (tx - x[i]) - 2f * damping * omega * v[i]) * h
                x[i] = LovqMath.clamp(x[i] + v[i] * h, -20f, 20f)
                vy[i] += (omega * omega * (ty - y[i]) - 2f * damping * omega * vy[i]) * h
                y[i] = LovqMath.clamp(y[i] + vy[i] * h, -4f, 4f)
            }
        }
        return LovqHairPose(
            regions = List(7) { i -> x[i] to y[i] },
            enabled = enabled,
            strength = strength,
            wind = wind
        )
    }
}

/**
 * Neck-anchored damped spring head & breathing rig matching LOVQ 0.15.0 `HeadMotion`.
 */
class HeadMotionEngine(private val rng: Random = Random.Default) {
    var enabled: Boolean = true
    var breathing: Boolean = true
    var strength: Float = 0.8f

    private var yaw = 0f
    private var pitch = 0f
    private var roll = 0f
    private var breath = 0f
    private var vYaw = 0f
    private var vPitch = 0f
    private var vRoll = 0f
    private var vBreath = 0f

    private var time = 0f
    private var nextIdle = 6f + rng.nextFloat() * 8f
    private var gestureName: String? = null
    private var gestureStart = 0f
    private var lastState = LovqState.IDLE

    fun reset() {
        yaw = 0f; pitch = 0f; roll = 0f; breath = 0f
        vYaw = 0f; vPitch = 0f; vRoll = 0f; vBreath = 0f
        gestureName = null
    }

    fun play(name: String) {
        if (enabled && name in GESTURE_DURATIONS) {
            gestureName = name
            gestureStart = time
        }
    }

    fun step(
        dtRaw: Float,
        motion: Boolean,
        state: LovqState,
        idle: Boolean,
        tilt: Float,
        gaze: Float,
        gazeY: Float,
        reaction: String?,
        glancing: Boolean,
        perfYaw: Float?,
        perfPitch: Float?,
        perfRoll: Float?
    ): LovqHeadPose {
        val dt = LovqMath.clamp(dtRaw, 0f, 0.1f)
        if (!enabled || !motion) {
            reset()
            return LovqHeadPose(enabled = enabled)
        }
        time += dt
        if (state != lastState) {
            gestureName = null
            nextIdle = time + 6f + rng.nextFloat() * 8f
            lastState = state
        }
        if (state != LovqState.IDLE) gestureName = null
        if (idle && state == LovqState.IDLE && perfYaw == null && reaction == null && !glancing && gestureName == null && time >= nextIdle) {
            val pick = listOf("look", "tilt", "nod")[rng.nextInt(3)]
            play(pick)
            nextIdle = time + 10f + rng.nextFloat() * 12f
        }

        var gY = 0f; var gP = 0f; var gR = 0f
        val activeG = gestureName
        if (activeG != null) {
            val dur = GESTURE_DURATIONS[activeG] ?: 1.5f
            val age = time - gestureStart
            if (age >= dur) {
                gestureName = null
            } else {
                val u = age / dur
                val env = sin(PI.toFloat() * u).let { it * it }
                when (activeG) {
                    "nod" -> gP = 0.78f * env * sin(u * PI.toFloat() * 2f)
                    "shake" -> {
                        gY = 0.78f * env * sin(u * PI.toFloat() * 4f)
                        gR = -2f * env * sin(u * PI.toFloat() * 4f)
                    }
                    "look" -> { gY = 0.85f * env; gP = -0.22f * env; gR = 2.5f * env }
                    else -> { gY = 0.12f * env; gR = 7f * env }
                }
            }
        }

        val follow = when {
            glancing || state == LovqState.THINKING -> 0.38f
            state == LovqState.IDLE -> 0.18f
            else -> 0f
        }
        val laugh = if (reaction == "Giggle" || reaction == "Happy") sin(time * 15f) * 0.065f else 0f

        val tYaw = LovqMath.clamp((perfYaw ?: gY) + gaze * follow, -1f, 1f) * strength
        val tPitch = LovqMath.clamp((perfPitch ?: gP) + gazeY * follow + (if (state == LovqState.LISTENING) 0.1f else 0f) + laugh, -1f, 1f) * strength
        val tRoll = LovqMath.clamp(tilt + (perfRoll ?: gR), -10f, 10f) * strength
        val tBreath = if (breathing) sin(time * 1.45f) * 0.68f * strength else 0f

        val subSteps = maxOf(1, (dt * 120f).toInt())
        val h = dt / subSteps
        val d = 0.94f
        for (s in 0 until subSteps) {
            vYaw += (144f * (tYaw - yaw) - 2f * d * 12f * vYaw) * h; yaw = LovqMath.clamp(yaw + vYaw * h, -1f, 1f)
            vPitch += (144f * (tPitch - pitch) - 2f * d * 12f * vPitch) * h; pitch = LovqMath.clamp(pitch + vPitch * h, -1f, 1f)
            vRoll += (144f * (tRoll - roll) - 2f * d * 12f * vRoll) * h; roll = LovqMath.clamp(roll + vRoll * h, -10f, 10f)
            vBreath += (64f * (tBreath - breath) - 2f * d * 8f * vBreath) * h; breath = LovqMath.clamp(breath + vBreath * h, -1f, 1f)
        }
        return LovqHeadPose(yaw = yaw, pitch = pitch, roll = roll, breath = breath, enabled = enabled, gesture = gestureName)
    }

    private companion object {
        val GESTURE_DURATIONS = mapOf("nod" to 1.45f, "shake" to 1.65f, "look" to 2.6f, "tilt" to 1.9f)
    }
}

/**
 * Core deterministic SOUL MOTION mascot engine shared across Home, Expanded Edge Panel,
 * Voice Sheet, and Edge Studio. Zero animation work occurs unless [step] is driven by a visible consumer.
 */
class LovqMotionEngine(private val rng: Random = Random.Default) {

    var state: LovqState = LovqState.IDLE
        private set
    var expressionName: String = "Neutral"
        private set
    var idleEnabled: Boolean = true
    var motionEnabled: Boolean = true
    var soulEnabled: Boolean = true
    var soulIntensity: Float = 1f
    var idleProfile: LovqIdleProfile = LovqIdleProfile.NATURAL

    private var clock = 0f
    private var nextBlink = 2f + rng.nextFloat() * 4f
    private var blinkStart = -10f
    private var doubleBlinkAt: Float? = null
    private var nextReaction = 8f + rng.nextFloat() * 7f
    private var reactionUntil = 0f
    private var reactionStart = 0f
    private var reaction: String? = null
    private var activeClip: LovqSoulClip? = null
    private var clipStart = 0f
    private var clipIntensity = 1f
    private var nextGlance = 4f + rng.nextFloat() * 3f
    private var glanceUntil = 0f
    private var glanceStart = 0f
    private var idleGaze: Pair<Float, Float>? = null
    private var pointerGaze: Pair<Float, Float>? = null
    private var pointerUntil = 0f
    private var speechEmotionKey: String = "warm"

    private var audioAmplitude = 0f
    private var viseme: LovqViseme? = null

    private var currentPose = LovqFacePose()
    private var targetBase = LovqCatalog.resolvePose("Neutral")

    val hair = HairMotionEngine(rng)
    val head = HeadMotionEngine(rng)

    private val touchRecent = ArrayDeque<String>()

    fun setState(next: LovqState) {
        if (state == next) return
        state = next
        if (next != LovqState.IDLE) {
            activeClip = null
            reaction = null
            idleGaze = null
            head.reset()
        }
        if (next != LovqState.SPEAKING) {
            audioAmplitude = 0f
            viseme = null
        }
    }

    fun setExpression(name: String): Boolean {
        if (name !in LovqCatalog.PRESETS) return false
        expressionName = name
        targetBase = LovqCatalog.resolvePose(name)
        activeClip = null
        reaction = null
        idleGaze = null
        return true
    }

    fun setSpeechEmotion(emotion: String) {
        if (emotion in LovqCatalog.SPEECH_EMOTIONS) {
            speechEmotionKey = emotion
        }
    }

    fun setSpeakingFrame(amplitude: Float, activeViseme: LovqViseme?) {
        audioAmplitude = LovqMath.clamp(amplitude)
        viseme = activeViseme
    }

    fun setPointerGaze(x: Float, y: Float, holdSec: Float = 2.2f) {
        pointerGaze = LovqMath.clamp(x, -1f, 1f) to LovqMath.clamp(y, -1f, 1f)
        pointerUntil = clock + holdSec
        idleGaze = null
    }

    fun clearPointerGaze() {
        pointerGaze = null
        pointerUntil = 0f
    }

    fun playClip(clipId: String, intensity: Float = soulIntensity): Boolean {
        val clip = LovqCatalog.SOUL_CLIPS[clipId] ?: return false
        if (!motionEnabled || !soulEnabled || state != LovqState.IDLE) return false
        activeClip = clip
        clipStart = clock
        clipIntensity = LovqMath.clamp(intensity)
        reaction = clip.emotion
        reactionStart = clock
        reactionUntil = clock + clip.durationSec
        nextReaction = reactionUntil + 8f
        nextGlance = reactionUntil + 3f
        return true
    }

    fun stopClip() {
        activeClip = null
        reaction = null
    }

    fun handleTouch(kind: String): Boolean {
        if (state != LovqState.IDLE || !motionEnabled || !soulEnabled) return false
        val options = when (kind) {
            "single" -> listOf("boop", "fluster", "smile")
            "double" -> listOf("wink", "giggle", "smug")
            "triple" -> listOf("pout")
            "hold" -> listOf("curiosity", "peek", "doubletake")
            else -> return false
        }
        val pool = options.filter { it !in touchRecent }.ifEmpty { options }
        val chosen = pool[rng.nextInt(pool.size)]
        if (touchRecent.size >= 2) touchRecent.removeFirst()
        touchRecent.addLast(chosen)
        return playClip(chosen, soulIntensity)
    }

    fun step(dtRaw: Float): LovqFacePose {
        val dt = LovqMath.clamp(dtRaw, 0f, 0.1f)
        if (state == LovqState.PAUSED) {
            return currentPose.copy(state = LovqState.PAUSED)
        }
        clock += dt
        if (pointerGaze != null && pointerUntil > 0f && clock >= pointerUntil) {
            clearPointerGaze()
        }

        val clip = activeClip
        if (reaction != null && clock >= reactionUntil) {
            reaction = null
            activeClip = null
        }

        val free = idleEnabled && motionEnabled && state == LovqState.IDLE && expressionName == "Neutral" && pointerGaze == null
        if (!free) idleGaze = null

        if (free && reaction == null && clock >= nextReaction) {
            val idx = rng.nextInt(LovqCatalog.IDLE_REACTIONS.size)
            val (rName, _, hold) = LovqCatalog.IDLE_REACTIONS[idx]
            val mappedClip = LovqCatalog.SOUL_IDLE_MAP[rName]
            if (mappedClip == null || !playClip(mappedClip, soulIntensity * 0.85f)) {
                reaction = rName
                reactionStart = clock
                reactionUntil = clock + hold
            }
            nextReaction = maxOf(clock, reactionUntil) + (9f + rng.nextFloat() * 12f) * idleProfile.reactionScale
        }

        var goal = targetBase
        var clipYaw: Float? = null
        var clipPitch: Float? = null
        var clipRoll: Float? = null

        when (state) {
            LovqState.LISTENING -> {
                goal = goal.copy(eye = 1f, tilt = 2f, gaze = 0f, gazeY = 0f, browLeft = 0.13f, browRight = 0.13f)
            }
            LovqState.THINKING -> {
                goal = goal.copy(gaze = 0.38f, gazeY = -0.32f, tilt = -3f, browLeft = 0.32f, browRight = 0.06f, browAngleLeft = 0.12f, browAngleRight = -0.1f)
            }
            LovqState.SPEAKING -> {
                val emo = LovqCatalog.SPEECH_EMOTIONS[speechEmotionKey] ?: LovqCatalog.SPEECH_EMOTIONS["warm"]!!
                val v = viseme
                val shape = if (v != null) LovqCatalog.VISEME_SHAPES[v] else null
                val openVal = shape?.get("open")?.let { if (it == 0f) 0f else LovqMath.clamp(it * (0.72f + 0.28f * audioAmplitude)) }
                    ?: LovqMath.clamp(audioAmplitude * 0.78f)
                goal = goal.copy(
                    open = openVal,
                    round = shape?.get("round") ?: 0f,
                    mouthWidth = shape?.get("mouthWidth") ?: 0f,
                    lipPress = shape?.get("lipPress") ?: 0f,
                    teeth = shape?.get("teeth") ?: LovqMath.clamp(audioAmplitude * 0.55f),
                    tongue = shape?.get("tongue") ?: 0f,
                    lipBite = shape?.get("lipBite") ?: 0f,
                    smile = LovqMath.clamp((goal.smile + (emo.faceDeltas["smile"] ?: 0f)), -0.15f, 0.55f),
                    eye = LovqMath.clamp(goal.eye + (emo.faceDeltas["eye"] ?: 0f), 0.1f, 1.08f),
                    browLeft = LovqMath.clamp(goal.browLeft + (emo.faceDeltas["browLeft"] ?: 0f), -1f, 1f),
                    browRight = LovqMath.clamp(goal.browRight + (emo.faceDeltas["browRight"] ?: 0f), -1f, 1f),
                    cheekLift = LovqMath.clamp(emo.faceDeltas["cheekLift"] ?: 0.22f),
                    blush = LovqMath.clamp(emo.faceDeltas["blush"] ?: 0.15f),
                    wink = 0f,
                    cheekPuff = 0f
                )
                clipYaw = emo.yaw * (0.5f + 0.5f * audioAmplitude)
                clipPitch = emo.pitch * (0.5f + 0.5f * audioAmplitude)
                clipRoll = emo.roll
            }
            LovqState.IDLE -> {
                if (clip != null && reaction != null) {
                    val u = LovqMath.clamp((clock - clipStart) / maxOf(0.1f, clip.durationSec))
                    val sampled = sampleClip(clip, u, goal, clipIntensity)
                    goal = sampled.first
                    clipYaw = sampled.second.first
                    clipPitch = sampled.second.second
                    clipRoll = sampled.second.third
                } else if (free && clock >= nextGlance) {
                    val target = LovqCatalog.GAZE_POINTS[rng.nextInt(LovqCatalog.GAZE_POINTS.size)]
                    idleGaze = if (target.first == 0f && target.second == 0f) null else target
                    glanceStart = clock
                    glanceUntil = clock + 0.9f + rng.nextFloat() * 1.1f
                    nextGlance = clock + (4.5f + rng.nextFloat() * 6.5f) * idleProfile.glanceScale
                }
                val g = idleGaze
                if (g != null) {
                    if (clock < glanceUntil) {
                        val lag = LovqMath.smoothstep((clock - glanceStart - 0.16f) / 0.45f)
                        goal = goal.copy(gaze = g.first, gazeY = g.second, tilt = g.first * 2.2f * lag)
                    } else {
                        idleGaze = null
                    }
                }
                val ptr = pointerGaze
                if (ptr != null && clip == null) {
                    goal = goal.copy(gaze = ptr.first, gazeY = ptr.second, tilt = LovqMath.clamp(ptr.first * 1.8f, -1.8f, 1.8f))
                }
            }
            LovqState.PAUSED -> Unit
        }

        if (motionEnabled && clock >= nextBlink) {
            blinkStart = clock
            nextBlink = clock + 2.5f + rng.nextFloat() * 4.0f
            if (rng.nextFloat() > 0.84f) doubleBlinkAt = clock + 0.34f
        }
        val dbl = doubleBlinkAt
        if (motionEnabled && dbl != null && clock >= dbl) {
            blinkStart = clock
            doubleBlinkAt = null
        }

        val blink = if (motionEnabled) LovqMath.blinkOpenness(clock - blinkStart) else 1f
        val k = if (motionEnabled) LovqMath.expDecay(dt, 13f) else 1f
        val kMouth = if (motionEnabled && state == LovqState.SPEAKING) LovqMath.expDecay(dt, 36f) else k
        val kTilt = if (motionEnabled) LovqMath.expDecay(dt, 5f) else 1f

        val nextGazeX = LovqMath.mix(currentPose.gaze, goal.gaze, if (motionEnabled) LovqMath.expDecay(dt, 8.5f) else 1f)
        val nextGazeY = LovqMath.mix(currentPose.gazeY, goal.gazeY, if (motionEnabled) LovqMath.expDecay(dt, 8.5f) else 1f)
        val nextTilt = LovqMath.mix(currentPose.tilt, goal.tilt, kTilt)

        val headPose = head.step(
            dtRaw = dt,
            motion = motionEnabled,
            state = state,
            idle = free && reaction == null,
            tilt = nextTilt,
            gaze = nextGazeX,
            gazeY = nextGazeY,
            reaction = if (clip != null) null else reaction,
            glancing = idleGaze != null,
            perfYaw = clipYaw,
            perfPitch = clipPitch,
            perfRoll = clipRoll
        )
        val hairPose = hair.step(
            dtRaw = dt,
            tilt = if (headPose.enabled) headPose.roll + headPose.yaw * 5f else nextTilt,
            clock = clock,
            motion = motionEnabled,
            idle = free && reaction == null,
            reaction = if (clip != null) null else reaction
        )

        currentPose = LovqFacePose(
            eye = LovqMath.mix(currentPose.eye, goal.eye, k),
            open = LovqMath.mix(currentPose.open, goal.open, kMouth),
            smile = LovqMath.mix(currentPose.smile, goal.smile, kMouth),
            round = LovqMath.mix(currentPose.round, goal.round, kMouth),
            mouthWidth = LovqMath.mix(currentPose.mouthWidth, goal.mouthWidth, kMouth),
            lipPress = LovqMath.mix(currentPose.lipPress, goal.lipPress, kMouth),
            mouthSkew = LovqMath.mix(currentPose.mouthSkew, goal.mouthSkew, kMouth),
            teeth = LovqMath.mix(currentPose.teeth, goal.teeth, kMouth),
            tongue = LovqMath.mix(currentPose.tongue, goal.tongue, kMouth),
            lipBite = LovqMath.mix(currentPose.lipBite, goal.lipBite, kMouth),
            tilt = nextTilt,
            gaze = nextGazeX,
            gazeY = nextGazeY,
            blush = LovqMath.mix(currentPose.blush, goal.blush, k),
            cheekPuff = LovqMath.mix(currentPose.cheekPuff, goal.cheekPuff, k),
            cheekLift = LovqMath.mix(currentPose.cheekLift, goal.cheekLift, k),
            cheekAsym = LovqMath.mix(currentPose.cheekAsym, goal.cheekAsym, k),
            brow = LovqMath.mix(currentPose.brow, goal.brow, k),
            browLeft = LovqMath.mix(currentPose.browLeft, goal.browLeft, k),
            browRight = LovqMath.mix(currentPose.browRight, goal.browRight, k),
            browAngleLeft = LovqMath.mix(currentPose.browAngleLeft, goal.browAngleLeft, k),
            browAngleRight = LovqMath.mix(currentPose.browAngleRight, goal.browAngleRight, k),
            browArch = LovqMath.mix(currentPose.browArch, goal.browArch, k),
            tears = LovqMath.mix(currentPose.tears, goal.tears, k),
            wink = LovqMath.mix(currentPose.wink, goal.wink, k),
            winkLeft = LovqMath.mix(currentPose.winkLeft, goal.winkLeft, k),
            blink = blink,
            breath = if (motionEnabled) sin(clock * 1.7f) else 0f,
            head = headPose,
            hair = hairPose,
            expressionName = expressionName,
            activeClipLabel = clip?.label ?: reaction,
            activeViseme = if (state == LovqState.SPEAKING) viseme else null,
            state = state
        )
        return currentPose
    }

    private fun sampleClip(
        clip: LovqSoulClip,
        u: Float,
        underlying: LovqFacePose,
        strength: Float
    ): Pair<LovqFacePose, Triple<Float, Float, Float>> {
        if (u <= 0f || u >= 1f || strength <= 0f) {
            return underlying to Triple(0f, 0f, 0f)
        }
        var idx = 0
        while (idx < clip.keys.size - 2 && u > clip.keys[idx + 1].timeNorm) idx += 1
        val a = clip.keys[idx]
        val b = clip.keys[idx + 1]
        val span = (b.timeNorm - a.timeNorm).coerceAtLeast(0.001f)
        val f = LovqMath.smoothstep((u - a.timeNorm) / span)

        fun resolveKey(k: LovqSoulKeyframe): LovqFacePose {
            val base = if (k.expression != null) LovqCatalog.resolvePose(k.expression) else underlying
            val o = k.faceOverrides
            return base.copy(
                open = o["open"] ?: base.open,
                smile = o["smile"] ?: base.smile,
                round = o["round"] ?: base.round,
                mouthSkew = o["mouthSkew"] ?: base.mouthSkew,
                eye = o["eye"] ?: base.eye,
                tilt = o["tilt"] ?: base.tilt,
                gaze = o["gaze"] ?: base.gaze,
                gazeY = o["gazeY"] ?: base.gazeY,
                blush = o["blush"] ?: base.blush,
                cheekPuff = o["cheekPuff"] ?: base.cheekPuff,
                cheekLift = o["cheekLift"] ?: base.cheekLift,
                cheekAsym = o["cheekAsym"] ?: base.cheekAsym,
                browLeft = o["browLeft"] ?: base.browLeft,
                browRight = o["browRight"] ?: base.browRight,
                wink = o["wink"] ?: base.wink
            )
        }

        val pa = resolveKey(a)
        val pb = resolveKey(b)
        val blended = underlying.copy(
            eye = LovqMath.mix(underlying.eye, LovqMath.mix(pa.eye, pb.eye, f), strength),
            open = LovqMath.mix(underlying.open, LovqMath.mix(pa.open, pb.open, f), strength),
            smile = LovqMath.mix(underlying.smile, LovqMath.mix(pa.smile, pb.smile, f), strength),
            round = LovqMath.mix(underlying.round, LovqMath.mix(pa.round, pb.round, f), strength),
            mouthSkew = LovqMath.mix(underlying.mouthSkew, LovqMath.mix(pa.mouthSkew, pb.mouthSkew, f), strength),
            tilt = LovqMath.mix(underlying.tilt, LovqMath.mix(pa.tilt, pb.tilt, f), strength),
            gaze = LovqMath.mix(underlying.gaze, LovqMath.mix(pa.gaze, pb.gaze, f), strength),
            gazeY = LovqMath.mix(underlying.gazeY, LovqMath.mix(pa.gazeY, pb.gazeY, f), strength),
            blush = LovqMath.mix(underlying.blush, LovqMath.mix(pa.blush, pb.blush, f), strength),
            cheekPuff = LovqMath.mix(underlying.cheekPuff, LovqMath.mix(pa.cheekPuff, pb.cheekPuff, f), strength),
            cheekLift = LovqMath.mix(underlying.cheekLift, LovqMath.mix(pa.cheekLift, pb.cheekLift, f), strength),
            cheekAsym = LovqMath.mix(underlying.cheekAsym, LovqMath.mix(pa.cheekAsym, pb.cheekAsym, f), strength),
            browLeft = LovqMath.mix(underlying.browLeft, LovqMath.mix(pa.browLeft, pb.browLeft, f), strength),
            browRight = LovqMath.mix(underlying.browRight, LovqMath.mix(pa.browRight, pb.browRight, f), strength),
            wink = LovqMath.mix(underlying.wink, LovqMath.mix(pa.wink, pb.wink, f), strength)
        )
        val yaw = LovqMath.mix(a.yaw ?: 0f, b.yaw ?: 0f, f) * strength
        val pitch = LovqMath.mix(a.pitch ?: 0f, b.pitch ?: 0f, f) * strength
        val roll = LovqMath.mix(a.roll ?: 0f, b.roll ?: 0f, f) * strength
        return blended to Triple(yaw, pitch, roll)
    }
}

/**
 * Single shared application-scoped LOVQ controller consumed by Home, Edge Panel, Voice Sheet,
 * and Edge Studio. Suspends automatically whenever zero visible surfaces are attached.
 */
@Singleton
class LovqSharedController @Inject constructor() {

    private val lock = ReentrantLock()
    private val engine = LovqMotionEngine()
    private val liveClock = LiveVoiceClock()
    private var activeVoiceSessionId: Long? = null
    private var voiceSequence: Long = 0L

    private val visibleSurfaces = AtomicInteger(0)
    private var lastStepNs: Long = 0L

    private val _pose = MutableStateFlow(LovqFacePose())
    val pose: StateFlow<LovqFacePose> = _pose.asStateFlow()

    fun hasVisibleConsumers(): Boolean = visibleSurfaces.get() > 0

    fun acquireSurface() {
        visibleSurfaces.incrementAndGet()
    }

    fun releaseSurface() {
        val left = visibleSurfaces.decrementAndGet().coerceAtLeast(0)
        if (left == 0) {
            lastStepNs = 0L
        }
    }

    fun syncState(next: LovqState) {
        lock.lock()
        try {
            engine.setState(next)
            if (visibleSurfaces.get() == 0) {
                _pose.value = _pose.value.copy(state = next)
            }
        } finally {
            lock.unlock()
        }
    }

    fun beginLiveVoice(speechEmotion: String = "warm"): Long {
        lock.lock()
        return try {
            val id = liveClock.begin()
            activeVoiceSessionId = id
            voiceSequence = 0L
            engine.setSpeechEmotion(speechEmotion)
            engine.setState(LovqState.SPEAKING)
            id
        } finally {
            lock.unlock()
        }
    }

    fun updateLiveVoice(
        sessionId: Long,
        positionMs: Long,
        amplitude: Float,
        textHint: String = ""
    ): Boolean {
        lock.lock()
        return try {
            voiceSequence += 1L
            val estViseme = LovqCatalog.estimateVisemeFromSpeech(textHint, amplitude, positionMs)
            liveClock.update(
                sessionId = sessionId,
                positionMs = positionMs,
                sequence = voiceSequence,
                amplitude = amplitude,
                status = "playing",
                viseme = estViseme
            )
        } finally {
            lock.unlock()
        }
    }

    fun updateInstantAmplitude(amplitude: Float, textHint: String = "", positionMs: Long = 0L) {
        lock.lock()
        try {
            val estViseme = LovqCatalog.estimateVisemeFromSpeech(textHint, amplitude, positionMs)
            engine.setSpeakingFrame(amplitude, estViseme)
        } finally {
            lock.unlock()
        }
    }

    fun endLiveVoice(sessionId: Long? = null) {
        lock.lock()
        try {
            val id = sessionId ?: activeVoiceSessionId
            liveClock.end(id)
            if (activeVoiceSessionId == id) activeVoiceSessionId = null
            engine.setSpeakingFrame(0f, null)
            if (engine.state == LovqState.SPEAKING) {
                engine.setState(LovqState.IDLE)
            }
        } finally {
            lock.unlock()
        }
    }

    fun setExpression(name: String) {
        lock.lock()
        try {
            engine.setExpression(name)
        } finally {
            lock.unlock()
        }
    }

    fun setSpeechEmotion(emotion: String) {
        lock.lock()
        try {
            engine.setSpeechEmotion(emotion)
        } finally {
            lock.unlock()
        }
    }

    fun setReducedMotion(reduced: Boolean) {
        lock.lock()
        try {
            engine.motionEnabled = !reduced
        } finally {
            lock.unlock()
        }
    }

    fun setPointerGaze(x: Float, y: Float) {
        lock.lock()
        try {
            engine.setPointerGaze(x, y)
        } finally {
            lock.unlock()
        }
    }

    fun clearPointerGaze() {
        lock.lock()
        try {
            engine.clearPointerGaze()
        } finally {
            lock.unlock()
        }
    }

    fun handleTouch(kind: String): Boolean {
        lock.lock()
        return try {
            engine.handleTouch(kind)
        } finally {
            lock.unlock()
        }
    }

    fun playClip(clipId: String): Boolean {
        lock.lock()
        return try {
            engine.playClip(clipId)
        } finally {
            lock.unlock()
        }
    }

    /**
     * Advances physics & SOUL MOTION by one frame ONLY when at least one UI surface is attached.
     */
    fun stepFrameIfVisible(nowNs: Long = SystemClock.elapsedRealtimeNanos()): LovqFacePose {
        if (visibleSurfaces.get() <= 0) return _pose.value
        val dt = if (lastStepNs == 0L) 0.016f else ((nowNs - lastStepNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
        lastStepNs = nowNs
        lock.lock()
        return try {
            val sample = liveClock.sample()
            if (sample != null && engine.state == LovqState.SPEAKING) {
                engine.setSpeakingFrame(sample.second, sample.first)
            }
            val next = engine.step(dt)
            _pose.value = next
            next
        } finally {
            lock.unlock()
        }
    }
}
