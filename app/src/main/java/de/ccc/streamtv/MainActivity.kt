package de.ccc.streamtv

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class HomeSection {
        LIVE,
        REPLAYS,
    }

    private enum class ReplaySortMode(val labelRes: Int) {
        RECENT(R.string.sort_recent),
        POPULAR(R.string.sort_popular),
        CHRONO(R.string.sort_chrono),
    }

    private enum class ReplayLangFilter(val labelRes: Int, val langCode: String?) {
        ALL(R.string.lang_filter_all, null),
        EN(R.string.lang_filter_en, "eng"),
        DE(R.string.lang_filter_de, "deu"),
        FR(R.string.lang_filter_fr, "fra"),
    }

    private sealed class ReplayCategoryFilter(val key: String) {
        object All : ReplayCategoryFilter("all")
        object Featured : ReplayCategoryFilter("featured")
        data class Day(val dayTag: String) : ReplayCategoryFilter("day:$dayTag")
        data class Track(val trackTag: String) : ReplayCategoryFilter("track:$trackTag")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var autoRefreshJob: Job? = null
    private var clockJob: Job? = null
    private var replaysLoadJob: Job? = null

    // Header
    private lateinit var headerStatusDot: View
    private lateinit var tvConferenceTitle: TextView
    private lateinit var btnTabLive: TextView
    private lateinit var btnTabReplays: TextView
    private lateinit var tvClock: TextView
    private lateinit var btnRefresh: TextView
    private lateinit var tvFooterHint: TextView

    // Live section
    private lateinit var liveSectionContainer: View
    private lateinit var gridContainer: LinearLayout
    private lateinit var rowTop: LinearLayout
    private lateinit var rowBottom: LinearLayout
    private lateinit var loadingContainer: View
    private lateinit var errorContainer: View
    private lateinit var tvErrorMessage: TextView
    private lateinit var btnRetry: TextView
    private lateinit var btnErrorOpenReplays: TextView

    // Replays section
    private lateinit var replaysSectionContainer: View
    private lateinit var replayFiltersContainer: LinearLayout
    private lateinit var btnReplayLang: TextView
    private lateinit var btnReplaySort: TextView
    private lateinit var tvReplayCount: TextView
    private lateinit var rvReplays: RecyclerView
    private lateinit var replaysLoadingContainer: View
    private lateinit var replaysErrorContainer: View
    private lateinit var tvReplaysErrorMessage: TextView
    private lateinit var btnReplaysRetry: TextView
    private lateinit var tvReplaysEmpty: TextView

    private lateinit var replayAdapter: ReplayGridAdapter

    private val cardViewsBySlug = linkedMapOf<String, View>()
    private var lastFocusedSlug: String? = null
    private var lastFocusedReplayGuid: String? = null
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private var activeSection: HomeSection = HomeSection.LIVE
    private var replayCategoryFilter: ReplayCategoryFilter = ReplayCategoryFilter.All
    private var replaySortMode: ReplaySortMode = ReplaySortMode.RECENT
    private var replayLangFilter: ReplayLangFilter = ReplayLangFilter.ALL
    private val filterPillViews = linkedMapOf<String, TextView>()
    private var builtFilterKeys: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        headerStatusDot = findViewById(R.id.headerStatusDot)
        tvConferenceTitle = findViewById(R.id.tvConferenceTitle)
        btnTabLive = findViewById(R.id.btnTabLive)
        btnTabReplays = findViewById(R.id.btnTabReplays)
        tvClock = findViewById(R.id.tvClock)
        btnRefresh = findViewById(R.id.btnRefresh)
        tvFooterHint = findViewById(R.id.tvFooterHint)

        liveSectionContainer = findViewById(R.id.liveSectionContainer)
        gridContainer = findViewById(R.id.gridContainer)
        rowTop = findViewById(R.id.rowTop)
        rowBottom = findViewById(R.id.rowBottom)
        loadingContainer = findViewById(R.id.loadingContainer)
        errorContainer = findViewById(R.id.errorContainer)
        tvErrorMessage = findViewById(R.id.tvErrorMessage)
        btnRetry = findViewById(R.id.btnRetry)
        btnErrorOpenReplays = findViewById(R.id.btnErrorOpenReplays)

        replaysSectionContainer = findViewById(R.id.replaysSectionContainer)
        replayFiltersContainer = findViewById(R.id.replayFiltersContainer)
        btnReplayLang = findViewById(R.id.btnReplayLang)
        btnReplaySort = findViewById(R.id.btnReplaySort)
        tvReplayCount = findViewById(R.id.tvReplayCount)
        rvReplays = findViewById(R.id.rvReplays)
        replaysLoadingContainer = findViewById(R.id.replaysLoadingContainer)
        replaysErrorContainer = findViewById(R.id.replaysErrorContainer)
        tvReplaysErrorMessage = findViewById(R.id.tvReplaysErrorMessage)
        btnReplaysRetry = findViewById(R.id.btnReplaysRetry)
        tvReplaysEmpty = findViewById(R.id.tvReplaysEmpty)

        setupReplaysGrid()
        setupListeners()
        updateTabUi()

        StreamRepository.latest?.let { renderStreams(it, requestInitialFocus = true) }
    }

    private fun setupReplaysGrid() {
        replayAdapter = ReplayGridAdapter(
            scope = scope,
            onEventClicked = { event ->
                lastFocusedReplayGuid = event.guid
                val intent = Intent(this, ReplayPlayerActivity::class.java).apply {
                    putExtra(ReplayPlayerActivity.EXTRA_EVENT_GUID, event.guid)
                    replayLangFilter.langCode?.let {
                        putExtra(ReplayPlayerActivity.EXTRA_PREFERRED_LANG, it)
                    }
                }
                startActivity(intent)
            },
            onEventFocused = { event ->
                lastFocusedReplayGuid = event.guid
            },
        )
        rvReplays.layoutManager = GridLayoutManager(this, 3)
        rvReplays.adapter = replayAdapter
        rvReplays.itemAnimator = null
        val gapPx = dpToPx(12)
        rvReplays.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State,
            ) {
                val pos = parent.getChildAdapterPosition(view)
                if (pos == RecyclerView.NO_POSITION) return
                val col = pos % 3
                outRect.left = if (col == 0) 0 else gapPx / 2
                outRect.right = if (col == 2) 0 else gapPx / 2
                outRect.bottom = gapPx
            }
        })
    }

    private fun setupListeners() {
        btnTabLive.setOnClickListener {
            switchSection(HomeSection.LIVE, focusContent = true)
        }
        btnTabReplays.setOnClickListener {
            switchSection(HomeSection.REPLAYS, focusContent = true)
        }
        btnRefresh.setOnClickListener {
            if (activeSection == HomeSection.LIVE) {
                loadStreams(showSpinnerIfEmpty = false)
            } else {
                loadReplays(forceRefresh = true, focusGridAfter = false)
            }
        }
        btnRetry.setOnClickListener { loadStreams(showSpinnerIfEmpty = true) }
        btnErrorOpenReplays.setOnClickListener {
            switchSection(HomeSection.REPLAYS, focusContent = true)
        }
        btnReplaysRetry.setOnClickListener {
            loadReplays(forceRefresh = true, focusGridAfter = true)
        }
        btnReplayLang.setOnClickListener {
            val all = ReplayLangFilter.values()
            replayLangFilter = all[(replayLangFilter.ordinal + 1) % all.size]
            btnReplayLang.text = getString(replayLangFilter.labelRes)
            applyReplaysFilterAndSort(scrollToTop = true)
        }
        btnReplaySort.setOnClickListener {
            val all = ReplaySortMode.values()
            replaySortMode = all[(replaySortMode.ordinal + 1) % all.size]
            btnReplaySort.text = getString(replaySortMode.labelRes)
            applyReplaysFilterAndSort(scrollToTop = true)
        }
    }

    private fun switchSection(section: HomeSection, focusContent: Boolean) {
        val changed = (activeSection != section)
        activeSection = section
        updateTabUi()

        if (section == HomeSection.LIVE) {
            if (cardViewsBySlug.isEmpty()) {
                loadStreams(showSpinnerIfEmpty = true)
            } else if (focusContent) {
                val target = lastFocusedSlug?.let { cardViewsBySlug[it] } ?: cardViewsBySlug.values.firstOrNull()
                target?.post { target.requestFocus() }
            }
            if (changed) startAutoRefresh()
        } else {
            autoRefreshJob?.cancel()
            val cached = ReplaysRepository.latestCatalog
            if (cached != null) {
                renderReplaysCatalog(cached, focusGridAfter = focusContent)
            } else {
                loadReplays(forceRefresh = false, focusGridAfter = focusContent)
            }
        }
    }

    private fun updateTabUi() {
        val isLive = activeSection == HomeSection.LIVE
        btnTabLive.isSelected = isLive
        btnTabReplays.isSelected = !isLive

        headerStatusDot.setBackgroundResource(
            if (isLive) R.drawable.bg_live_badge else R.drawable.bg_replay_badge
        )
        liveSectionContainer.visibility = if (isLive) View.VISIBLE else View.GONE
        replaysSectionContainer.visibility = if (isLive) View.GONE else View.VISIBLE
        tvFooterHint.setText(if (isLive) R.string.footer_hint else R.string.footer_hint_replays)

        if (!isLive) {
            val replayTitle = ReplaysRepository.latestCatalog?.title
            if (!replayTitle.isNullOrBlank()) {
                tvConferenceTitle.text = replayTitle
            }
        } else {
            val liveTitle = StreamRepository.latest?.conferenceTitle
            if (!liveTitle.isNullOrBlank()) {
                tvConferenceTitle.text = liveTitle
            }
        }
    }

    override fun onResume() {
        super.onResume()
        startClock()
        if (activeSection == HomeSection.LIVE) {
            startAutoRefresh()
        } else if (ReplaysRepository.latestCatalog != null) {
            // Refresh watch progress bars after returning from ReplayPlayerActivity
            replayAdapter.notifyDataSetChanged()
        }
    }

    override fun onPause() {
        super.onPause()
        autoRefreshJob?.cancel()
        clockJob?.cancel()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun startClock() {
        clockJob?.cancel()
        clockJob = scope.launch {
            while (isActive) {
                tvClock.text = clockFormat.format(Date())
                if (activeSection == HomeSection.LIVE) {
                    refreshProgressBarsOnly()
                }
                delay(15_000L)
            }
        }
    }

    private fun startAutoRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = scope.launch {
            while (isActive) {
                loadStreams(showSpinnerIfEmpty = cardViewsBySlug.isEmpty())
                delay(60_000L)
            }
        }
    }

    private fun loadStreams(showSpinnerIfEmpty: Boolean) {
        scope.launch {
            if (showSpinnerIfEmpty && cardViewsBySlug.isEmpty()) {
                loadingContainer.visibility = View.VISIBLE
                errorContainer.visibility = View.GONE
                gridContainer.visibility = View.GONE
            }
            try {
                val data = StreamRepository.refresh()
                val hadCards = cardViewsBySlug.isNotEmpty()
                renderStreams(data, requestInitialFocus = !hadCards && activeSection == HomeSection.LIVE)
                // Warm up today's schedule cache in the background for instant opening in player
                if (data.scheduleUrl.isNotBlank()) {
                    scope.launch {
                        try {
                            ScheduleRepository.getDays(data.scheduleUrl)
                        } catch (_: Exception) {
                            // Ignore background prefetch errors
                        }
                    }
                }
            } catch (e: Exception) {
                if (cardViewsBySlug.isEmpty()) {
                    loadingContainer.visibility = View.GONE
                    gridContainer.visibility = View.GONE
                    errorContainer.visibility = View.VISIBLE
                    tvErrorMessage.text = "${getString(R.string.error_loading)}\n${e.message ?: ""}".trim()
                    if (activeSection == HomeSection.LIVE) {
                        btnErrorOpenReplays.requestFocus()
                    }
                }
            }
        }
    }

    private fun loadReplays(forceRefresh: Boolean, focusGridAfter: Boolean) {
        replaysLoadJob?.cancel()
        replaysLoadJob = scope.launch {
            val hadCatalog = ReplaysRepository.latestCatalog != null
            if (!hadCatalog) {
                replaysLoadingContainer.visibility = View.VISIBLE
                replaysErrorContainer.visibility = View.GONE
                rvReplays.visibility = View.GONE
                tvReplaysEmpty.visibility = View.GONE
            }
            try {
                val catalog = ReplaysRepository.getCatalog(forceRefresh = forceRefresh)
                renderReplaysCatalog(catalog, focusGridAfter = focusGridAfter)
            } catch (e: Exception) {
                if (ReplaysRepository.latestCatalog == null) {
                    replaysLoadingContainer.visibility = View.GONE
                    rvReplays.visibility = View.GONE
                    tvReplaysEmpty.visibility = View.GONE
                    replaysErrorContainer.visibility = View.VISIBLE
                    tvReplaysErrorMessage.text = "${getString(R.string.replays_error)}\n${e.message ?: ""}".trim()
                    if (activeSection == HomeSection.REPLAYS) {
                        btnReplaysRetry.requestFocus()
                    }
                }
            }
        }
    }

    private fun renderReplaysCatalog(catalog: ReplayCatalog, focusGridAfter: Boolean) {
        if (activeSection == HomeSection.REPLAYS && catalog.title.isNotBlank()) {
            tvConferenceTitle.text = catalog.title
        }
        replaysLoadingContainer.visibility = View.GONE
        replaysErrorContainer.visibility = View.GONE

        buildReplayFilterPills(catalog)
        applyReplaysFilterAndSort(scrollToTop = false)

        if (focusGridAfter && activeSection == HomeSection.REPLAYS) {
            rvReplays.post {
                val first = rvReplays.findViewHolderForAdapterPosition(0)?.itemView
                if (first != null) {
                    first.requestFocus()
                } else {
                    btnTabReplays.requestFocus()
                }
            }
        }
    }

    private fun buildReplayFilterPills(catalog: ReplayCatalog) {
        val filters = mutableListOf<Pair<ReplayCategoryFilter, String>>()
        filters.add(ReplayCategoryFilter.All to getString(R.string.filter_all))
        if (catalog.events.any { it.promoted }) {
            filters.add(ReplayCategoryFilter.Featured to getString(R.string.filter_featured))
        }

        // Day filters sorted naturally (Day 1, Day 2, Day 3, Day 4)
        val days = catalog.events
            .map { it.dayTag }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedBy { it.filter(Char::isDigit).toIntOrNull() ?: 99 }
        days.forEach { day ->
            filters.add(ReplayCategoryFilter.Day(day) to formatDayLabel(day))
        }

        // Track filters sorted by frequency descending (at least 3 talks)
        val trackCounts = catalog.events
            .map { it.trackTag }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()
            .entries
            .filter { it.value >= 3 }
            .sortedByDescending { it.value }
        trackCounts.forEach { (track, _) ->
            filters.add(ReplayCategoryFilter.Track(track) to shortTrackLabel(track))
        }

        val keys = filters.map { it.first.key }
        if (keys == builtFilterKeys) {
            updateFilterPillSelection()
            return
        }
        builtFilterKeys = keys

        replayFiltersContainer.removeAllViews()
        filterPillViews.clear()
        val padH = dpToPx(12)
        val padV = dpToPx(5)
        val marginEnd = dpToPx(8)

        filters.forEach { (filter, label) ->
            val pill = TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(ContextCompat.getColorStateList(this@MainActivity, R.color.tv_pill_text))
                setBackgroundResource(R.drawable.bg_tv_pill)
                setPadding(padH, padV, padH, padV)
                isFocusable = true
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    this.marginEnd = marginEnd
                }
                setOnClickListener {
                    replayCategoryFilter = filter
                    updateFilterPillSelection()
                    applyReplaysFilterAndSort(scrollToTop = true)
                }
            }
            replayFiltersContainer.addView(pill)
            filterPillViews[filter.key] = pill
        }
        updateFilterPillSelection()
    }

    private fun updateFilterPillSelection() {
        val activeKey = replayCategoryFilter.key
        filterPillViews.forEach { (key, view) ->
            view.isSelected = (key == activeKey)
        }
    }

    private fun applyReplaysFilterAndSort(scrollToTop: Boolean) {
        val events = ReplaysRepository.latestCatalog?.events ?: return

        val byCategory = when (val f = replayCategoryFilter) {
            ReplayCategoryFilter.All -> events
            ReplayCategoryFilter.Featured -> events.filter { it.promoted }
            is ReplayCategoryFilter.Day -> events.filter { it.dayTag.equals(f.dayTag, ignoreCase = true) }
            is ReplayCategoryFilter.Track -> events.filter { it.trackTag.equals(f.trackTag, ignoreCase = true) }
        }

        val langCode = replayLangFilter.langCode
        val byLang = if (langCode != null) {
            byCategory.filter { it.hasLanguage(langCode) }
        } else {
            byCategory
        }

        val sorted = when (replaySortMode) {
            ReplaySortMode.RECENT -> byLang.sortedWith(
                compareByDescending<ReplayEvent> { it.releaseEpochSec }
                    .thenByDescending { it.dateEpochSec }
            )
            ReplaySortMode.POPULAR -> byLang.sortedByDescending { it.viewCount }
            ReplaySortMode.CHRONO -> byLang.sortedBy { it.dateEpochSec }
        }

        tvReplayCount.text = getString(R.string.replays_count, sorted.size)
        replayAdapter.submitList(sorted)

        if (sorted.isEmpty()) {
            rvReplays.visibility = View.GONE
            tvReplaysEmpty.visibility = View.VISIBLE
        } else {
            tvReplaysEmpty.visibility = View.GONE
            rvReplays.visibility = View.VISIBLE
            if (scrollToTop) {
                rvReplays.scrollToPosition(0)
            }
        }
    }

    private fun formatDayLabel(dayTag: String): String {
        val num = dayTag.filter(Char::isDigit).toIntOrNull() ?: return dayTag
        val isFrench = Locale.getDefault().language.equals("fr", ignoreCase = true)
        return if (isFrench) "Jour $num" else "Day $num"
    }

    private fun shortTrackLabel(track: String): String {
        return when (track.lowercase(Locale.US)) {
            "security and hacking" -> "Security"
            "ethics, society and politics" -> "Ethics & Politics"
            "art, culture and beauty" -> "Art & Culture"
            "chaos community creations" -> "Community"
            else -> track
        }
    }

    private fun renderStreams(data: ConferenceStreams, requestInitialFocus: Boolean) {
        if (activeSection == HomeSection.LIVE) {
            tvConferenceTitle.text = data.conferenceTitle
        }
        loadingContainer.visibility = View.GONE
        errorContainer.visibility = View.GONE
        gridContainer.visibility = View.VISIBLE

        val rooms = data.rooms.take(5)
        val sameSlugs = cardViewsBySlug.keys.toList() == rooms.map { it.slug }

        if (!sameSlugs) {
            rowTop.removeAllViews()
            rowBottom.removeAllViews()
            cardViewsBySlug.clear()

            val inflater = LayoutInflater.from(this)
            val gapPx = dpToPx(14)

            val topRooms = rooms.take(3)
            val bottomRooms = rooms.drop(3)

            topRooms.forEachIndexed { idx, room ->
                val card = inflater.inflate(R.layout.item_room_card, rowTop, false)
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                if (idx > 0) lp.marginStart = gapPx
                card.layoutParams = lp
                setupCardInteractions(card, room)
                rowTop.addView(card)
                cardViewsBySlug[room.slug] = card
            }

            if (bottomRooms.isNotEmpty()) {
                rowBottom.visibility = View.VISIBLE
                val sideWeight = if (bottomRooms.size == 2) 0.5f else 1f
                rowBottom.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, sideWeight)
                })
                bottomRooms.forEachIndexed { idx, room ->
                    val card = inflater.inflate(R.layout.item_room_card, rowBottom, false)
                    val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    if (idx > 0) lp.marginStart = gapPx
                    card.layoutParams = lp
                    setupCardInteractions(card, room)
                    rowBottom.addView(card)
                    cardViewsBySlug[room.slug] = card
                }
                rowBottom.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, sideWeight)
                })
            } else {
                rowBottom.visibility = View.GONE
            }
        }

        rooms.forEach { room ->
            val card = cardViewsBySlug[room.slug] ?: return@forEach
            bindCardData(card, room, reloadThumbnail = true)
        }

        if (requestInitialFocus) {
            val target = lastFocusedSlug?.let { cardViewsBySlug[it] } ?: cardViewsBySlug.values.firstOrNull()
            target?.post { target.requestFocus() }
        }
    }

    private fun refreshProgressBarsOnly() {
        val rooms = StreamRepository.latest?.rooms?.take(5) ?: return
        rooms.forEach { room ->
            val card = cardViewsBySlug[room.slug] ?: return@forEach
            bindCardData(card, room, reloadThumbnail = false)
        }
    }

    private fun setupCardInteractions(card: View, room: RoomStream) {
        card.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                lastFocusedSlug = room.slug
            }
            v.animate()
                .scaleX(if (hasFocus) 1.035f else 1.0f)
                .scaleY(if (hasFocus) 1.035f else 1.0f)
                .setDuration(130L)
                .start()
            v.elevation = if (hasFocus) dpToPx(12).toFloat() else 0f
        }
        card.setOnClickListener {
            lastFocusedSlug = room.slug
            val intent = Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_ROOM_SLUG, room.slug)
            }
            startActivity(intent)
        }
    }

    private fun bindCardData(card: View, room: RoomStream, reloadThumbnail: Boolean) {
        val ivThumb = card.findViewById<ImageView>(R.id.ivThumb)
        val tvRoomName = card.findViewById<TextView>(R.id.tvRoomName)
        val tvStatusBadge = card.findViewById<TextView>(R.id.tvStatusBadge)
        val pbTalkProgress = card.findViewById<ProgressBar>(R.id.pbTalkProgress)
        val tvTalkTitle = card.findViewById<TextView>(R.id.tvTalkTitle)
        val tvTalkMeta = card.findViewById<TextView>(R.id.tvTalkMeta)

        tvRoomName.text = room.display

        val cur = room.currentTalk
        val next = room.nextTalk
        val nowSec = System.currentTimeMillis() / 1000L
        val progress = cur?.progressFraction(nowSec)
        val remMin = cur?.remainingMinutes(nowSec)

        if (progress != null) {
            pbTalkProgress.visibility = View.VISIBLE
            pbTalkProgress.progressDrawable = ContextCompat.getDrawable(
                this,
                if (cur.isPause) R.drawable.progress_talk_pause else R.drawable.progress_talk_live,
            )
            pbTalkProgress.progress = (progress * 1000f).toInt()
        } else {
            pbTalkProgress.visibility = View.GONE
        }

        val remText = formatRemaining(remMin)

        if (cur != null && cur.isPause) {
            tvStatusBadge.text = getString(R.string.pause_badge)
            tvStatusBadge.setBackgroundResource(R.drawable.bg_pause_badge)
            tvTalkTitle.text = cur.title
            tvTalkMeta.text = if (next != null) {
                val timePart = if (next.tstart.isNotBlank()) " ${next.tstart}" else ""
                "${getString(R.string.next_prefix)}$timePart · ${next.title}"
            } else {
                listOfNotNull(cur.timeRange.takeIf { it.isNotBlank() }, remText).joinToString(" · ")
            }
        } else if (cur != null) {
            tvStatusBadge.text = getString(R.string.live_badge)
            tvStatusBadge.setBackgroundResource(R.drawable.bg_live_badge)
            tvTalkTitle.text = cur.title
            val metaParts = listOfNotNull(
                cur.timeRange.takeIf { it.isNotBlank() },
                remText,
                cur.speaker.takeIf { it.isNotBlank() },
                cur.track.takeIf { it.isNotBlank() && cur.speaker.isBlank() },
            )
            tvTalkMeta.text = metaParts.joinToString(" · ")
        } else {
            tvStatusBadge.text = getString(R.string.live_badge)
            tvStatusBadge.setBackgroundResource(R.drawable.bg_live_badge)
            tvTalkTitle.text = getString(R.string.no_talk_info)
            tvTalkMeta.text = room.display
        }

        if (reloadThumbnail) {
            ThumbnailLoader.getCached(room.posterUrl)?.let { ivThumb.setImageBitmap(it) }
            scope.launch {
                val bmp = ThumbnailLoader.loadFresh(room.posterUrl)
                if (bmp != null) {
                    ivThumb.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun formatRemaining(remMin: Int?): String? {
        if (remMin == null || remMin <= 0) return null
        return if (remMin == 1) getString(R.string.remaining_less_than_min)
        else getString(R.string.remaining_min, remMin)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (activeSection == HomeSection.REPLAYS) {
                switchSection(HomeSection.LIVE, focusContent = true)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
}
