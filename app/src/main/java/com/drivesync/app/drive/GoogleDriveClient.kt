package com.drivesync.app.drive

import com.drivesync.app.data.DriveAccountInfo
import com.drivesync.app.data.DriveFileItem
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLConnection
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

data class RemoteTreeSnapshot(
    val files: Map<String, DriveFileItem>,
    val folders: Map<String, DriveFileItem>, // relativePath -> folder item
    val skippedGoogleDocs: List<String>
)

class GoogleDriveClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun getAbout(accessToken: String): DriveAccountInfo {
        val url = "$API_BASE/about".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "user(displayName,emailAddress),storageQuota(limit,usage)")
            .build()
        val json = executeJsonGet(accessToken, url.toString())
        val user = json.optJSONObject("user") ?: JSONObject()
        val quota = json.optJSONObject("storageQuota") ?: JSONObject()
        return DriveAccountInfo(
            email = user.optString("emailAddress", "未知帳號"),
            displayName = user.optString("displayName", user.optString("emailAddress", "Google 使用者")),
            usedBytes = quota.optString("usage", "0").toLongOrNull() ?: 0L,
            limitBytes = quota.optString("limit", "0").toLongOrNull() ?: 0L
        )
    }

    fun getFileMetadata(accessToken: String, fileId: String): DriveFileItem? {
        val url = "$API_BASE/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Drive API 錯誤 (${resp.code}): ${extractApiError(bodyStr)}")
            }
            return parseFileItem(JSONObject(bodyStr))
        }
    }

    fun listChildren(accessToken: String, folderId: String): List<DriveFileItem> {
        val result = mutableListOf<DriveFileItem>()
        var pageToken: String? = null
        val escapedId = folderId.replace("'", "\\'")
        val query = "'$escapedId' in parents and trashed = false"

        do {
            val urlBuilder = "$API_BASE/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "nextPageToken,files($FILE_FIELDS)")
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("orderBy", "folder,name")
                .addQueryParameter("supportsAllDrives", "true")
                .addQueryParameter("includeItemsFromAllDrives", "true")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }
            val json = executeJsonGet(accessToken, urlBuilder.build().toString())
            val filesArray = json.optJSONArray("files") ?: JSONArray()
            for (i in 0 until filesArray.length()) {
                val item = parseFileItem(filesArray.getJSONObject(i))
                if (!item.trashed) {
                    result += item
                }
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)

        return result
    }

    fun listTreeRecursive(
        accessToken: String,
        rootFolderId: String,
        ignoreHidden: Boolean = true
    ): RemoteTreeSnapshot {
        val files = mutableMapOf<String, DriveFileItem>()
        val folders = mutableMapOf<String, DriveFileItem>()
        val skippedDocs = mutableListOf<String>()

        fun walk(parentId: String, prefix: String) {
            val children = listChildren(accessToken, parentId)
            for (child in children) {
                if (ignoreHidden && child.name.startsWith(".")) {
                    continue
                }
                val relPath = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                when {
                    child.isFolder -> {
                        folders[relPath] = child
                        walk(child.id, relPath)
                    }
                    child.isGoogleWorkspaceNative -> {
                        skippedDocs += relPath
                    }
                    else -> {
                        // If duplicate names exist on Drive, prefer the most recently modified
                        val existing = files[relPath]
                        if (existing == null || child.modifiedTimeMs >= existing.modifiedTimeMs) {
                            files[relPath] = child
                        }
                    }
                }
            }
        }

        walk(rootFolderId, "")
        return RemoteTreeSnapshot(files = files, folders = folders, skippedGoogleDocs = skippedDocs)
    }

    fun createFolder(accessToken: String, name: String, parentId: String): DriveFileItem {
        val metadata = JSONObject().apply {
            put("name", name)
            put("mimeType", DriveFileItem.FOLDER_MIME_TYPE)
            put("parents", JSONArray().put(parentId))
        }
        val url = "$API_BASE/files".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .post(metadata.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("建立雲端資料夾失敗 (${resp.code}): ${extractApiError(bodyStr)}")
            }
            return parseFileItem(JSONObject(bodyStr))
        }
    }

    /**
     * Uploads a new file or updates an existing file using Google Drive resumable upload,
     * streaming directly from disk to keep memory usage low and preserving modifiedTime.
     */
    fun uploadFile(
        accessToken: String,
        localFile: File,
        remoteName: String,
        parentId: String?,
        existingFileId: String?
    ): DriveFileItem {
        val mimeType = guessMimeType(remoteName)
        val modifiedIso = formatRfc3339(localFile.lastModified())

        val metadata = JSONObject().apply {
            put("name", remoteName)
            put("modifiedTime", modifiedIso)
            if (existingFileId == null && !parentId.isNullOrBlank()) {
                put("parents", JSONArray().put(parentId))
            }
        }

        val initUrlBuilder = if (existingFileId == null) {
            "$UPLOAD_BASE/files".toHttpUrl().newBuilder()
        } else {
            "$UPLOAD_BASE/files/$existingFileId".toHttpUrl().newBuilder()
        }
        initUrlBuilder
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", FILE_FIELDS)

        val initReqBuilder = Request.Builder()
            .url(initUrlBuilder.build())
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", mimeType)
            .header("X-Upload-Content-Length", localFile.length().toString())

        val metadataBody = metadata.toString().toRequestBody(JSON_MEDIA_TYPE)
        val initReq = if (existingFileId == null) {
            initReqBuilder.post(metadataBody).build()
        } else {
            initReqBuilder.patch(metadataBody).build()
        }

        val uploadSessionUri = client.newCall(initReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("初始化上傳失敗 (${resp.code}): ${extractApiError(bodyStr)}")
            }
            resp.header("Location") ?: throw IOException("Drive API 未回傳上傳位址 (Location)")
        }

        val fileBody = object : RequestBody() {
            override fun contentType() = mimeType.toMediaType()
            override fun contentLength() = localFile.length()
            override fun writeTo(sink: BufferedSink) {
                localFile.source().use { source ->
                    sink.writeAll(source)
                }
            }
        }

        val uploadReq = Request.Builder()
            .url(uploadSessionUri)
            .header("Authorization", "Bearer $accessToken")
            .put(fileBody)
            .build()

        client.newCall(uploadReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("上傳檔案失敗 (${resp.code}): ${extractApiError(bodyStr)}")
            }
            return parseFileItem(JSONObject(bodyStr))
        }
    }

    fun downloadFile(
        accessToken: String,
        fileId: String,
        destinationFile: File,
        expectedModifiedTimeMs: Long
    ) {
        destinationFile.parentFile?.mkdirs()
        val tempFile = File(destinationFile.parentFile, ".${destinationFile.name}.drivesync.tmp")

        val url = "$API_BASE/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "media")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty()
                    throw IOException("下載檔案失敗 (${resp.code}): ${extractApiError(err)}")
                }
                val body = resp.body ?: throw IOException("下載回傳內容為空")
                FileOutputStream(tempFile).use { out ->
                    body.byteStream().copyTo(out, bufferSize = 64 * 1024)
                    out.fd.sync()
                }
            }

            if (destinationFile.exists() && !destinationFile.delete()) {
                // Fallback: copy directly if delete+rename fails
                tempFile.copyTo(destinationFile, overwrite = true)
                tempFile.delete()
            } else if (!tempFile.renameTo(destinationFile)) {
                tempFile.copyTo(destinationFile, overwrite = true)
                tempFile.delete()
            }

            if (expectedModifiedTimeMs > 0L) {
                destinationFile.setLastModified(expectedModifiedTimeMs)
            }
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }

    fun trashFile(accessToken: String, fileId: String) {
        val body = JSONObject().put("trashed", true).toString().toRequestBody(JSON_MEDIA_TYPE)
        val req = Request.Builder()
            .url("$API_BASE/files/$fileId")
            .header("Authorization", "Bearer $accessToken")
            .patch(body)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 404) {
                val err = resp.body?.string().orEmpty()
                throw IOException("移至垃圾桶失敗 (${resp.code}): ${extractApiError(err)}")
            }
        }
    }

    private fun executeJsonGet(accessToken: String, url: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Drive API 錯誤 (${resp.code}): ${extractApiError(bodyStr)}")
            }
            return JSONObject(bodyStr)
        }
    }

    private fun parseFileItem(obj: JSONObject): DriveFileItem {
        val parents = obj.optJSONArray("parents")
        val parentId = if (parents != null && parents.length() > 0) parents.optString(0) else null
        return DriveFileItem(
            id = obj.getString("id"),
            name = obj.optString("name", ""),
            mimeType = obj.optString("mimeType", "application/octet-stream"),
            modifiedTimeMs = parseRfc3339(obj.optString("modifiedTime", "")),
            size = obj.optString("size", "0").toLongOrNull() ?: 0L,
            md5Checksum = obj.optString("md5Checksum").takeIf { it.isNotBlank() },
            parentId = parentId,
            trashed = obj.optBoolean("trashed", false)
        )
    }

    private fun extractApiError(body: String): String {
        return runCatching {
            val errObj = JSONObject(body).optJSONObject("error")
            errObj?.optString("message")?.takeIf { it.isNotBlank() } ?: body.take(200)
        }.getOrDefault(body.take(200))
    }

    companion object {
        private const val API_BASE = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"
        private const val FILE_FIELDS = "id,name,mimeType,modifiedTime,size,md5Checksum,parents,trashed"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun formatRfc3339(epochMillis: Long): String {
            val safeMs = if (epochMillis > 0L) epochMillis else System.currentTimeMillis()
            return DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(safeMs))
        }

        fun parseRfc3339(value: String): Long {
            if (value.isBlank()) return 0L
            return runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
        }

        fun guessMimeType(fileName: String): String {
            return URLConnection.guessContentTypeFromName(fileName) ?: "application/octet-stream"
        }
    }
}
