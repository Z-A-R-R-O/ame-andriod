package com.opendroid.ai.core.lovq

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class LovqState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    PAUSED
}

enum class LovqIdleProfile(val key: String, val glanceScale: Float, val reactionScale: Float) {
    CALM("calm", 1.5f, 1.7f),
    NATURAL("natural", 1.0f, 1.0f),
    PLAYFUL("playful", 0.75f, 0.65f)
}

enum class LovqViseme {
    REST, A, E, I, O, U, M, B, P, F, L, TH, S, SH, R, N, H, LAUGH, SIGH, GASP;

    val isClosure: Boolean
        get() = this == M || this == B || this == P || this == REST
}

data class LovqHeadPose(
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val roll: Float = 0f,
    val breath: Float = 0f,
    val enabled: Boolean = true,
    val gesture: String? = null
)

data class LovqHairPose(
    val regions: List<Pair<Float, Float>> = List(7) { 0f to 0f },
    val enabled: Boolean = true,
    val strength: Float = 0.7f,
    val wind: Float = 0f
)

/**
 * Exact rig vector mirroring LOVQ 0.15.0 `BASE` parameters plus rendered blink, breath,
 * head pose, and 7-region hair inertia offsets.
 */
data class LovqFacePose(
    val eye: Float = 1f,
    val open: Float = 0f,
    val smile: Float = 0f,
    val round: Float = 0f,
    val mouthWidth: Float = 0f,
    val lipPress: Float = 0f,
    val mouthSkew: Float = 0f,
    val teeth: Float = 0f,
    val tongue: Float = 0f,
    val lipBite: Float = 0f,
    val tilt: Float = 0f,
    val gaze: Float = 0f,
    val gazeY: Float = 0f,
    val blush: Float = 0f,
    val cheekPuff: Float = 0f,
    val cheekLift: Float = 0f,
    val cheekAsym: Float = 0f,
    val brow: Float = 0f,
    val browLeft: Float = 0f,
    val browRight: Float = 0f,
    val browAngleLeft: Float = 0f,
    val browAngleRight: Float = 0f,
    val browArch: Float = 0f,
    val tears: Float = 0f,
    val wink: Float = 0f,
    val winkLeft: Float = 0f,
    val blink: Float = 1f,
    val breath: Float = 0f,
    val head: LovqHeadPose = LovqHeadPose(),
    val hair: LovqHairPose = LovqHairPose(),
    val expressionName: String = "Neutral",
    val activeClipLabel: String? = null,
    val activeViseme: LovqViseme? = null,
    val state: LovqState = LovqState.IDLE
)

data class LovqMouthGeometry(
    val width: Float,
    val depth: Float,
    val arc: Float,
    val skew: Float,
    val round: Float,
    val press: Float,
    val teeth: Float,
    val open: Float
)

data class LovqCheekGeometry(
    val puff: Float,
    val lift: Float,
    val blush: Float,
    val sign: Float
)

data class LovqSoulKeyframe(
    val timeNorm: Float,
    val expression: String? = null,
    val faceOverrides: Map<String, Float> = emptyMap(),
    val yaw: Float? = null,
    val pitch: Float? = null,
    val roll: Float? = null
)

data class LovqSoulClip(
    val id: String,
    val label: String,
    val emotion: String,
    val durationSec: Float,
    val isPersonalityStory: Boolean = false,
    val keys: List<LovqSoulKeyframe>
)

data class LovqSpeechEmotionProfile(
    val faceDeltas: Map<String, Float>,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val roll: Float = 0f
)

data class LovqEmotionCue(
    val startMs: Long,
    val endMs: Long,
    val emotion: String,
    val intensity: Float = 1f
)

data class LovqSpeechCue(
    val startMs: Long,
    val endMs: Long,
    val viseme: LovqViseme
)

object LovqMath {
    fun clamp(v: Float, minVal: Float = 0f, maxVal: Float = 1f): Float =
        max(minVal, min(maxVal, v))

    fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    fun smoothstep(t: Float): Float {
        val x = clamp(t)
        return x * x * (3f - 2f * x)
    }

    /** 240 ms continuous blink envelope: quick close, brief contact, smooth reopen. */
    fun blinkOpenness(tSec: Float): Float {
        if (tSec < 0f || tSec >= 0.24f) return 1f
        if (tSec < 0.095f) return 1f - smoothstep(tSec / 0.095f)
        if (tSec < 0.125f) return 0f
        return smoothstep((tSec - 0.125f) / 0.115f)
    }

    fun browShift(p: LovqFacePose, isLeft: Boolean, u: Float): Float {
        val lift = clamp(if (isLeft) p.browLeft else p.browRight, -1f, 1f)
        val angle = clamp((if (isLeft) p.browAngleLeft else p.browAngleRight) - 0.75f * p.brow, -1f, 1f)
        val arch = clamp(p.browArch, -1f, 1f)
        val un = clamp(u)
        return clamp(-lift * 10f - angle * (un - 0.5f) * 22f - arch * sin(PI.toFloat() * un) * 5f, -19f, 19f)
    }

    fun mouthGeometry(p: LovqFacePose): LovqMouthGeometry {
        val o = clamp(p.open)
        val s = clamp(p.smile, -1f, 1f)
        val r = clamp(p.round)
        val press = clamp(p.lipPress)
        val skew = clamp(p.mouthSkew, -1f, 1f)
        val width = clamp(mix(68f + 10f * s, 23f + 15f * o, r) + clamp(p.mouthWidth, -1f, 1f) * 13f, 14f, 94f)
        val depth = clamp(o * (1f - press) * mix(42f, 51f, r), 0f, 53f)
        val arc = mix(5f + 10f * s, 0f, r)
        return LovqMouthGeometry(
            width = width,
            depth = depth,
            arc = arc,
            skew = skew * 5f,
            round = r,
            press = press,
            teeth = clamp(p.teeth) * clamp((depth - 3f) / 12f),
            open = o
        )
    }

