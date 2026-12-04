/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.chat.forward

import android.util.Log
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.nextcloud.talk.api.NcApiCoroutines
import com.nextcloud.talk.chat.data.model.ChatMessage
import com.nextcloud.talk.data.user.model.User
import com.nextcloud.talk.utils.ApiUtils
import com.nextcloud.talk.utils.CloudIdUtils
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException
import java.net.HttpURLConnection
import java.util.Locale
import javax.inject.Inject

private const val MARKER = "cf1:"
private const val TAG = "FederatedFileResolver"
private const val OCS_SUCCESS = 100
private val fallbackLine = Regex("(?:^|\\n)📎 [^\\n]* — đã gửi tệp \\(chỉ đọc\\)\\.[^\\n]*$")

internal fun federatedFileIds(referenceId: String?): List<String> {
    if (referenceId == null || !referenceId.startsWith(MARKER)) return emptyList()
    return referenceId.removePrefix(MARKER).split(',').filter { id -> id.isNotEmpty() && id.all { it in '0'..'9' } }
}

internal data class FederatedFile(
    val id: String,
    val path: String,
    val mimetype: String,
    val size: String,
    val mtime: String,
    val permissions: String
) {
    fun applyTo(message: ChatMessage, baseUrl: String): ChatMessage {
        val homePath = path.trimStart('/')
        val params = hashMapOf<String?, String?>(
            "type" to "file",
            "id" to id,
            "name" to homePath.substringAfterLast('/'),
            "path" to homePath,
            "link" to "${baseUrl.trimEnd('/')}/f/$id",
            "mimetype" to mimetype,
            "size" to size,
            "etag" to mtime,
            "permissions" to permissions,
            "preview-available" to if (
                mimetype.startsWith("image/") || mimetype.startsWith("video/") || mimetype == "application/pdf"
            ) {
                "yes"
            } else {
                "no"
            }
        )
        val caption = message.message.orEmpty().replace(fallbackLine, "").trim()
        return message.copy(
            message = caption.ifEmpty { "{file}" },
            messageParameters = HashMap(message.messageParameters.orEmpty()).apply { put("file", params) }
        )
    }
}

class FederatedFileResolver @Inject constructor(private val api: NcApiCoroutines) {
    @Suppress("ReturnCount")
    internal suspend fun resolve(message: ChatMessage, user: User): FederatedFile? {
        val ids = federatedFileIds(message.referenceId)
        if (ids.isEmpty() || message.hasFileAttachment) return null
        val base = requireNotNull(user.baseUrl).trimEnd('/')
        val credentials = requireNotNull(ApiUtils.getCredentials(user.username, user.token))
        val actor = message.actorId.orEmpty()
        val ownCloudId = CloudIdUtils.ownCloudId(requireNotNull(user.userId), base)
        if (!message.incoming || CloudIdUtils.isSameCloudId(actor, ownCloudId)) {
            return resolveOwn(ids, base, credentials)
        }
        val host = normalizeHost(actor.substringAfterLast('@', ""))
        if (message.actorType != "federated_users" || host.isBlank()) return null
        return resolveReceived(ids, host, user, base, credentials)
    }

    private suspend fun resolveOwn(ids: List<String>, base: String, credentials: String): FederatedFile? {
        var failure: IOException? = null
        for (id in ids) {
            try {
                val url = "$base/ocs/v2.php/apps/files_sharing/api/v1/shares/$id"
                val response = api.getFederatedFileMetadata(credentials, url)
                val data = readOcsData(response) ?: continue
                val share = if (data.isJsonArray) data.asJsonArray.firstOrNull() else data
                share?.objectOrNull()?.let { fileFrom(it, "file_source", "path", "item_size", "stime", "1") }
                    ?.let { return it }
            } catch (e: IOException) {
                Log.w(TAG, "Could not look up an outgoing federated share", e)
                failure = e
            }
        }
        failure?.let { throw it }
        return null
    }

    @Suppress("ReturnCount")
    private suspend fun resolveReceived(
        ids: List<String>,
        host: String,
        user: User,
        base: String,
        credentials: String
    ): FederatedFile? {
        lookupFast(ids, host, base, credentials)?.let { return it }
        var share = lookupRemoteShare(ids, host, base, credentials)
        share?.let { fileFrom(it, "file_id", "mountpoint", "item_size", "mtime") }?.let { return it }
        mountHome(user, credentials)
        lookupFast(ids, host, base, credentials)?.let { return it }
        share = lookupRemoteShare(ids, host, base, credentials)
        return share?.let { fileFrom(it, "file_id", "mountpoint", "item_size", "mtime") }
    }

