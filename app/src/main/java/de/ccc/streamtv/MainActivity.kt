package de.ccc.streamtv

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var autoRefreshJob: Job? = null
    private var clockJob: Job? = null

    private lateinit var tvConferenceTitle: TextView
    private lateinit var tvClock: TextView
    private lateinit var btnRefresh: TextView
    private lateinit var gridContainer: LinearLayout
    private lateinit var rowTop: LinearLayout
    private lateinit var rowBottom: LinearLayout
    private lateinit var loadingContainer: View
    private lateinit var errorContainer: View
    private lateinit var tvErrorMessage: TextView
    private lateinit var btnRetry: TextView

    private val cardViewsBySlug = linkedMapOf<String, View>()
    private var lastFocusedSlug: String? = null
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvConferenceTitle = findViewById(R.id.tvConferenceTitle)
        tvClock = findViewById(R.id.tvClock)
        btnRefresh = findViewById(R.id.btnRefresh)
        gridContainer = findViewById(R.id.gridContainer)
        rowTop = findViewById(R.id.rowTop)
        rowBottom = findViewById(R.id.rowBottom)
        loadingContainer = findViewById(R.id.loadingContainer)
        errorContainer = findViewById(R.id.errorContainer)
        tvErrorMessage = findViewById(R.id.tvErrorMessage)
        btnRetry = findViewById(R.id.btnRetry)

        btnRefresh.setOnClickListener { loadStreams(showSpinnerIfEmpty = false) }
        btnRetry.setOnClickListener { loadStreams(showSpinnerIfEmpty = true) }

        StreamRepository.latest?.let { renderStreams(it, requestInitialFocus = true) }
    }

    override fun onResume() {
        super.onResume()
        startClock()
        startAutoRefresh()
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
                refreshProgressBarsOnly()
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
                val hadCards = cardViewsBySlug.isEmpty().not()
                renderStreams(data, requestInitialFocus = !hadCards)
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
                    btnRetry.requestFocus()
                }
            }
        }
    }

    private fun renderStreams(data: ConferenceStreams, requestInitialFocus: Boolean) {
        tvConferenceTitle.text = data.conferenceTitle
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

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
}