    fun cheekGeometry(p: LovqFacePose, isLeft: Boolean): LovqCheekGeometry {
        val sign = if (isLeft) -1f else 1f
        val a = clamp(p.cheekAsym, -1f, 1f)
        return LovqCheekGeometry(
            puff = clamp(p.cheekPuff * (1f + sign * a * 0.30f)),
            lift = clamp(p.cheekLift * (1f + sign * a * 0.35f)),
            blush = clamp(p.blush * (1f + sign * a * 0.12f)),
            sign = sign
        )
    }

    fun expDecay(dt: Float, rate: Float): Float =
        1f - exp((-clamp(dt, 0f, 0.1f) * rate).toDouble()).toFloat()
}

object LovqCatalog {

    val HAIR_REGIONS = listOf("crown", "fringe", "leftOuter", "rightOuter", "leftLock", "rightLock", "underlayer")
    val HAIR_TUNING = listOf(
        Triple(8.0f, 1.0f, 0.25f),
        Triple(10.0f, 0.82f, 0.42f),
        Triple(6.5f, 0.66f, 1.0f),
        Triple(7.0f, 0.70f, 0.94f),
        Triple(9.0f, 0.73f, 0.72f),
        Triple(8.5f, 0.76f, 0.78f),
        Triple(6.0f, 0.85f, 0.48f)
    )

    val GAZE_POINTS = listOf(
        -0.46f to 0.02f, 0.46f to 0.02f,
        -0.32f to -0.34f, 0.32f to -0.34f,
        0.0f to -0.38f, -0.26f to 0.26f,
        0.26f to 0.26f, 0.0f to 0.0f
    )

    val IDLE_REACTIONS = listOf(
        Triple("Curious", 5f, 1.8f),
        Triple("Gentle", 5f, 2.1f),
        Triple("Playful", 3f, 1.35f),
        Triple("Content", 4f, 1.7f),
        Triple("Pout", 2f, 1.3f),
        Triple("Sleepy", 1f, 2.2f),
        Triple("Giggle", 3f, 1.45f),
        Triple("Yawn", 1f, 1.65f)
    )

    val IDLE_EYE_FAMILY = setOf(
        "Neutral", "Gentle", "Caring", "Concerned", "Pout",
        "Nervous", "Embarrassed", "Hurt", "Curious", "Thinking"
    )

    val EYE_TARGETS = mapOf(
        "Happy" to 0.06f, "Excited" to 1.03f, "Surprised" to 1.06f, "Amazed" to 1.04f,
        "Realization" to 1.03f, "Confused" to 0.93f, "Worried" to 0.95f, "Anxious" to 0.93f,
        "Determined" to 0.86f, "Confident" to 0.94f, "Encouraging" to 1f, "Sad" to 0.92f,
        "Lonely" to 0.89f, "Melancholic" to 0.94f, "Angry" to 0.83f, "Annoyed" to 0.85f, "Flustered" to 1.03f
    )

