package run.companion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class GeminiStop(val reason: String) : Exception()

internal fun geminiInputMatches(headset: Boolean, type: Int?) =
    if (headset) headsetInput(type) else type == AudioDeviceInfo.TYPE_BUILTIN_MIC

internal interface LiveAudioSession {
    fun checkPermission()
    suspend fun stream(
        send: (ByteArray, Int) -> Unit,
        receive: suspend (ResearchSpeaker) -> Unit
    )
}

/** One explicit route for both directions. Never stream during route negotiation. */
internal class GeminiLiveAudio(private val context: Context, private val headset: Boolean) : LiveAudioSession {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    @Volatile private var lostFocus = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0) lostFocus = true }.build()

    override fun checkPermission() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw GeminiStop("Allow microphone access to talk")
        if (manager.isMicrophoneMute) throw GeminiStop("Microphone muted in Android")
        if (lostFocus) throw GeminiStop("Audio interrupted · tap to reconnect")
    }

    @Suppress("DEPRECATION")
    override suspend fun stream(
        send: (ByteArray, Int) -> Unit,
        receive: suspend (ResearchSpeaker) -> Unit
    ) {
        checkPermission()
        val previousMode = manager.mode
        val previousSpeaker = manager.isSpeakerphoneOn
        var startedSco = false
        val route = HeadsetRoute(
            focus = { manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED },
            select = {
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= 31) {
                    val selected = manager.availableCommunicationDevices.firstOrNull {
                        if (headset) headsetInput(it.type) else it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    selected != null && manager.setCommunicationDevice(selected)
                } else {
                    manager.isSpeakerphoneOn = !headset
                    val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    if (headset && inputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) {
                        startedSco = true
                        manager.startBluetoothSco()
                        manager.isBluetoothScoOn = true
                    }
                    !headset || inputs.any { headsetInput(it.type) }
                }
            },
            clear = {
                if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
                else {
                    if (startedSco) manager.stopBluetoothSco()
                    manager.isSpeakerphoneOn = previousSpeaker
                }
            },
            resetMode = { manager.mode = previousMode },
            abandon = { manager.abandonAudioFocusRequest(focus) }
        )
        route.open()?.let { throw GeminiStop(if (headset) it else "Phone audio unavailable · retry") }
        try {
            openDevices(send, receive)
        } finally { route.close() }
    }

    private suspend fun openDevices(send: (ByteArray, Int) -> Unit, receive: suspend (ResearchSpeaker) -> Unit) {
        val track = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(24_000)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(AudioTrack.getMinBufferSize(24_000, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(9600)).build()
        try {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw GeminiStop("Microphone permission lost")
            val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16_000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(6400))
            try {
                val echo = runCatching { AcousticEchoCanceler.create(mic.audioSessionId) }.getOrNull()
                try {
                    runCatching { echo?.setEnabled(true) }
                    val speaker = ResearchSpeaker(track, maxBufferFrames = 24_000L * 60)
                    try {
                        track.play()
                        mic.startRecording()
                        val deadline = SystemClock.elapsedRealtime() + 3500L
                        while (!matches(mic, track) && SystemClock.elapsedRealtime() < deadline) delay(40)
                        if (!matches(mic, track)) throw GeminiStop("Check the selected microphone and speaker")
                        coroutineScope {
                            launch { capture(mic, track, send) }
                            receive(speaker)
                        }
                    } finally { speaker.close() }
                } finally { echo?.release() }
            } finally { mic.release() }
        } finally { track.release() }
    }

    private fun matches(mic: AudioRecord, track: AudioTrack): Boolean {
        val output = track.routedDevice?.type
            // Some devices do not expose a track route until the first PCM write. Check
            // Android's selected communication device while waiting for that first reply.
            ?: if (Build.VERSION.SDK_INT >= 31) manager.communicationDevice?.type else null
        return mic.recordingState == AudioRecord.RECORDSTATE_RECORDING &&
            geminiInputMatches(headset, mic.routedDevice?.type) &&
            (if (headset) headsetInput(output) else output == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }

    private suspend fun capture(mic: AudioRecord, track: AudioTrack, send: (ByteArray, Int) -> Unit) {
        val bytes = ByteArray(1280) // At most 40 ms of PCM per message.
        var discard = mic.bufferSizeInFrames * 2
        var lastRead = SystemClock.elapsedRealtime()
        val scope = currentCoroutineContext()
        while (scope.isActive) {
            checkPermission()
            if (!matches(mic, track)) throw GeminiStop("Audio route changed · reconnect")
            val count = mic.read(bytes, 0, bytes.size, AudioRecord.READ_NON_BLOCKING)
            scope.ensureActive()
            if (count < 0 || SystemClock.elapsedRealtime() - lastRead > 3000)
                throw GeminiStop("Microphone stopped · reconnect")
            if (count == 0) {
                delay(15)
                continue
            }
            lastRead = SystemClock.elapsedRealtime()
            if (discard > 0) {
                discard -= count
                continue
            }
            if (!matches(mic, track) || lostFocus) throw GeminiStop("Audio interrupted · reconnect")
            send(bytes, count)
        }
    }
}
