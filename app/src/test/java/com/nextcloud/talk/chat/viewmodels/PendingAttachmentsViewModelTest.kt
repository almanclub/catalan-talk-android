/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.chat.viewmodels

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Looper
import com.nextcloud.talk.utils.FileUtils
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PendingAttachmentsViewModelTest {
    private val application = RuntimeEnvironment.getApplication()
    private val context = mock<Context>()
    private val resolver = mock<ContentResolver>()
    private val files = mutableListOf<File>()
    private val viewModel = PendingAttachmentsViewModel { _, file -> Uri.fromFile(file) }

    @Before
    fun setUp() {
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.contentResolver).thenReturn(resolver)
        whenever(context.cacheDir).thenReturn(application.cacheDir)
    }

    @After
    fun cleanUp() {
        files.forEach { it.delete() }
        viewModel.state.value.files.forEach { it.file.delete() }
    }

    @Test
    fun pastedImagesAreCopiedBeforePermissionIsReleasedAndCanBeRemoved() {
        val source = sourceFile("png")
        val uri = sourceUri(source, "image/png")
        val released = AtomicInteger()

        viewModel.stage(context, uri, true) { released.incrementAndGet() }
        viewModel.stage(context, uri, true) { released.incrementAndGet() }
        awaitCopies()

        val staged = viewModel.state.value.files
        assertEquals(2, staged.size)
        assertEquals(2, released.get())
        assertTrue(staged[0].file.name.matches(Regex("\\d{8}_\\d{6}\\.png")))
        assertTrue(staged[1].file.name.matches(Regex("\\d{8}_\\d{6}\\.png")))
        assertTrue(staged[0].file.name != staged[1].file.name)
        assertArrayEquals(source.readBytes(), staged[0].file.readBytes())
        viewModel.remove(staged[0])
        assertFalse(staged[0].file.exists())
        assertEquals(1, viewModel.state.value.files.size)
    }

    @Test
    fun nonImageClipboardContentIsNotStagedAndReleasesPermission() {
        val source = sourceFile("txt")
        val uri = sourceUri(source, "text/plain")
        val released = AtomicInteger()

        viewModel.stage(context, uri, true) { released.incrementAndGet() }
        awaitCopies()

        assertTrue(viewModel.state.value.error)
        assertTrue(viewModel.state.value.files.isEmpty())
        assertEquals(1, released.get())
    }

    private fun sourceFile(extension: String): File {
        val directory = requireNotNull(FileUtils.getSharedAttachmentsDirectory(context.cacheDir))
        return File(directory, "test-${UUID.randomUUID()}.$extension").also {
            it.writeBytes(byteArrayOf(1, 2, 3))
            files += it
        }
    }

    private fun sourceUri(file: File, mimeType: String): Uri {
        val uri = Uri.parse("content://test/${file.name}")
        whenever(resolver.getType(uri)).thenReturn(mimeType)
        whenever(resolver.openInputStream(uri)).thenAnswer { file.inputStream() }
        return uri
    }

    private fun awaitCopies() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (viewModel.state.value.copying > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, viewModel.state.value.copying)
    }
}
