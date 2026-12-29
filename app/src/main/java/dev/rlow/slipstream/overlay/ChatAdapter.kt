package dev.rlow.slipstream.overlay

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import dev.rlow.slipstream.R
import dev.rlow.slipstream.UiMessage
import dev.rlow.slipstream.UiThread
import dev.rlow.slipstream.notifications.NotificationMedia
import java.util.Date
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private val main = Handler(Looper.getMainLooper())
private val decoder = ThreadPoolExecutor(
    0, 2, 15L, TimeUnit.SECONDS, ArrayBlockingQueue(32), ThreadPoolExecutor.DiscardOldestPolicy(),
)

private fun mediaLabel(media: NotificationMedia?, text: String): String {
    if (text == "GIF" || text == "Image") return text
    val link = media?.mediaLink.orEmpty()
    return if (link.contains(".gif", ignoreCase = true) || link.contains("tenor.com") ||
        link.contains("giphy.com") || link.contains("klipy.com")
    ) "GIF" else "Image"
}

class ChatAdapter : RecyclerView.Adapter<ChatAdapter.MessageViewHolder>() {
    private val items = ArrayList<UiMessage>()
    private val pendingAnimations = HashSet<String>()
    val hasMedia: Boolean get() = items.any { it.media?.mediaUri != null || it.media?.mediaLink != null }

    fun submit(newItems: List<UiMessage>) {
        if (items == newItems) return
        val oldIds = items.mapTo(HashSet()) { it.id }
        val newIds = newItems.mapTo(HashSet()) { it.id }
        if (oldIds.isEmpty()) {
            pendingAnimations.addAll(newIds)
        } else {
            pendingAnimations.addAll(newIds.filter { it !in oldIds })
        }
        pendingAnimations.retainAll(newIds)
        val old = ArrayList(items)
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = old.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition].id == newItems[newPosition].id

