package com.wusper.facial.rec.state

import com.wusper.facial.rec.model.DetectedBox
import com.wusper.facial.rec.model.DetectedSkeleton
import com.wusper.facial.rec.model.PerformanceMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

object ScannerState {
    private val _isAccessibilityEnabled = MutableStateFlow(false)
    val isAccessibilityEnabled: StateFlow<Boolean> = _isAccessibilityEnabled.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _detectFaces = MutableStateFlow(true)
    val detectFaces: StateFlow<Boolean> = _detectFaces.asStateFlow()

    private val _detectBodies = MutableStateFlow(true)
    val detectBodies: StateFlow<Boolean> = _detectBodies.asStateFlow()

    private val _drawSkeleton = MutableStateFlow(true)
    val drawSkeleton: StateFlow<Boolean> = _drawSkeleton.asStateFlow()

    private val _showHud = MutableStateFlow(false)
    val showHud: StateFlow<Boolean> = _showHud.asStateFlow()

    private val _performanceMode = MutableStateFlow(PerformanceMode.BALANCED)
    val performanceMode: StateFlow<PerformanceMode> = _performanceMode.asStateFlow()

    private val _detectedBoxes = MutableStateFlow<List<DetectedBox>>(emptyList())
    val detectedBoxes: StateFlow<List<DetectedBox>> = _detectedBoxes.asStateFlow()

    private val _detectedSkeleton = MutableStateFlow<DetectedSkeleton?>(null)
    val detectedSkeleton: StateFlow<DetectedSkeleton?> = _detectedSkeleton.asStateFlow()

    private val _lastLatencyMs = MutableStateFlow(0L)
    val lastLatencyMs: StateFlow<Long> = _lastLatencyMs.asStateFlow()

    private val _targetCount = MutableStateFlow(0)
    val targetCount: StateFlow<Int> = _targetCount.asStateFlow()

    private val _isIdleSaving = MutableStateFlow(false)
    val isIdleSaving: StateFlow<Boolean> = _isIdleSaving.asStateFlow()

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addOverlayListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeOverlayListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyOverlay() {
        for (l in listeners) {
            l()
        }
    }

    fun setAccessibilityEnabled(enabled: Boolean) {
        _isAccessibilityEnabled.value = enabled
    }

    fun setScanning(scanning: Boolean) {
        _isScanning.value = scanning
        if (!scanning) {
            _isPaused.value = false
            _isIdleSaving.value = false
            updateDetections(emptyList(), null, 0L)
        } else {
            notifyOverlay()
        }
    }

    fun setPaused(paused: Boolean) {
        _isPaused.value = paused
        if (paused) {
            _isIdleSaving.value = false
            updateDetections(emptyList(), null, 0L)
        } else {
            notifyOverlay()
        }
    }

    fun setDetectFaces(enabled: Boolean) {
        _detectFaces.value = enabled
    }

    fun setDetectBodies(enabled: Boolean) {
        _detectBodies.value = enabled
    }

    fun setDrawSkeleton(enabled: Boolean) {
        _drawSkeleton.value = enabled
        if (!enabled) {
            _detectedSkeleton.value = null
        }
        notifyOverlay()
    }

    fun setShowHud(show: Boolean) {
        _showHud.value = show
        notifyOverlay()
    }

    fun setPerformanceMode(mode: PerformanceMode) {
        _performanceMode.value = mode
    }

    fun setIdleSaving(idle: Boolean) {
        _isIdleSaving.value = idle
    }

    fun updateDetections(boxes: List<DetectedBox>, skeleton: DetectedSkeleton?, latencyMs: Long) {
        _detectedBoxes.value = boxes
        _detectedSkeleton.value = skeleton
        _targetCount.value = boxes.size
        _lastLatencyMs.value = latencyMs
        notifyOverlay()
    }
}
