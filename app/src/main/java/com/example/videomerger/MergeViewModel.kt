package com.example.videomerger

import android.app.Application
import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Clip(
    val id: Long,
    val uri: Uri,
    val name: String,
    val durationMs: Long,
)

enum class OutputPreset(val label: String, val width: Int, val height: Int) {
    LANDSCAPE_1080("Ngang 1080p", 1920, 1080),
    LANDSCAPE_720("Ngang 720p", 1280, 720),
    PORTRAIT_1080("Dọc 1080p", 1080, 1920),
    PORTRAIT_720("Dọc 720p", 720, 1280),
}

sealed interface MergeState {
    data object Idle : MergeState
    data class Running(val progress: Float) : MergeState
    data class Done(val uri: Uri) : MergeState
    data class Failed(val message: String) : MergeState
}

@OptIn(UnstableApi::class)
class MergeViewModel(app: Application) : AndroidViewModel(app) {

    val clips = mutableStateListOf<Clip>()
    var preset by mutableStateOf(OutputPreset.LANDSCAPE_1080)
    var state by mutableStateOf<MergeState>(MergeState.Idle)
        private set

    private var nextId = 0L
    private var transformer: Transformer? = null
    private var progressJob: Job? = null
    private var tempFile: File? = null

    // ---------- Quản lý danh sách clip ----------

    fun addClips(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val newClips = withContext(Dispatchers.IO) { uris.map { readClip(it) } }
            clips.addAll(newClips)
            resetResult()
        }
    }

    fun remove(index: Int) {
        if (index in clips.indices) clips.removeAt(index)
        resetResult()
    }

    fun move(index: Int, delta: Int) {
        val target = index + delta
        if (index !in clips.indices || target !in clips.indices) return
        val item = clips.removeAt(index)
        clips.add(target, item)
        resetResult()
    }

    fun clearAll() {
        clips.clear()
        resetResult()
    }

    private fun resetResult() {
        if (state !is MergeState.Running) state = MergeState.Idle
    }

    private fun readClip(uri: Uri): Clip {
        val context = getApplication<Application>()
        var name = "Video"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }

        var duration = 0L
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            duration = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
        } finally {
            retriever.release()
        }
        return Clip(nextId++, uri, name, duration)
    }

    // ---------- Ghép video ----------

    fun merge() {
        if (clips.size < 2 || state is MergeState.Running) return
        val context = getApplication<Application>()
        val output = File(context.cacheDir, "merged_${System.currentTimeMillis()}.mp4")
        tempFile = output

        val size = preset
        val items = clips.map { clip ->
            // Đưa mọi clip về cùng khung hình (thêm viền đen nếu khác tỉ lệ)
            val effects = Effects(
                emptyList(),
                listOf(
                    Presentation.createForWidthAndHeight(
                        size.width,
                        size.height,
                        Presentation.LAYOUT_SCALE_TO_FIT,
                    )
                ),
            )
            EditedMediaItem.Builder(MediaItem.fromUri(clip.uri))
                .setEffects(effects)
                .build()
        }
        val sequence = EditedMediaItemSequence.Builder(*items.toTypedArray())
            .experimentalSetForceAudioTrack(true) // clip không có tiếng vẫn được chèn âm thanh im lặng
            .build()
        val composition = Composition.Builder(sequence).build()

        val t = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setMaxDelayBetweenMuxerSamplesMs(C.TIME_UNSET) // không ngắt khi máy xử lý chậm
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    progressJob?.cancel()
                    saveToGallery(output)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    progressJob?.cancel()
                    output.delete()
                    state = MergeState.Failed(
                        "Lỗi khi ghép video: ${exportException.errorCodeName} " +
                            "(${exportException.message ?: "không rõ nguyên nhân"})"
                    )
                }
            })
            .build()
        transformer = t

        state = MergeState.Running(0f)
        t.start(composition, output.absolutePath)

        progressJob = viewModelScope.launch {
            val holder = ProgressHolder()
            while (true) {
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    state = MergeState.Running(holder.progress / 100f)
                }
                delay(300)
            }
        }
    }

    fun cancel() {
        transformer?.cancel()
        progressJob?.cancel()
        tempFile?.delete()
        state = MergeState.Idle
    }

    private fun saveToGallery(source: File) {
        viewModelScope.launch {
            state = try {
                val uri = withContext(Dispatchers.IO) { copyToMediaStore(source) }
                MergeState.Done(uri)
            } catch (e: Exception) {
                MergeState.Failed("Không lưu được video: ${e.message}")
            } finally {
                source.delete()
            }
        }
    }

    private fun copyToMediaStore(source: File): Uri {
        val resolver = getApplication<Application>().contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "GhepVideo_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/GhepVideo")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore từ chối tạo file")
        resolver.openOutputStream(uri)?.use { out ->
            source.inputStream().use { it.copyTo(out) }
        } ?: error("Không mở được file đích")
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    override fun onCleared() {
        transformer?.cancel()
        progressJob?.cancel()
        super.onCleared()
    }
}
