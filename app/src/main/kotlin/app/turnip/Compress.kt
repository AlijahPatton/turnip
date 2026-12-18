package app.turnip

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File

/**
 * Shrinks a video on the phone before it's locked and sent: 480p, a bit rate that keeps it under
 * about 14 MB, and at most [MAX_MS] long. Uses AndroidX Media3 Transformer and the phone's own encoder.
 */
object Compress {
    const val MAX_MS = 3 * 60_000L
    private const val TARGET_BYTES = 13L * 1024 * 1024
    private val main = Handler(Looper.getMainLooper())
    private var running: Transformer? = null

    class Probe(val durMs: Long, val w: Int, val h: Int)

    fun probe(ctx: Context, uri: Uri): Probe? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            if (w <= 0 || h <= 0) null else Probe(d, w, h)
        } catch (e: Exception) { null } finally { try { r.release() } catch (_: Exception) {} }
    }

    /** Runs on the main thread. [done] gets the smaller file, or an error in plain words. */
    fun video(ctx: Context, uri: Uri, out: File, onProgress: (Float) -> Unit, done: (File?, String?) -> Unit) {
        val p = probe(ctx, uri) ?: run { done(null, "turnip couldn't read that video"); return }
        val lengthMs = minOf(p.durMs.coerceAtLeast(1000), MAX_MS)
        // fit the shorter side to 480
        val height = if (p.h > p.w) (480f * p.h / p.w).toInt() else 480
        val bitrate = ((TARGET_BYTES * 8 * 1000 / lengthMs) - 128_000).coerceIn(300_000, 1_800_000).toInt()
        val item = MediaItem.Builder().setUri(uri)
            .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(lengthMs).build())
            .build()
        val edited = EditedMediaItem.Builder(item)
            .setEffects(Effects(listOf(), listOf(Presentation.createForHeight(minOf(height, p.h).let { it - it % 2 }))))
            .build()
        val encoders = DefaultEncoderFactory.Builder(ctx.applicationContext)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
            .setEnableFallback(true)
            .build()
        out.delete()
        var finished = false
        val t = Transformer.Builder(ctx.applicationContext)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoders)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished = true; running = null; done(out, null)
                }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finished = true; running = null; out.delete(); done(null, "this phone couldn't shrink that video")
                }
            })
            .build()
        running = t
        try { t.start(edited, out.absolutePath) } catch (e: Exception) { running = null; done(null, "this phone couldn't shrink that video"); return }
        val holder = ProgressHolder()
        main.post(object : Runnable {
            override fun run() {
                if (finished) return
                try { if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f) } catch (_: Exception) {}
                main.postDelayed(this, 400)
            }
        })
    }

    fun cancel() { try { running?.cancel() } catch (_: Exception) {}; running = null }
}
