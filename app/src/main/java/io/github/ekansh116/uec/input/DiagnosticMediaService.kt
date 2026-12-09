package io.github.ekansh116.uec.input

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import io.github.ekansh116.uec.action.AccessibilityActionExecutor
import io.github.ekansh116.uec.diagnostics.DiagnosticExecutors
import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.diagnostics.EventSource
import io.github.ekansh116.uec.diagnostics.monotonicNanos
import io.github.ekansh116.uec.mapping.GestureMappingEngine
import io.github.ekansh116.uec.mapping.InputNormalizer
import io.github.ekansh116.uec.mapping.MappingRepository
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import io.github.ekansh116.uec.profile.DeviceProfileRepository
import io.github.ekansh116.uec.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Experimental audio priority modes for testing Android 16 media-button routing.
 */
enum class AudioCompatibilityMode(
    val label: String,
    val usesAudioFocus: Boolean,
    val usesSilentTrack: Boolean,
) {
    OFF("Off (Passive)", usesAudioFocus = false, usesSilentTrack = false),
    AUDIO_FOCUS_ONLY("A: Focus Only", usesAudioFocus = true, usesSilentTrack = false),
    SILENT_AUDIO_TRACK_ONLY("B: Silent Track Only", usesAudioFocus = false, usesSilentTrack = true),
    COMBINED("C: Combined", usesAudioFocus = true, usesSilentTrack = true),
}

/**
 * Actual observable runtime state of [DiagnosticMediaService].
 */
data class MediaProbeStatus(
    val serviceRunning: Boolean = false,
    val sessionCreated: Boolean = false,
    val sessionActive: Boolean = false,
    val callbackRegistered: Boolean = false,
    val compatibilityMode: AudioCompatibilityMode = AudioCompatibilityMode.OFF,
    val hasAudioFocus: Boolean = false,
    val silentTrackActive: Boolean = false,
    val systemPlaybackDetected: Boolean = false,
    val playbackStateLabel: String = "Stopped",
    val lastError: String? = null,
) {
    val captureRunning: Boolean
        get() = serviceRunning && sessionCreated && sessionActive && callbackRegistered
}

/**
 * Foreground [Service] hosting UEC's [MediaSession], optional experimental
 * [AudioCompatibilityMode] (AudioFocus / silent [AudioTrack]), and [GestureMappingEngine].
 */
class DiagnosticMediaService : Service() {

    private val logRepository = EventLogRepository.shared
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inputNormalizer = InputNormalizer()
    private lateinit var audioManager: AudioManager
    private lateinit var hfpVendorReceiver: HfpVendorEventReceiver
    private lateinit var deviceProfileRepository: DeviceProfileRepository
    private lateinit var mappingEngine: GestureMappingEngine

    private var mediaSession: MediaSession? = null
    private var callbackRegistered = false
    private var foregroundStarted = false
    private var tornDown = false

    private var compatibilityMode = AudioCompatibilityMode.OFF
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var silentTrack: AudioTrack? = null
    private var silentLoopThread: Thread? = null
    @Volatile
    private var silentTrackRunning = false
    private var playbackCallbackRegistered = false
    private var systemPlaybackDetected = false

    private var currentPlaybackState = PlaybackState.STATE_PAUSED
    private var lastError: String? = null

