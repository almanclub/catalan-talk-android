/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.chat.forward

import com.nextcloud.talk.api.NcApiCoroutines
import com.nextcloud.talk.chat.data.model.ChatMessage
import com.nextcloud.talk.data.user.model.User
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import retrofit2.Response

class FederatedFileResolverTest {
    private val api = mock<NcApiCoroutines>()
    private val resolver = FederatedFileResolver(api)
    private val user = User(userId = "me", username = "me", token = "token", baseUrl = BASE)

    @Test
    fun parsesOnlyNumericIdsFromTheMarker() {
        assertEquals(listOf("12", "34"), federatedFileIds("cf1:12,abc,34,"))
        assertTrue(federatedFileIds("old-reference").isEmpty())
    }

    @Test
    fun resolvesOwnShareAndBuildsFileMessageWithCaption() =
        runTest {
            whenever(api.getFederatedFileMetadata(any(), eq("$SHARES/12"), any()))
                .thenReturn(ocs("""{"file_source":42,"path":"/Talk-forwarded/x/photo.jpg","mimetype":"image/jpeg"}"""))
            val message = ChatMessage(
                referenceId = "cf1:12",
                message = "caption\n📎 photo.jpg — đã gửi tệp (chỉ đọc). " +
                    "Mở mục “Được chia sẻ với bạn” trong Tệp để xem."
            )

            val enriched = resolver.resolve(message, user)!!.applyTo(message, BASE)

            assertEquals("caption", enriched.message)
            assertEquals("42", enriched.fileParameters.id)
            assertEquals("Talk-forwarded/x/photo.jpg", enriched.fileParameters.path)
            assertTrue(enriched.fileParameters.previewAvailable)
            assertFalse(message.hasFileAttachment)
        }

    @Test
    fun triesAnotherOwnShareIfTheFirstIsUnavailable() =
        runTest {
            whenever(api.getFederatedFileMetadata(any(), eq("$SHARES/12"), any()))
                .thenReturn(Response.error(403, "".toResponseBody()))
            whenever(api.getFederatedFileMetadata(any(), eq("$SHARES/13"), any()))
                .thenReturn(ocs("""{"file_source":42,"path":"/Talk-forwarded/x/photo.jpg"}"""))

            assertEquals("42", resolver.resolve(ChatMessage(referenceId = "cf1:12,13"), user)?.id)
        }

    @Test
    fun resolvesReceivedFileUsingSenderHostAndShareIds() =
        runTest {
            whenever(api.getReceivedFederatedFile(any(), eq(RECEIVED), eq("12"), eq("other.example"), any()))
                .thenReturn(Response.error(404, "".toResponseBody()))
            whenever(api.getReceivedFederatedFile(any(), eq(RECEIVED), eq("13"), eq("other.example"), any()))
                .thenReturn(ocs("""{"file_id":99,"mountpoint":"/photo.png","mimetype":"image/png","size":12}"""))
            val message = incoming("cf1:12,13")

            val enriched = resolver.resolve(message, user)!!.applyTo(message, BASE)

            assertEquals("{file}", enriched.message)
            assertEquals("99", enriched.fileParameters.id)
            assertEquals("photo.png", enriched.fileParameters.path)
            assertEquals(12L, enriched.fileParameters.size)
        }

    @Test
    fun aFailedLookupDoesNotPreventResolvingAnotherShareId() =
        runTest {
            whenever(api.getReceivedFederatedFile(any(), eq(RECEIVED), eq("12"), eq("other.example"), any()))
                .thenReturn(Response.error(503, "".toResponseBody()))
            whenever(api.getReceivedFederatedFile(any(), eq(RECEIVED), eq("13"), eq("other.example"), any()))
                .thenReturn(ocs("""{"file_id":99,"mountpoint":"/photo.png","mimetype":"image/png"}"""))

            assertEquals("99", resolver.resolve(incoming("cf1:12,13"), user)?.id)
        }

    @Test
    fun matchesAcceptedRemoteShareByHostAndMountsBeforeRetrying() =
        runTest {
            whenever(api.getReceivedFederatedFile(any(), eq(RECEIVED), eq("12"), eq("other.example"), any()))
                .thenReturn(Response.error(404, "".toResponseBody()))
            val before =
                """[
                {"remote_id":12,"remote":"https://wrong.example","accepted":1,"file_id":11,"mountpoint":"/wrong"},
                {"remote_id":12,"remote":"https://other.example/path","accepted":1,"mountpoint":"/photo.pdf"}
            ]
                """.trimIndent()
            val after =
                """[
                {"remote_id":12,"remote":"https://other.example/path","accepted":1,
                 "file_id":88,"mountpoint":"/photo.pdf","mimetype":"application/pdf"}
            ]
                """.trimIndent()
            whenever(api.getFederatedFileMetadata(any(), eq(REMOTE_SHARES), any()))
                .thenReturn(ocs(before), ocs(after))
            whenever(api.mountReceivedFederatedFiles(any(), eq("1"), any(), any()))
                .thenReturn(Response.success("".toResponseBody()))

            val result = resolver.resolve(incoming("cf1:12"), user)

            assertEquals("88", result?.id)
            assertEquals("/photo.pdf", result?.path)
            verify(api).mountReceivedFederatedFiles(any(), eq("1"), eq("$BASE/remote.php/dav/files/me/"), any())
        }

    @Test
    fun leavesOldMessagesAndUnacceptedSharesAsText() =
        runTest {
            assertNull(resolver.resolve(incoming("old"), user))
            whenever(api.getReceivedFederatedFile(any(), eq(RECEIVED), eq("12"), eq("other.example"), any()))
                .thenReturn(Response.error(404, "".toResponseBody()))
            val unaccepted = """[{"remote_id":12,"remote":"https://other.example","accepted":0,"file_id":88}]"""
            whenever(api.getFederatedFileMetadata(any(), eq(REMOTE_SHARES), any()))
                .thenReturn(ocs(unaccepted), ocs(unaccepted))
            whenever(api.mountReceivedFederatedFiles(any(), eq("1"), any(), any()))
                .thenReturn(Response.success("".toResponseBody()))

            assertNull(resolver.resolve(incoming("cf1:12"), user))
        }

    private fun incoming(referenceId: String) =
        ChatMessage(
            actorType = "federated_users",
            actorId = "someone@other.example",
            incoming = true,
            referenceId = referenceId,
            message = "📎 photo.png — đã gửi tệp (chỉ đọc). Mở mục “Được chia sẻ với bạn” trong Tệp để xem."
        )

    private fun ocs(data: String): Response<ResponseBody> =
        Response.success("""{"ocs":{"meta":{"statuscode":200},"data":$data}}""".toResponseBody())

    private companion object {
        const val BASE = "https://server.example"
        const val RECEIVED = "$BASE/ocs/v2.php/apps/spreed/api/v1/catalan/federated-files/received"
        const val SHARES = "$BASE/ocs/v2.php/apps/files_sharing/api/v1/shares"
        const val REMOTE_SHARES = "$BASE/ocs/v2.php/apps/files_sharing/api/v1/remote_shares"
    }
}
