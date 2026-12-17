package com.voicecoach.app.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.voicecoach.app.MainActivity
import com.voicecoach.app.R
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.progress.ComparisonWindow
import com.voicecoach.core.progress.ProgressComparisonEngine
import com.voicecoach.core.progress.ProgressionEngine
import com.voicecoach.core.progress.SpokenCoachIntroGenerator
import com.voicecoach.core.state.DriveSessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Media3 [SimpleBasePlayer] adapter bridging car steering-wheel / Bluetooth AVRCP commands
 * (`COMMAND_PLAY_PAUSE`, `COMMAND_SEEK_TO_NEXT`, `COMMAND_SEEK_TO_PREVIOUS`) directly to
 * [DriveRoutinePlaybackCoordinator].
 */
@UnstableApi
class DriveMediaSessionPlayer(
    looper: Looper,
    private val coordinator: DriveRoutinePlaybackCoordinator,
    private val startDefaultRoutine: () -> Unit,
) : SimpleBasePlayer(looper) {

    private val mainHandler = Handler(looper)
    private val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    @Volatile
    private var released: Boolean = false

    @Volatile
    var isPlayerReleased: Boolean = false
        private set

    init {
        stateJob = collectorScope.launch {
            coordinator.state.collect {
                notifyStateChanged()
            }
        }
    }

    override fun getState(): State {
        val snapshot = coordinator.state.value
        val plan = snapshot.routine
        val commands = Player.Commands.Builder()
            .add(Player.COMMAND_PLAY_PAUSE)
            .add(Player.COMMAND_PREPARE)
            .add(Player.COMMAND_STOP)
            .add(Player.COMMAND_RELEASE)
            .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
            .add(Player.COMMAND_GET_METADATA)
            .add(Player.COMMAND_GET_TIMELINE)
            .apply {
                if (plan != null && plan.steps.isNotEmpty()) {
                    add(Player.COMMAND_SEEK_TO_NEXT)
                    add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
            }
            .build()

        val playbackState = when (snapshot.status) {
            DriveSessionStatus.IDLE -> Player.STATE_IDLE
            DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED -> Player.STATE_READY
            DriveSessionStatus.COMPLETED -> Player.STATE_ENDED
        }

        val playlist = if (plan != null && plan.steps.isNotEmpty()) {
            plan.steps.map { step ->
                val metadata = MediaMetadata.Builder()
                    .setTitle(step.title)
                    .setArtist(step.round.displayName)
                    .setSubtitle("Target ${step.targetNoteName}")
                    .build()
                val mediaItem = MediaItem.Builder()
                    .setMediaId(step.id)
                    .setMediaMetadata(metadata)
                    .build()
                MediaItemData.Builder(step.id)
                    .setMediaItem(mediaItem)
                    .setMediaMetadata(metadata)
                    .setDurationUs(step.durationMs.toLong() * 1_000L)
                    .setIsSeekable(true)
                    .build()
            }
        } else {
            emptyList()
        }

        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(
                snapshot.status == DriveSessionStatus.ACTIVE,
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            )
            .setPlaybackState(playbackState)

        if (playlist.isNotEmpty()) {
            builder.setPlaylist(playlist)
            builder.setCurrentMediaItemIndex(
                snapshot.currentStepIndex.coerceIn(0, playlist.lastIndex),
            )
        }

        return builder.build()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        notifyStateChanged()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) {
            when (coordinator.state.value.status) {
                DriveSessionStatus.PAUSED -> coordinator.resume()
                DriveSessionStatus.IDLE, DriveSessionStatus.COMPLETED -> startDefaultRoutine()
                DriveSessionStatus.ACTIVE -> Unit
            }
        } else {
            coordinator.pause()
        }
        notifyStateChanged()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            -> coordinator.skipNext()

            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            -> coordinator.skipPrev()

            else -> {
                val currentIdx = coordinator.state.value.currentStepIndex
                if (mediaItemIndex != C.INDEX_UNSET) {
                    if (mediaItemIndex > currentIdx) {
                        coordinator.skipNext()
                    } else if (mediaItemIndex < currentIdx) {
                        coordinator.skipPrev()
                    }
                }
            }
        }
        notifyStateChanged()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        coordinator.pause()
        notifyStateChanged()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        released = true
        isPlayerReleased = true
        stateJob?.cancel()
        collectorScope.cancel()
        return Futures.immediateVoidFuture()
    }

    private fun notifyStateChanged() {
        if (released) return
        if (Looper.myLooper() == applicationLooper) {
            invalidateState()
        } else {
            mainHandler.post {
                if (!released) {
                    invalidateState()
                }
            }
        }
    }
}

