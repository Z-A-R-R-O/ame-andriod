package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.agent.ActionRisk
import com.opendroid.ai.data.models.AiResponseProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Privacy-safe diagnostic telemetry for every cognitive turn (Section 20).
 * Deliberately excludes API keys, credentials, hidden model reasoning, and private message bodies.
 */
data class CognitiveDiagnosticRecord(
    val requestId: String,
    val sessionId: String,
    val timestampMs: Long,
    val category: CognitiveCategory,
    val routePath: RoutePath,
    val providerName: String,
    val modelId: String,
    val reasoningProfile: AiResponseProfile,
    val privacyRequirement: PrivacyRequirement,
    val contextSources: List<String>,
    val riskLevel: ActionRisk,
    val approvalRequired: Boolean,
    val toolDecision: String,
    val orchestrationOverheadMs: Long,
    val providerLatencyMs: Long,
    val totalLatencyMs: Long,
    val cancelled: Boolean,
    val errorCode: String? = null
) {
    fun toRedactedSummary(): String =
        "req=$requestId cat=${category.name} route=${routePath.name} prov=$providerName/$modelId " +
            "prof=${reasoningProfile.name} priv=${privacyRequirement.name} ctx=$contextSources " +
            "risk=${riskLevel.name} approval=$approvalRequired tool=$toolDecision " +
            "orchMs=$orchestrationOverheadMs provMs=$providerLatencyMs totalMs=$totalLatencyMs " +
            "cancelled=$cancelled err=${errorCode ?: "none"}"

    override fun toString(): String = "CognitiveDiagnosticRecord(${toRedactedSummary()})"
}

@Singleton
class NexusDiagnosticsRecorder @Inject constructor() {

    private val lock = Any()
    private val ring = ArrayDeque<CognitiveDiagnosticRecord>(MAX_RECORDS)
    private val _records = MutableStateFlow<List<CognitiveDiagnosticRecord>>(emptyList())
    val records: StateFlow<List<CognitiveDiagnosticRecord>> = _records.asStateFlow()

    private val _latest = MutableStateFlow<CognitiveDiagnosticRecord?>(null)
    val latest: StateFlow<CognitiveDiagnosticRecord?> = _latest.asStateFlow()

    fun record(entry: CognitiveDiagnosticRecord) {
        synchronized(lock) {
            if (ring.size >= MAX_RECORDS) {
                ring.removeFirst()
            }
            ring.addLast(entry)
            _records.value = ring.toList()
            _latest.value = entry
        }
    }

    fun clear() {
        synchronized(lock) {
            ring.clear()
            _records.value = emptyList()
            _latest.value = null
        }
    }

    companion object {
        const val MAX_RECORDS = 100
    }
}