    private val audioPlaybackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            val hasMediaConfig = configs.any { config ->
                config.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
            }
            if (systemPlaybackDetected != hasMediaConfig) {
                systemPlaybackDetected = hasMediaConfig
                publishStatus()
                DiagnosticExecutors.background.invoke {
                    Log.i(TAG, "[AUDIO_PLAYBACK_CB] systemMediaPlaybackDetected=$hasMediaConfig (configs=${configs.size})")
                }
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val label = when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> "AUDIOFOCUS_GAIN"
            AudioManager.AUDIOFOCUS_LOSS -> "AUDIOFOCUS_LOSS"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "AUDIOFOCUS_LOSS_TRANSIENT"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK"
            else -> "FOCUS($focusChange)"
        }
        hasAudioFocus = focusChange == AudioManager.AUDIOFOCUS_GAIN
        publishStatus()
        DiagnosticExecutors.background.invoke {
            Log.i(TAG, "[AUDIO_FOCUS] changed -> $label")
            logRepository.record(
                source = EventSource.SYSTEM_INFO,
                summary = "AudioFocus changed: $label",
                details = if (focusChange < 0) "Competing app requested audio focus" else "",
            )
        }
    }

    private val sessionCallback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val receivedNs = monotonicNanos()
            val receivedUptimeMs = SystemClock.uptimeMillis()
            val keyEvent = extractKeyEvent(mediaButtonIntent)
            if (keyEvent != null) {
                mappingEngine.onMediaKeyEvent(
                    event = keyEvent,
                    eventReceivedNs = receivedNs,
                    eventReceivedUptimeMs = receivedUptimeMs,
                )
                syncPlaybackStateFromMediaKey(keyEvent)
                DiagnosticExecutors.background.invoke {
                    val meta = KeyEventFormatter.toMetadata(keyEvent)
                    val details = KeyEventFormatter.formatDetails(meta)
                    val summary = KeyEventFormatter.formatSummary(meta)
                    Log.i(TAG, "[STAGE 1: EVENT_RECEIVED] MediaSession.onMediaButtonEvent -> $summary | $details")
                    logRepository.record(
                        source = EventSource.MEDIA_SESSION_BUTTON,
                        summary = "[STAGE 1: Received] $summary",
                        details = details,
                        keyMetadata = meta,
                    )
                }
            } else {
                val action = mediaButtonIntent.action
                DiagnosticExecutors.background.invoke {
                    Log.w(TAG, "[STAGE 1: EVENT_RECEIVED] MediaSession.onMediaButtonEvent without EXTRA_KEY_EVENT action=$action")
                    logRepository.record(
                        source = EventSource.MEDIA_SESSION_BUTTON,
                        summary = "[STAGE 1: Received] MEDIA_BUTTON intent without EXTRA_KEY_EVENT",
                        details = "action=$action",
                    )
                }
            }
            return true
        }

        override fun onPlay() {
            val receivedNs = monotonicNanos()
            mappingEngine.onTransportCommand(NormalizedTrigger.PLAY_OR_PAUSE, eventReceivedNs = receivedNs)
            syncTransportPlaybackState(PlaybackState.STATE_PLAYING)
            enqueueTransportLog("onPlay", PlaybackState.STATE_PLAYING)
        }

        override fun onPause() {
            val receivedNs = monotonicNanos()
            mappingEngine.onTransportCommand(NormalizedTrigger.PLAY_OR_PAUSE, eventReceivedNs = receivedNs)
            syncTransportPlaybackState(PlaybackState.STATE_PAUSED)
            enqueueTransportLog("onPause", PlaybackState.STATE_PAUSED)
        }

        override fun onStop() {
            syncTransportPlaybackState(PlaybackState.STATE_STOPPED)
            enqueueTransportLog("onStop", PlaybackState.STATE_STOPPED)
        }

        override fun onSkipToNext() {
            val receivedNs = monotonicNanos()
            mappingEngine.onTransportCommand(NormalizedTrigger.NEXT, eventReceivedNs = receivedNs)
            enqueueTransportLog("onSkipToNext")
        }

        override fun onSkipToPrevious() {
            val receivedNs = monotonicNanos()
            mappingEngine.onTransportCommand(NormalizedTrigger.PREVIOUS, eventReceivedNs = receivedNs)
            enqueueTransportLog("onSkipToPrevious")
        }

        override fun onFastForward() = enqueueTransportLog("onFastForward")
        override fun onRewind() = enqueueTransportLog("onRewind")
        override fun onSeekTo(pos: Long) = enqueueTransportLog("onSeekTo(pos=$pos)")
        override fun onCustomAction(action: String, extras: Bundle?) =
            enqueueTransportLog("onCustomAction(action=$action)")
        override fun onCommand(command: String, args: Bundle?, cb: ResultReceiver?) =
            enqueueTransportLog("onCommand(command=$command)")

        private fun syncPlaybackStateFromMediaKey(event: KeyEvent) {
            val targetState = resolvePlaybackStateForMediaKey(
                currentState = currentPlaybackState,
                keyAction = event.action,
                keyCode = event.keyCode,
                keepPlayingPinned = compatibilityMode.usesSilentTrack || compatibilityMode.usesAudioFocus,
            ) ?: return
            transitionPlaybackStateIfChanged(targetState)
        }

        private fun syncTransportPlaybackState(newState: Int) {
            if (!compatibilityMode.usesSilentTrack && !compatibilityMode.usesAudioFocus) {
                transitionPlaybackStateIfChanged(newState)
            }
        }

        private fun transitionPlaybackStateIfChanged(newState: Int) {
            if (currentPlaybackState == newState) return
            currentPlaybackState = newState
            updatePlaybackState(newState)
            publishStatus()
        }

        private fun enqueueTransportLog(callbackName: String, newState: Int? = null) {
            DiagnosticExecutors.background.invoke {
                Log.i(TAG, "[STAGE 1: TRANSPORT_CALLBACK] $callbackName (newState=$newState)")
                logRepository.record(
                    source = EventSource.MEDIA_SESSION_TRANSPORT,
                    summary = "[STAGE 1: Transport] $callbackName",
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        tornDown = false
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        deviceProfileRepository = DeviceProfileRepository.getInstance(this)
        BluetoothAudioMonitor.acquireShared(this)
        mappingEngine = GestureMappingEngine(
            inputNormalizer = inputNormalizer,
            mappingRepository = MappingRepository.getInstance(this),
            actionExecutor = AccessibilityActionExecutor.shared,
            logRepository = logRepository,
            diagnosticDispatcher = DiagnosticExecutors.background,
            activeMappingProvider = deviceProfileRepository::currentActiveMappingSnapshot,
            onTriggerObserved = { profileId, trigger, rawKeyCode ->
                deviceProfileRepository.recordObservedInput(
                    trigger = trigger,
                    rawKeyCode = rawKeyCode,
                    profileId = profileId,
                )
            },
        )
        hfpVendorReceiver = HfpVendorEventReceiver(logRepository)
        ensureNotificationChannel()
        registerAudioPlaybackObserver()
        initMediaSessionIfNeeded()
        hfpVendorReceiver.register(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val modeExtra = intent?.getStringExtra(EXTRA_COMPATIBILITY_MODE)
        Log.i(TAG, "[LIFECYCLE] DiagnosticMediaService.onStartCommand(action=$action)")

        return when (val command = parseServiceCommand(action, modeExtra, compatibilityMode)) {
            ServiceCommand.Stop -> {
                logRepository.record(EventSource.SYSTEM_INFO, "Earbud listener stopped by user")
                releaseAudioFocus()
                stopSilentAudioTrack()
                stopForegroundCompat()
                stopSelfResult(startId)
                START_NOT_STICKY
            }
            is ServiceCommand.SetCompatibilityMode -> {
                ensureForegroundStarted()
                applyCompatibilityMode(command.mode)
                START_STICKY
            }
            is ServiceCommand.Start -> {
                ensureForegroundStarted()
                initMediaSessionIfNeeded()
                applyCompatibilityMode(command.mode)
                START_STICKY
            }
            is ServiceCommand.Reject -> {
                Log.w(TAG, "[SECURITY] ${command.reason}")
                logRepository.record(
                    source = EventSource.SYSTEM_INFO,
                    summary = "Ignored invalid service command",
                    details = command.reason,
                )
                if (!foregroundStarted) {
                    stopSelfResult(startId)
                    START_NOT_STICKY
                } else {
                    START_STICKY
                }
            }
        }
    }

    override fun onDestroy() {
        if (!tornDown) {
            tornDown = true
            Log.i(TAG, "[LIFECYCLE] DiagnosticMediaService.onDestroy()")
            stopSilentAudioTrack()
            releaseAudioFocus()
            unregisterAudioPlaybackObserver()
            BluetoothAudioMonitor.releaseShared()
            hfpVendorReceiver.unregister(this)
            inputNormalizer.reset()
            mediaSession?.run {
                setCallback(null)
                isActive = false
                release()
            }
            mediaSession = null
            callbackRegistered = false
            foregroundStarted = false
            compatibilityMode = AudioCompatibilityMode.OFF
            _status.value = MediaProbeStatus(serviceRunning = false)
            logRepository.record(
                source = EventSource.SYSTEM_INFO,
                summary = "DiagnosticMediaService destroyed, audio resources & MediaSession released",
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun initMediaSessionIfNeeded() {
        if (mediaSession != null) return
        try {
            val session = MediaSession(this, "UECDiagnosticSession")
            session.setCallback(sessionCallback, mainHandler)
            callbackRegistered = true

            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "UEC Earbud Controller")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Listening for Bluetooth earbud gestures")
                    .build()
            )
            configureMediaButtonReceiver(session)
            mediaSession = session
            updatePlaybackState(currentPlaybackState)
            session.isActive = true

            lastError = null
            publishStatus()
            val summary = "MediaSession created & activated (isActive=${session.isActive})"
            Log.i(TAG, "[MEDIA_SESSION_INIT] $summary | token=${session.sessionToken}")
            logRepository.record(
                source = EventSource.SYSTEM_INFO,
                summary = summary,
                details = "callbackRegistered=$callbackRegistered, isActive=${session.isActive}",
            )
        } catch (e: Exception) {
            callbackRegistered = false
            lastError = "MediaSession init failed: ${e.message}"
            publishStatus()
            Log.e(TAG, "[MEDIA_SESSION_INIT] Failed", e)
            logRepository.record(
                source = EventSource.SYSTEM_INFO,
                summary = "MediaSession initialization failed",
                details = "${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }

    private fun applyCompatibilityMode(targetMode: AudioCompatibilityMode) {
        compatibilityMode = targetMode
        Log.i(TAG, "[COMPAT_MODE] Applying mode=${targetMode.name} (focus=${targetMode.usesAudioFocus}, silentTrack=${targetMode.usesSilentTrack})")

        if (targetMode.usesAudioFocus) {
            requestAudioFocus()
        } else {
            releaseAudioFocus()
        }

        if (targetMode.usesSilentTrack) {
            startSilentAudioTrack()
        } else {
            stopSilentAudioTrack()
        }

        currentPlaybackState = if (targetMode == AudioCompatibilityMode.OFF) {
            PlaybackState.STATE_PAUSED
        } else {
            PlaybackState.STATE_PLAYING
        }
        updatePlaybackState(currentPlaybackState)
        publishStatus()
        updateNotification()

        logRepository.record(
            source = EventSource.SYSTEM_INFO,
            summary = "Audio mode: ${targetMode.label}",
            details = "hasAudioFocus=$hasAudioFocus, silentTrackActive=$silentTrackRunning, state=${stateLabel(currentPlaybackState)}",
        )
    }

    private fun requestAudioFocus() {
        if (audioFocusRequest != null && hasAudioFocus) return
        if (audioFocusRequest == null) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
                .build()
        }
        val req = audioFocusRequest ?: return
        val result = audioManager.requestAudioFocus(req)
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Log.i(TAG, "[AUDIO_FOCUS] requestAudioFocus -> ${if (hasAudioFocus) "GRANTED" else "FAILED($result)"}")
    }

    private fun releaseAudioFocus() {
        val req = audioFocusRequest ?: return
        audioManager.abandonAudioFocusRequest(req)
        audioFocusRequest = null
        hasAudioFocus = false
        Log.i(TAG, "[AUDIO_FOCUS] abandoned")
    }

    private fun startSilentAudioTrack() {
        if (silentTrackRunning) return
        val sampleRate = 8000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            lastError = "AudioTrack.getMinBufferSize failed ($minBuf)"
            Log.e(TAG, "[SILENT_TRACK] $lastError")
            return
        }
        val bufferSize = minBuf.coerceAtLeast(1024)

        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                lastError = "AudioTrack failed to initialize (state=${track.state})"
                Log.e(TAG, "[SILENT_TRACK] $lastError")
                return
            }

            track.setVolume(1.0f)
            track.play()
            silentTrack = track
            silentTrackRunning = true

            silentLoopThread = Thread({
                val silence = ByteArray(bufferSize)
                while (silentTrackRunning) {
                    try {
                        val written = track.write(silence, 0, silence.size)
                        if (written < 0) break
                    } catch (_: IllegalStateException) {
                        break
                    }
                }
            }, "UEC-SilentAudioProbe").apply { start() }

            Log.i(TAG, "[SILENT_TRACK] started (sampleRate=$sampleRate, bufferBytes=$bufferSize, gain=1.0)")
        } catch (e: Exception) {
            lastError = "AudioTrack error: ${e.message}"
            Log.e(TAG, "[SILENT_TRACK] failed", e)
        }
    }

    private fun stopSilentAudioTrack() {
        if (!silentTrackRunning && silentTrack == null) return
        silentTrackRunning = false
        val thread = silentLoopThread
        silentLoopThread = null
        try {
            silentTrack?.pause()
            silentTrack?.flush()
            silentTrack?.stop()
        } catch (_: IllegalStateException) {
            // Track already stopped/released.
        }
        thread?.interrupt()
        try {
            thread?.join(200L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        try {
            silentTrack?.release()
        } catch (_: IllegalStateException) {
            // Already released.
        } finally {
            silentTrack = null
        }
        Log.i(TAG, "[SILENT_TRACK] stopped & released")
    }

    private fun registerAudioPlaybackObserver() {
        if (playbackCallbackRegistered) return
        audioManager.registerAudioPlaybackCallback(audioPlaybackCallback, mainHandler)
        playbackCallbackRegistered = true
        systemPlaybackDetected = audioManager.activePlaybackConfigurations.any {
            it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
        }
    }

    private fun unregisterAudioPlaybackObserver() {
        if (!playbackCallbackRegistered) return
        audioManager.unregisterAudioPlaybackCallback(audioPlaybackCallback)
        playbackCallbackRegistered = false
        systemPlaybackDetected = false
    }

    @Suppress("DEPRECATION")
    private fun configureMediaButtonReceiver(session: MediaSession) {
        val receiverComponent = ComponentName(this, DiagnosticMediaButtonReceiver::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            session.setMediaButtonBroadcastReceiver(receiverComponent)
            Log.i(TAG, "[MEDIA_SESSION_INIT] setMediaButtonBroadcastReceiver=$receiverComponent")
        } else {
            val mediaButtonIntent = Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(receiverComponent)
            val pi = PendingIntent.getBroadcast(
                this,
                0,
                mediaButtonIntent,
                PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.setMediaButtonReceiver(pi)
        }
    }

    private fun updatePlaybackState(state: Int) {
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_REWIND

        val playbackState = PlaybackState.Builder()
            .setActions(actions)
            .setState(state, 0L, 1.0f, SystemClock.elapsedRealtime())
            .build()
        mediaSession?.setPlaybackState(playbackState)
        Log.i(TAG, "[MEDIA_SESSION_STATE] PlaybackState updated -> ${stateLabel(state)}")
    }

    private fun ensureForegroundStarted() {
        if (foregroundStarted) return
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foregroundStarted = true
            Log.i(TAG, "[LIFECYCLE] Foreground service promoted (mediaPlayback)")
        } catch (e: Exception) {
            lastError = "startForeground failed: ${e.message}"
            Log.e(TAG, "[LIFECYCLE] startForeground failed", e)
            logRepository.record(
                source = EventSource.SYSTEM_INFO,
                summary = "startForeground failed: ${e.javaClass.simpleName}",
                details = e.message.orEmpty(),
            )
            publishStatus()
        }
    }

    private fun stopForegroundCompat() {
        if (!foregroundStarted) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openUiIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DiagnosticMediaService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("UEC Earbud Listener Active")
            .setContentText("Mode: ${compatibilityMode.label}")
            .setSmallIcon(android.R.drawable.stat_sys_headset)
            .setContentIntent(openUiIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Stop",
                    stopIntent,
                ).build()
            )
            .setStyle(Notification.MediaStyle().setMediaSession(mediaSession?.sessionToken))
            .setOngoing(true)
            .build()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Bluetooth Earbud Listener",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the UEC MediaSession active to receive Bluetooth earbud commands."
        }
        manager.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    private fun extractKeyEvent(intent: Intent): KeyEvent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
    }

    private fun stateLabel(state: Int): String = when (state) {
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        else -> "STATE($state)"
    }

    private fun publishStatus() {
        val session = mediaSession
        _status.value = MediaProbeStatus(
            serviceRunning = true,
            sessionCreated = session != null,
            sessionActive = session?.isActive == true,
            callbackRegistered = callbackRegistered,
            compatibilityMode = compatibilityMode,
            hasAudioFocus = hasAudioFocus,
            silentTrackActive = silentTrackRunning,
            systemPlaybackDetected = systemPlaybackDetected,
            playbackStateLabel = stateLabel(currentPlaybackState),
            lastError = lastError,
        )
    }

    internal sealed interface ServiceCommand {
        data class Start(val mode: AudioCompatibilityMode) : ServiceCommand
        data object Stop : ServiceCommand
        data class SetCompatibilityMode(val mode: AudioCompatibilityMode) : ServiceCommand
        data class Reject(val reason: String) : ServiceCommand
    }

    companion object {
        private const val TAG = "UEC_PIPE"
        private const val CHANNEL_ID = "uec_media_diagnostics"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "io.github.ekansh116.uec.ACTION_START_PROBE"
        const val ACTION_STOP = "io.github.ekansh116.uec.ACTION_STOP_PROBE"
        const val ACTION_SET_COMPATIBILITY_MODE = "io.github.ekansh116.uec.ACTION_SET_COMPATIBILITY_MODE"
        const val EXTRA_COMPATIBILITY_MODE = "extra_compatibility_mode"

        private val _status = MutableStateFlow(MediaProbeStatus())
        val status: StateFlow<MediaProbeStatus> = _status.asStateFlow()

        internal fun parseCompatibilityMode(name: String?): AudioCompatibilityMode? =
            AudioCompatibilityMode.entries.firstOrNull { it.name == name }

        /**
         * Returns the new [PlaybackState] only when a transition is required on [KeyEvent.ACTION_UP];
         * returns `null` when no change is needed, avoiding redundant Binder IPC updates.
         */
        internal fun resolvePlaybackStateForMediaKey(
            currentState: Int,
            keyAction: Int,
            keyCode: Int,
            keepPlayingPinned: Boolean,
        ): Int? {
            if (keyAction != KeyEvent.ACTION_UP) return null
            val desired = when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY -> PlaybackState.STATE_PLAYING
                KeyEvent.KEYCODE_MEDIA_PAUSE -> if (keepPlayingPinned) return null else PlaybackState.STATE_PAUSED
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (keepPlayingPinned) return null
                    if (currentState == PlaybackState.STATE_PLAYING) {
                        PlaybackState.STATE_PAUSED
                    } else {
                        PlaybackState.STATE_PLAYING
                    }
                }
                else -> return null
            }
            return desired.takeIf { it != currentState }
        }

        internal fun parseServiceCommand(
            action: String?,
            compatibilityModeExtra: String?,
            currentMode: AudioCompatibilityMode,
        ): ServiceCommand = when (action) {
            ACTION_START -> ServiceCommand.Start(
                parseCompatibilityMode(compatibilityModeExtra) ?: currentMode
            )
            ACTION_STOP -> ServiceCommand.Stop
            ACTION_SET_COMPATIBILITY_MODE -> {
                val parsed = parseCompatibilityMode(compatibilityModeExtra)
                if (parsed != null) {
                    ServiceCommand.SetCompatibilityMode(parsed)
                } else {
                    ServiceCommand.Reject("Missing or invalid EXTRA_COMPATIBILITY_MODE='$compatibilityModeExtra'")
                }
            }
            null -> ServiceCommand.Reject("Rejected null Intent action")
            else -> ServiceCommand.Reject("Rejected unrecognized Intent action='$action'")
        }

        fun start(context: Context, mode: AudioCompatibilityMode = AudioCompatibilityMode.COMBINED) {
            val intent = Intent(context, DiagnosticMediaService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_COMPATIBILITY_MODE, mode.name)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                _status.value = _status.value.copy(
                    serviceRunning = false,
                    lastError = "${e.javaClass.simpleName}: ${e.message}",
                )
                Log.e(TAG, "[LIFECYCLE] startForegroundService failed", e)
                EventLogRepository.shared.record(
                    source = EventSource.SYSTEM_INFO,
                    summary = "Failed to start DiagnosticMediaService",
                    details = "${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }

        fun setCompatibilityMode(context: Context, mode: AudioCompatibilityMode) {
            val intent = Intent(context, DiagnosticMediaService::class.java).apply {
                action = ACTION_SET_COMPATIBILITY_MODE
                putExtra(EXTRA_COMPATIBILITY_MODE, mode.name)
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                _status.value = _status.value.copy(lastError = "${e.javaClass.simpleName}: ${e.message}")
                Log.e(TAG, "[COMPAT_MODE] Failed to update mode", e)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, DiagnosticMediaService::class.java).setAction(ACTION_STOP)
            try {
                context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "[LIFECYCLE] Failed to stop DiagnosticMediaService", e)
                EventLogRepository.shared.record(
                    source = EventSource.SYSTEM_INFO,
                    summary = "Failed to stop DiagnosticMediaService",
                    details = "${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }
    }
}
