package com.drivesync.app.drive

import com.drivesync.app.data.DriveAccountInfo
import com.drivesync.app.data.DriveFileItem
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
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
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

data class RemoteTreeSnapshot(
    val files: Map<String, DriveFileItem>,
    val folders: Map<String, DriveFileItem>, // relativePath -> folder item
    val skippedGoogleDocs: List<String>
)

private class RetryableDriveException(
    val code: Int,
    message: String
) : IOException(message)

class GoogleDriveClient {

    private val client = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 16
            }
        )
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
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
        val files = ConcurrentHashMap<String, DriveFileItem>()
        val folders = ConcurrentHashMap<String, DriveFileItem>()
        val skippedDocs = Collections.synchronizedList(mutableListOf<String>())
        val executor = Executors.newFixedThreadPool(LIST_CONCURRENCY)
        val pending = AtomicInteger(0)
        val firstError = AtomicReference<Throwable?>(null)
        val monitor = Object()

        fun finishOne() {
            if (pending.decrementAndGet() == 0) {
                synchronized(monitor) { monitor.notifyAll() }
            }
        }

        fun submitWalk(parentId: String, prefix: String) {
            if (firstError.get() != null) return
            pending.incrementAndGet()
            executor.execute {
                try {
                    if (firstError.get() != null) return@execute
                    val children = listChildren(accessToken, parentId)
                    for (child in children) {
                        if (ignoreHidden && child.name.startsWith(".")) {
                            continue
                        }
                        val relPath = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                        when {
                            child.isFolder -> {
                                folders[relPath] = child
                                submitWalk(child.id, relPath)
                            }
                            child.isGoogleWorkspaceNative -> {
                                skippedDocs += relPath
                            }
                            else -> {
                                // If duplicate names exist on Drive, prefer the most recently modified
                                files.compute(relPath) { _, existing ->
                                    if (existing == null || child.modifiedTimeMs >= existing.modifiedTimeMs) {
                                        child
                                    } else {
                                        existing
                                    }
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    firstError.compareAndSet(null, t)
                } finally {
                    finishOne()
                }
            }
        }

        try {
            submitWalk(rootFolderId, "")
            synchronized(monitor) {
                while (pending.get() > 0) {
                    monitor.wait()
                }
            }
            firstError.get()?.let { err ->
                if (err is IOException) throw err
                if (err is RuntimeException) throw err
                throw IOException("掃描雲端資料夾失敗: ${err.message}", err)
            }
            return RemoteTreeSnapshot(
                files = HashMap(files),
                folders = HashMap(folders),
                skippedGoogleDocs = ArrayList(skippedDocs)
            )
        } finally {
            executor.shutdownNow()
        }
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
     * Uploads a new file or updates an existing file.
     * Small files (<= 5 MB) use a single-round-trip multipart/related upload;
     * larger files use Google Drive resumable upload streaming directly from disk.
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

        return if (localFile.length() <= MULTIPART_UPLOAD_THRESHOLD_BYTES) {
            uploadFileMultipart(
                accessToken = accessToken,
                localFile = localFile,
                mimeType = mimeType,
                metadata = metadata,
                existingFileId = existingFileId
            )
        } else {
            uploadFileResumable(
                accessToken = accessToken,
                localFile = localFile,
                mimeType = mimeType,
                metadata = metadata,
                existingFileId = existingFileId
            )
        }
    }

    private fun uploadFileMultipart(
        accessToken: String,
        localFile: File,
        mimeType: String,
        metadata: JSONObject,
        existingFileId: String?
    ): DriveFileItem {
        val urlBuilder = if (existingFileId == null) {
            "$UPLOAD_BASE/files".toHttpUrl().newBuilder()
        } else {
            "$UPLOAD_BASE/files/$existingFileId".toHttpUrl().newBuilder()
        }
        val url = urlBuilder
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()

        val multipartBody = buildMultipartUploadBody(
            metadataJson = metadata.toString(),
            localFile = localFile,
            mimeType = mimeType
        )

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
        val req = if (existingFileId == null) {
            reqBuilder.post(multipartBody).build()
        } else {
            reqBuilder.patch(multipartBody).build()
        }

        return executeWithRetry("上傳檔案") {
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throwApiError("上傳檔案失敗", resp.code, bodyStr)
                }
                parseFileItem(JSONObject(bodyStr))
            }
        }
    }

    private fun uploadFileResumable(
        accessToken: String,
        localFile: File,
        mimeType: String,
        metadata: JSONObject,
        existingFileId: String?
    ): DriveFileItem {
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

        val uploadSessionUri = executeWithRetry("初始化上傳") {
            client.newCall(initReq).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throwApiError("初始化上傳失敗", resp.code, bodyStr)
                }
                resp.header("Location") ?: throw IOException("Drive API 未回傳上傳位址 (Location)")
            }
        }

        val safeMediaType = mimeType.toMediaTypeOrNull() ?: OCTET_STREAM_MEDIA_TYPE
        val fileBody = object : RequestBody() {
            override fun contentType() = safeMediaType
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

        return executeWithRetry("上傳檔案") {
            client.newCall(uploadReq).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throwApiError("上傳檔案失敗", resp.code, bodyStr)
                }
                parseFileItem(JSONObject(bodyStr))
            }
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
            executeWithRetry("下載檔案") {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val err = resp.body?.string().orEmpty()
                        throwApiError("下載檔案失敗", resp.code, err)
                    }
                    val body = resp.body ?: throw IOException("下載回傳內容為空")
                    FileOutputStream(tempFile).use { out ->
                        body.byteStream().copyTo(out, bufferSize = 64 * 1024)
                    }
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
        return executeWithRetry("Drive API GET") {
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throwApiError("Drive API 錯誤", resp.code, bodyStr)
                }
                JSONObject(bodyStr)
            }
        }
    }

    private fun throwApiError(prefix: String, code: Int, bodyStr: String): Nothing {
        val msg = "$prefix ($code): ${extractApiError(bodyStr)}"
        if (isRetryableResponse(code, bodyStr)) {
            throw RetryableDriveException(code, msg)
        }
        throw IOException(msg)
    }

    private fun isRetryableResponse(code: Int, bodyStr: String): Boolean {
        if (code == 429 || code == 500 || code == 502 || code == 503 || code == 504) {
            return true
        }
        if (code == 403) {
            val lower = bodyStr.lowercase()
            return lower.contains("userratelimitexceeded") || lower.contains("ratelimitexceeded")
        }
        return false
    }

    private fun <T> executeWithRetry(operation: String, block: () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: RetryableDriveException) {
                if (attempt >= MAX_RETRIES) {
                    throw e
                }
                val baseDelayMs = BASE_RETRY_DELAY_MS * (1L shl attempt)
                val jitterMs = Random.nextLong(0L, 300L)
                try {
                    Thread.sleep(baseDelayMs + jitterMs)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("$operation 已中斷", ie)
                }
                attempt++
            }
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
        private const val MULTIPART_UPLOAD_THRESHOLD_BYTES = 5L * 1024L * 1024L
        private const val LIST_CONCURRENCY = 6
        private const val MAX_RETRIES = 4
        private const val BASE_RETRY_DELAY_MS = 500L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
        private val MULTIPART_RELATED_MEDIA_TYPE = "multipart/related".toMediaType()

        internal fun buildMultipartUploadBody(
            metadataJson: String,
            localFile: File,
            mimeType: String
        ): MultipartBody {
            val fileMediaType = mimeType.toMediaTypeOrNull() ?: OCTET_STREAM_MEDIA_TYPE
            return MultipartBody.Builder()
                .setType(MULTIPART_RELATED_MEDIA_TYPE)
                .addPart(metadataJson.toRequestBody(JSON_MEDIA_TYPE))
                .addPart(localFile.asRequestBody(fileMediaType))
                .build()
        }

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
