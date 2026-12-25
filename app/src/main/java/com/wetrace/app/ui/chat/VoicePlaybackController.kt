package com.wetrace.app.ui.chat

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.wetrace.app.data.media.MediaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 聊天详情页的语音播放控制器：同一时间只播放一条语音，支持播放/暂停/进度。
 */
class VoicePlaybackController(private val scope: CoroutineScope) {
    var playingId by mutableStateOf<Long?>(null)
        private set
    var preparingId by mutableStateOf<Long?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private var player: MediaPlayer? = null
    private var ticker: Job? = null
    private var prepareJob: Job? = null
    private var tempFile: File? = null

    fun toggle(messageId: Long, fileName: String, media: MediaRepository, durationMs: Int) {
        if (playingId == messageId || preparingId == messageId) {
            stop()
            return
        }
        stop()
        preparingId = messageId
        error = null
        prepareJob = scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { media.playableVoiceTempFile(fileName) }.getOrNull()
            }
            if (preparingId != messageId) {
                file?.delete()
                return@launch
            }
            if (file == null) {
                preparingId = null
                error = "语音文件不在本机或尚未下载"
                return@launch
            }
            tempFile = file
            val prepared = runCatching {
                withContext(Dispatchers.IO) {
                    MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                        setDataSource(file.absolutePath)
                        prepare()
                    }
                }
            }
            val mp = prepared.getOrNull()
            if (mp == null) {
                preparingId = null
                playingId = null
                error = "无法播放语音：${prepared.exceptionOrNull()?.message ?: "文件格式不受支持"}"
                return@launch
            }
            if (preparingId != messageId) {
                runCatching { mp.release() }
                return@launch
            }
            player = mp
            mp.setOnCompletionListener {
                if (playingId == messageId) stop()
            }
            mp.setOnErrorListener { _, _, _ ->
                if (playingId == messageId) {
                    stop()
                    error = "语音播放失败"
                }
                true
            }
            preparingId = null
            playingId = messageId
            progress = 0f
            runCatching { mp.start() }.onFailure {
                stop()
                error = "语音播放失败"
                return@launch
            }
            ticker = scope.launch {
                val total = runCatching { mp.duration }.getOrDefault(0).coerceAtLeast(1)
                while (playingId == messageId) {
                    progress = (runCatching { mp.currentPosition }.getOrDefault(0).toFloat() / total)
                        .coerceIn(0f, 1f)
                    delay(80)
                }
            }
        }
    }

    fun clearError() {
        error = null
    }

    fun stop() {
        prepareJob?.cancel()
        prepareJob = null
        ticker?.cancel()
        ticker = null
        playingId = null
        preparingId = null
        progress = 0f
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        tempFile?.delete()
        tempFile = null
    }

    fun release() {
        stop()
    }
}
