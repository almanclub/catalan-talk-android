/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.chat.viewmodels

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nextcloud.talk.utils.FileUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class PendingAttachment(val uri: Uri, val file: File, val mimeType: String, val size: Long, val pasted: Boolean)

data class PendingAttachmentsState(
    val files: List<PendingAttachment> = emptyList(),
    val copying: Int = 0,
    val compress: Boolean = false,
    val error: Boolean = false
)

class PendingAttachmentsViewModel(
    private val fileUri: (Context, File) -> Uri = { context, file ->
        FileProvider.getUriForFile(context, context.packageName, file)
    }
) : ViewModel() {
    private val mutableState = MutableStateFlow(PendingAttachmentsState())
    private val copyMutex = Mutex()
    private var initialized = false
    val state: StateFlow<PendingAttachmentsState> = mutableState

    fun initialize(compress: Boolean) {
        if (!initialized) {
            initialized = true
            setCompress(compress)
        }
    }

    fun setCompress(compress: Boolean) {
        mutableState.update { it.copy(compress = compress) }
    }

    fun clearError() {
        mutableState.update { it.copy(error = false) }
    }

    fun stage(context: Context, uri: Uri, pasted: Boolean, release: () -> Unit = {}) {
        val appContext = context.applicationContext
        mutableState.update { it.copy(copying = it.copying + 1) }
        viewModelScope.launch {
            try {
                val attachment = copyMutex.withLock {
                    withContext(Dispatchers.IO) { copyAttachment(appContext, uri, pasted) }
                }
                mutableState.update { it.copy(files = it.files + attachment) }
            } catch (e: IOException) {
                Log.w(TAG, "Could not copy attachment", e)
                mutableState.update { it.copy(error = true) }
            } catch (e: SecurityException) {
                Log.w(TAG, "Cannot read attachment", e)
                mutableState.update { it.copy(error = true) }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Invalid attachment", e)
                mutableState.update { it.copy(error = true) }
            } finally {
                try {
                    release()
                } finally {
                    mutableState.update { it.copy(copying = it.copying - 1) }
                }
            }
        }
    }

    fun remove(attachment: PendingAttachment) {
        mutableState.update { it.copy(files = it.files - attachment) }
        if (!attachment.file.delete()) Log.w(TAG, "Could not remove staged attachment")
    }

    fun takeFiles(): List<PendingAttachment> {
        val files = mutableState.value.files
        mutableState.update { it.copy(files = emptyList()) }
        return files
    }

    override fun onCleared() {
        state.value.files.forEach { if (!it.file.delete()) Log.w(TAG, "Could not remove staged attachment") }
        super.onCleared()
    }

    @Suppress("CyclomaticComplexMethod", "ThrowsCount")
    private fun copyAttachment(context: Context, uri: Uri, pasted: Boolean): PendingAttachment {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri) ?: throw IOException("Attachment has no MIME type")
        val originalName = FileUtils.getFileName(uri, context).substringAfterLast('\\').substringAfterLast('/')
        val name = if (pasted) {
            if (!mimeType.startsWith("image/")) throw IOException("Pasted content is not an image")
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                ?: throw IOException("Unknown image type")
            "${ZonedDateTime.now(ZoneOffset.UTC).format(DATE_FORMAT)}.$extension"
        } else {
            originalName.takeIf { it.isNotBlank() && it != "." && it != ".." }
                ?: throw IOException("Attachment has no file name")
        }
        val shared = FileUtils.getSharedAttachmentsDirectory(context.cacheDir)
            ?: throw IOException("Cannot create attachment cache")
        val directory = File(shared, "clipboard")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create attachment directory")
        val file = createAvailableFile(directory, context.cacheDir, name, pasted)
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("Cannot open attachment")
            input.use { source -> file.outputStream().use { source.copyTo(it) } }
            val localUri = fileUri(context, file)
            return PendingAttachment(localUri, file, mimeType, file.length(), pasted)
        } catch (e: IOException) {
            if (!file.delete()) Log.w(TAG, "Could not remove incomplete attachment")
            throw e
        } catch (e: SecurityException) {
            if (!file.delete()) Log.w(TAG, "Could not remove incomplete attachment")
            throw e
        } catch (e: IllegalArgumentException) {
            if (!file.delete()) Log.w(TAG, "Could not remove incomplete attachment")
            throw e
        }
    }

    private fun createAvailableFile(directory: File, cacheDir: File, name: String, pasted: Boolean): File {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var candidate = name
        var number = 2
        while (true) {
            val file = File(directory, candidate)
            if (!File(cacheDir, candidate).exists() && file.createNewFile()) return file
            candidate = if (pasted) {
                LocalDateTime.parse(stem, DATE_FORMAT)
                    .plusSeconds((number - 1).toLong()).format(DATE_FORMAT) + extension
            } else {
                "$stem ($number)$extension"
            }
            number++
        }
    }

    private companion object {
        const val TAG = "PendingAttachments"
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }
}