            override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition] == newItems[newPosition]
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    fun clear() {
        items.clear()
        pendingAnimations.clear()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
        return MessageViewHolder(view)
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        val item = items[position]
        holder.bind(item, pendingAnimations.remove(item.id))
    }

    override fun onViewAttachedToWindow(holder: MessageViewHolder) {
        holder.loadMedia()
        holder.animateInIfNeeded()
    }

    override fun onViewDetachedFromWindow(holder: MessageViewHolder) {
        holder.stopMedia()
        holder.cancelEntrance()
    }

    override fun onViewRecycled(holder: MessageViewHolder) = holder.recycle()

    class MessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val text: TextView = itemView.findViewById(R.id.messageText)
        private val avatar: View = itemView.findViewById(R.id.avatar)
        private val initial: TextView = itemView.findViewById(R.id.initial)
        private val photo: ImageView = itemView.findViewById(R.id.photo)
        private val mediaImage: ImageView = itemView.findViewById(R.id.gif)
        private var media: NotificationMedia? = null
        private var mediaLabelStart = -1
        private var mediaLabelText = "Image"
        private var job: Future<*>? = null
        private var generation = 0L
        private var pendingEntrance = false

        init {
            avatar.clipToOutline = true
        }

        fun bind(message: UiMessage, animateEntrance: Boolean) {
            itemView.animate().cancel()
            itemView.alpha = 1f
            itemView.translationY = 0f
            pendingEntrance = animateEntrance
            stopMedia()
            media = message.media
            val builder = SpannableStringBuilder()
            val sender = message.sender?.trim()?.removeSuffix(":").orEmpty()
            avatar.visibility = if (sender.isEmpty()) View.GONE else View.VISIBLE
            photo.setImageBitmap(media?.avatar)
            initial.visibility = if (media?.avatar == null) View.VISIBLE else View.GONE
            initial.text = ""
            mediaImage.visibility = if (media?.mediaUri == null && media?.mediaLink == null) View.GONE else View.VISIBLE
            if (sender.isNotEmpty()) {
                initial.text = sender.substring(0, sender.offsetByCodePoints(0, 1)).uppercase()
                val start = builder.length
                builder.append(sender).append(':')
                builder.setSpan(StyleSpan(Typeface.BOLD), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(ForegroundColorSpan(Color.WHITE), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.append(" ")
            }
            mediaLabelStart = if (media?.mediaLink == message.text ||
                (media?.mediaUri != null && (message.text == "GIF" || message.text == "Image"))
            ) {
                builder.length
            } else -1
            mediaLabelText = if (mediaLabelStart >= 0) mediaLabel(media, message.text) else ""
            builder.append(if (mediaLabelStart >= 0) mediaLabelText else message.text)
            text.text = builder
            val time = formatTime(message.timestamp)
            val description = if (sender.isNotEmpty()) {
                itemView.context.getString(R.string.message_accessibility_with_sender, sender, time, message.text)
            } else {
                itemView.context.getString(R.string.message_accessibility, time, message.text)
            }
            text.contentDescription = description
            if (itemView.isAttachedToWindow) {
                loadMedia()
                animateInIfNeeded()
            }
        }

        fun animateInIfNeeded() {
            if (!pendingEntrance) return
            pendingEntrance = false
            val position = bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION) return
            val density = itemView.resources.displayMetrics.density
            itemView.animate().cancel()
            itemView.alpha = 0f
            itemView.translationY = 8f * density
            itemView.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(minOf(position, 5) * 18L)
                .setDuration(190L)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .start()
        }

        fun cancelEntrance() {
            pendingEntrance = false
            itemView.animate().cancel()
            itemView.alpha = 1f
            itemView.translationY = 0f
        }

        fun loadMedia() {
            val pending = media ?: return
            if (job != null || (pending.mediaUri == null && pending.mediaLink == null && pending.avatarUri == null)) return
            val token = generation
            val context = itemView.context.applicationContext
            job = decoder.submit {
                val image = pending.avatarUri?.let { NotificationMedia.decode(context, it, false) }
                val mediaDrawable = pending.mediaUri?.let { NotificationMedia.decode(context, Uri.parse(it), true) }
                    ?: pending.mediaLink?.takeUnless { Thread.currentThread().isInterrupted }?.let {
                        NotificationMedia.decode(context, Uri.parse(it), true)
                    }
                main.post {
                    if (token != generation || !itemView.isAttachedToWindow) return@post
                    if (image != null) {
                        photo.setImageDrawable(image)
                        initial.visibility = View.GONE
                    }
                    mediaImage.visibility = if (mediaDrawable == null) View.GONE else View.VISIBLE
                    if (mediaLabelStart >= 0) {
                        val label = if (mediaDrawable == null) {
                            itemView.context.getString(R.string.media_unavailable)
                        } else {
                            mediaLabelText
                        }
                        text.text = SpannableStringBuilder(text.text, 0, mediaLabelStart).append(label)
                    }
                    mediaImage.setImageDrawable(mediaDrawable)
                    (mediaDrawable as? Animatable)?.start()
                }
            }
        }

        fun stopMedia() {
            generation++
            job?.cancel(true)
            job = null
            (mediaImage.drawable as? Animatable)?.stop()
            mediaImage.setImageDrawable(null)
        }

        fun recycle() {
            cancelEntrance()
            stopMedia()
            media = null
            mediaLabelStart = -1
            mediaLabelText = "Image"
            photo.setImageDrawable(null)
            initial.text = ""
            text.text = ""
            text.contentDescription = null
        }

        private fun formatTime(timestamp: Long): String {
            if (timestamp <= 0L) return ""
            return try {
                DateFormat.getTimeFormat(itemView.context).format(Date(timestamp))
            } catch (t: Throwable) {
                ""
            }
        }
    }
}

class ThreadListAdapter(private val onClick: (String) -> Unit) : RecyclerView.Adapter<ThreadListAdapter.ThreadViewHolder>() {
    private val items = ArrayList<UiThread>()
    private val pendingAnimations = HashSet<String>()

    fun submit(newItems: List<UiThread>) {
        if (items == newItems) return
        val oldIds = items.mapTo(HashSet()) { it.threadId }
        val newIds = newItems.mapTo(HashSet()) { it.threadId }
        if (oldIds.isEmpty()) {
            pendingAnimations.addAll(newIds)
        } else {
            pendingAnimations.addAll(newIds.filter { it !in oldIds })
        }
        pendingAnimations.retainAll(newIds)
        val old = ArrayList(items)
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = old.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition].threadId == newItems[newPosition].threadId