    val PRESETS: Map<String, Map<String, Float>> = linkedMapOf(
        "Neutral" to emptyMap(),
        "Happy" to mapOf("smile" to 1f, "open" to 0.46f, "eye" to 0.76f, "blush" to 0.2f),
        "Excited" to mapOf("smile" to 1f, "open" to 0.85f, "eye" to 1.06f, "blush" to 0.3f),
        "Cheerful" to mapOf("smile" to 1f, "open" to 0.6f, "wink" to 1f, "blush" to 0.2f),
        "Gentle" to mapOf("smile" to 0.45f, "eye" to 0.82f, "blush" to 0.22f),
        "Content" to mapOf("smile" to 0.65f, "eye" to 0.05f, "blush" to 0.15f),
        "Surprised" to mapOf("open" to 0.65f, "round" to 1f, "eye" to 1.12f, "brow" to -0.6f),
        "Amazed" to mapOf("open" to 0.8f, "round" to 0.8f, "eye" to 1.08f, "brow" to -0.4f),
        "Curious" to mapOf("open" to 0.14f, "round" to 0.9f, "tilt" to 7f, "brow" to -0.25f, "gaze" to 0.35f),
        "Confused" to mapOf("smile" to -0.55f, "eye" to 0.85f, "brow" to 0.6f, "tilt" to -6f),
        "Thinking" to mapOf("open" to 0.05f, "smile" to -0.12f, "gaze" to 0.45f, "gazeY" to -0.38f, "tilt" to -4f),
        "Realization" to mapOf("smile" to 0.7f, "open" to 0.6f, "eye" to 1.06f, "brow" to -0.35f),
        "Concerned" to mapOf("smile" to -0.5f, "open" to 0.18f, "brow" to -0.35f, "eye" to 0.88f),
        "Worried" to mapOf("smile" to -0.65f, "open" to 0.25f, "brow" to 0.25f, "eye" to 0.9f),
        "Anxious" to mapOf("smile" to -0.7f, "blush" to 0.8f, "eye" to 0.83f, "brow" to 0.3f),
        "Nervous" to mapOf("smile" to 0.25f, "gaze" to 0.48f, "blush" to 0.45f, "eye" to 0.92f),
        "Relieved" to mapOf("smile" to 0.45f, "eye" to 0.03f, "tilt" to 2f),
        "Proud" to mapOf("smile" to 0.55f, "eye" to 0.12f, "tilt" to -3f),
        "Determined" to mapOf("smile" to -0.35f, "brow" to 0.85f, "eye" to 0.78f),
        "Confident" to mapOf("smile" to 0.7f, "eye" to 0.75f, "brow" to 0.35f, "tilt" to 3f),
        "Encouraging" to mapOf("smile" to 0.85f, "open" to 0.45f, "eye" to 0.9f),
        "Caring" to mapOf("smile" to 0.5f, "eye" to 0.88f, "blush" to 0.35f),
        "Affectionate" to mapOf("smile" to 0.85f, "eye" to 0.03f, "blush" to 0.8f, "tilt" to 4f),
        "Happy tears" to mapOf("smile" to 1f, "open" to 0.7f, "eye" to 0.03f, "tears" to 0.8f),
        "Sad" to mapOf("smile" to -0.75f, "eye" to 0.7f, "tilt" to -2f, "brow" to -0.3f),
        "Disappointed" to mapOf("smile" to -0.6f, "eye" to 0.02f, "tilt" to -5f),
        "Hurt" to mapOf("smile" to -0.75f, "eye" to 0.92f, "tears" to 0.8f, "blush" to 0.3f),
        "Crying" to mapOf("smile" to -0.85f, "open" to 0.85f, "eye" to 0.02f, "tears" to 1f),
        "Lonely" to mapOf("smile" to -0.55f, "eye" to 0.6f, "gaze" to -0.45f, "gazeY" to 0.35f),
        "Melancholic" to mapOf("smile" to -0.3f, "eye" to 0.8f, "gaze" to 0.52f, "gazeY" to -0.34f, "tilt" to 5f),
        "Angry" to mapOf("smile" to -0.9f, "open" to 0.65f, "brow" to 1f, "eye" to 0.8f),
        "Frustrated" to mapOf("smile" to -0.8f, "eye" to 0.03f, "brow" to 0.7f),
        "Annoyed" to mapOf("smile" to -0.65f, "eye" to 0.58f, "brow" to 0.7f, "gaze" to 0.4f),
        "Embarrassed" to mapOf("smile" to 0.15f, "eye" to 0.65f, "blush" to 1f, "gaze" to -0.46f),
        "Flustered" to mapOf("smile" to -0.3f, "open" to 0.2f, "round" to 0.7f, "eye" to 1.05f, "blush" to 1f),
        "Playful" to mapOf("smile" to 1f, "open" to 0.48f, "wink" to 1f, "tilt" to 6f, "blush" to 0.4f),
        "Pout" to mapOf("smile" to -0.8f, "round" to 1f, "open" to 0.12f, "blush" to 0.5f),
        "Sleepy" to mapOf("eye" to 0.32f, "smile" to 0.1f, "tilt" to -5f),
        "Yawn" to mapOf("eye" to 0.1f, "open" to 0.9f, "round" to 1f, "tilt" to -4f),
        "Giggle" to mapOf("eye" to 0.03f, "smile" to 1f, "open" to 0.65f, "blush" to 0.55f, "tilt" to 3f)
    )

    val BROW_POSES: Map<String, FloatArray> = mapOf(
        "Neutral" to floatArrayOf(0f, 0f, 0f, 0f, 0f),
        "Happy" to floatArrayOf(0.12f, 0.12f, 0.02f, 0.02f, 0.18f),
        "Excited" to floatArrayOf(0.68f, 0.68f, 0.12f, 0.12f, 0.25f),
        "Cheerful" to floatArrayOf(0.25f, 0.1f, 0.1f, 0f, 0.2f),
        "Gentle" to floatArrayOf(0.05f, 0.05f, 0.04f, 0.04f, 0.05f),
        "Content" to floatArrayOf(-0.12f, -0.12f, 0.04f, 0.04f, 0f),
        "Surprised" to floatArrayOf(0.92f, 0.92f, 0.10f, 0.10f, 0.4f),
        "Amazed" to floatArrayOf(0.78f, 0.78f, 0.12f, 0.12f, 0.35f),
        "Curious" to floatArrayOf(0.65f, 0.08f, 0.18f, -0.12f, 0.2f),
        "Confused" to floatArrayOf(0.55f, -0.34f, 0.28f, -0.35f, 0.05f),
        "Thinking" to floatArrayOf(0.4f, -0.15f, 0.15f, -0.2f, 0.12f),
        "Realization" to floatArrayOf(0.75f, 0.72f, 0.14f, 0.14f, 0.25f),
        "Concerned" to floatArrayOf(0.12f, 0.12f, 0.62f, 0.62f, -0.04f),
        "Worried" to floatArrayOf(0.20f, 0.20f, 0.9f, 0.9f, -0.1f),
        "Anxious" to floatArrayOf(0.10f, 0.13f, 0.72f, 0.8f, -0.08f),
        "Nervous" to floatArrayOf(0.35f, 0.04f, 0.5f, 0.25f, 0.1f),
        "Relieved" to floatArrayOf(-0.13f, -0.13f, 0.18f, 0.18f, 0f),
        "Proud" to floatArrayOf(0.12f, 0.24f, -0.12f, -0.15f, 0.12f),
        "Determined" to floatArrayOf(-0.35f, -0.35f, -0.78f, -0.78f, -0.15f),
        "Confident" to floatArrayOf(0.28f, -0.16f, 0.06f, -0.4f, 0.08f),
        "Encouraging" to floatArrayOf(0.38f, 0.38f, 0.18f, 0.18f, 0.2f),
        "Caring" to floatArrayOf(0.08f, 0.08f, 0.32f, 0.32f, 0.03f),
        "Affectionate" to floatArrayOf(0.08f, 0.08f, 0.1f, 0.1f, 0.14f),
        "Happy tears" to floatArrayOf(0.25f, 0.25f, 0.42f, 0.42f, 0.1f),
        "Sad" to floatArrayOf(0.03f, 0.03f, 0.85f, 0.85f, -0.1f),
        "Disappointed" to floatArrayOf(-0.25f, -0.25f, 0.65f, 0.65f, -0.1f),
        "Hurt" to floatArrayOf(0.2f, 0.2f, 0.95f, 0.95f, -0.08f),
        "Crying" to floatArrayOf(0.27f, 0.27f, 1f, 1f, -0.12f),
        "Lonely" to floatArrayOf(-0.1f, -0.12f, 0.62f, 0.62f, -0.12f),
        "Melancholic" to floatArrayOf(0.03f, -0.08f, 0.48f, 0.6f, -0.1f),
        "Angry" to floatArrayOf(-0.45f, -0.45f, -1f, -1f, -0.2f),
        "Frustrated" to floatArrayOf(-0.45f, -0.4f, -0.8f, -0.85f, -0.15f),
        "Annoyed" to floatArrayOf(-0.32f, -0.18f, -0.65f, -0.4f, -0.12f),
        "Embarrassed" to floatArrayOf(0.06f, -0.08f, 0.5f, 0.55f, 0.04f),
        "Flustered" to floatArrayOf(0.72f, 0.58f, 0.7f, 0.6f, 0.18f),
        "Playful" to floatArrayOf(0.5f, -0.08f, 0.12f, -0.3f, 0.2f),
        "Pout" to floatArrayOf(-0.08f, -0.08f, 0.32f, 0.32f, -0.05f),
        "Sleepy" to floatArrayOf(-0.3f, -0.3f, 0.15f, 0.15f, -0.1f),
        "Yawn" to floatArrayOf(0.22f, 0.22f, 0.4f, 0.4f, 0.1f),
        "Giggle" to floatArrayOf(0.18f, 0.18f, 0.12f, 0.12f, 0.15f)
    )

