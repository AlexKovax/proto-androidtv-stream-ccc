package de.ccc.streamtv

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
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
        private const val HUD_TIMEOUT_MS = 6_000L
        private const val DROPDOWN_TIMEOUT_MS = 10_000L
        private const val LIVE_DELAY_THRESHOLD_MS = 15_000L
    }

    private enum class QualityMode(val shortLabelRes: Int?, val fixedLabel: String?, val menuLabelRes: Int) {
        AUTO(R.string.quality_auto, null, R.string.quality_auto_menu),
        HD_1080(null, "1080p", R.string.quality_1080_menu),
        SD_576(null, "576p", R.string.quality_576_menu),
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
    private var liveTickerJob: Job? = null
    private var scheduleLoadJob: Job? = null

    private lateinit var playerView: PlayerView
    private lateinit var statusBanner: View
    private lateinit var tvStatusText: TextView
    private lateinit var hudOverlay: View
    private lateinit var tvHudRoom: TextView
    private lateinit var tvHudTitle: TextView
    private lateinit var tvHudMeta: TextView
    private lateinit var pbHudProgress: ProgressBar
    private lateinit var tvHudNext: TextView
    private lateinit var tvHudLiveBadge: TextView
    private lateinit var roomPillsContainer: LinearLayout
    private lateinit var btnAudioTrack: TextView
    private lateinit var btnQuality: TextView
    private lateinit var btnSchedule: TextView
    private lateinit var btnReload: TextView
    private lateinit var tvStreamStats: TextView
    private lateinit var dropdownPanel: LinearLayout
    private lateinit var tvDropdownTitle: TextView
    private lateinit var dropdownItemsContainer: LinearLayout
    private lateinit var scheduleDrawer: LinearLayout
    private lateinit var tvScheduleHeader: TextView
    private lateinit var scheduleLoading: View
    private lateinit var tvScheduleStatus: TextView
    private lateinit var scheduleScroll: ScrollView
    private lateinit var scheduleListContainer: LinearLayout

    private var player: ExoPlayer? = null
    private var rooms: List<RoomStream> = emptyList()
    private var currentRoom: RoomStream? = null

    private var audioOptions: List<AudioOption> = emptyList()
    private var selectedAudioIndex: Int = 0
    private var qualityMode: QualityMode = QualityMode.AUTO
    private val roomCardViews = linkedMapOf<String, View>()
    private var dropdownAnchor: View? = null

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
        pbHudProgress = findViewById(R.id.pbHudProgress)
        tvHudNext = findViewById(R.id.tvHudNext)
        tvHudLiveBadge = findViewById(R.id.tvHudLiveBadge)
        roomPillsContainer = findViewById(R.id.roomPillsContainer)
        btnAudioTrack = findViewById(R.id.btnAudioTrack)
        btnQuality = findViewById(R.id.btnQuality)
        btnSchedule = findViewById(R.id.btnSchedule)
        btnReload = findViewById(R.id.btnReload)
        tvStreamStats = findViewById(R.id.tvStreamStats)
        dropdownPanel = findViewById(R.id.dropdownPanel)
        tvDropdownTitle = findViewById(R.id.tvDropdownTitle)
        dropdownItemsContainer = findViewById(R.id.dropdownItemsContainer)
        scheduleDrawer = findViewById(R.id.scheduleDrawer)
        tvScheduleHeader = findViewById(R.id.tvScheduleHeader)
        scheduleLoading = findViewById(R.id.scheduleLoading)
        tvScheduleStatus = findViewById(R.id.tvScheduleStatus)
        scheduleScroll = findViewById(R.id.scheduleScroll)
        scheduleListContainer = findViewById(R.id.scheduleListContainer)

        btnAudioTrack.setOnClickListener {
            openAudioDropdown()
        }
        btnQuality.setOnClickListener {
            openQualityDropdown()
        }
        btnSchedule.setOnClickListener {
            openScheduleDrawer()
        }
        btnReload.setOnClickListener {
            closeDropdown(restoreFocus = false)
            closeScheduleDrawer(restoreFocus = false)
            jumpToLiveOrReload()
            scheduleHudHide()
        }

        updateQualityLabel()
        updateAudioLabel()

        val initialSlug = intent.getStringExtra(EXTRA_ROOM_SLUG)
        val cached = StreamRepository.latest
        if (cached != null && cached.rooms.isNotEmpty()) {
            rooms = cached.rooms.take(5)
            buildRoomCards()
            currentRoom = StreamRepository.findRoom(initialSlug)
            initPlayerAndPlay()
        } else {
            showStatus(getString(R.string.loading_streams))
            scope.launch {
                try {
                    val fetched = StreamRepository.refresh()
                    rooms = fetched.rooms.take(5)
                    buildRoomCards()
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
        startLiveTicker()
    }

    override fun onStop() {
        super.onStop()
        metadataJob?.cancel()
        liveTickerJob?.cancel()
        reconnectJob?.cancel()
        scheduleLoadJob?.cancel()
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
                    updateLiveStatusBadge()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateLiveStatusBadge()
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
        closeDropdown(restoreFocus = false)
        closeScheduleDrawer(restoreFocus = false)
        currentRoom = room
        audioOptions = emptyList()
        selectedAudioIndex = 0
        tvStreamStats.text = ""
        updateHudMetadata(room)
        updateRoomCardsData()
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

    private fun jumpToLiveOrReload() {
        val exo = player
        val room = currentRoom ?: return
        if (exo != null && exo.playbackState == Player.STATE_READY && exo.isCurrentMediaItemLive) {
            val offset = exo.currentLiveOffset
            val behindLive = offset != C.TIME_UNSET && offset > 10_000L
            if (!exo.isPlaying || behindLive) {
                exo.seekToDefaultPosition()
                exo.play()
                updateLiveStatusBadge()
                return
            }
        }
        playRoom(room)
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        showStatus(getString(R.string.reconnecting))
        reconnectJob = scope.launch {
            delay(3_000L)
            currentRoom?.let { playRoom(it) }
        }
    }

    private fun startLiveTicker() {
        liveTickerJob?.cancel()
        liveTickerJob = scope.launch {
            while (isActive) {
                if (hudOverlay.visibility == View.VISIBLE) {
                    updateLiveStatusBadge()
                    currentRoom?.let { updateHudProgressAndMeta(it) }
                }
                delay(1_000L)
            }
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
                    updateRoomCardsData()
                } catch (_: Exception) {
                    // Keep existing metadata silently
                }
            }
        }
    }

    private fun buildRoomCards() {
        roomPillsContainer.removeAllViews()
        roomCardViews.clear()
        val inflater = LayoutInflater.from(this)
        val gapPx = dpToPx(8)

        rooms.forEachIndexed { idx, room ->
            val card = inflater.inflate(R.layout.item_hud_room, roomPillsContainer, false)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (idx > 0) lp.marginStart = gapPx
            card.layoutParams = lp

            card.setOnFocusChangeListener { v, hasFocus ->
                v.animate()
                    .scaleX(if (hasFocus) 1.03f else 1.0f)
                    .scaleY(if (hasFocus) 1.03f else 1.0f)
                    .setDuration(110L)
                    .start()
                v.elevation = if (hasFocus) dpToPx(8).toFloat() else 0f
            }

            card.setOnClickListener {
                closeDropdown(restoreFocus = false)
                closeScheduleDrawer(restoreFocus = false)
                val latestRoom = rooms.firstOrNull { it.slug == room.slug } ?: room
                if (currentRoom?.slug != latestRoom.slug) {
                    playRoom(latestRoom)
                }
                scheduleHudHide()
            }

            roomPillsContainer.addView(card)
            roomCardViews[room.slug] = card
        }
        updateRoomCardsData()
    }

    private fun updateRoomCardsData() {
        val activeSlug = currentRoom?.slug
        rooms.forEach { room ->
            val card = roomCardViews[room.slug] ?: return@forEach
            card.isSelected = (room.slug == activeSlug)

            val dot = card.findViewById<View>(R.id.hudRoomDot)
            val tvRoom = card.findViewById<TextView>(R.id.tvHudCardRoom)
            val tvTime = card.findViewById<TextView>(R.id.tvHudCardTime)
            val tvTitle = card.findViewById<TextView>(R.id.tvHudCardTitle)

            tvRoom.text = room.display

            val cur = room.currentTalk
            val next = room.nextTalk
            if (cur != null && cur.isPause) {
                dot.setBackgroundResource(R.drawable.bg_pause_badge)
                tvTime.text = next?.tstart?.ifBlank { cur.tstart } ?: cur.tstart
                tvTitle.text = if (next != null) {
                    "${getString(R.string.next_prefix)} · ${next.title}"
                } else {
                    cur.title
                }
            } else if (cur != null) {
                dot.setBackgroundResource(R.drawable.bg_live_badge)
                tvTime.text = cur.tstart
                tvTitle.text = cur.title
            } else {
                dot.setBackgroundResource(R.drawable.bg_live_badge)
                tvTime.text = ""
                tvTitle.text = getString(R.string.no_talk_info)
            }
        }
    }

    private fun updateHudMetadata(room: RoomStream) {
        tvHudRoom.text = room.display
        updateHudProgressAndMeta(room)

        val next = room.nextTalk
        if (next != null) {
            val timePart = if (next.tstart.isNotBlank()) " ${next.tstart}" else ""
            val details = listOfNotNull(
                next.title.takeIf { it.isNotBlank() },
                next.speaker.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            tvHudNext.text = "${getString(R.string.next_prefix)}$timePart · $details"
            tvHudNext.visibility = View.VISIBLE
        } else {
            tvHudNext.visibility = View.GONE
        }

        updateLiveStatusBadge()
    }

    private fun updateHudProgressAndMeta(room: RoomStream) {
        val cur = room.currentTalk
        val nowSec = System.currentTimeMillis() / 1000L
        val progress = cur?.progressFraction(nowSec)
        val remText = formatRemaining(cur?.remainingMinutes(nowSec))

        if (progress != null) {
            pbHudProgress.visibility = View.VISIBLE
            pbHudProgress.progressDrawable = ContextCompat.getDrawable(
                this,
                if (cur.isPause) R.drawable.progress_talk_pause else R.drawable.progress_talk_live,
            )
            pbHudProgress.progress = (progress * 1000f).toInt()
        } else {
            pbHudProgress.visibility = View.GONE
        }

        if (cur != null && cur.isPause) {
            tvHudTitle.text = cur.title
            tvHudMeta.text = listOfNotNull(
                cur.timeRange.takeIf { it.isNotBlank() },
                remText,
            ).joinToString(" · ")
        } else if (cur != null) {
            tvHudTitle.text = cur.title
            tvHudMeta.text = listOfNotNull(
                cur.timeRange.takeIf { it.isNotBlank() },
                remText,
                cur.speaker.takeIf { it.isNotBlank() },
                cur.track.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
        } else {
            tvHudTitle.text = getString(R.string.no_talk_info)
            tvHudMeta.text = room.display
        }
    }

    private fun updateLiveStatusBadge() {
        val exo = player
        val cur = currentRoom?.currentTalk
        if (exo != null && exo.playbackState == Player.STATE_READY && !exo.isPlaying) {
            tvHudLiveBadge.text = getString(R.string.paused_badge)
            tvHudLiveBadge.setBackgroundResource(R.drawable.bg_paused_badge)
            return
        }
        if (exo != null && exo.isCurrentMediaItemLive) {
            val offsetMs = exo.currentLiveOffset
            if (offsetMs != C.TIME_UNSET && offsetMs > LIVE_DELAY_THRESHOLD_MS) {
                val totalSec = (offsetMs / 1000L).toInt()
                val label = if (totalSec >= 60) {
                    "-${totalSec / 60}m${(totalSec % 60).toString().padStart(2, '0')}s"
                } else {
                    "-${totalSec}s"
                }
                tvHudLiveBadge.text = label
                tvHudLiveBadge.setBackgroundResource(R.drawable.bg_paused_badge)
                return
            }
        }
        if (cur != null && cur.isPause) {
            tvHudLiveBadge.text = getString(R.string.pause_badge)
            tvHudLiveBadge.setBackgroundResource(R.drawable.bg_pause_badge)
        } else {
            tvHudLiveBadge.text = getString(R.string.live_badge)
            tvHudLiveBadge.setBackgroundResource(R.drawable.bg_live_badge)
        }
    }

    private fun formatRemaining(remMin: Int?): String? {
        if (remMin == null || remMin <= 0) return null
        return if (remMin == 1) getString(R.string.remaining_less_than_min)
        else getString(R.string.remaining_min, remMin)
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

    private fun openAudioDropdown() {
        closeScheduleDrawer(restoreFocus = false)
        if (dropdownPanel.visibility == View.VISIBLE && dropdownAnchor === btnAudioTrack) {
            closeDropdown(restoreFocus = true)
            return
        }
        val labels = if (audioOptions.isNotEmpty()) {
            audioOptions.map { it.label }
        } else {
            listOf("Native")
        }
        val selected = selectedAudioIndex.coerceIn(0, labels.lastIndex)
        openDropdown(
            anchor = btnAudioTrack,
            title = getString(R.string.audio_prefix),
            items = labels,
            selectedIndex = selected,
        ) { index ->
            selectAudioTrack(index)
        }
    }

    private fun selectAudioTrack(index: Int) {
        val exo = player ?: return
        val opt = audioOptions.getOrNull(index) ?: return
        selectedAudioIndex = index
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
        btnAudioTrack.text = "${getString(R.string.audio_prefix)} : $label ▾"
    }

    private fun openQualityDropdown() {
        closeScheduleDrawer(restoreFocus = false)
        if (dropdownPanel.visibility == View.VISIBLE && dropdownAnchor === btnQuality) {
            closeDropdown(restoreFocus = true)
            return
        }
        val modes = QualityMode.values()
        openDropdown(
            anchor = btnQuality,
            title = getString(R.string.quality_prefix),
            items = modes.map { getString(it.menuLabelRes) },
            selectedIndex = qualityMode.ordinal,
        ) { index ->
            qualityMode = modes[index]
            applyQualityParameters()
            updateQualityLabel()
        }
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
        val shortText = qualityMode.shortLabelRes?.let { getString(it) } ?: qualityMode.fixedLabel.orEmpty()
        btnQuality.text = "${getString(R.string.quality_prefix)} : $shortText ▾"
    }

    private fun openDropdown(
        anchor: View,
        title: String,
        items: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ) {
        dropdownAnchor = anchor
        tvDropdownTitle.text = title
        dropdownItemsContainer.removeAllViews()

        val padH = dpToPx(12)
        val padV = dpToPx(9)
        val marginV = dpToPx(2)
        val itemViews = mutableListOf<TextView>()

        items.forEachIndexed { index, label ->
            val isCurrent = (index == selectedIndex)
            val tv = TextView(this).apply {
                id = View.generateViewId()
                text = if (isCurrent) "✓  $label" else "    $label"
                textSize = 14f
                setTextColor(ContextCompat.getColorStateList(this@PlayerActivity, R.color.tv_pill_text))
                setBackgroundResource(R.drawable.bg_dropdown_item)
                setPadding(padH, padV, padH, padV)
                isFocusable = true
                isClickable = true
                isSelected = isCurrent
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = marginV
                    bottomMargin = marginV
                }
                setOnClickListener {
                    onSelected(index)
                    closeDropdown(restoreFocus = true)
                    scheduleHudHide()
                }
            }
            itemViews.add(tv)
            dropdownItemsContainer.addView(tv)
        }

        // Keep D-pad focus cleanly trapped inside the dropdown until Back or OK
        itemViews.forEachIndexed { idx, view ->
            view.nextFocusLeftId = view.id
            view.nextFocusRightId = view.id
            view.nextFocusUpId = if (idx == 0) view.id else itemViews[idx - 1].id
            view.nextFocusDownId = if (idx == itemViews.lastIndex) view.id else itemViews[idx + 1].id
        }

        dropdownPanel.visibility = View.VISIBLE
        dropdownPanel.post {
            val anchorLoc = IntArray(2)
            val hudLoc = IntArray(2)
            anchor.getLocationInWindow(anchorLoc)
            hudOverlay.getLocationInWindow(hudLoc)
            val rawX = (anchorLoc[0] - hudLoc[0]).toFloat()
            val minX = dpToPx(24).toFloat()
            val maxX = (hudOverlay.width - dropdownPanel.width - dpToPx(24)).toFloat().coerceAtLeast(minX)
            dropdownPanel.translationX = rawX.coerceIn(minX, maxX)
            val focusTarget = itemViews.getOrNull(selectedIndex) ?: itemViews.firstOrNull()
            focusTarget?.requestFocus()
        }
        scheduleHudHide()
    }

    private fun closeDropdown(restoreFocus: Boolean) {
        val anchor = dropdownAnchor
        dropdownAnchor = null
        dropdownPanel.visibility = View.GONE
        dropdownItemsContainer.removeAllViews()
        if (restoreFocus && anchor != null && hudOverlay.visibility == View.VISIBLE) {
            anchor.post { anchor.requestFocus() }
        }
    }

    private fun openScheduleDrawer() {
        closeDropdown(restoreFocus = false)
        if (scheduleDrawer.visibility == View.VISIBLE) {
            closeScheduleDrawer(restoreFocus = true)
            return
        }
        val room = currentRoom ?: return
        val scheduleUrl = StreamRepository.latest?.scheduleUrl.orEmpty()

        hudHideJob?.cancel()
        scheduleDrawer.visibility = View.VISIBLE
        tvScheduleHeader.text = room.display.uppercase()
        scheduleLoading.visibility = View.VISIBLE
        tvScheduleStatus.visibility = View.GONE
        scheduleScroll.visibility = View.GONE
        scheduleListContainer.removeAllViews()

        scheduleLoadJob?.cancel()
        scheduleLoadJob = scope.launch {
            try {
                val days = ScheduleRepository.getDays(scheduleUrl)
                val nowSec = System.currentTimeMillis() / 1000L
                val activeDay = ScheduleRepository.selectActiveDay(days, nowSec)
                if (activeDay == null) {
                    showScheduleMessage(getString(R.string.schedule_empty))
                    return@launch
                }
                tvScheduleHeader.text = getString(
                    R.string.schedule_day_header,
                    room.display.uppercase(),
                    activeDay.index,
                    activeDay.date,
                )
                val events = ScheduleRepository.eventsForRoom(activeDay, room)
                if (events.isEmpty()) {
                    showScheduleMessage(getString(R.string.schedule_empty))
                    return@launch
                }
                renderScheduleEvents(events, nowSec)
            } catch (e: Exception) {
                showScheduleMessage("${getString(R.string.schedule_error)}\n${e.message ?: ""}".trim())
            }
        }
    }

    private fun showScheduleMessage(message: String) {
        scheduleLoading.visibility = View.GONE
        scheduleScroll.visibility = View.GONE
        tvScheduleStatus.visibility = View.VISIBLE
        tvScheduleStatus.text = message
    }

    private fun renderScheduleEvents(events: List<ScheduleEvent>, nowSec: Long) {
        scheduleLoading.visibility = View.GONE
        tvScheduleStatus.visibility = View.GONE
        scheduleScroll.visibility = View.VISIBLE
        scheduleListContainer.removeAllViews()

        val inflater = LayoutInflater.from(this)
        val itemViews = mutableListOf<View>()
        var focusIndex = -1

        events.forEachIndexed { idx, ev ->
            val row = inflater.inflate(R.layout.item_schedule_event, scheduleListContainer, false)
            row.id = View.generateViewId()

            val isNow = ev.startEpochSec > 0L && nowSec in ev.startEpochSec until ev.endEpochSec
            val isPast = ev.endEpochSec > 0L && nowSec >= ev.endEpochSec

            if (isNow) {
                focusIndex = idx
            } else if (focusIndex == -1 && !isPast) {
                focusIndex = idx
            }

            row.isSelected = isNow
            row.alpha = if (isPast) 0.55f else 1.0f

            row.findViewById<TextView>(R.id.tvSchedTime).text = ev.startTime
            row.findViewById<TextView>(R.id.tvSchedDuration).text =
                if (ev.durationMinutes > 0) "${ev.durationMinutes}m" else ""

            val tvLang = row.findViewById<TextView>(R.id.tvSchedLang)
            if (ev.language.isNotBlank()) {
                tvLang.visibility = View.VISIBLE
                tvLang.text = ev.language
            } else {
                tvLang.visibility = View.GONE
            }

            row.findViewById<View>(R.id.tvSchedNow).visibility = if (isNow) View.VISIBLE else View.GONE
            row.findViewById<TextView>(R.id.tvSchedTitle).text = ev.title

            val tvSpeakers = row.findViewById<TextView>(R.id.tvSchedSpeakers)
            val metaLine = listOfNotNull(
                ev.speakers.takeIf { it.isNotBlank() },
                ev.track.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (metaLine.isNotBlank()) {
                tvSpeakers.visibility = View.VISIBLE
                tvSpeakers.text = metaLine
            } else {
                tvSpeakers.visibility = View.GONE
            }

            val tvAbstract = row.findViewById<TextView>(R.id.tvSchedAbstract)
            if (ev.abstractText.isNotBlank()) {
                tvAbstract.visibility = View.VISIBLE
                tvAbstract.text = ev.abstractText
            } else {
                tvAbstract.visibility = View.GONE
            }

            row.setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus) {
                    v.alpha = 1.0f
                    tvAbstract.maxLines = 4
                } else {
                    v.alpha = if (isPast) 0.55f else 1.0f
                    tvAbstract.maxLines = 2
                }
            }

            itemViews.add(row)
            scheduleListContainer.addView(row)
        }

        // Trap D-pad cleanly inside the schedule drawer
        itemViews.forEachIndexed { idx, view ->
            view.nextFocusLeftId = view.id
            view.nextFocusRightId = view.id
            view.nextFocusUpId = if (idx == 0) view.id else itemViews[idx - 1].id
            view.nextFocusDownId = if (idx == itemViews.lastIndex) view.id else itemViews[idx + 1].id
        }

        val targetIdx = if (focusIndex >= 0) focusIndex else 0
        val targetView = itemViews.getOrNull(targetIdx)
        targetView?.post {
            scheduleScroll.smoothScrollTo(0, (targetView.top - dpToPx(24)).coerceAtLeast(0))
            targetView.requestFocus()
        }
    }

    private fun closeScheduleDrawer(restoreFocus: Boolean) {
        scheduleLoadJob?.cancel()
        if (scheduleDrawer.visibility == View.VISIBLE) {
            scheduleDrawer.visibility = View.GONE
            scheduleListContainer.removeAllViews()
            if (restoreFocus && hudOverlay.visibility == View.VISIBLE) {
                btnSchedule.post { btnSchedule.requestFocus() }
                scheduleHudHide()
            }
        }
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
        updateLiveStatusBadge()
        currentRoom?.let { updateHudProgressAndMeta(it) }
        if (focusCurrentRoom) {
            val card = currentRoom?.slug?.let { roomCardViews[it] } ?: btnAudioTrack
            card.post { card.requestFocus() }
        }
        scheduleHudHide()
    }

    private fun hideHud() {
        hudHideJob?.cancel()
        closeDropdown(restoreFocus = false)
        closeScheduleDrawer(restoreFocus = false)
        hudOverlay.visibility = View.GONE
    }

    private fun scheduleHudHide() {
        hudHideJob?.cancel()
        if (scheduleDrawer.visibility == View.VISIBLE) return
        val timeout = if (dropdownPanel.visibility == View.VISIBLE) DROPDOWN_TIMEOUT_MS else HUD_TIMEOUT_MS
        hudHideJob = scope.launch {
            delay(timeout)
            closeDropdown(restoreFocus = false)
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

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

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
                    if (scheduleDrawer.visibility == View.VISIBLE) {
                        closeScheduleDrawer(restoreFocus = true)
                        return true
                    }
                    if (dropdownPanel.visibility == View.VISIBLE) {
                        closeDropdown(restoreFocus = true)
                        scheduleHudHide()
                        return true
                    }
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
