package com.purveyor.ops.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.purveyor.ops.jobcard.domain.AssetDataSheetDocument
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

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
    private val bitmapCacheLock = Any()
    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean = size > 40
    }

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

    fun isVideoFileOrUrl(
        uriOrPath: String?,
        mediaType: String? = null,
        attachmentId: String? = null,
    ): Boolean {
        if (!mediaType.isNullOrBlank() && mediaType.trim().startsWith("video/", ignoreCase = true)) {
            return true
        }
        if (!attachmentId.isNullOrBlank() && attachmentId.trim().startsWith("wd-video-", ignoreCase = true)) {
            return true
        }
        val clean = uriOrPath?.trim()?.substringBefore('?')?.lowercase().orEmpty()
        return clean.endsWith(".mp4") ||
            clean.endsWith(".mov") ||
            clean.endsWith(".webm") ||
            clean.endsWith(".3gp") ||
            clean.endsWith(".m4v")
    }

    fun detectMediaExtensionAndMime(bytes: ByteArray): Pair<String, String>? {
        detectImageExtensionAndMime(bytes)?.let { return it }
        // ISO Base Media File Format (MP4 / MOV / 3GP): 'ftyp' box at bytes 4..8
        if (bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        ) {
            return "mp4" to "video/mp4"
        }
        // EBML / WebM video container
        if (bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()
        ) {
            return "webm" to "video/webm"
        }
        return null
    }

    /**
     * Reads real photo or video bytes from a local path, `file://` URI, or `content://` URI.
     * Returns `null` if no readable recognized image or video file exists.
     */
    fun readMediaBytes(
        uriOrPath: String?,
        context: Context? = null,
    ): Triple<ByteArray, String, String>? {
        val raw = uriOrPath?.trim().orEmpty()
        if (raw.isBlank()) return null
        val loaded: ByteArray? = if (raw.startsWith("content://") && context != null) {
            runCatching {
                context.contentResolver.openInputStream(Uri.parse(raw))?.use { it.readBytes() }
            }.getOrNull()
        } else {
            val path = raw.removePrefix("file://")
            val file = File(path)
            if (file.isFile && file.canRead() && file.length() > 0L) {
                runCatching { file.readBytes() }.getOrNull()
            } else {
                null
            }
        }
        val detected = loaded?.let { detectMediaExtensionAndMime(it) } ?: return null
        return Triple(loaded, detected.first, detected.second)
    }

    /**
     * Reads real image bytes from a local path, `file://` URI, or `content://` URI.
     * Falls back to a valid minimal JPEG only if no readable image file exists (e.g., simulated test capture).
     */
    fun readImageBytes(
        uriOrPath: String?,
        context: Context? = null,
    ): Triple<ByteArray, String, String> {
        val media = readMediaBytes(uriOrPath, context)
        if (media != null && media.third.startsWith("image/", ignoreCase = true)) {
            return media
        }
        return Triple(FALLBACK_MINIMAL_JPEG, "jpg", "image/jpeg")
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

    fun decodeSampledBitmap(
        bytes: ByteArray,
        maxDimension: Int = 1600,
    ): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        var sampleSize = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sampleSize > maxDimension) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /**
     * Loads a photo [Bitmap] for inline chat cards, gallery thumbnails, or the full-screen zoom viewer.
     * Prefers the backend Docker volume when a remote URL or `att-...` attachment ID exists,
     * and falls back cleanly to a readable local file or `content://` URI when queued offline.
     */
    fun loadPhotoBitmap(
        remoteUrl: String?,
        attachmentId: String? = null,
        localUri: String? = null,
        compressedUri: String? = null,
        accessToken: String? = null,
        deviceId: String? = null,
        context: Context? = null,
        baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
        maxDimension: Int = 1400,
    ): Pair<Bitmap?, String> {
        val candidateRemote = resolveBackendUrl(remoteUrl, baseUrl)
            ?: attachmentId
                ?.trim()
                ?.takeIf { it.startsWith("att-") }
                ?.let { resolveAttachmentContentUrl(it, null, baseUrl) }

        val cacheKey = candidateRemote
            ?: compressedUri?.takeIf { it.isNotBlank() }
            ?: localUri?.takeIf { it.isNotBlank() }

        if (!cacheKey.isNullOrBlank()) {
            synchronized(bitmapCacheLock) { bitmapCache[cacheKey] }?.let { cached ->
                val label = if (candidateRemote != null) {
                    "Backend Docker Volume ($candidateRemote)"
                } else {
                    "Local Cache (${cacheKey.substringAfterLast('/')})"
                }
                return cached to label
            }
        }

        if (!candidateRemote.isNullOrBlank() &&
            (candidateRemote.startsWith("http://") || candidateRemote.startsWith("https://"))
        ) {
            val downloaded = fetchBinaryMedia(
                rawUrl = candidateRemote,
                accessToken = accessToken,
                deviceId = deviceId,
                baseUrl = baseUrl,
            )
            if (downloaded != null) {
                val isVideoBinary = downloaded.contentType.startsWith("video/", ignoreCase = true) ||
                    detectMediaExtensionAndMime(downloaded.bytes)?.second?.startsWith("video/") == true
                val bmp = if (isVideoBinary && context != null) {
                    val cachedVideo = saveVideoBytesToCache(context, candidateRemote, downloaded.bytes)
                    cachedVideo?.let { extractVideoThumbnailBitmap(it.absolutePath, maxDimension = maxDimension) }
                } else {
                    decodeSampledBitmap(downloaded.bytes, maxDimension = maxDimension)
                }
                if (bmp != null) {
                    synchronized(bitmapCacheLock) { bitmapCache[candidateRemote] = bmp }
                    return bmp to "Backend Docker Volume (${downloaded.resolvedUrl})"
                }
            }
        }

        val readableLocal = listOfNotNull(compressedUri, localUri)
            .firstOrNull { hasReadableLocalPhoto(it, context) }
        if (!readableLocal.isNullOrBlank()) {
            if (isVideoFileOrUrl(readableLocal, attachmentId = attachmentId)) {
                val path = readableLocal.removePrefix("file://")
                val videoThumb = extractVideoThumbnailBitmap(path, maxDimension = maxDimension)
                if (videoThumb != null) {
                    synchronized(bitmapCacheLock) { bitmapCache[readableLocal] = videoThumb }
                    return videoThumb to "Local Video (${readableLocal.substringAfterLast('/')})"
                }
            } else {
                val (localBytes, _, _) = readImageBytes(readableLocal, context)
                val bmp = decodeSampledBitmap(localBytes, maxDimension = maxDimension)
                if (bmp != null && localBytes.size > FALLBACK_MINIMAL_JPEG.size) {
                    synchronized(bitmapCacheLock) { bitmapCache[readableLocal] = bmp }
                    return bmp to "Local Cache (${readableLocal.substringAfterLast('/')})"
                }
            }
        }

        return null to (candidateRemote ?: localUri ?: compressedUri ?: "No binary stored")
    }

    fun photoCacheDir(context: Context): File =
        File(context.cacheDir, "purveyor_photos").apply { mkdirs() }

    fun videoCacheDir(context: Context): File =
        File(context.cacheDir, "purveyor_videos").apply { mkdirs() }

    /**
     * Creates a persistent cache MP4 file for CameraX 30-second Work Done video recording.
     */
    fun createVideoCaptureFile(
        context: Context,
        assetId: String,
    ): File {
        val safeAsset = assetId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "asset" }
        return File(
            videoCacheDir(context),
            "vid_${safeAsset}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(4)}.mp4",
        )
    }

    private fun saveVideoBytesToCache(
        context: Context,
        cacheKey: String,
        bytes: ByteArray,
    ): File? = runCatching {
        val safeName = "remote_${cacheKey.hashCode().toUInt().toString(16)}.mp4"
        val target = File(videoCacheDir(context), safeName)
        if (!target.exists() || target.length().toInt() != bytes.size) {
            target.writeBytes(bytes)
        }
        target
    }.getOrNull()

    /**
     * Extracts a thumbnail frame from a local video file using [MediaMetadataRetriever].
     */
    fun extractVideoThumbnailBitmap(
        path: String,
        maxDimension: Int = 1000,
    ): Bitmap? {
        val cleanPath = path.removePrefix("file://")
        val file = File(cleanPath)
        if (!file.isFile || !file.canRead() || file.length() == 0L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(cleanPath)
            val raw = retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
                ?: return null
            val longest = maxOf(raw.width, raw.height)
            if (longest > maxDimension && longest > 0) {
                val scale = maxDimension.toFloat() / longest.toFloat()
                Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).toInt().coerceAtLeast(1),
                    (raw.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                raw
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Resolves a locally playable video [File] for in-app playback — preferring a local file on disk
     * or downloading and caching the MP4 from the authenticated Purveyor backend volume.
     */
    fun resolvePlayableVideoFile(
        remoteUrl: String?,
        attachmentId: String? = null,
        localUri: String? = null,
        compressedUri: String? = null,
        accessToken: String? = null,
        deviceId: String? = null,
        context: Context,
        baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    ): File? {
        val localCandidate = listOfNotNull(compressedUri, localUri)
            .map { it.removePrefix("file://") }
            .map { File(it) }
            .firstOrNull { it.isFile && it.canRead() && it.length() > 0L }
        if (localCandidate != null) return localCandidate

        val candidateRemote = resolveBackendUrl(remoteUrl, baseUrl)
            ?: attachmentId
                ?.trim()
                ?.takeIf { it.startsWith("att-") }
                ?.let { resolveAttachmentContentUrl(it, null, baseUrl) }
            ?: return null

        if (!candidateRemote.startsWith("http://") && !candidateRemote.startsWith("https://")) {
            return null
        }

        val safeName = "remote_${candidateRemote.hashCode().toUInt().toString(16)}.mp4"
        val existingCached = File(videoCacheDir(context), safeName)
        if (existingCached.isFile && existingCached.length() > 0L) {
            return existingCached
        }

        val downloaded = fetchBinaryMedia(
            rawUrl = candidateRemote,
            accessToken = accessToken,
            deviceId = deviceId,
            baseUrl = baseUrl,
        ) ?: return null
        return saveVideoBytesToCache(context, candidateRemote, downloaded.bytes)
    }

    /**
     * Creates a persistent cache file + FileProvider [Uri] suitable for `ActivityResultContracts.TakePicture`.
     */
    fun createCameraCaptureTarget(
        context: Context,
        assetId: String,
    ): Pair<File, Uri> {
        val safeAsset = assetId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "asset" }
        val file = File(
            photoCacheDir(context),
            "cam_${safeAsset}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(4)}.jpg",
        )
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        return file to uri
    }

    /**
     * Downscales, EXIF-orients, and JPEG-compresses a captured or picked image file in place
     * so WorkManager uploads stay lightweight on field mobile networks.
     */
    fun compressImageFileInPlace(
        file: File,
        maxDimension: Int = 1600,
        jpegQuality: Int = 85,
    ): String {
        if (!file.isFile || file.length() == 0L) return file.absolutePath
        return runCatching {
            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val rawBytes = file.readBytes()
            val decoded = decodeSampledBitmap(rawBytes, maxDimension = maxDimension) ?: return file.absolutePath
            val rotationDegrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            val finalBitmap = if (rotationDegrees != 0f) {
                val matrix = Matrix().apply { postRotate(rotationDegrees) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } else {
                decoded
            }
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmpFile).use { out ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
            }
            if (tmpFile.isFile && tmpFile.length() > 0L) {
                if (file.exists()) file.delete()
                tmpFile.renameTo(file)
            }
            file.absolutePath
        }.getOrDefault(file.absolutePath)
    }

    /**
     * Copies a gallery-picked `content://` image URI into Purveyor's persistent cache directory,
     * compresses it, and returns its local file path (surviving WorkManager retries & process restarts).
     */
    fun copyAndCompressGalleryUri(
        context: Context,
        sourceUri: Uri,
        assetId: String,
        maxDimension: Int = 1600,
        jpegQuality: Int = 85,
    ): String? {
        val safeAsset = assetId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "asset" }
        val destFile = File(
            photoCacheDir(context),
            "gal_${safeAsset}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(4)}.jpg",
        )
        val copied = runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
                destFile.length() > 0L
            } ?: false
        }.getOrDefault(false)
        if (!copied) {
            destFile.delete()
            return null
        }
        return compressImageFileInPlace(destFile, maxDimension = maxDimension, jpegQuality = jpegQuality)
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
        // Only upload when an actual photo or video file/stream exists on the device
        if (!hasReadableLocalPhoto(photoUri, context)) {
            return null
        }
        val (bytes, ext, mime) = readMediaBytes(photoUri, context) ?: readImageBytes(photoUri, context)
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
            val bmp = decodeSampledBitmap(media.bytes)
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
