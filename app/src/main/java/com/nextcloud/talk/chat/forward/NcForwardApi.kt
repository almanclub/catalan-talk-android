/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.chat.forward

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.nextcloud.talk.api.NcApi
import com.nextcloud.talk.api.NcApiCoroutines
import com.nextcloud.talk.data.user.model.User
import com.nextcloud.talk.models.json.chatpostattachment.PostConversationAttachmentRequestDto
import com.nextcloud.talk.models.json.chatprobeattachmentfolder.ProbeConversationAttachmentRequestDto
import com.nextcloud.talk.models.json.converters.EnumActorTypeConverter
import com.nextcloud.talk.utils.ApiUtils
import com.nextcloud.talk.utils.RemoteFileUtils
import com.nextcloud.talk.utils.message.SendMessageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection

class NcForwardApi(
    private val ncApi: NcApi,
    private val ncApiCoroutines: NcApiCoroutines,
    private val user: User,
    private val roomToken: String
) : ForwardApi {
    private val credentials = ApiUtils.getCredentials(user.username, user.token).orEmpty()
    private val baseUrl = user.baseUrl!!

    override suspend fun roomMembers(): List<RoomMember> {
        val apiVersion = ApiUtils.getConversationApiVersion(user, intArrayOf(ApiUtils.API_V4, 1))
        val ocs = ncApiCoroutines.getParticipants(
            credentials,
            ApiUtils.getUrlForParticipants(apiVersion, baseUrl, roomToken)
        ).ocs ?: throw IOException("No participants response")
        val status = ocs.meta?.statusCode ?: throw IOException("No participants status")
        if (status != OCS_SUCCESS && status != HttpURLConnection.HTTP_OK) {
            throw IOException("Participants returned OCS status $status")
        }
        val participants = ocs.data ?: throw IOException("No participants in response")
        val actorTypeConverter = EnumActorTypeConverter()
        return participants.map {
            RoomMember(actorTypeConverter.convertToString(it.calculatedActorType), it.calculatedActorId.orEmpty())
        }
    }

    override suspend fun probeAttachmentFolder(fileName: String): AttachmentDraft {
        val request = ProbeConversationAttachmentRequestDto().apply { fileNames = listOf(fileName) }
        val data = ncApiCoroutines.probeConversationAttachmentFolder(
            credentials,
            ApiUtils.getUrlForChatAttachmentFolder(ApiUtils.API_V1, baseUrl, roomToken),
            request
        ).ocs?.data
        val folder = data?.folder
        if (data == null || folder.isNullOrEmpty()) {
            throw IOException("Draft folder missing in probe response")
        }
        return AttachmentDraft(folder, data.renames?.get(fileName) ?: fileName)
    }

    override suspend fun postAttachment(
        draftPath: String,
        fileName: String,
        referenceId: String,
        talkMetaData: String
    ) {
        val request = PostConversationAttachmentRequestDto().apply {
            filePath = draftPath
            this.fileName = fileName
            this.referenceId = referenceId
            this.talkMetaData = talkMetaData
        }
        ncApiCoroutines.postConversationAttachment(
            credentials,
            ApiUtils.getUrlForChatAttachment(ApiUtils.API_V1, baseUrl, roomToken),
            request
        )
    }

    override suspend fun freePath(path: String): String =
        withContext(Dispatchers.IO) { RemoteFileUtils.getNewPathIfFileExists(ncApi, user, path) }

    @Suppress("CyclomaticComplexMethod")
    override suspend fun receivedMountpoints(): Set<String> {
        val fastUrl = "${baseUrl.trimEnd('/')}/ocs/v2.php/apps/spreed/api/v1/catalan/federated-files/mountpoints"
        val fast = ncApiCoroutines.getFederatedFileMetadata(credentials, fastUrl)
        val fallback = fast.code() == HttpURLConnection.HTTP_NOT_FOUND
        val response = if (fallback) {
            fast.errorBody()?.close()
            val url = "${baseUrl.trimEnd('/')}/ocs/v2.php/apps/files_sharing/api/v1/remote_shares"
            ncApiCoroutines.getFederatedFileMetadata(credentials, url)
        } else {
            fast
        }
        if (!response.isSuccessful) {
            response.errorBody()?.close()
            throw IOException("Could not load received shares: HTTP ${response.code()}")
        }
        val body = response.body() ?: throw IOException("Received shares response is empty")
        try {
            val root = body.use { JsonParser.parseString(it.string()) }
            val ocs = root.takeIf { it.isJsonObject }?.asJsonObject?.get("ocs")
                ?.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw IOException("Received shares response has no OCS envelope")
            val code = ocs.get("meta")?.takeIf { it.isJsonObject }?.asJsonObject?.get("statuscode")?.asInt
                ?: throw IOException("Received shares response has no OCS status")
            if (code != OCS_SUCCESS && code != HttpURLConnection.HTTP_OK) {
                throw IOException("Received shares returned OCS status $code")
            }
            val data = ocs.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: throw IOException("Received shares response has no data")
            return data.map { item ->
                val value = if (fallback) {
                    item.takeIf { it.isJsonObject }?.asJsonObject?.get("mountpoint")
                } else {
                    item
                }
                value?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                    ?: throw IOException("Received share has no mountpoint")
            }.toSet()
        } catch (e: JsonParseException) {
            throw IOException("Could not parse received shares response", e)
        } catch (e: IllegalStateException) {
            throw IOException("Invalid received shares response", e)
        } catch (e: NumberFormatException) {
            throw IOException("Invalid received shares status", e)
        }
    }

    override suspend fun copy(sourcePath: String, destinationPath: String): Int =
        ncApiCoroutines.copyFile(
            credentials,
            webDavUrl(sourcePath),
            webDavUrl(destinationPath),
            DO_NOT_OVERWRITE
        ).code()

    override suspend fun createFolder(path: String): Int =
        ncApiCoroutines.createFolder(credentials, webDavUrl(path)).code()

    override suspend fun shareWithConversation(path: String, referenceId: String, talkMetaData: String) {
        ncApiCoroutines.createShare(
            credentials,
            ApiUtils.getSharingUrl(baseUrl),
            path,
            SHARE_TYPE_ROOM,
            roomToken,
            null,
            talkMetaData,
            referenceId
        )
    }

    override suspend fun shareReadOnly(path: String, recipient: ReadOnlyRecipient): String {
        val response = ncApiCoroutines.createReadOnlyFileShare(
            credentials,
            ApiUtils.getSharingUrl(baseUrl),
            path,
            recipient.shareType,
            recipient.shareWith,
            SHARE_PERMISSION_READ
        )
        if (!response.isSuccessful) {
            response.errorBody()?.close()
            throw IOException("Could not share file: HTTP ${response.code()}")
        }
        val body = response.body() ?: throw IOException("Share response is empty")
        try {
            val root = body.use { JsonParser.parseString(it.string()) }
            val ocs = root.takeIf { it.isJsonObject }?.asJsonObject?.getAsJsonObject("ocs")
                ?: throw IOException("Share response has no OCS envelope")
            val code = ocs.getAsJsonObject("meta")?.get("statuscode")?.asInt
            if (code != OCS_SUCCESS && code != HttpURLConnection.HTTP_OK) {
                throw IOException("Share returned OCS status $code")
            }
            val id = ocs.getAsJsonObject("data")?.get("id")?.asString
            return id?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
                ?: throw IOException("Share response has no valid id")
        } catch (e: JsonParseException) {
            throw IOException("Could not parse share response", e)
        } catch (e: IllegalStateException) {
            throw IOException("Invalid share response", e)
        } catch (e: NumberFormatException) {
            throw IOException("Invalid share status", e)
        }
    }

    override suspend fun sendMessage(message: String, silent: Boolean, referenceId: String?, replyTo: Int) {
        val chatApiVersion = ApiUtils.getChatApiVersion(user.capabilities!!.spreedCapability!!, intArrayOf(1))
        val response = ncApiCoroutines.sendChatMessage(
            credentials,
            ApiUtils.getUrlForChat(chatApiVersion, baseUrl, roomToken),
            message,
            user.displayName.orEmpty(),
            replyTo,
            silent,
            referenceId ?: SendMessageUtils().generateReferenceId(),
            null
        )
        val status = response.ocs?.meta?.statusCode ?: throw IOException("Message response has no OCS status")
        if (status != OCS_SUCCESS && status !in HttpURLConnection.HTTP_OK until HttpURLConnection.HTTP_MULT_CHOICE) {
            throw IOException("Message returned OCS status $status")
        }
    }

    private fun webDavUrl(path: String) = ApiUtils.getUrlForFileUpload(baseUrl, user.userId!!, path)

    companion object {
        private const val DO_NOT_OVERWRITE = "F"
        private const val OCS_SUCCESS = 100
    }
}
