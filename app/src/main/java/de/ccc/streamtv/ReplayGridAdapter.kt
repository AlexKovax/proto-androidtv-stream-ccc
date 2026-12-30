package de.ccc.streamtv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ReplayGridAdapter(
    private val scope: CoroutineScope,
    private val onEventClicked: (ReplayEvent) -> Unit,
    private val onEventFocused: (ReplayEvent) -> Unit,
) : RecyclerView.Adapter<ReplayGridAdapter.ReplayViewHolder>() {

    private var items: List<ReplayEvent> = emptyList()

    fun submitList(newItems: List<ReplayEvent>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ReplayViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_replay_card, parent, false)
        return ReplayViewHolder(view)
    }

    override fun onBindViewHolder(holder: ReplayViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun onViewRecycled(holder: ReplayViewHolder) {
        super.onViewRecycled(holder)
        holder.cancelThumbLoad()
    }

    inner class ReplayViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivThumb: ImageView = itemView.findViewById(R.id.ivReplayThumb)
        private val tvHallBadge: TextView = itemView.findViewById(R.id.tvReplayHallBadge)
        private val tvLangBadge: TextView = itemView.findViewById(R.id.tvReplayLangBadge)
        private val tvDuration: TextView = itemView.findViewById(R.id.tvReplayDuration)
        private val tvWatchedBadge: TextView = itemView.findViewById(R.id.tvReplayWatchedBadge)
        private val pbWatchProgress: ProgressBar = itemView.findViewById(R.id.pbReplayWatchProgress)
        private val tvTitle: TextView = itemView.findViewById(R.id.tvReplayTitle)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvReplayMeta)

        private var thumbJob: Job? = null
        private var boundThumbUrl: String = ""

        fun cancelThumbLoad() {
            thumbJob?.cancel()
            thumbJob = null
        }

        fun bind(event: ReplayEvent) {
            val ctx = itemView.context

            // Top-left badge: Room · Day (or Track if room missing)
            val hallLabel = listOfNotNull(
                event.roomTag.takeIf { it.isNotBlank() },
                event.dayTag.takeIf { it.isNotBlank() },
            ).joinToString(" · ").ifBlank { event.trackTag }

            if (hallLabel.isNotBlank()) {
                tvHallBadge.visibility = View.VISIBLE
                tvHallBadge.text = hallLabel
            } else {
                tvHallBadge.visibility = View.GONE
            }

            // Top-right language badge: original lang + FR indicator if French translation exists
            val origShort = shortLangBadge(event.originalLanguage)
            val hasFr = event.hasLanguage("fra") && normalizeLangCode(event.originalLanguage) != "fra"
            val langLabel = when {
                origShort.isNotBlank() && hasFr -> "$origShort · FR"
                origShort.isNotBlank() -> origShort
                else -> ""
            }
            if (langLabel.isNotBlank()) {
                tvLangBadge.visibility = View.VISIBLE
                tvLangBadge.text = langLabel
            } else {
                tvLangBadge.visibility = View.GONE
            }

            // Duration badge
            val dur = event.durationFormatted
            if (dur.isNotBlank()) {
                tvDuration.visibility = View.VISIBLE
                tvDuration.text = dur
            } else {
                tvDuration.visibility = View.GONE
            }

            // Watch progress / Watched indicator
            val watched = WatchHistoryStore.isWatched(ctx, event.guid)
            val progress = WatchHistoryStore.getProgressFraction(ctx, event.guid)
            tvWatchedBadge.visibility = if (watched) View.VISIBLE else View.GONE
            if (progress != null && progress > 0f) {
                pbWatchProgress.visibility = View.VISIBLE
                pbWatchProgress.progress = (progress * 1000f).toInt()
            } else {
                pbWatchProgress.visibility = View.GONE
            }

            tvTitle.text = event.title

            val viewsStr = when {
                event.viewCount >= 1000 -> ctx.getString(R.string.views_short_k, event.viewCount / 1000.0)
                event.viewCount > 0 -> ctx.getString(R.string.views_short, event.viewCount)
                else -> null
            }
            val metaParts = listOfNotNull(
                event.persons.takeIf { it.isNotBlank() },
                viewsStr,
                event.trackTag.takeIf { it.isNotBlank() && event.persons.isBlank() },
            )
            tvMeta.text = metaParts.joinToString(" · ").ifBlank { event.dayTag }

            // Thumbnail loading with LRU cache
            cancelThumbLoad()
            val url = event.previewImageUrl
            boundThumbUrl = url
            val cached = ThumbnailLoader.getCached(url)
            if (cached != null) {
                ivThumb.setImageBitmap(cached)
            } else {
                ivThumb.setImageDrawable(null)
                if (url.isNotBlank()) {
                    thumbJob = scope.launch {
                        val bmp = ThumbnailLoader.loadReplayThumb(url, maxWidthPx = 480)
                        if (bmp != null && boundThumbUrl == url) {
                            ivThumb.setImageBitmap(bmp)
                        }
                    }
                }
            }

            itemView.setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus) {
                    onEventFocused(event)
                }
                v.animate()
                    .scaleX(if (hasFocus) 1.035f else 1.0f)
                    .scaleY(if (hasFocus) 1.035f else 1.0f)
                    .setDuration(120L)
                    .start()
                v.elevation = if (hasFocus) (10f * v.resources.displayMetrics.density) else 0f
            }

            itemView.setOnClickListener {
                onEventClicked(event)
            }
        }
    }
}
