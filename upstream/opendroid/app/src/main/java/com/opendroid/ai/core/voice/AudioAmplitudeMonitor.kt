package com.opendroid.ai.core.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

/**
 * Publishes volatile, normalized RMS amplitude (`0f..1f`) computed solely from real captured
 * audio chunks or recognizer callbacks. Resets to `0f` immediately when capture stops.
 */
class AudioAmplitudeMonitor {
    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    fun updateFromNormalizedPcm(samples: FloatArray, count: Int) {
        if (count <= 0 || samples.isEmpty()) {
            _rmsLevel.value = 0f
            return
        }
        val limit = count.coerceAtMost(samples.size)
        var sumSq = 0.0
        for (i in 0 until limit) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        val rms = sqrt(sumSq / limit).toFloat()
        // Boost soft conversational speech RMS into a legible 0..1 visual range while keeping 0 at silence.
        val scaled = (rms * 4.2f).coerceIn(0f, 1f)
        _rmsLevel.value = if (scaled < 0.015f) 0f else scaled
    }

    fun updateNormalizedLevel(level: Float) {
        _rmsLevel.value = level.coerceIn(0f, 1f)
    }

    fun reset() {
        _rmsLevel.value = 0f
    }
}
