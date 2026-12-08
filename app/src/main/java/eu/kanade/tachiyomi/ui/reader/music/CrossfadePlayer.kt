package eu.kanade.tachiyomi.ui.reader.music

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioBecomingNoisyManager
import androidx.media3.common.audio.AudioFocusManager
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Plays one track at a time, crossfading between them. Two players take turns, and audio focus is held once for both.
 *
 * Each player's volume moves towards a target that comes from the state, see [target] and [isHolding].
 *
 * @param buildPlayer builds each player from the given builder.
 * @param onInterrupted called when losing audio focus or unplugging headphones muted the music, which stays muted
 * until [setMuted] lifts it.
 */
@OptIn(UnstableApi::class)
class CrossfadePlayer(
    context: Context,
    private val scope: CoroutineScope,
    buildPlayer: (ExoPlayer.Builder) -> ExoPlayer,
    private val onInterrupted: () -> Unit,
) {

    private val audioFocus = AudioFocusManager(context, Looper.getMainLooper(), FocusControl())
        .apply { setAudioAttributes(AUDIO_ATTRIBUTES) }

    private val slots = List(2) {
        Slot(buildPlayer(ExoPlayer.Builder(context).setAudioAttributes(AUDIO_ATTRIBUTES, false)))
    }

    private val becomingNoisy = AudioBecomingNoisyManager(
        context,
        slots.first().player.playbackLooper,
        Looper.getMainLooper(),
        ::interrupt,
        Clock.DEFAULT,
    )

    private val current get() = slots.find { it.role == Role.CURRENT }

    /**
     * The track that went out last, which plays on until the current one starts.
     */
    private var lastOutgoing: Slot? = null

    /**
     * The track to play once a player is free, while both are busy with earlier tracks.
     */
    private var pending: MediaSource? = null

    private var muted = false

    /**
     * Whether the current track is fading back in after unmuting, which goes as quickly as muting.
     */
    private var unmuting = false

    private var paused = false

    private var focusWanted = false

    private var focusCommand = AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY

    private var volumeMultiplier = 1f

    private var fadeJob: Job? = null

    /**
     * Whether a track is playing.
     */
    val isPlaying get() = slots.any { it.player.isPlaying }

    /**
     * Whether a player has [source], as two players can't play the same source.
     */
    fun isUsing(source: MediaSource) = slots.any { it.source === source }

    /**
     * Crossfades to [source], played from its start.
     */
    fun play(source: MediaSource) {
        unmuting = false
        pending = source
        current?.let(::letGo)
        update()
    }

    /**
     * Fades out the current track.
     */
    fun stop() {
        pending = null
        current?.let(::letGo)
        update()
    }

    /**
     * Fades the music out and pauses it while [muted], and fades it back in otherwise.
     */
    fun setMuted(muted: Boolean) {
        if (muted == this.muted) return
        this.muted = muted
        unmuting = !muted
        update()
    }

    /**
     * Pauses the music while [paused], keeping audio focus without asking for it. Fades in carry on afterwards, fades out
     * end at once.
     */
    fun setPaused(paused: Boolean) {
        this.paused = paused
        update()
    }

    fun release() {
        slots.forEach { it.player.release() }
        fadeJob?.cancel()
        becomingNoisy.setEnabled(false)
        audioFocus.release()
    }

    /**
     * The volume [slot] fades towards: full for the current track, silent for the tracks before it and while muted.
     */
    private fun target(slot: Slot) = if (!muted && slot.role == Role.CURRENT) 1f else 0f

    /**
     * Whether [slot] is the track that went out last, playing on at its volume until the next one starts.
     */
    private fun isHolding(slot: Slot) =
        !muted && slot === lastOutgoing && (pending != null || current?.hasStarted == false)

    /**
     * How long a fade between silent and full takes for [slot]. Muting and unmuting, and an earlier track making way
     * for a waiting one, go quickly.
     */
    private fun fadeDurationOf(slot: Slot) = when {
        muted -> MUTE_FADE_DURATION
        unmuting && slot.role == Role.CURRENT -> MUTE_FADE_DURATION
        pending != null && slot.role == Role.OUTGOING -> MUTE_FADE_DURATION
        else -> CROSSFADE_DURATION
    }

    /**
     * Makes the current track outgoing, or drops it if it hasn't started.
     */
    private fun letGo(slot: Slot) {
        if (slot.hasStarted) {
            slot.role = Role.OUTGOING
            lastOutgoing = slot
        } else {
            slot.clear()
        }
    }

    /**
     * Ends the fades towards silence of [slots] at once.
     */
    private fun endFadeOuts(slots: List<Slot>) {
        slots.filter { target(it) == 0f && !isHolding(it) }.forEach {
            if (it.role == Role.OUTGOING) it.clear() else it.level = 0f
        }
    }

    /**
     * Mutes the music at once, as losing audio focus or unplugging headphones shouldn't leave anything to fade.
     */
    private fun interrupt() {
        muted = true
        endFadeOuts(slots)
        update()
        onInterrupted()
    }

    /**
     * Brings the players and audio focus in line with the state, and fades the players towards their targets.
     */
    private fun update() {
        slots.filter { it.role == Role.OUTGOING && it.level == 0f && !isHolding(it) }.forEach { it.clear() }
        pending?.let { source ->
            val free = slots.firstOrNull { it.role == Role.IDLE } ?: return@let
            pending = null
            free.load(source)
        }
        val audible = slots.filter { it.role != Role.IDLE && (target(it) > 0f || it.level > 0f) }
        // A loading track asks for focus once it's ready, so that one failing to load doesn't take it from others
        val wanted = audible.any { it.level > 0f || it.player.playbackState == Player.STATE_READY }
        // Asked only on a change, as asking again while ducked would take focus back. Not asked while paused, and kept
        // through a short loss, as asking then would take focus from what is playing.
        val focusChanges = when {
            wanted == focusWanted -> false
            wanted -> !paused
            else -> focusCommand != AudioFocusManager.PLAYER_COMMAND_WAIT_FOR_CALLBACK
        }
        if (focusChanges) {
            focusWanted = wanted
            // An idle playback state is what has the manager give up focus
            focusCommand = audioFocus.updateAudioFocus(wanted, if (wanted) Player.STATE_READY else Player.STATE_IDLE)
            if (focusCommand == AudioFocusManager.PLAYER_COMMAND_DO_NOT_PLAY) {
                interrupt()
                return
            }
        }
        becomingNoisy.setEnabled(focusWanted)
        val canPlay = focusWanted && !paused && focusCommand == AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY
        slots.forEach { it.player.playWhenReady = canPlay && it in audible }
        // A track that isn't playing can't fade, so its fade out ends at once
        val stopped = slots.filter { !it.player.isPlaying && it.level > 0f && target(it) == 0f && !isHolding(it) }
        if (stopped.isNotEmpty()) {
            endFadeOuts(stopped)
            update()
            return
        }
        fade()
    }

    /**
     * Steps the volume of each playing track towards its target until none is left to move.
     */
    private fun fade() {
        if (fadeJob?.isActive == true) return
        fadeJob = scope.launch {
            while (slots.any { it.isFading }) {
                val stepStart = TimeSource.Monotonic.markNow()
                delay(FADE_STEP)
                val elapsed = stepStart.elapsedNow()
                val fading = slots.filter { it.isFading }
                fading.forEach { it.stepTowards(target(it), (elapsed / fadeDurationOf(it)).toFloat()) }
                val finishedFade = fading.any { it.level == target(it) }
                if (finishedFade) update()
            }
        }
    }

    private enum class Role { IDLE, CURRENT, OUTGOING }

    private inner class Slot(val player: ExoPlayer) {

        var role = Role.IDLE

        var source: MediaSource? = null

        /**
         * Whether the track has played, rather than still loading.
         */
        var hasStarted = false

        /**
         * How far the track is faded in, from 0 to 1.
         */
        var level = 0f
            set(value) {
                field = value
                applyVolume()
            }

        val isFading get() = player.isPlaying && !isHolding(this) && level != target(this)

        init {
            player.volume = 0f
            player.addListener(SlotListener(this))
        }

        fun load(source: MediaSource) {
            role = Role.CURRENT
            this.source = source
            hasStarted = false
            player.setMediaSource(source)
            player.prepare()
        }

        fun clear() {
            role = Role.IDLE
            source = null
            hasStarted = false
            if (this === lastOutgoing) lastOutgoing = null
            player.stop()
            player.clearMediaItems()
            level = 0f
        }

        fun stepTowards(target: Float, step: Float) {
            level = if (target > level) min(level + step, target) else max(level - step, target)
        }

        /**
         * Sets the volume on an equal-power curve, so that a crossfade doesn't dip in the middle.
         */
        fun applyVolume() {
            player.volume = sin(level * PI / 2).toFloat() * volumeMultiplier
        }
    }

    private inner class SlotListener(private val slot: Slot) : Player.Listener {

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) slot.hasStarted = true
            fade()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> update()
                Player.STATE_ENDED -> {
                    slot.clear()
                    update()
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            logcat(LogPriority.WARN, error) {
                "Failed to play music ${slot.player.currentMediaItem?.localConfiguration?.uri}"
            }
            slot.clear()
            update()
        }
    }

    private inner class FocusControl : AudioFocusManager.PlayerControl {

        override fun setVolumeMultiplier(volumeMultiplier: Float) {
            this@CrossfadePlayer.volumeMultiplier = volumeMultiplier
            slots.forEach { it.applyVolume() }
        }

        override fun executePlayerCommand(playerCommand: Int) {
            focusCommand = playerCommand
            if (playerCommand == AudioFocusManager.PLAYER_COMMAND_DO_NOT_PLAY) interrupt() else update()
        }
    }
}

private val AUDIO_ATTRIBUTES = AudioAttributes.Builder()
    .setUsage(C.USAGE_MEDIA)
    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
    .build()

private val CROSSFADE_DURATION = 1500.milliseconds

private val MUTE_FADE_DURATION = 300.milliseconds

private val FADE_STEP = 20.milliseconds
