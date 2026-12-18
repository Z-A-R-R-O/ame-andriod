package com.opendroid.ai.core.aora

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class EdgeNavigationTarget(
    val route: String,
    val categoryName: String? = null,
    val requestNonce: Long = System.nanoTime()
)

/**
 * In-process navigation bridge allowing global EDGE overlay controls (e.g., Settings gear)
 * to route directly to native Settings or specific categories inside [MainActivity].
 */
object AoraOverlayNavigationBridge {
    private val _pendingTarget = MutableStateFlow<EdgeNavigationTarget?>(null)
    val pendingTarget: StateFlow<EdgeNavigationTarget?> = _pendingTarget.asStateFlow()

    fun requestSettings(categoryName: String? = null) {
        _pendingTarget.value = EdgeNavigationTarget(route = "settings", categoryName = categoryName)
    }

    fun consumeIfMatches(target: EdgeNavigationTarget) {
        if (_pendingTarget.value?.requestNonce == target.requestNonce) {
            _pendingTarget.value = null
        }
    }
}