    val MOUTH_POSES: Map<String, Map<String, Float>> = mapOf(
        "Happy" to mapOf("teeth" to 0.85f),
        "Excited" to mapOf("teeth" to 1f, "mouthWidth" to 0.38f),
        "Cheerful" to mapOf("teeth" to 0.8f, "mouthWidth" to 0.15f),
        "Encouraging" to mapOf("teeth" to 0.6f),
        "Realization" to mapOf("teeth" to 0.65f),
        "Playful" to mapOf("teeth" to 0.6f, "mouthSkew" to 0.18f),
        "Giggle" to mapOf("teeth" to 0.65f, "mouthWidth" to 0.15f),
        "Happy tears" to mapOf("teeth" to 0.9f),
        "Pout" to mapOf("open" to 0f, "round" to 0.65f, "lipPress" to 0.8f, "mouthWidth" to -0.48f),
        "Anxious" to mapOf("lipPress" to 0.5f, "mouthSkew" to 0.12f),
        "Confused" to mapOf("mouthSkew" to 0.35f),
        "Confident" to mapOf("mouthSkew" to 0.3f),
        "Nervous" to mapOf("mouthSkew" to 0.18f),
        "Frustrated" to mapOf("lipPress" to 0.75f),
        "Angry" to mapOf("teeth" to 0.3f, "mouthWidth" to 0.18f),
        "Crying" to mapOf("mouthWidth" to 0.3f),
        "Sleepy" to mapOf("lipPress" to 0.08f),
        "Yawn" to mapOf("round" to 1f, "mouthWidth" to 0.1f),
        "Embarrassed" to mapOf("mouthSkew" to 0.1f, "lipPress" to 0.2f)
    )

    val CHEEK_POSES: Map<String, Map<String, Float>> = mapOf(
        "Happy" to mapOf("cheekLift" to 0.65f),
        "Excited" to mapOf("cheekLift" to 0.8f),
        "Cheerful" to mapOf("cheekLift" to 0.6f, "cheekAsym" to 0.22f),
        "Gentle" to mapOf("cheekLift" to 0.2f),
        "Content" to mapOf("cheekLift" to 0.25f),
        "Caring" to mapOf("cheekLift" to 0.2f),
        "Affectionate" to mapOf("cheekLift" to 0.55f),
        "Happy tears" to mapOf("cheekLift" to 0.8f),
        "Encouraging" to mapOf("cheekLift" to 0.45f),
        "Playful" to mapOf("cheekLift" to 0.65f, "cheekAsym" to 0.38f),
        "Giggle" to mapOf("cheekLift" to 0.78f),
        "Pout" to mapOf("cheekPuff" to 0.85f, "cheekLift" to 0.12f),
        "Embarrassed" to mapOf("cheekPuff" to 0.17f),
        "Flustered" to mapOf("cheekPuff" to 0.12f),
        "Annoyed" to mapOf("cheekPuff" to 0.28f),
        "Frustrated" to mapOf("cheekPuff" to 0.22f),
        "Confident" to mapOf("cheekLift" to 0.28f, "cheekAsym" to 0.38f),
        "Nervous" to mapOf("cheekLift" to 0.12f, "cheekAsym" to -0.15f)
    )

