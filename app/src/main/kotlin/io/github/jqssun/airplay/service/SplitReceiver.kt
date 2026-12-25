package io.github.jqssun.airplay.service

import android.content.Context
import io.github.jqssun.airplay.bridge.LogListener
import io.github.jqssun.airplay.bridge.NativeBridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.renderer.AudioRenderer
import io.github.jqssun.airplay.renderer.VideoRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * second, mirroring-only receiver shown beside the main one in split screen;
 * [AirPlayService] owns its native handle lifecycle, this holds everything that is per sender
 */
class SplitReceiver(
    ctx: Context,
    private val log: (String) -> Unit,
    private val onUse: () -> Unit,
    private val onIdle: () -> Unit,
    private val onPin: (String?) -> Unit,
) : RaopCallbackHandler, LogListener {

    val videoRenderer = VideoRenderer(ctx)
    val audioRenderer = AudioRenderer()

    @Volatile private var handle = 0L

    private val _connectionCount = MutableStateFlow(0)
    val connectionCount = _connectionCount.asStateFlow()

    private val _mirroringActive = MutableStateFlow(false)
    val mirroringActive = _mirroringActive.asStateFlow()

    private val _videoAspect = MutableStateFlow(16f / 9f)
    val videoAspect = _videoAspect.asStateFlow()

    private var _gain = 1f
    private var _muted = false

    fun attach(handle: Long) {
        this.handle = handle
        audioRenderer.attachEngine(handle)
    }

    fun setDisplaySize(w: Int, h: Int, fps: Int) {
        if (handle != 0L) NativeBridge.nativeSetDisplaySize(handle, w, h, fps)
    }

    fun release() {
        val h = handle
        handle = 0L
        audioRenderer.detachEngine()
        if (h != 0L) {
            NativeBridge.nativeStop(h)
            NativeBridge.nativeDestroy(h)
        }
        videoRenderer.release()
        _connectionCount.value = 0
        _mirroringActive.value = false
    }

    // only one side is audible: the main receiver wins while it has a sender
    @Synchronized
    fun setMuted(muted: Boolean) {
        _muted = muted
        _applyGain()
    }

    @Synchronized
    private fun _setGain(gain: Float) {
        _gain = gain
        _applyGain()
    }

    private fun _applyGain() = audioRenderer.setClientGain(if (_muted) 0f else _gain)

    override fun onLog(msg: String) = log("[split] $msg")

    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean) =
        videoRenderer.feedFrame(data, ntpTimeNs, isH265)

    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float) {
        onPin(null)
        if (w > 0 && h > 0) {
            _videoAspect.value = w / h
            videoRenderer.setResolution(w.toInt(), h.toInt())
            _mirroringActive.value = true
            onUse()
        }
        log("[split] Video size: ${srcW}x${srcH} -> ${w}x${h}")
    }

    override fun onMirrorRunning(running: Boolean) {
        if (running) onUse()
        if (running) videoRenderer.startSession() else {
            videoRenderer.stopSession()
            _mirroringActive.value = false
        }
    }

    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) {
        onUse()
        onPin(null)
        audioRenderer.start()
        audioRenderer.setFormat(ct, spf)
    }

    // sender volume only scales this side; receiver volume follows the main sender
    override fun onClientVolume(db: Float) = _setGain(AirPlayService.dbToGain(db))
    override fun onClientVolumeQuery(): Float = 0f

    override fun onConnectionInit() {
        _connectionCount.value++
        log("[split] Sender connected (${_connectionCount.value})")
    }

    override fun onConnectionDestroy() {
        _connectionCount.value = (_connectionCount.value - 1).coerceAtLeast(0)
        if (_connectionCount.value == 0) {
            audioRenderer.stop()
            _mirroringActive.value = false
        }
        onIdle()
        log("[split] Sender disconnected (${_connectionCount.value})")
    }

    override fun onConnectionReset(reason: Int) = log("[split] Connection reset: $reason")
    override fun onDisplayPin(pin: String) = onPin(pin)

    // music metadata and airplay video belong to the main receiver
    override fun onAudioTeardown() {}
    override fun onMetadata(data: ByteArray) {}
    override fun onCoverArt(data: ByteArray) {}
    override fun onProgress(start: Long, curr: Long, end: Long) {}
    override fun onDacpId(dacpId: String, activeRemote: String) {}
    override fun onVideoPlay(location: String, startPositionSeconds: Float) {}
    override fun onVideoScrub(positionSeconds: Float) {}
    override fun onVideoRate(rate: Float) {}
    override fun onVideoStop() {}
    override fun onVideoSessionPoll() {}
}