/**
 * Foreground [MediaSessionService] keeping Drive Mode vocal playback active with the screen off
 * and routing steering-wheel / Bluetooth AVRCP controls into [DriveRoutinePlaybackCoordinator].
 */
@UnstableApi
class DriveMediaSessionService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(DRIVE_NOTIFICATION_ID)
            .setChannelId(DRIVE_CHANNEL_ID)
            .setChannelName(R.string.drive_notification_channel_name)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_drive_notification)
            }
        setMediaNotificationProvider(notificationProvider)

        val app = application as VoiceCoachApplication
        val container = app.container
        val coordinator = container.driveCoordinator
        val player = DriveMediaSessionPlayer(
            looper = Looper.getMainLooper(),
            coordinator = coordinator,
            startDefaultRoutine = {
                val repoSnap = container.voiceCoachRepository.state.value
                val priorFeel = coordinator.state.value.selectedVoiceFeel
                    ?: repoSnap.takeIf { it.profile.isLoaded }?.let {
                        it.sessions.lastOrNull { s -> s.completed }?.voiceFeel ?: it.profile.lastVoiceFeel
                    }
                    ?: VoiceFeel.fromStorageKey(container.driveStore.readLastVoiceFeelKey())
                val baseRange = repoSnap.takeIf { it.profile.isLoaded }?.profile?.calibratedRange
                    ?: container.vocalProfileStore.readSnapshot().calibratedRange
                    ?: VocalRange.DEFAULT

                val decision = if (repoSnap.profile.isLoaded) {
                    ProgressionEngine.evaluate(
                        baseRange = baseRange,
                        currentLevel = repoSnap.profile.currentLevel,
                        currentToleranceCents = repoSnap.profile.pitchToleranceCents,
                        sessions = repoSnap.sessions,
                        benchmarks = repoSnap.benchmarks,
                    )
                } else {
                    ProgressionEngine.evaluate(baseRange = baseRange)
                }
                val comparison = ProgressComparisonEngine.compare(
                    nowEpochMs = System.currentTimeMillis(),
                    window = ComparisonWindow.DAYS_30,
                    benchmarks = repoSnap.benchmarks,
                    sessions = repoSnap.sessions,
                )
                val effectiveDecision = if (priorFeel?.requiresSafetyTrim == true && !decision.isSovtRecovery) {
                    decision.copy(
                        todayEffectiveRange = decision.recommendedBaseRange.adaptedFor(priorFeel),
                        isSovtRecovery = true,
                    )
                } else {
                    decision
                }
                val spokenIntro = SpokenCoachIntroGenerator.generate(effectiveDecision, comparison)
                val plan = DailyRoutineSequencer.buildRoutine(
                    range = effectiveDecision.recommendedBaseRange,
                    level = effectiveDecision.recommendedLevel,
                    priorVoiceFeel = priorFeel,
                    spokenIntroText = spokenIntro,
                )
                coordinator.startRoutine(plan)
            },
        )
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val session = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()
        mediaSession = session
        addSession(session)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = mediaSession
        if (session != null && !isSessionAdded(session)) {
            addSession(session)
        }
        if (intent?.action == ACTION_START_DRIVE_FOREGROUND || (intent != null && intent.data == null && intent.action == null)) {
            ensureForegroundNotificationStarted()
            val status = (application as VoiceCoachApplication)
                .container.driveCoordinator.state.value.status
            if (status == DriveSessionStatus.IDLE || status == DriveSessionStatus.COMPLETED) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.let { session ->
            if (isSessionAdded(session)) {
                removeSession(session)
            }
            session.player.release()
            session.release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private fun ensureForegroundNotificationStarted() {
        ensureNotificationChannel()
        val session = mediaSession
        val step = (application as VoiceCoachApplication).container.driveCoordinator.state.value.currentStep
        val notification = NotificationCompat.Builder(this, DRIVE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_drive_notification)
            .setContentTitle(step?.title ?: getString(R.string.app_name))
            .setContentText(
                step?.let { "${it.round.displayName} · Target ${it.targetNoteName}" }
                    ?: "Drive Mode vocal routine active",
            )
            .setContentIntent(session?.sessionActivity)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .build()
        ServiceCompat.startForeground(
            this,
            DRIVE_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(DRIVE_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                DRIVE_CHANNEL_ID,
                getString(R.string.drive_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_START_DRIVE_FOREGROUND: String = "com.voicecoach.app.action.START_DRIVE_FOREGROUND"
        const val DRIVE_CHANNEL_ID: String = "voicecoach_drive_playback"
        const val DRIVE_NOTIFICATION_ID: Int = 1001
    }
}