            override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition] == newItems[newPosition]
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    fun clear() {
        items.clear()
        pendingAnimations.clear()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThreadViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_thread, parent, false)
        return ThreadViewHolder(view)
    }

    override fun onBindViewHolder(holder: ThreadViewHolder, position: Int) {
        val item = items[position]
        holder.bind(item, onClick, pendingAnimations.remove(item.threadId))
    }

    override fun onViewAttachedToWindow(holder: ThreadViewHolder) = holder.animateInIfNeeded()

    override fun onViewRecycled(holder: ThreadViewHolder) {
        holder.clearIcon()
        holder.cancelEntrance()
        holder.resetBadge()
    }

    class ThreadViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val titleView: TextView = itemView.findViewById(R.id.threadTitle)
        private val contextView: TextView = itemView.findViewById(R.id.threadContext)
        private val previewView: TextView = itemView.findViewById(R.id.threadPreview)
        private val badgeView: TextView = itemView.findViewById(R.id.threadBadge)
        private val photo: ImageView = itemView.findViewById(R.id.threadPhoto)
        private val initial: TextView = itemView.findViewById(R.id.threadInitial)
        private var iconJob: Future<*>? = null
        private var iconVersion = 0
        private var pendingEntrance = false
        private var lastBadgeText: String? = null

        init {
            itemView.findViewById<View>(R.id.threadAvatar).clipToOutline = true
        }

        fun clearIcon() {
            iconVersion++
            iconJob?.cancel(true)
            iconJob = null
            photo.setImageDrawable(null)
            initial.text = ""
        }

        fun bind(thread: UiThread, onClick: (String) -> Unit, animateEntrance: Boolean) {
            itemView.animate().cancel()
            itemView.alpha = 1f
            itemView.translationX = 0f
            pendingEntrance = animateEntrance
            val context = itemView.context
            val title = thread.title.ifBlank { context.getString(R.string.app_name) }
            clearIcon()
            val label = title.trimStart('#', ' ').ifEmpty { title }
            initial.text = label.substring(0, label.offsetByCodePoints(0, 1)).uppercase()
            initial.visibility = if (thread.icon?.avatar == null) View.VISIBLE else View.GONE
            photo.setImageBitmap(thread.icon?.avatar)
            thread.icon?.avatarUri?.let { uri ->
                val version = iconVersion
                iconJob = decoder.submit {
                    val image = NotificationMedia.decode(context, uri, false) ?: return@submit
                    main.post {
                        if (version != iconVersion) return@post
                        initial.visibility = View.GONE
                        photo.setImageDrawable(image)
                    }
                }
            }
            titleView.text = title
            if (thread.context.isBlank() || thread.context == title) {
                contextView.visibility = View.GONE
                contextView.text = ""
            } else {
                contextView.visibility = View.VISIBLE
                contextView.text = thread.context
            }
            val last = thread.messages.lastOrNull()
            val sender = last?.sender?.takeUnless { it == title }
            val body = if (last?.media?.mediaLink == thread.preview) mediaLabel(last.media, thread.preview) else thread.preview
            previewView.text = if (sender == null) body else "$sender: $body"
            previewView.setTextColor(context.getColor(if (thread.unread > 0) R.color.text_message else R.color.text_secondary))
            if (thread.unread > 0) {
                badgeView.visibility = View.VISIBLE
                val badgeText = if (thread.unread > 9) {
                    context.getString(R.string.badge_overflow)
                } else {
                    thread.unread.toString()
                }
                badgeView.text = badgeText
                if (lastBadgeText != badgeText) animateBadge()
                lastBadgeText = badgeText
            } else {
                badgeView.visibility = View.GONE
                badgeView.text = ""
                lastBadgeText = null
                badgeView.animate().cancel()
                badgeView.alpha = 1f
                badgeView.scaleX = 1f
                badgeView.scaleY = 1f
            }
            val unreadText = if (thread.unread > 0) {
                context.getString(R.string.thread_accessibility_unread, thread.unread)
            } else {
                ""
            }
            itemView.contentDescription = context.getString(
                R.string.thread_accessibility,
                title,
                unreadText,
                thread.preview,
            )
            itemView.setOnClickListener { onClick(thread.threadId) }
            if (itemView.isAttachedToWindow) animateInIfNeeded()
        }

        fun animateInIfNeeded() {
            if (!pendingEntrance) return
            pendingEntrance = false
            val position = bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION) return
            val density = itemView.resources.displayMetrics.density
            itemView.animate().cancel()
            itemView.alpha = 0f
            itemView.translationX = 10f * density
            itemView.animate()
                .alpha(1f)
                .translationX(0f)
                .setStartDelay(minOf(position, 5) * 18L)
                .setDuration(190L)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .start()
        }

        fun cancelEntrance() {
            pendingEntrance = false
            itemView.animate().cancel()
            itemView.alpha = 1f
            itemView.translationX = 0f
        }

        private fun animateBadge() {
            badgeView.animate().cancel()
            badgeView.alpha = 0f
            badgeView.scaleX = 0.65f
            badgeView.scaleY = 0.65f
            badgeView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(190L)
                .setInterpolator(OvershootInterpolator(1.8f))
                .start()
        }

        fun resetBadge() {
            lastBadgeText = null
            badgeView.animate().cancel()
            badgeView.alpha = 1f
            badgeView.scaleX = 1f
            badgeView.scaleY = 1f
        }
    }
}
