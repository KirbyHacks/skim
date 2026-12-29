package dev.rlow.slipstream.notifications

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import java.nio.ByteBuffer
import kotlin.math.roundToInt

data class NotificationMedia(
    val avatar: Bitmap?,
    val avatarUri: Uri?,
    val mediaUri: String?,
    val mediaLink: String? = null,
) {
    companion object {
        private const val AVATAR_SIZE = 56

        fun from(context: Context, row: MappedMessage): NotificationMedia? {
            val local = row.mediaUri?.takeIf { it.startsWith("content://") }
            val link = row.mediaUri?.takeIf(MediaLinks::isMedia) ?: MediaLinks.find(row.text)
            val avatar = icon(context, row.avatar)
            if (local == null && link == null) return avatar
            return NotificationMedia(avatar?.avatar, avatar?.avatarUri, local, link)
        }

        fun icon(context: Context, icon: Icon?): NotificationMedia? {
            if (icon == null) return null
            val uri = when (icon.type) {
                Icon.TYPE_URI, Icon.TYPE_URI_ADAPTIVE_BITMAP -> icon.uri.takeIf {
                    it.scheme == "content" && it.toString().length <= 2048
                }
                else -> null
            }
            val bitmap = when (icon.type) {
                Icon.TYPE_BITMAP, Icon.TYPE_ADAPTIVE_BITMAP -> try {
                    icon.loadDrawable(context)?.let { drawable ->
                        Bitmap.createBitmap(AVATAR_SIZE, AVATAR_SIZE, Bitmap.Config.ARGB_8888).also {
                            drawable.setBounds(0, 0, AVATAR_SIZE, AVATAR_SIZE)
                            drawable.draw(Canvas(it))
                        }
                    }
                } catch (_: RuntimeException) {
                    null
                }
                else -> null
            }
            if (bitmap == null && uri == null) return null
            return NotificationMedia(bitmap, uri, null)
        }

        fun decode(context: Context, uri: Uri, media: Boolean): Drawable? {
            val limit = if (media) MediaLinks.MAX_BYTES else 256 * 1024
            return try {
                val bytes = when {
                    uri.scheme == "content" -> context.contentResolver.openInputStream(uri)?.use { MediaLinks.read(it, limit) }
                    media && uri.scheme == "https" -> MediaLinks.fetch(uri.toString())
                    else -> null
                } ?: return null
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    require(info.mimeType.startsWith("image/"))
                    if (!media) require(!info.isAnimated)
                    val w = info.size.width
                    val h = info.size.height
                    require(w in 1..2048 && h in 1..2048 && w * h <= 2_097_152)
                    val scale = if (media) minOf(1f, 400f / w, 240f / h) else minOf(1f, AVATAR_SIZE.toFloat() / maxOf(w, h))
                    decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
