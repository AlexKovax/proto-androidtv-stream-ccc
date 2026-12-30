package de.ccc.streamtv

import android.os.Bundle
import android.view.KeyEvent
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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
class ReplayPlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_EVENT_GUID = "extra_event_guid"
        const val EXTRA_PREFERRED_LANG = "extra_preferred_lang"
        private const val HUD_TIMEOUT_MS = 6_000L
        private const val DROPDOWN_TIMEOUT_MS = 10_000L
        private const val QUICK_SEEK_MS = 10_000L
        private const val BUTTON_SEEK_MS = 30_000L
    }

    private data class EmbeddedAudioOption(
        val group: Tracks.Group,
        val trackIndex: Int,
        val langCode: String,
        val label: String,
    )

    private data class QualityOption(
        val isHd: Boolean,
        val label: String,
        val menuLabel: String,
        val recording: ReplayRecording,
    )

    private val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var hudHideJob: Job? = null
    private var tickerJob: Job? = null
    private var feedbackHideJob: Job? = null
    private var loadRecordingJob: Job? = null

    private lateinit var playerView: PlayerView
    private lateinit var statusBanner: View
    private lateinit var statusSpinner: View
    private lateinit var tvStatusText: TextView
    private lateinit var tvSeekFeedback: TextView
    private lateinit var hudOverlay: View
    private lateinit var tvHudRoom: TextView
    private lateinit var tvHudTitle: TextView
    private lateinit var tvHudMeta: TextView
    private lateinit var tvHudBadge: TextView
    private lateinit var tvPosition: TextView
    private lateinit var pbTimeline: ProgressBar
    private lateinit var tvDurationTotal: TextView
    private lateinit var btnPlayPause: TextView
    private lateinit var btnRewind: TextView
    private lateinit var btnForward: TextView
    private lateinit var btnAudio: TextView
    private lateinit var btnQuality: TextView
    private lateinit var btnSpeed: TextView
    private lateinit var btnInfo: TextView
    private lateinit var tvStats: TextView
    private lateinit var dropdownPanel: LinearLayout
    private lateinit var tvDropdownTitle: TextView
    private lateinit var dropdownItemsContainer: LinearLayout
    private lateinit var infoDrawer: LinearLayout
    private lateinit var infoScroll: ScrollView
    private lateinit var tvInfoTitle: TextView
    private lateinit var tvInfoSubtitle: TextView
    private lateinit var tvInfoMeta: TextView
    private lateinit var tvInfoDescription: TextView

    private var player: ExoPlayer? = null
    private var currentEvent: ReplayEvent? = null
    private var mediaBundle: ReplayMediaBundle? = null
    private var qualityOptions: List<QualityOption> = emptyList()
    private var selectedQualityIndex: Int = 0
    private var embeddedAudioOptions: List<EmbeddedAudioOption> = emptyList()
    private var selectedAudioIndex: Int = 0
    private var selectedSpeedIndex: Int = 1 // 1.0x
    private var preferredLangCode: String? = null
    private var appliedInitialLangPref: Boolean = false
    private var pendingResumePositionMs: Long = 0L
    private var dropdownAnchor: View? = null
    private var lastSavedAtMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_replay_player)

        playerView = findViewById(R.id.replayPlayerView)
        statusBanner = findViewById(R.id.replayStatusBanner)
        statusSpinner = findViewById(R.id.replayStatusSpinner)
        tvStatusText = findViewById(R.id.tvReplayStatusText)
        tvSeekFeedback = findViewById(R.id.tvSeekFeedback)
        hudOverlay = findViewById(R.id.replayHudOverlay)
        tvHudRoom = findViewById(R.id.tvReplayHudRoom)
        tvHudTitle = findViewById(R.id.tvReplayHudTitle)
        tvHudMeta = findViewById(R.id.tvReplayHudMeta)
        tvHudBadge = findViewById(R.id.tvReplayHudBadge)
        tvPosition = findViewById(R.id.tvReplayPosition)
        pbTimeline = findViewById(R.id.pbReplayTimeline)
        tvDurationTotal = findViewById(R.id.tvReplayDurationTotal)
        btnPlayPause = findViewById(R.id.btnReplayPlayPause)
        btnRewind = findViewById(R.id.btnReplayRewind)
        btnForward = findViewById(R.id.btnReplayForward)
        btnAudio = findViewById(R.id.btnReplayAudio)
        btnQuality = findViewById(R.id.btnReplayQuality)
        btnSpeed = findViewById(R.id.btnReplaySpeed)
        btnInfo = findViewById(R.id.btnReplayInfo)
        tvStats = findViewById(R.id.tvReplayStats)
        dropdownPanel = findViewById(R.id.replayDropdownPanel)
        tvDropdownTitle = findViewById(R.id.tvReplayDropdownTitle)
        dropdownItemsContainer = findViewById(R.id.replayDropdownItemsContainer)
        infoDrawer = findViewById(R.id.replayInfoDrawer)
        infoScroll = findViewById(R.id.replayInfoScroll)
        tvInfoTitle = findViewById(R.id.tvInfoTitle)
        tvInfoSubtitle = findViewById(R.id.tvInfoSubtitle)
        tvInfoMeta = findViewById(R.id.tvInfoMeta)
        tvInfoDescription = findViewById(R.id.tvInfoDescription)

        preferredLangCode = intent.getStringExtra(EXTRA_PREFERRED_LANG)?.let { normalizeLangCode(it) }

        setupButtons()
        updateAudioLabel()
        updateQualityLabel()
        updateSpeedLabel()

        val guid = intent.getStringExtra(EXTRA_EVENT_GUID)
        val cachedEvent = ReplaysRepository.findEvent(guid)
        if (cachedEvent != null) {
            currentEvent = cachedEvent
            bindEventMetadata(cachedEvent)
        } else if (!guid.isNullOrBlank()) {
            showStatus(getString(R.string.replay_loading_video), showSpinner = true)
            scope.launch {
                try {
                    ReplaysRepository.getCatalog()
                    val found = ReplaysRepository.findEvent(guid)
                    if (found != null) {
                        currentEvent = found
                        bindEventMetadata(found)
                        startLoadingAndPlaying()
                    } else {
                        showStatus(getString(R.string.replay_no_video), showSpinner = false)
                    }
                } catch (e: Exception) {
                    showStatus("${getString(R.string.replay_error_video)}: ${e.message ?: ""}", showSpinner = false)
                }
            }
        } else {
            showStatus(getString(R.string.replay_no_video), showSpinner = false)
        }
    }

    private fun setupButtons() {
        btnPlayPause.setOnClickListener {
            togglePlayPause()
            scheduleHudHide()
        }
        btnRewind.setOnClickListener {
            seekBy(-BUTTON_SEEK_MS)
            scheduleHudHide()
        }
        btnForward.setOnClickListener {
            seekBy(+BUTTON_SEEK_MS)
            scheduleHudHide()
        }
        btnAudio.setOnClickListener { openAudioDropdown() }
        btnQuality.setOnClickListener { openQualityDropdown() }
        btnSpeed.setOnClickListener { openSpeedDropdown() }
        btnInfo.setOnClickListener { openInfoDrawer() }
    }

    override fun onStart() {
        super.onStart()
        if (currentEvent != null && player == null) {
            startLoadingAndPlaying()
        }
        startTicker()
    }

    override fun onStop() {
        super.onStop()
        saveWatchProgress(force = true)
        tickerJob?.cancel()
        loadRecordingJob?.cancel()
        releasePlayer()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun bindEventMetadata(event: ReplayEvent) {
        val roomLabel = event.roomTag.ifBlank { event.dayTag.ifBlank { "40C3" } }
        tvHudRoom.text = roomLabel
        tvHudTitle.text = event.title

        val viewsStr = when {
            event.viewCount >= 1000 -> getString(R.string.views_short_k, event.viewCount / 1000.0)
            event.viewCount > 0 -> getString(R.string.views_short, event.viewCount)
            else -> null
        }
        val metaParts = listOfNotNull(
            event.persons.takeIf { it.isNotBlank() },
            event.dayTag.takeIf { it.isNotBlank() },
            event.trackTag.takeIf { it.isNotBlank() },
            viewsStr,
        )
        tvHudMeta.text = metaParts.joinToString(" · ")

        // Populate info drawer
        tvInfoTitle.text = event.title
        if (event.subtitle.isNotBlank()) {
            tvInfoSubtitle.visibility = View.VISIBLE
            tvInfoSubtitle.text = event.subtitle
        } else {
            tvInfoSubtitle.visibility = View.GONE
        }
        tvInfoMeta.text = listOfNotNull(
            event.persons.takeIf { it.isNotBlank() },
            event.roomTag.takeIf { it.isNotBlank() },
            event.dayTag.takeIf { it.isNotBlank() },
            event.trackTag.takeIf { it.isNotBlank() },
            event.durationFormatted.takeIf { it.isNotBlank() },
            viewsStr,
        ).joinToString(" · ")
        tvInfoDescription.text = event.description

        if (event.lengthSec > 0) {
            tvDurationTotal.text = formatTimeMs(event.lengthSec * 1000L)
        }
    }

    private fun startLoadingAndPlaying() {
        val event = currentEvent ?: return
        showStatus(getString(R.string.replay_loading_video), showSpinner = true)

        loadRecordingJob?.cancel()
        loadRecordingJob = scope.launch {
            try {
                val bundle = ReplaysRepository.getMediaBundle(event)
                if (!bundle.hasPlayableVideo) {
                    showStatus(getString(R.string.replay_no_video), showSpinner = false)
                    return@launch
                }
                mediaBundle = bundle
                buildQualityOptions(bundle)
                if (qualityOptions.isEmpty()) {
                    showStatus(getString(R.string.replay_no_video), showSpinner = false)
                    return@launch
                }
                selectedQualityIndex = 0
                updateQualityLabel()

                pendingResumePositionMs = WatchHistoryStore.getResumePositionMs(this@ReplayPlayerActivity, event.guid)
                initPlayerAndLoadUrl(qualityOptions[selectedQualityIndex].recording.url, seekPositionMs = pendingResumePositionMs)
                if (pendingResumePositionMs > 0L) {
                    showSeekFeedback(getString(R.string.replay_resumed_at, formatTimeMs(pendingResumePositionMs)))
                }
            } catch (e: Exception) {
                showStatus("${getString(R.string.replay_error_video)}\n${e.message ?: ""}".trim(), showSpinner = false)
            }
        }
    }

    private fun buildQualityOptions(bundle: ReplayMediaBundle) {
        val opts = mutableListOf<QualityOption>()
        bundle.hdRecording?.let { rec ->
            opts.add(
                QualityOption(
                    isHd = true,
                    label = rec.resolutionLabel,
                    menuLabel = if (rec.height >= 1000) getString(R.string.quality_1080_menu) else "${rec.resolutionLabel} (HD)",
                    recording = rec,
                )
            )
        }
        bundle.sdRecording?.let { rec ->
            opts.add(
                QualityOption(
                    isHd = false,
                    label = rec.resolutionLabel,
                    menuLabel = if (rec.height == 576) getString(R.string.quality_576_menu) else "${rec.resolutionLabel} (SD)",
                    recording = rec,
                )
            )
        }
        if (opts.isEmpty()) {
            val fallback = bundle.singleLangHd.values.firstOrNull() ?: bundle.singleLangSd.values.firstOrNull()
            if (fallback != null) {
                opts.add(
                    QualityOption(
                        isHd = fallback.highQuality,
                        label = fallback.resolutionLabel,
                        menuLabel = fallback.resolutionLabel,
                        recording = fallback,
                    )
                )
            }
        }
        qualityOptions = opts
        btnQuality.visibility = if (opts.size > 1) View.VISIBLE else View.GONE
    }

    private fun initPlayerAndLoadUrl(url: String, seekPositionMs: Long) {
        if (player == null) {
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12_000)
                .setReadTimeoutMs(20_000)
                .setUserAgent("CCCLiveTV/1.0 (AndroidTV)")

            val exo = ExoPlayer.Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
                .build()
                .also { p ->
                    p.addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            when (playbackState) {
                                Player.STATE_BUFFERING -> showStatus(getString(R.string.replay_loading_video), showSpinner = true)
                                Player.STATE_READY -> hideStatus()
                                Player.STATE_ENDED -> {
                                    saveWatchProgress(force = true)
                                    showHud(focusPlayPause = true)
                                }
                                Player.STATE_IDLE -> Unit
                            }
                            updatePlayStateUi()
                        }

                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            updatePlayStateUi()
                        }

                        override fun onTracksChanged(tracks: Tracks) {
                            refreshEmbeddedAudioOptions(tracks)
                        }

                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            if (videoSize.width > 0 && videoSize.height > 0) {
                                tvStats.text = "${videoSize.width}×${videoSize.height}"
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            showStatus(
                                "${getString(R.string.replay_error_video)}: ${error.errorCodeName}",
                                showSpinner = false,
                            )
                        }
                    })
                }
            player = exo
            playerView.player = exo
        }

        val exo = player ?: return
        embeddedAudioOptions = emptyList()
        selectedAudioIndex = 0
        appliedInitialLangPref = false

        exo.setMediaItem(MediaItem.fromUri(url))
        exo.playbackParameters = PlaybackParameters(speeds[selectedSpeedIndex])
        if (seekPositionMs > 0L) {
            exo.seekTo(seekPositionMs)
        }
        exo.prepare()
        exo.playWhenReady = true
        showHud(focusPlayPause = false)
    }

    private fun releasePlayer() {
        playerView.player = null
        player?.release()
        player = null
    }

    private fun togglePlayPause() {
        val exo = player ?: return
        if (exo.playbackState == Player.STATE_ENDED) {
            exo.seekTo(0L)
            exo.play()
        } else if (exo.isPlaying) {
            exo.pause()
        } else {
            exo.play()
        }
        updatePlayStateUi()
    }

    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val dur = exo.duration.takeIf { it > 0L } ?: ((currentEvent?.lengthSec ?: 0) * 1000L)
        val target = (exo.currentPosition + deltaMs).coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
        exo.seekTo(target)
        updateTimelineUi()
        val sec = (kotlin.math.abs(deltaMs) / 1000L).toInt()
        val msg = if (deltaMs < 0) getString(R.string.replay_seek_back, sec)
        else getString(R.string.replay_seek_forward, sec)
        showSeekFeedback(msg)
    }

    private fun showSeekFeedback(message: String) {
        feedbackHideJob?.cancel()
        tvSeekFeedback.text = message
        tvSeekFeedback.visibility = View.VISIBLE
        feedbackHideJob = scope.launch {
            delay(1_200L)
            tvSeekFeedback.visibility = View.GONE
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                updateTimelineUi()
                saveWatchProgress(force = false)
                delay(1_000L)
            }
        }
    }

    private fun saveWatchProgress(force: Boolean) {
        val event = currentEvent ?: return
        val exo = player ?: return
        val dur = exo.duration
        if (dur <= 0L) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastSavedAtMs) < 5_000L) return
        lastSavedAtMs = now
        WatchHistoryStore.saveProgress(this, event.guid, exo.currentPosition, dur)
    }

    private fun updateTimelineUi() {
        val exo = player ?: return
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val dur = exo.duration.takeIf { it > 0L } ?: ((currentEvent?.lengthSec ?: 0) * 1000L)
        tvPosition.text = formatTimeMs(pos)
        if (dur > 0L) {
            tvDurationTotal.text = formatTimeMs(dur)
            pbTimeline.progress = ((pos.toDouble() / dur.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        }
    }

    private fun updatePlayStateUi() {
        val exo = player
        val isPlaying = exo?.isPlaying == true
        btnPlayPause.text = if (isPlaying) getString(R.string.replay_pause) else getString(R.string.replay_play)

        val speed = speeds[selectedSpeedIndex]
        if (exo != null && exo.playbackState == Player.STATE_READY && !isPlaying) {
            tvHudBadge.text = getString(R.string.paused_badge)
            tvHudBadge.setBackgroundResource(R.drawable.bg_paused_badge)
        } else if (speed != 1.0f) {
            tvHudBadge.text = "${formatSpeed(speed)} · ${getString(R.string.replay_badge)}"
            tvHudBadge.setBackgroundResource(R.drawable.bg_replay_badge)
        } else {
            tvHudBadge.text = getString(R.string.replay_badge)
            tvHudBadge.setBackgroundResource(R.drawable.bg_replay_badge)
        }
    }

    private fun refreshEmbeddedAudioOptions(tracks: Tracks) {
        val origLang = normalizeLangCode(currentEvent?.originalLanguage)
        val options = mutableListOf<EmbeddedAudioOption>()
        var currentSelected = 0

        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val rawCode = fmt.language?.takeIf { it.isNotBlank() && it != "und" }
                val normCode = normalizeLangCode(rawCode)
                val baseName = when {
                    normCode.isNotBlank() -> friendlyLangName(normCode)
                    !fmt.label.isNullOrBlank() -> fmt.label!!
                    else -> "Track ${options.size + 1}"
                }
                val niceLabel = if (normCode.isNotBlank() && normCode == origLang) {
                    "$baseName (${getString(R.string.replay_original_tag)})"
                } else {
                    baseName
                }
                if (group.isTrackSelected(i)) {
                    currentSelected = options.size
                }
                options.add(
                    EmbeddedAudioOption(
                        group = group,
                        trackIndex = i,
                        langCode = normCode,
                        label = niceLabel,
                    )
                )
            }
        }

        embeddedAudioOptions = options
        selectedAudioIndex = currentSelected.coerceIn(0, (options.size - 1).coerceAtLeast(0))

        // Auto-select preferred language if user came from a language filter (e.g. FR) or switched quality
        val pref = preferredLangCode
        if (!appliedInitialLangPref && !pref.isNullOrBlank() && options.size > 1) {
            val matchIdx = options.indexOfFirst { it.langCode == pref }
            if (matchIdx >= 0 && matchIdx != selectedAudioIndex) {
                appliedInitialLangPref = true
                selectEmbeddedAudioTrack(matchIdx)
                return
            }
            appliedInitialLangPref = true
        }

        updateAudioLabel()
    }

    private fun selectEmbeddedAudioTrack(index: Int) {
        val exo = player ?: return
        val opt = embeddedAudioOptions.getOrNull(index) ?: return
        selectedAudioIndex = index
        if (opt.langCode.isNotBlank()) {
            preferredLangCode = opt.langCode
        }
        val override = TrackSelectionOverride(opt.group.mediaTrackGroup, listOf(opt.trackIndex))
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(override)
            .build()
        updateAudioLabel()
    }

    private fun updateAudioLabel() {
        val label = embeddedAudioOptions.getOrNull(selectedAudioIndex)?.label
            ?: friendlyLangName(currentEvent?.originalLanguage)
        btnAudio.text = "${getString(R.string.audio_prefix)} : $label ▾"
    }

    private fun openAudioDropdown() {
        closeInfoDrawer(restoreFocus = false)
        if (dropdownPanel.visibility == View.VISIBLE && dropdownAnchor === btnAudio) {
            closeDropdown(restoreFocus = true)
            return
        }

        if (embeddedAudioOptions.size > 1) {
            openDropdown(
                anchor = btnAudio,
                title = getString(R.string.audio_prefix),
                items = embeddedAudioOptions.map { it.label },
                selectedIndex = selectedAudioIndex.coerceIn(0, embeddedAudioOptions.lastIndex),
            ) { index ->
                selectEmbeddedAudioTrack(index)
            }
            return
        }

        // Fallback: if the currently loaded MP4 only has 1 audio track, check if separate single-lang MP4s exist
        val bundle = mediaBundle
        val isHd = qualityOptions.getOrNull(selectedQualityIndex)?.isHd ?: true
        val altMap = if (isHd) {
            bundle?.singleLangHd?.takeIf { it.size > 1 } ?: bundle?.singleLangSd
        } else {
            bundle?.singleLangSd?.takeIf { it.size > 1 } ?: bundle?.singleLangHd
        }
        if (altMap != null && altMap.size > 1) {
            val entries = altMap.entries.toList()
            val origLang = normalizeLangCode(currentEvent?.originalLanguage)
            val labels = entries.map { (code, _) ->
                val base = friendlyLangName(code)
                if (code == origLang) "$base (${getString(R.string.replay_original_tag)})" else base
            }
            val currentCode = preferredLangCode ?: origLang
            val curIdx = entries.indexOfFirst { it.key == currentCode }.coerceAtLeast(0)
            openDropdown(
                anchor = btnAudio,
                title = getString(R.string.audio_prefix),
                items = labels,
                selectedIndex = curIdx,
            ) { index ->
                val chosen = entries[index]
                preferredLangCode = chosen.key
                val pos = player?.currentPosition ?: 0L
                initPlayerAndLoadUrl(chosen.value.url, seekPositionMs = pos)
            }
            return
        }

        // Single track only — still display cleanly in dropdown
        val singleLabel = embeddedAudioOptions.firstOrNull()?.label
            ?: friendlyLangName(currentEvent?.originalLanguage)
        openDropdown(
            anchor = btnAudio,
            title = getString(R.string.audio_prefix),
            items = listOf(singleLabel),
            selectedIndex = 0,
        ) { }
    }

    private fun openQualityDropdown() {
        closeInfoDrawer(restoreFocus = false)
        if (dropdownPanel.visibility == View.VISIBLE && dropdownAnchor === btnQuality) {
            closeDropdown(restoreFocus = true)
            return
        }
        if (qualityOptions.isEmpty()) return
        openDropdown(
            anchor = btnQuality,
            title = getString(R.string.quality_prefix),
            items = qualityOptions.map { it.menuLabel },
            selectedIndex = selectedQualityIndex.coerceIn(0, qualityOptions.lastIndex),
        ) { index ->
            if (index != selectedQualityIndex) {
                selectedQualityIndex = index
                updateQualityLabel()
                val pos = player?.currentPosition ?: 0L
                initPlayerAndLoadUrl(qualityOptions[index].recording.url, seekPositionMs = pos)
            }
        }
    }

    private fun updateQualityLabel() {
        val label = qualityOptions.getOrNull(selectedQualityIndex)?.label ?: "HD"
        btnQuality.text = "${getString(R.string.quality_prefix)} : $label ▾"
    }

    private fun openSpeedDropdown() {
        closeInfoDrawer(restoreFocus = false)
        if (dropdownPanel.visibility == View.VISIBLE && dropdownAnchor === btnSpeed) {
            closeDropdown(restoreFocus = true)
            return
        }
        openDropdown(
            anchor = btnSpeed,
            title = getString(R.string.speed_prefix),
            items = speeds.map { formatSpeed(it) },
            selectedIndex = selectedSpeedIndex,
        ) { index ->
            selectedSpeedIndex = index
            player?.playbackParameters = PlaybackParameters(speeds[index])
            updateSpeedLabel()
            updatePlayStateUi()
        }
    }

    private fun updateSpeedLabel() {
        btnSpeed.text = "${getString(R.string.speed_prefix)} : ${formatSpeed(speeds[selectedSpeedIndex])} ▾"
    }

    private fun formatSpeed(speed: Float): String {
        return if (speed == speed.toInt().toFloat()) "${speed.toInt()}×" else "${speed}×"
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
                setTextColor(ContextCompat.getColorStateList(this@ReplayPlayerActivity, R.color.tv_pill_text))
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

    private fun openInfoDrawer() {
        closeDropdown(restoreFocus = false)
        if (infoDrawer.visibility == View.VISIBLE) {
            closeInfoDrawer(restoreFocus = true)
            return
        }
        hudHideJob?.cancel()
        infoDrawer.visibility = View.VISIBLE
        infoScroll.post {
            infoScroll.scrollTo(0, 0)
            infoScroll.requestFocus()
        }
    }

    private fun closeInfoDrawer(restoreFocus: Boolean) {
        if (infoDrawer.visibility == View.VISIBLE) {
            infoDrawer.visibility = View.GONE
            if (restoreFocus && hudOverlay.visibility == View.VISIBLE) {
                btnInfo.post { btnInfo.requestFocus() }
                scheduleHudHide()
            }
        }
    }

    private fun showHud(focusPlayPause: Boolean) {
        hudOverlay.visibility = View.VISIBLE
        updateTimelineUi()
        updatePlayStateUi()
        if (focusPlayPause) {
            btnPlayPause.post { btnPlayPause.requestFocus() }
        }
        scheduleHudHide()
    }

    private fun hideHud() {
        hudHideJob?.cancel()
        closeDropdown(restoreFocus = false)
        closeInfoDrawer(restoreFocus = false)
        hudOverlay.visibility = View.GONE
    }

    private fun scheduleHudHide() {
        hudHideJob?.cancel()
        if (infoDrawer.visibility == View.VISIBLE) return
        val timeout = if (dropdownPanel.visibility == View.VISIBLE) DROPDOWN_TIMEOUT_MS else HUD_TIMEOUT_MS
        hudHideJob = scope.launch {
            delay(timeout)
            closeDropdown(restoreFocus = false)
            if (player?.isPlaying == true) {
                hudOverlay.visibility = View.GONE
            }
        }
    }

    private fun showStatus(message: String, showSpinner: Boolean) {
        statusSpinner.visibility = if (showSpinner) View.VISIBLE else View.GONE
        tvStatusText.text = message
        statusBanner.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        statusBanner.visibility = View.GONE
    }

    private fun formatTimeMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            "%d:%02d:%02d".format(h, m, s)
        } else {
            "%02d:%02d".format(m, s)
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlayPause()
                    showHud(focusPlayPause = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-BUTTON_SEEK_MS)
                    showHud(focusPlayPause = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(+BUTTON_SEEK_MS)
                    showHud(focusPlayPause = false)
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (infoDrawer.visibility == View.VISIBLE) {
                        closeInfoDrawer(restoreFocus = true)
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
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (hudOverlay.visibility != View.VISIBLE) {
                        seekBy(-QUICK_SEEK_MS)
                        showHud(focusPlayPause = false)
                        return true
                    }
                    scheduleHudHide()
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (hudOverlay.visibility != View.VISIBLE) {
                        seekBy(+QUICK_SEEK_MS)
                        showHud(focusPlayPause = false)
                        return true
                    }
                    scheduleHudHide()
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER -> {
                    if (hudOverlay.visibility != View.VISIBLE) {
                        togglePlayPause()
                        showHud(focusPlayPause = true)
                        return true
                    }
                    scheduleHudHide()
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_INFO -> {
                    if (hudOverlay.visibility != View.VISIBLE) {
                        showHud(focusPlayPause = true)
                        return true
                    }
                    scheduleHudHide()
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
