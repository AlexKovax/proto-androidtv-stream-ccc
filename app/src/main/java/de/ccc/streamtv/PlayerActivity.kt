package de.ccc.streamtv

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROOM_SLUG = "extra_room_slug"
        private const val HUD_TIMEOUT_MS = 5_500L
    }

    private enum class QualityMode(val label: String, val maxHeight: Int?) {
        AUTO("Auto", null),
        HD_1080("1080p", 1080),
        SD_576("576p", 576),
    }

    private data class AudioOption(
        val group: Tracks.Group,
        val trackIndex: Int,
        val label: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var hudHideJob: Job? = null
    private var reconnectJob: Job? = null
    private var metadataJob: Job? = null

    private lateinit var playerView: PlayerView
    private lateinit var statusBanner: View
    private lateinit var tvStatusText: TextView
    private lateinit var hudOverlay: View
    private lateinit var tvHudRoom: TextView
    private lateinit var tvHudTitle: TextView
    private lateinit var tvHudMeta: TextView
    private lateinit var tvHudLiveBadge: TextView
    private lateinit var roomPillsContainer: LinearLayout
    private lateinit var btnAudioTrack: TextView
    private lateinit var btnQuality: TextView
    private lateinit var btnReload: TextView
    private lateinit var tvStreamStats: TextView

    private var player: ExoPlayer? = null
    private var rooms: List<RoomStream> = emptyList()
    private var currentRoom: RoomStream? = null

    private var audioOptions: List<AudioOption> = emptyList()
    private var selectedAudioIndex: Int = 0
    private var qualityMode: QualityMode = QualityMode.AUTO
    private val roomPillViews = linkedMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        playerView = findViewById(R.id.playerView)
        statusBanner = findViewById(R.id.statusBanner)
        tvStatusText = findViewById(R.id.tvStatusText)
        hudOverlay = findViewById(R.id.hudOverlay)
        tvHudRoom = findViewById(R.id.tvHudRoom)
        tvHudTitle = findViewById(R.id.tvHudTitle)
        tvHudMeta = findViewById(R.id.tvHudMeta)
        tvHudLiveBadge = findViewById(R.id.tvHudLiveBadge)
        roomPillsContainer = findViewById(R.id.roomPillsContainer)
        btnAudioTrack = findViewById(R.id.btnAudioTrack)
        btnQuality = findViewById(R.id.btnQuality)
        btnReload = findViewById(R.id.btnReload)
        tvStreamStats = findViewById(R.id.tvStreamStats)

        btnAudioTrack.setOnClickListener {
            cycleAudioTrack()
            scheduleHudHide()
        }
        btnQuality.setOnClickListener {
            cycleQuality()
            scheduleHudHide()
        }
        btnReload.setOnClickListener {
            currentRoom?.let { playRoom(it) }
            scheduleHudHide()
        }

        updateQualityLabel()
        updateAudioLabel()

        val initialSlug = intent.getStringExtra(EXTRA_ROOM_SLUG)
        val cached = StreamRepository.latest
        if (cached != null && cached.rooms.isNotEmpty()) {
            rooms = cached.rooms.take(5)
            buildRoomPills()
            currentRoom = StreamRepository.findRoom(initialSlug)
            initPlayerAndPlay()
        } else {
            showStatus(getString(R.string.loading_streams))
            scope.launch {
                try {
                    val fetched = StreamRepository.refresh()
                    rooms = fetched.rooms.take(5)
                    buildRoomPills()
                    currentRoom = StreamRepository.findRoom(initialSlug)
                    initPlayerAndPlay()
                } catch (e: Exception) {
                    showStatus("${getString(R.string.error_loading)}: ${e.message ?: ""}")
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (player == null && currentRoom != null) {
            initPlayerAndPlay()
        }
        startMetadataRefresh()
    }

    override fun onStop() {
        super.onStop()
        metadataJob?.cancel()
        reconnectJob?.cancel()
        releasePlayer()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun initPlayerAndPlay() {
        val exo = ExoPlayer.Builder(this).build().also { p ->
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> showStatus(getString(R.string.loading_streams))
                        Player.STATE_READY -> hideStatus()
                        Player.STATE_ENDED -> scheduleReconnect()
                        Player.STATE_IDLE -> Unit
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    refreshAudioOptions(tracks)
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        tvStreamStats.text = "${videoSize.width}×${videoSize.height}"
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    scheduleReconnect()
                }
            })
        }
        player = exo
        playerView.player = exo
        applyQualityParameters()
        currentRoom?.let { playRoom(it) }
        showHud(focusCurrentRoom = false)
    }

    private fun releasePlayer() {
        playerView.player = null
        player?.release()
        player = null
    }

    private fun playRoom(room: RoomStream) {
        reconnectJob?.cancel()
        currentRoom = room
        audioOptions = emptyList()
        selectedAudioIndex = 0
        tvStreamStats.text = ""
        updateHudMetadata(room)
        updateRoomPillSelection()
        updateAudioLabel()
        showStatus("${room.display.uppercase()} · ${getString(R.string.loading_streams)}")

        val exo = player ?: return
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setUserAgent("CCCLiveTV/1.0 (AndroidTV)")

        val mediaItem = MediaItem.fromUri(room.hlsUrl)
        val hlsSource = HlsMediaSource.Factory(httpFactory)
            .setAllowChunklessPreparation(true)
            .createMediaSource(mediaItem)

        exo.setMediaSource(hlsSource)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        showStatus(getString(R.string.reconnecting))
        reconnectJob = scope.launch {
            delay(3_000L)
            currentRoom?.let { playRoom(it) }
        }
    }

    private fun startMetadataRefresh() {
        metadataJob?.cancel()
        metadataJob = scope.launch {
            while (isActive) {
                delay(60_000L)
                try {
                    val refreshed = StreamRepository.refresh()
                    rooms = refreshed.rooms.take(5)
                    val updated = currentRoom?.slug?.let { slug -> rooms.firstOrNull { it.slug == slug } }
                    if (updated != null) {
                        currentRoom = updated
                        updateHudMetadata(updated)
                    }
                } catch (_: Exception) {
                    // Keep existing metadata silently
                }
            }
        }
    }

    private fun buildRoomPills() {
        roomPillsContainer.removeAllViews()
        roomPillViews.clear()
        val marginEndPx = (10 * resources.displayMetrics.density).toInt()
        val padH = (16 * resources.displayMetrics.density).toInt()
        val padV = (7 * resources.displayMetrics.density).toInt()

        rooms.forEach { room ->
            val pill = TextView(this).apply {
                text = room.display.uppercase()
                textSize = 13f
                setTextColor(ContextCompat.getColorStateList(this@PlayerActivity, R.color.tv_pill_text))
                setBackgroundResource(R.drawable.bg_tv_pill)
                setPadding(padH, padV, padH, padV)
                isFocusable = true
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = marginEndPx
                }
                setOnClickListener {
                    if (currentRoom?.slug != room.slug) {
                        playRoom(room)
                    }
                    scheduleHudHide()
                }
            }
            roomPillsContainer.addView(pill)
            roomPillViews[room.slug] = pill
        }
        updateRoomPillSelection()
    }

    private fun updateRoomPillSelection() {
        val activeSlug = currentRoom?.slug
        roomPillViews.forEach { (slug, view) ->
            view.isSelected = (slug == activeSlug)
        }
    }

    private fun updateHudMetadata(room: RoomStream) {
        tvHudRoom.text = room.display
        val cur = room.currentTalk
        val next = room.nextTalk
        if (cur != null && cur.isPause) {
            tvHudLiveBadge.text = getString(R.string.pause_badge)
            tvHudLiveBadge.setBackgroundResource(R.drawable.bg_pause_badge)
            tvHudTitle.text = cur.title
            tvHudMeta.text = if (next != null) {
                "${getString(R.string.next_prefix)} ${next.tstart} · ${next.title}"
            } else {
                cur.timeRange
            }
        } else if (cur != null) {
            tvHudLiveBadge.text = getString(R.string.live_badge)
            tvHudLiveBadge.setBackgroundResource(R.drawable.bg_live_badge)
            tvHudTitle.text = cur.title
            tvHudMeta.text = listOfNotNull(
                cur.timeRange.takeIf { it.isNotBlank() },
                cur.speaker.takeIf { it.isNotBlank() },
                cur.track.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
        } else {
            tvHudLiveBadge.text = getString(R.string.live_badge)
            tvHudLiveBadge.setBackgroundResource(R.drawable.bg_live_badge)
            tvHudTitle.text = getString(R.string.no_talk_info)
            tvHudMeta.text = room.display
        }
    }

    private fun refreshAudioOptions(tracks: Tracks) {
        val options = mutableListOf<AudioOption>()
        var currentSelected = 0
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val rawLabel = fmt.language?.takeIf { it.isNotBlank() && it != "und" }
                    ?: fmt.label?.takeIf { it.isNotBlank() }
                    ?: "Track ${options.size + 1}"
                val niceLabel = rawLabel.replaceFirstChar { it.uppercase() }
                if (group.isTrackSelected(i)) {
                    currentSelected = options.size
                }
                options.add(AudioOption(group = group, trackIndex = i, label = niceLabel))
            }
        }
        audioOptions = options
        selectedAudioIndex = currentSelected.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        updateAudioLabel()
    }

    private fun cycleAudioTrack() {
        val exo = player ?: return
        if (audioOptions.size <= 1) return
        selectedAudioIndex = (selectedAudioIndex + 1) % audioOptions.size
        val opt = audioOptions[selectedAudioIndex]
        val override = TrackSelectionOverride(opt.group.mediaTrackGroup, listOf(opt.trackIndex))
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(override)
            .build()
        updateAudioLabel()
    }

    private fun updateAudioLabel() {
        val label = audioOptions.getOrNull(selectedAudioIndex)?.label ?: "Native"
        btnAudioTrack.text = "${getString(R.string.audio_prefix)} : $label"
    }

    private fun cycleQuality() {
        val values = QualityMode.values()
        qualityMode = values[(qualityMode.ordinal + 1) % values.size]
        applyQualityParameters()
        updateQualityLabel()
    }

    private fun applyQualityParameters() {
        val exo = player ?: return
        val builder = exo.trackSelectionParameters.buildUpon()
        when (qualityMode) {
            QualityMode.AUTO -> builder.clearVideoSizeConstraints()
            QualityMode.HD_1080 -> {
                builder.setMinVideoSize(0, 720)
                builder.setMaxVideoSize(Int.MAX_VALUE, 1080)
            }
            QualityMode.SD_576 -> {
                builder.setMinVideoSize(0, 0)
                builder.setMaxVideoSize(Int.MAX_VALUE, 576)
            }
        }
        exo.trackSelectionParameters = builder.build()
    }

    private fun updateQualityLabel() {
        btnQuality.text = "${getString(R.string.quality_prefix)} : ${qualityMode.label}"
    }

    private fun zapRoom(delta: Int) {
        if (rooms.size <= 1) return
        val idx = rooms.indexOfFirst { it.slug == currentRoom?.slug }.coerceAtLeast(0)
        val nextIdx = (idx + delta + rooms.size) % rooms.size
        playRoom(rooms[nextIdx])
        showHud(focusCurrentRoom = true)
    }

    private fun showHud(focusCurrentRoom: Boolean) {
        hudOverlay.visibility = View.VISIBLE
        if (focusCurrentRoom) {
            val pill = currentRoom?.slug?.let { roomPillViews[it] } ?: btnAudioTrack
            pill.post { pill.requestFocus() }
        }
        scheduleHudHide()
    }

    private fun hideHud() {
        hudHideJob?.cancel()
        hudOverlay.visibility = View.GONE
    }

    private fun scheduleHudHide() {
        hudHideJob?.cancel()
        hudHideJob = scope.launch {
            delay(HUD_TIMEOUT_MS)
            hudOverlay.visibility = View.GONE
        }
    }

    private fun showStatus(message: String) {
        tvStatusText.text = message
        statusBanner.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        statusBanner.visibility = View.GONE
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    zapRoom(+1)
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    zapRoom(-1)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    player?.let { p ->
                        if (p.isPlaying) p.pause() else p.play()
                    }
                    showHud(focusCurrentRoom = false)
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (hudOverlay.visibility == View.VISIBLE) {
                        hideHud()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_INFO -> {
                    if (hudOverlay.visibility != View.VISIBLE) {
                        showHud(focusCurrentRoom = true)
                        return true
                    }
                    scheduleHudHide()
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
