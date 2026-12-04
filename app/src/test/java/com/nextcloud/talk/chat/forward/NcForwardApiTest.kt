/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.chat.forward

import com.nextcloud.talk.api.NcApi
import com.nextcloud.talk.api.NcApiCoroutines
import com.nextcloud.talk.data.user.model.User
import com.nextcloud.talk.models.json.capabilities.CapabilitiesDto
import com.nextcloud.talk.models.json.capabilities.SpreedCapabilityDto
import com.nextcloud.talk.models.json.chat.ChatOCSSingleMessage
import com.nextcloud.talk.models.json.chat.ChatOverallSingleMessage
import com.nextcloud.talk.models.json.generic.GenericMetaDto
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import retrofit2.Response
import java.io.IOException

class NcForwardApiTest {
    private val api = mock<NcApiCoroutines>()
    private val user = User(
        username = "user",
        token = "token",
        baseUrl = BASE_URL,
        capabilities = CapabilitiesDto().apply {
            spreedCapability = SpreedCapabilityDto().apply { features = listOf("chat-v2") }
        }
    )
    private val forwardApi = NcForwardApi(mock<NcApi>(), api, user, "room")

    @Test
    fun usesTheFastMountpointsEndpoint() =
        runTest {
            whenever(api.getFederatedFileMetadata(any(), eq(FAST_URL), any()))
                .thenReturn(
                    Response.success("""{"ocs":{"meta":{"statuscode":200},"data":["/photo.jpg"]}}""".toResponseBody())
                )

            assertEquals(setOf("/photo.jpg"), forwardApi.receivedMountpoints())
            verify(api, never()).getFederatedFileMetadata(any(), eq(FALLBACK_URL), any())
        }

    @Test
    fun fallsBackWhenTheFastEndpointIsMissing() =
        runTest {
            whenever(api.getFederatedFileMetadata(any(), eq(FAST_URL), any()))
                .thenReturn(Response.error(404, "".toResponseBody()))
            whenever(api.getFederatedFileMetadata(any(), eq(FALLBACK_URL), any()))
                .thenReturn(
                    Response.success(
                        """{"ocs":{"meta":{"statuscode":200},"data":[{"mountpoint":"/photo.jpg"}]}}""".toResponseBody()
                    )
                )

            assertEquals(setOf("/photo.jpg"), forwardApi.receivedMountpoints())
        }

    @Test
    fun refusesToGuessWhenTheLookupFails() =
        runTest {
            whenever(api.getFederatedFileMetadata(any(), eq(FAST_URL), any()))
                .thenReturn(Response.error(503, "".toResponseBody()))

            assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { forwardApi.receivedMountpoints() }
            }
            verify(api, never()).getFederatedFileMetadata(any(), eq(FALLBACK_URL), any())
        }

    @Test
    fun usesTheShareIdReturnedByTheServer() =
        runTest {
            whenever(api.createReadOnlyFileShare(any(), any(), any(), eq(6), eq(RECIPIENT), eq(1), any()))
                .thenReturn(
                    Response.success("""{"ocs":{"meta":{"statuscode":200},"data":{"id":123}}}""".toResponseBody())
                )

            val id = forwardApi.shareReadOnly("/Talk-forwarded/x/photo.jpg", ReadOnlyRecipient(6, RECIPIENT))
            assertEquals("123", id)
        }

    @Test
    fun rejectsSuccessfulHttpResponsesThatDoNotContainAShareId() =
        runTest {
            whenever(api.createReadOnlyFileShare(any(), any(), any(), eq(6), eq(RECIPIENT), eq(1), any()))
                .thenReturn(Response.success("""{"ocs":{"meta":{"statuscode":200},"data":{}}}""".toResponseBody()))

            assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking {
                    forwardApi.shareReadOnly("/Talk-forwarded/x/photo.jpg", ReadOnlyRecipient(6, RECIPIENT))
                }
            }
        }

    @Test
    fun rejectsChatResponsesWithAnOcsError() =
        runTest {
            whenever(api.sendChatMessage(any(), any(), any(), any(), any(), any(), any(), anyOrNull()))
                .thenReturn(ChatOverallSingleMessage(ChatOCSSingleMessage(GenericMetaDto(statusCode = 403))))

            assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { forwardApi.sendMessage("message", false, "cf1:123", 0) }
            }
        }

    private companion object {
        const val RECIPIENT = "alice@other.example"
        const val BASE_URL = "https://server.example.com"
        const val FAST_URL = "$BASE_URL/ocs/v2.php/apps/spreed/api/v1/catalan/federated-files/mountpoints"
        const val FALLBACK_URL = "$BASE_URL/ocs/v2.php/apps/files_sharing/api/v1/remote_shares"
    }
}
