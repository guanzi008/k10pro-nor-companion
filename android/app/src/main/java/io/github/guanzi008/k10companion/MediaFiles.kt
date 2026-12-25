// SPDX-License-Identifier: MIT
package io.github.guanzi008.k10companion

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.util.Base64
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** Spool media in app cache so a WAV need not cross WebView as a single message. */
internal class MediaFiles(
    private val activity: Activity, private val scope: LifecycleCoroutineScope,
    private val emit: (JSONObject) -> Unit,
) {
    private class Transfer(
        val id: Long, val name: String, val mime: String, val operation: String, val length: Int,
        val file: File, val stream: FileOutputStream, var count: Int = 0,
    )
    private var transfer: Transfer? = null
    private var decoding: Job? = null
    private val storage = File(activity.cacheDir, "workbench-media").also { folder ->
        folder.mkdirs()
        val yesterday = System.currentTimeMillis() - 86_400_000L
        folder.listFiles()?.filter { it.lastModified() < yesterday }?.forEach { it.deleteRecursively() }
    }

    fun handle(action: String, message: JSONObject) {
        val id = message.optLong("fileId")
        if (id <= 0) return
        try {
            when (action) {
                "file-begin" -> begin(id, message)
                "file-chunk" -> append(id, message.optString("data"))
                "file-end" -> finish(id)
            }
        } catch (error: Exception) {
            if (transfer?.id == id) discard()
            emit(JSONObject().put("fileId", id).put("error", error.message ?: "无法处理文件"))
        }
    }

    private fun begin(id: Long, message: JSONObject) {
        discard()
        val length = message.optInt("length")
        val name = message.optString("name")
        val operation = message.optString("operation")
        val mime = when {
            name.endsWith(".wav") -> "audio/wav"
            name.endsWith(".png") -> "image/png"
            name.endsWith(".csv") -> "text/csv"
            else -> error("文件类型不符")
        }
        check(length in 1..10_000_000 && name.matches(Regex("[A-Za-z0-9_.-]{1,80}")) && !name.startsWith(".")) {
            "文件名称或长度不符"
        }
        check(operation == "save-media" || (operation == "sstv-decode-wav" && mime == "audio/wav")) { "文件操作不符" }
        val folder = File(storage, id.toString()).also { it.mkdir() }
        val file = File(folder, name)
        transfer = Transfer(id, name, mime, operation, length, file, FileOutputStream(file))
    }

    private fun append(id: Long, value: String) {
        val current = transfer?.takeIf { it.id == id } ?: return
        check(value.length in 4..65536) { "媒体分段长度不符" }
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        check(current.count + bytes.size <= current.length) { "媒体长度超出声明" }
        current.stream.write(bytes)
        current.count += bytes.size
    }

    private fun finish(id: Long) {
        val current = transfer?.takeIf { it.id == id } ?: return
        check(current.count == current.length) { "媒体文件不完整" }
        transfer = null
        current.stream.close()
        if (current.operation == "sstv-decode-wav") {
            decoding?.cancel()
            emit(JSONObject().put("fileId", id).put("progress", "正在从录音解码 SSTV…"))
            decoding = scope.launch {
                try {
                    val result = runInterruptible(Dispatchers.Default) { ReceiveAudio.decodeRecording(current.file) }
                    emit(result)
                } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    emit(JSONObject().put("error", error.message ?: "SSTV 解码失败"))
                } finally { current.file.parentFile?.deleteRecursively() }
            }
        } else {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.media", current.file)
            val share = Intent(Intent.ACTION_SEND).apply {
                type = current.mime
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(current.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(share, "保存或分享"))
            emit(JSONObject().put("fileId", id))
        }
    }

    private fun discard() {
        transfer?.let {
            runCatching { it.stream.close() }
            it.file.parentFile?.deleteRecursively()
        }
        transfer = null
    }

    fun close() {
        discard()
        decoding?.cancel()
    }
}