    val SPEECH_EMOTIONS: Map<String, LovqSpeechEmotionProfile> = mapOf(
        "neutral" to LovqSpeechEmotionProfile(
            mapOf("smile" to 0.09f, "browLeft" to 0.04f, "browRight" to 0.04f, "cheekLift" to 0.04f)
        ),
        "warm" to LovqSpeechEmotionProfile(
            mapOf("smile" to 0.46f, "eye" to -0.09f, "browLeft" to 0.12f, "browRight" to 0.12f, "browAngleLeft" to 0.16f, "browAngleRight" to 0.16f, "cheekLift" to 0.25f, "blush" to 0.16f),
            yaw = 0.045f, pitch = 0.04f, roll = 1.5f
        ),
        "joyful" to LovqSpeechEmotionProfile(
            mapOf("smile" to 0.65f, "eye" to -0.34f, "browLeft" to 0.23f, "browRight" to 0.23f, "browArch" to 0.18f, "cheekLift" to 0.48f, "blush" to 0.24f),
            yaw = 0.025f, pitch = -0.09f, roll = -1.5f
        ),
        "curious" to LovqSpeechEmotionProfile(
            mapOf("smile" to 0.13f, "eye" to 0.04f, "browLeft" to 0.48f, "browRight" to 0.06f, "browAngleLeft" to 0.2f, "gaze" to 0.22f, "gazeY" to -0.12f),
            yaw = 0.15f, pitch = -0.1f, roll = 2.6f
        ),
        "thoughtful" to LovqSpeechEmotionProfile(
            mapOf("smile" to -0.1f, "eye" to -0.13f, "browLeft" to 0.24f, "browRight" to -0.06f, "browAngleLeft" to 0.15f, "gaze" to -0.25f, "gazeY" to -0.27f),
            yaw = -0.13f, pitch = -0.11f, roll = -1.8f
        ),
        "concerned" to LovqSpeechEmotionProfile(
            mapOf("smile" to -0.39f, "eye" to -0.07f, "browLeft" to 0.09f, "browRight" to 0.09f, "browAngleLeft" to 0.63f, "browAngleRight" to 0.63f, "gazeY" to 0.11f),
            yaw = 0f, pitch = 0.11f, roll = 1.1f
        ),
        "excited" to LovqSpeechEmotionProfile(
            mapOf("smile" to 0.54f, "eye" to 0.06f, "browLeft" to 0.55f, "browRight" to 0.55f, "browArch" to 0.24f, "cheekLift" to 0.34f, "blush" to 0.2f),
            yaw = 0f, pitch = -0.15f, roll = -1f
        ),
        "playful" to LovqSpeechEmotionProfile(
            mapOf("smile" to 0.48f, "eye" to -0.16f, "browLeft" to 0.35f, "browRight" to -0.06f, "browArch" to 0.12f, "cheekLift" to 0.29f, "cheekAsym" to 0.25f, "blush" to 0.18f, "gaze" to 0.12f),
            yaw = 0.07f, pitch = 0.035f, roll = 2.3f
        ),
        "serious" to LovqSpeechEmotionProfile(
            mapOf("smile" to -0.23f, "eye" to -0.08f, "browLeft" to -0.18f, "browRight" to -0.18f, "browAngleLeft" to -0.42f, "browAngleRight" to -0.42f),
            yaw = 0f, pitch = 0.08f, roll = 0f
        )
    )

    val VISEME_SHAPES: Map<LovqViseme, Map<String, Float>> = mapOf(
        LovqViseme.REST to mapOf("open" to 0f, "round" to 0f, "mouthWidth" to 0f, "teeth" to 0f, "lipPress" to 0f),
        LovqViseme.A to mapOf("open" to 0.82f, "round" to 0.1f, "mouthWidth" to 0.15f, "teeth" to 0.24f, "lipPress" to 0f),
        LovqViseme.E to mapOf("open" to 0.38f, "round" to 0f, "mouthWidth" to 0.6f, "teeth" to 0.8f, "lipPress" to 0f),
        LovqViseme.I to mapOf("open" to 0.22f, "round" to 0f, "mouthWidth" to 0.78f, "teeth" to 0.68f, "lipPress" to 0f),
        LovqViseme.O to mapOf("open" to 0.65f, "round" to 1f, "mouthWidth" to -0.1f, "teeth" to 0f, "lipPress" to 0f),
        LovqViseme.U to mapOf("open" to 0.28f, "round" to 1f, "mouthWidth" to -0.55f, "teeth" to 0f, "lipPress" to 0f),
        LovqViseme.M to mapOf("open" to 0f, "round" to 0.05f, "mouthWidth" to -0.05f, "teeth" to 0f, "lipPress" to 0.75f),
        LovqViseme.B to mapOf("open" to 0f, "round" to 0.05f, "mouthWidth" to -0.05f, "teeth" to 0f, "lipPress" to 0.9f),
        LovqViseme.P to mapOf("open" to 0f, "round" to 0.18f, "mouthWidth" to -0.22f, "teeth" to 0f, "lipPress" to 1f),
        LovqViseme.F to mapOf("open" to 0.12f, "round" to 0f, "mouthWidth" to 0.15f, "teeth" to 0.95f, "lipPress" to 0.28f, "lipBite" to 0.85f),
        LovqViseme.L to mapOf("open" to 0.32f, "round" to 0.05f, "mouthWidth" to 0.2f, "teeth" to 0.48f, "lipPress" to 0f, "tongue" to 0.55f),
        LovqViseme.TH to mapOf("open" to 0.2f, "round" to 0f, "mouthWidth" to 0.22f, "teeth" to 0.4f, "lipPress" to 0f, "tongue" to 0.85f),
        LovqViseme.S to mapOf("open" to 0.12f, "round" to 0f, "mouthWidth" to 0.4f, "teeth" to 0.95f, "lipPress" to 0f),
        LovqViseme.SH to mapOf("open" to 0.19f, "round" to 0.6f, "mouthWidth" to -0.32f, "teeth" to 0.4f, "lipPress" to 0f),
        LovqViseme.R to mapOf("open" to 0.26f, "round" to 0.45f, "mouthWidth" to -0.16f, "teeth" to 0.1f, "lipPress" to 0f),
        LovqViseme.N to mapOf("open" to 0.18f, "round" to 0f, "mouthWidth" to 0.12f, "teeth" to 0.3f, "lipPress" to 0f),
        LovqViseme.H to mapOf("open" to 0.3f, "round" to 0.08f, "mouthWidth" to 0.02f, "teeth" to 0.1f, "lipPress" to 0f),
        LovqViseme.LAUGH to mapOf("open" to 0.7f, "round" to 0.07f, "mouthWidth" to 0.35f, "teeth" to 0.62f, "lipPress" to 0f),
        LovqViseme.SIGH to mapOf("open" to 0.3f, "round" to 0.12f, "mouthWidth" to -0.1f, "teeth" to 0.06f, "lipPress" to 0f),
        LovqViseme.GASP to mapOf("open" to 0.65f, "round" to 0.78f, "mouthWidth" to -0.08f, "teeth" to 0.03f, "lipPress" to 0f)
    )

