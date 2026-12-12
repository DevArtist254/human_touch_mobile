package com.purveyor.ops.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.purveyor.ops.jobcard.domain.AssetDataSheetDocument
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DownloadedBackendMedia(
    val bytes: ByteArray,
    val contentType: String,
    val filename: String,
    val resolvedUrl: String,
)

/**
 * Unified Android client for routing all photo uploads and reading all photos & technical
 * data sheets exclusively from the Purveyor backend Docker volumes (`purveyor_media_photos`
 * and `purveyor_media_datasheets`) over authenticated HTTPS requests.
 */
object BackendMediaClient {
    private val LEGACY_ATT_REGEX = Regex("""/attachments/(att-[A-Za-z0-9_-]+)(?:_thumb)?\.[A-Za-z0-9]+$""")

    // Valid minimal 1x1 JPEG used only as fallback when a simulated test URI has no local file bytes
    private val FALLBACK_MINIMAL_JPEG = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00,
        0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0xFF.toByte(), 0xDB.toByte(),
        0x00, 0x43, 0x00, 0x08, 0x06, 0x06, 0x07, 0x06, 0x05, 0x08,
        0x07, 0x07, 0x07, 0x09, 0x09, 0x08, 0x0A, 0x0C, 0x14, 0x0D,
        0x0C, 0x0B, 0x0B, 0x0C, 0x19, 0x12, 0x13, 0x0F, 0x14, 0x1D,
        0x1A, 0x1F, 0x1E, 0x1D, 0x1A, 0x1C, 0x1C, 0x20, 0x24, 0x2E,
        0x27, 0x20, 0x22, 0x2C, 0x23, 0x1C, 0x1C, 0x28, 0x37, 0x29,
        0x2C, 0x30, 0x31, 0x34, 0x34, 0x34, 0x1F, 0x27, 0x39, 0x3D,
        0x38, 0x32, 0x3C, 0x2E, 0x33, 0x34, 0x32, 0xFF.toByte(), 0xC0.toByte(),
        0x00, 0x0B, 0x08, 0x00, 0x01, 0x00, 0x01, 0x01, 0x01, 0x11, 0x00,
        0xFF.toByte(), 0xC4.toByte(), 0x00, 0x1F, 0x00, 0x00, 0x01, 0x05,
        0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
        0x09, 0x0A, 0x0B, 0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01,
        0x01, 0x00, 0x00, 0x3F, 0x00, 0x7F, 0xFF.toByte(), 0xD9.toByte(),
    )

    fun resolveBackendUrl(
        rawUrl: String?,
        baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    ): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isBlank() || trimmed == "null") return null
        val cleanBase = baseUrl.trimEnd('/')
        if (trimmed.startsWith("/")) {
            return "$cleanBase$trimmed"
        }
        if (trimmed.contains("media.purveyor.ops")) {
            val match = LEGACY_ATT_REGEX.find(trimmed)
            if (match != null) {
                val attId = match.groupValues[1]
                return "$cleanBase/api/ops/chat/attachments/$attId/content"
            }
        }
        return trimmed
    }

    fun resolveAttachmentContentUrl(
        attachmentId: String,
        remoteUrl: String?,
        baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    ): String {
        val resolved = resolveBackendUrl(remoteUrl, baseUrl)
        if (!resolved.isNullOrBlank() && (resolved.startsWith("http://") || resolved.startsWith("https://"))) {
            return resolved
        }
        return "${baseUrl.trimEnd('/')}/api/ops/chat/attachments/$attachmentId/content"
    }

    fun detectImageExtensionAndMime(bytes: ByteArray): Pair<String, String>? {
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "jpg" to "image/jpeg"
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) {
            return "png" to "image/png"
        }
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "webp" to "image/webp"
        }
        return null
    }

    /**
     * Reads real image bytes from a local path, `file://` URI, or `content://` URI.
     * Falls back to a valid minimal JPEG only if no readable image file exists (e.g., simulated test capture).
     */
    fun readImageBytes(
        uriOrPath: String?,
        context: Context? = null,
    ): Triple<ByteArray, String, String> {
        val raw = uriOrPath?.trim().orEmpty()
        var loaded: ByteArray? = null
        if (raw.isNotBlank()) {
            if (raw.startsWith("content://") && context != null) {
                loaded = runCatching {
                    context.contentResolver.openInputStream(Uri.parse(raw))?.use { it.readBytes() }
                }.getOrNull()
            } else {
                val path = raw.removePrefix("file://")
                val file = File(path)
                if (file.isFile && file.canRead() && file.length() > 0L) {
                    loaded = runCatching { file.readBytes() }.getOrNull()
                }
            }
        }
        val detected = loaded?.let { detectImageExtensionAndMime(it) }
        return if (loaded != null && detected != null) {
            Triple(loaded, detected.first, detected.second)
        } else {
            Triple(FALLBACK_MINIMAL_JPEG, "jpg", "image/jpeg")
        }
    }

    fun hasReadableLocalPhoto(
        uriOrPath: String?,
        context: Context? = null,
    ): Boolean {
        val raw = uriOrPath?.trim().orEmpty()
        if (raw.isBlank()) return false
        if (raw.startsWith("content://")) {
            if (context == null) return false
            return runCatching {
                context.contentResolver.openInputStream(Uri.parse(raw))?.use { it.read() != -1 } ?: false
            }.getOrDefault(false)
        }
        val file = File(raw.removePrefix("file://"))
        return file.isFile && file.canRead() && file.length() > 0L
    }

    fun uploadStandalonePhoto(
        baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
        assetId: String,
        category: String = "meter_capture",
        photoUri: String?,
        accessToken: String?,
        deviceId: String?,
        context: Context? = null,
        client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
    ): String? {
        if (photoUri.isNullOrBlank()) return null
        if (photoUri.startsWith("http://") || photoUri.startsWith("https://") || photoUri.startsWith("/api/ops/")) {
            return resolveBackendUrl(photoUri, baseUrl)
        }
        // Only upload when an actual photo file/stream exists on the device
        if (!hasReadableLocalPhoto(photoUri, context)) {
            return null
        }
        val (bytes, ext, mime) = readImageBytes(photoUri, context)
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("asset_id", assetId)
            .addFormDataPart("category", category)
            .addFormDataPart("file", "${category}_${System.currentTimeMillis()}.$ext", bytes.toRequestBody(mime.toMediaType()))
            .build()

        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/photos")
            .post(multipart)
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }

        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val json = JSONObject(resp.body?.string().orEmpty())
                resolveBackendUrl(
                    json.optString("content_url").takeIf { it.isNotBlank() }
                        ?: json.optString("content_path").takeIf { it.isNotBlank() },
                    baseUrl,
                )
            }
        }.getOrNull()
    }

    fun fetchBinaryMedia(
        rawUrl: String,
        accessToken: String?,
        deviceId: String?,
        baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
        client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
    ): DownloadedBackendMedia? {
        val url = resolveBackendUrl(rawUrl, baseUrl) ?: return null
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }

        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.isEmpty()) return@use null
                val contentType = resp.header("Content-Type") ?: "application/octet-stream"
                val disposition = resp.header("Content-Disposition").orEmpty()
                val nameMatch = Regex("""filename="?([^";]+)"?""").find(disposition)
                val filename = nameMatch?.groupValues?.get(1) ?: url.substringAfterLast('/').ifBlank { "document" }
                DownloadedBackendMedia(
                    bytes = bytes,
                    contentType = contentType,
                    filename = filename,
                    resolvedUrl = url,
                )
            }
        }.getOrNull()
    }

    fun fetchAssetDatasheets(
        assetId: String,
        accessToken: String?,
        deviceId: String?,
        baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
        client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
    ): List<AssetDataSheetDocument> {
        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/assets/$assetId/datasheets")
            .get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("datasheets") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val dsId = o.optString("datasheet_id")
                        if (dsId.isBlank()) continue
                        val url = resolveBackendUrl(
                            o.optString("content_url").takeIf { it.isNotBlank() }
                                ?: o.optString("content_path").takeIf { it.isNotBlank() }
                                ?: "/api/ops/datasheets/$dsId/content",
                            baseUrl,
                        ).orEmpty()
                        add(
                            AssetDataSheetDocument(
                                datasheetId = dsId,
                                title = o.optString("title", o.optString("filename", dsId)),
                                filename = o.optString("filename", "$dsId.pdf"),
                                contentType = o.optString("content_type", "application/pdf"),
                                fileSizeBytes = o.optInt("file_size_bytes", 0),
                                contentUrl = url,
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Renders an image or the first pages of a PDF downloaded from the backend Docker volume
     * into [Bitmap]s for in-app viewing without requiring external file providers.
     */
    fun decodeMediaPreviewBitmaps(
        context: Context,
        media: DownloadedBackendMedia,
        maxPdfPages: Int = 3,
    ): List<Bitmap> {
        if (media.contentType.startsWith("image/", ignoreCase = true) ||
            detectImageExtensionAndMime(media.bytes) != null
        ) {
            val bmp = BitmapFactory.decodeByteArray(media.bytes, 0, media.bytes.size)
            return if (bmp != null) listOf(bmp) else emptyList()
        }
        if (media.contentType.contains("pdf", ignoreCase = true) ||
            media.filename.endsWith(".pdf", ignoreCase = true)
        ) {
            return runCatching {
                val cacheDir = File(context.cacheDir, "datasheets").apply { mkdirs() }
                val pdfFile = File(cacheDir, media.filename.replace(Regex("[^A-Za-z0-9._-]"), "_"))
                pdfFile.writeBytes(media.bytes)
                val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                pfd.use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        val count = minOf(renderer.pageCount, maxPdfPages)
                        buildList {
                            for (pageIndex in 0 until count) {
                                renderer.openPage(pageIndex).use { page ->
                                    val width = (page.width * 2).coerceIn(300, 1400)
                                    val height = (page.height * 2).coerceIn(300, 2000)
                                    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                    bmp.eraseColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    add(bmp)
                                }
                            }
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
        return emptyList()
    }
}