    private suspend fun lookupFast(ids: List<String>, host: String, base: String, credentials: String): FederatedFile? =
        coroutineScope {
            val url = "$base/ocs/v2.php/apps/spreed/api/v1/catalan/federated-files/received"
            ids.map { id ->
                async {
                    try {
                        val data = readOcsData(api.getReceivedFederatedFile(credentials, url, id, host))
                        data?.objectOrNull()?.let { fileFrom(it, "file_id", "mountpoint", "size", "mtime") }
                    } catch (e: IOException) {
                        Log.w(TAG, "Could not look up a federated share", e)
                        null
                    }
                }
            }.awaitAll().firstOrNull { it != null }
        }

    private suspend fun lookupRemoteShare(
        ids: List<String>,
        host: String,
        base: String,
        credentials: String
    ): JsonObject? {
        val url = "$base/ocs/v2.php/apps/files_sharing/api/v1/remote_shares"
        val data = readOcsData(api.getFederatedFileMetadata(credentials, url)) ?: return null
        if (!data.isJsonArray) throw IOException("Received shares data is not an array")
        return data.asJsonArray.mapNotNull { it.objectOrNull() }.firstOrNull {
            it.string("remote_id") in ids &&
                it.string("accepted") == "1" &&
                normalizeHost(it.string("remote").orEmpty()) == host
        }
    }

    private suspend fun mountHome(user: User, credentials: String) {
        val url = requireNotNull(user.baseUrl).toHttpUrl().newBuilder()
            .addPathSegments("remote.php/dav/files")
            .addPathSegment(requireNotNull(user.userId))
            .addPathSegment("")
            .build().toString()
        val body = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop>""" +
            """<d:resourcetype/></d:prop></d:propfind>"""
        val response = api.mountReceivedFederatedFiles(
            credentials,
            "1",
            url,
            body.toRequestBody("application/xml".toMediaType())
        )
        response.body()?.close()
        response.errorBody()?.close()
        if (!response.isSuccessful) throw IOException("Could not load received mounts: HTTP ${response.code()}")
    }

    private fun normalizeHost(value: String): String =
        value.replace(Regex("^[a-zA-Z]+://"), "").substringBefore('/').lowercase(Locale.ROOT)

    @Suppress("LongParameterList", "ReturnCount")
    private fun fileFrom(
        json: JsonObject,
        idKey: String,
        pathKey: String,
        sizeKey: String,
        timeKey: String,
        defaultPermissions: String = "1"
    ): FederatedFile? {
        val id = json.string(idKey)?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } } ?: return null
        val path = json.string(pathKey)?.takeIf { it.trim('/').isNotEmpty() } ?: return null
        return FederatedFile(
            id,
            path,
            json.string("mimetype")?.takeIf { it.isNotEmpty() } ?: "application/octet-stream",
            json.string(sizeKey) ?: "0",
            json.string(timeKey).orEmpty(),
            json.string("permissions") ?: defaultPermissions
        )
    }

    private fun JsonElement.objectOrNull(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.string(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString

    @Suppress("ReturnCount", "ThrowsCount")
    private fun readOcsData(response: Response<ResponseBody>): JsonElement? {
        if (!response.isSuccessful) {
            response.errorBody()?.close()
            if (response.code() == HttpURLConnection.HTTP_NOT_FOUND) return null
            throw IOException("Federated file lookup failed: HTTP ${response.code()}")
        }
        val body = response.body() ?: throw IOException("Federated file lookup returned no body")
        try {
            val ocs = body.use { JsonParser.parseString(it.string()) }.objectOrNull()?.get("ocs")?.objectOrNull()
                ?: throw IOException("Federated file lookup has no OCS envelope")
            val status = ocs.get("meta")?.objectOrNull()?.string("statuscode")?.toIntOrNull()
                ?: throw IOException("Federated file lookup has no OCS status")
            if (status != OCS_SUCCESS && status != HttpURLConnection.HTTP_OK) {
                if (status == HttpURLConnection.HTTP_NOT_FOUND) return null
                throw IOException("Federated file lookup returned OCS status $status")
            }
            return ocs.get("data")?.takeUnless { it.isJsonNull }
        } catch (e: JsonParseException) {
            Log.w(TAG, "Invalid federated file response", e)
            throw IOException("Invalid federated file response", e)
        }
    }
}