    val SOUL_CLIPS: Map<String, LovqSoulClip> = listOf(
        LovqSoulClip("delight", "Delighted", "Happy", 2.7f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.12f, "Surprised", mapOf("open" to 0.28f, "browLeft" to 0.45f, "browRight" to 0.45f)),
            LovqSoulKeyframe(0.33f, "Happy", mapOf("open" to 0.6f, "tilt" to 2f), pitch = 0.16f),
            LovqSoulKeyframe(0.58f, "Giggle", mapOf("open" to 0.42f, "tilt" to -3f), pitch = 0.09f),
            LovqSoulKeyframe(0.79f, "Gentle", mapOf("smile" to 0.65f, "blush" to 0.25f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("curiosity", "Curious glance", "Curious", 2.8f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.11f, "Neutral", mapOf("gaze" to 0.6f, "gazeY" to -0.22f)),
            LovqSoulKeyframe(0.3f, "Curious", mapOf("tilt" to 4f, "open" to 0.08f), yaw = 0.27f),
            LovqSoulKeyframe(0.61f, "Curious", mapOf("gaze" to 0.5f, "gazeY" to -0.45f, "tilt" to 5f), yaw = 0.22f),
            LovqSoulKeyframe(0.8f, "Gentle", mapOf("gaze" to 0.08f, "tilt" to 1f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("giggle", "Little giggle", "Giggle", 2.4f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.16f, "Gentle", mapOf("smile" to 0.7f, "blush" to 0.3f)),
            LovqSoulKeyframe(0.33f, "Giggle", mapOf("open" to 0.68f, "tilt" to 3f), pitch = 0.14f),
            LovqSoulKeyframe(0.54f, "Giggle", mapOf("open" to 0.54f, "tilt" to -2f), pitch = 0.06f),
            LovqSoulKeyframe(0.72f, "Happy", mapOf("open" to 0.18f, "smile" to 0.9f)),
            LovqSoulKeyframe(0.86f, "Gentle"),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("pout", "Cheeky pout", "Pout", 2.65f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.14f, "Surprised", mapOf("open" to 0.12f)),
            LovqSoulKeyframe(0.34f, "Pout", mapOf("cheekPuff" to 0.95f, "tilt" to -3f)),
            LovqSoulKeyframe(0.59f, "Pout", mapOf("gaze" to -0.38f, "cheekAsym" to 0.25f)),
            LovqSoulKeyframe(0.78f, "Playful", mapOf("wink" to 0f, "open" to 0.08f, "smile" to 0.65f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("sleepy", "Sleepy yawn", "Yawn", 3.4f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.19f, "Sleepy", mapOf("tilt" to -2f, "gazeY" to 0.2f), pitch = 0.13f),
            LovqSoulKeyframe(0.4f, "Yawn", mapOf("open" to 0.78f, "tilt" to -4f), pitch = -0.16f),
            LovqSoulKeyframe(0.57f, "Yawn", mapOf("open" to 0.9f), pitch = -0.1f),
            LovqSoulKeyframe(0.76f, "Sleepy", mapOf("eye" to 0.45f, "open" to 0f)),
            LovqSoulKeyframe(0.9f, "Gentle"),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("wink", "Playful wink", "Playful", 2.25f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.15f, "Confident", mapOf("wink" to 0f, "smile" to 0.55f)),
            LovqSoulKeyframe(0.36f, "Playful", mapOf("wink" to 1f, "open" to 0.25f, "tilt" to 4f)),
            LovqSoulKeyframe(0.56f, "Playful", mapOf("wink" to 1f, "open" to 0.12f, "tilt" to 3f)),
            LovqSoulKeyframe(0.74f, "Gentle", mapOf("smile" to 0.65f, "wink" to 0f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("shy", "Shy thank-you", "Embarrassed", 3.1f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.16f, "Surprised", mapOf("open" to 0.13f, "blush" to 0.2f)),
            LovqSoulKeyframe(0.38f, "Embarrassed", mapOf("gaze" to -0.45f, "gazeY" to 0.35f, "smile" to 0.32f), pitch = 0.19f),
            LovqSoulKeyframe(0.61f, "Affectionate", mapOf("eye" to 0.22f, "open" to 0.13f, "tilt" to 3f, "blush" to 0.75f)),
            LovqSoulKeyframe(0.8f, "Gentle", mapOf("smile" to 0.6f, "blush" to 0.4f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("comfort", "Gentle reassurance", "Caring", 3.3f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.2f, "Concerned", mapOf("open" to 0f, "smile" to -0.2f)),
            LovqSoulKeyframe(0.42f, "Caring", mapOf("smile" to 0.35f, "tilt" to 2f), pitch = 0.19f),
            LovqSoulKeyframe(0.66f, "Caring", mapOf("smile" to 0.6f), pitch = -0.04f),
            LovqSoulKeyframe(0.85f, "Gentle"),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("surprise", "Oh! Realization", "Realization", 2.6f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.13f, "Surprised", mapOf("open" to 0.45f), pitch = -0.14f),
            LovqSoulKeyframe(0.35f, "Amazed", mapOf("open" to 0.65f)),
            LovqSoulKeyframe(0.57f, "Realization", mapOf("open" to 0.45f, "smile" to 0.7f), pitch = 0.18f),
            LovqSoulKeyframe(0.8f, "Encouraging", mapOf("open" to 0.1f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("relief", "Soft sigh", "Relieved", 3.0f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.19f, "Thinking", mapOf("gazeY" to -0.25f, "open" to 0.04f)),
            LovqSoulKeyframe(0.42f, "Relieved", mapOf("open" to 0.12f, "round" to 0.5f), pitch = 0.2f),
            LovqSoulKeyframe(0.65f, "Content", mapOf("eye" to 0.13f, "open" to 0f), pitch = 0.07f),
            LovqSoulKeyframe(0.85f, "Gentle"),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("smile", "Warm smile", "Gentle", 2.6f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.2f, "Gentle", mapOf("smile" to 0.3f)),
            LovqSoulKeyframe(0.46f, "Gentle", mapOf("smile" to 0.6f, "cheekLift" to 0.3f, "blush" to 0.28f)),
            LovqSoulKeyframe(0.7f, "Gentle", mapOf("smile" to 0.45f, "blush" to 0.2f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("rest", "Quiet contentment", "Content", 2.7f, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.21f, "Gentle"),
            LovqSoulKeyframe(0.43f, "Content", mapOf("eye" to 0.06f, "smile" to 0.45f)),
            LovqSoulKeyframe(0.69f, "Content", mapOf("eye" to 0.2f)),
            LovqSoulKeyframe(0.86f, "Gentle"),
            LovqSoulKeyframe(1f)
        )),
        // 6 Personality clips
        LovqSoulClip("peek", "Sneaky peek", "Curious", 2.9f, isPersonalityStory = true, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.12f, "Neutral", mapOf("gaze" to -0.72f, "gazeY" to -0.15f)),
            LovqSoulKeyframe(0.34f, "Curious", mapOf("gaze" to -0.65f, "tilt" to -4f, "open" to 0f), yaw = -0.28f),
            LovqSoulKeyframe(0.56f, "Confident", mapOf("gaze" to 0.25f, "smile" to 0.65f, "browLeft" to 0.45f, "tilt" to -2f)),
            LovqSoulKeyframe(0.78f, "Gentle", mapOf("smile" to 0.5f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("smug", "Cheeky little grin", "Confident", 2.5f, isPersonalityStory = true, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.18f, "Curious", mapOf("gaze" to 0.4f, "open" to 0f)),
            LovqSoulKeyframe(0.4f, "Confident", mapOf("smile" to 0.8f, "mouthSkew" to 0.55f, "cheekAsym" to 0.45f, "browRight" to 0.35f, "eye" to 0.95f, "tilt" to 3f)),
            LovqSoulKeyframe(0.62f, "Playful", mapOf("wink" to 1f, "open" to 0.1f, "smile" to 0.7f, "tilt" to 4f)),
            LovqSoulKeyframe(0.8f, "Gentle", mapOf("smile" to 0.35f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("boop", "Boop!", "Surprised", 1.9f, isPersonalityStory = true, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.10f, "Surprised", mapOf("open" to 0.25f, "round" to 1f, "eye" to 1.05f), pitch = -0.2f),
            LovqSoulKeyframe(0.28f, "Curious", mapOf("open" to 0.05f, "tilt" to 3f)),
            LovqSoulKeyframe(0.48f, "Happy", mapOf("eye" to 0.08f, "open" to 0.25f, "smile" to 0.85f, "blush" to 0.35f), pitch = 0.12f),
            LovqSoulKeyframe(0.76f, "Gentle", mapOf("smile" to 0.55f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("doubletake", "Wait, what?", "Confused", 2.65f, isPersonalityStory = true, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.12f, "Neutral", mapOf("gaze" to 0.6f)),
            LovqSoulKeyframe(0.28f, "Curious", mapOf("gaze" to -0.6f, "tilt" to -3f), yaw = -0.18f),
            LovqSoulKeyframe(0.48f, "Confused", mapOf("gaze" to 0f, "eye" to 1f, "open" to 0.09f, "browLeft" to 0.75f, "browRight" to -0.24f, "tilt" to 4f)),
            LovqSoulKeyframe(0.72f, "Confident", mapOf("smile" to 0.45f, "eye" to 1f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("drowse", "Sleepy little blink", "Sleepy", 3.7f, isPersonalityStory = true, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.18f, "Sleepy", mapOf("eye" to 0.62f, "tilt" to -2f)),
            LovqSoulKeyframe(0.37f, "Sleepy", mapOf("eye" to 0.08f, "tilt" to -4f), pitch = 0.23f),
            LovqSoulKeyframe(0.54f, "Surprised", mapOf("eye" to 1.04f, "open" to 0.15f), pitch = -0.09f),
            LovqSoulKeyframe(0.74f, "Gentle", mapOf("smile" to 0.4f, "eye" to 0.94f)),
            LovqSoulKeyframe(1f)
        )),
        LovqSoulClip("fluster", "Shy little smile", "Embarrassed", 3.0f, isPersonalityStory = true, keys = listOf(
            LovqSoulKeyframe(0f),
            LovqSoulKeyframe(0.14f, "Surprised", mapOf("open" to 0.1f, "blush" to 0.25f)),
            LovqSoulKeyframe(0.33f, "Embarrassed", mapOf("gaze" to -0.55f, "gazeY" to 0.28f, "smile" to 0.25f, "blush" to 0.8f), pitch = 0.12f),
            LovqSoulKeyframe(0.58f, "Affectionate", mapOf("eye" to 0.08f, "smile" to 0.7f, "tilt" to 3f, "blush" to 0.75f)),
            LovqSoulKeyframe(0.8f, "Gentle", mapOf("smile" to 0.45f, "blush" to 0.35f)),
            LovqSoulKeyframe(1f)
        ))
    ).associateBy { it.id }

    val SOUL_IDLE_MAP = mapOf(
        "Curious" to "curiosity",
        "Gentle" to "smile",
        "Playful" to "wink",
        "Content" to "rest",
        "Pout" to "pout",
        "Sleepy" to "sleepy",
        "Giggle" to "giggle",
        "Yawn" to "sleepy",
        "Happy" to "delight",
        "Embarrassed" to "shy",
        "Caring" to "comfort",
        "Surprised" to "surprise",
        "Relieved" to "relief",
        "Realization" to "surprise"
    )

    fun mapBloomToSpeechEmotion(
        emotion: TentativeEmotion,
        mode: AmePersonalityMode
    ): String = when (emotion) {
        TentativeEmotion.HAPPY,
        TentativeEmotion.AMUSEMENT,
        TentativeEmotion.GRATITUDE -> "joyful"
        TentativeEmotion.EXCITED,
        TentativeEmotion.SURPRISE -> "excited"
        TentativeEmotion.PLAYFUL -> "playful"
        TentativeEmotion.AFFECTIONATE -> "warm"
        TentativeEmotion.TIRED,
        TentativeEmotion.SAD,
        TentativeEmotion.CONCERN,
        TentativeEmotion.WORRIED,
        TentativeEmotion.FRUSTRATED,
        TentativeEmotion.DISAPPOINTED -> "concerned"
        TentativeEmotion.CURIOUS -> "curious"
        TentativeEmotion.FOCUSED,
        TentativeEmotion.THOUGHTFUL -> "thoughtful"
        TentativeEmotion.CALM -> "warm"
        TentativeEmotion.UNCERTAIN,
        TentativeEmotion.NEUTRAL -> when (mode) {
            AmePersonalityMode.PLAYFUL -> "playful"
            AmePersonalityMode.CARING -> "warm"
            AmePersonalityMode.FOCUSED -> "serious"
            else -> "warm"
        }
    }

    fun resolvePose(name: String): LovqFacePose {
        val preset = PRESETS[name] ?: emptyMap()
        val eyeTarget = if (name in IDLE_EYE_FAMILY) 1f else EYE_TARGETS[name] ?: preset["eye"] ?: 1f
        val brows = BROW_POSES[name] ?: FloatArray(5)
        val mouth = MOUTH_POSES[name] ?: emptyMap()
        val cheek = CHEEK_POSES[name] ?: emptyMap()
        val merged = LinkedHashMap<String, Float>()
        merged.putAll(preset)
        merged.putAll(mouth)
        merged.putAll(cheek)
        return LovqFacePose(
            eye = eyeTarget,
            open = merged["open"] ?: 0f,
            smile = merged["smile"] ?: 0f,
            round = merged["round"] ?: 0f,
            mouthWidth = merged["mouthWidth"] ?: 0f,
            lipPress = merged["lipPress"] ?: 0f,
            mouthSkew = merged["mouthSkew"] ?: 0f,
            teeth = merged["teeth"] ?: 0f,
            tongue = merged["tongue"] ?: 0f,
            lipBite = merged["lipBite"] ?: 0f,
            tilt = merged["tilt"] ?: 0f,
            gaze = merged["gaze"] ?: 0f,
            gazeY = merged["gazeY"] ?: 0f,
            blush = merged["blush"] ?: 0f,
            cheekPuff = merged["cheekPuff"] ?: 0f,
            cheekLift = merged["cheekLift"] ?: 0f,
            cheekAsym = merged["cheekAsym"] ?: 0f,
            brow = merged["brow"] ?: 0f,
            browLeft = brows[0],
            browRight = brows[1],
            browAngleLeft = brows[2],
            browAngleRight = brows[3],
            browArch = brows[4],
            tears = merged["tears"] ?: 0f,
            wink = merged["wink"] ?: 0f,
            winkLeft = merged["winkLeft"] ?: 0f,
            expressionName = name
        )
    }

    /**
     * Derives quick acoustic speech visemes from an energy envelope and optional text cue,
     * falling back cleanly to `REST` during silence.
     */
    fun estimateVisemeFromSpeech(textHint: String, amplitude: Float, phaseMs: Long): LovqViseme {
        val amp = LovqMath.clamp(amplitude)
        if (amp < 0.025f) return LovqViseme.REST
        val lower = textHint.lowercase()
        if (lower.contains("haha") || lower.contains("hehe")) return LovqViseme.LAUGH
        if (lower.contains("aww") || lower.contains("hmm")) return LovqViseme.M
        return when (((phaseMs / 85L) % 6L).toInt()) {
            0 -> if (amp > 0.45f) LovqViseme.A else LovqViseme.E
            1 -> LovqViseme.O
            2 -> LovqViseme.I
            3 -> LovqViseme.L
            4 -> LovqViseme.E
            else -> if (amp > 0.55f) LovqViseme.A else LovqViseme.U
        }
    }
}
