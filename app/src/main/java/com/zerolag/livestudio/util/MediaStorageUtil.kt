package com.zerolag.livestudio.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

object MediaStorageUtil {

    private const val TAG = "MediaStorageUtil"

    fun getFileSize(context: Context, uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex != -1 && cursor.moveToFirst()) {
                    cursor.getLong(sizeIndex)
                } else -1L
            } ?: -1L
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query file size for uri: $uri, error: ${e.message}")
            -1L
        }
    }

    suspend fun saveImageToAppStorage(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val mediaDir = File(context.filesDir, "media").apply {
            if (!exists()) mkdirs()
        }
        val mimeType = context.contentResolver.getType(uri)?.lowercase() ?: ""
        val ext = when {
            mimeType.contains("gif") -> "gif"
            mimeType.contains("jpeg") || mimeType.contains("jpg") -> "jpg"
            mimeType.contains("webp") -> "webp"
            mimeType.contains("png") -> "png"
            else -> "png"
        }
        val targetFile = File(mediaDir, "${UUID.randomUUID()}.$ext")
        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                FileOutputStream(targetFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            } ?: throw IOException("Could not open input stream from uri: $uri")
        } catch (e: Exception) {
            if (targetFile.exists()) targetFile.delete()
            throw e
        }

        targetFile.absolutePath
    }

    suspend fun saveVideoToAppStorage(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val mediaDir = File(context.filesDir, "media").apply {
            if (!exists()) mkdirs()
        }

        val fileSize = getFileSize(context, uri)
        if (fileSize > 500L * 1024L * 1024L) {
            Log.w(TAG, "Large video file selected: ${fileSize / (1024 * 1024)}MB. Copying to app storage...")
        }

        val mimeType = context.contentResolver.getType(uri)?.lowercase() ?: ""
        val ext = when {
            mimeType.contains("mkv") -> "mkv"
            mimeType.contains("webm") -> "webm"
            else -> "mp4"
        }
        val targetFile = File(mediaDir, "${UUID.randomUUID()}.$ext")
        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                FileOutputStream(targetFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            } ?: throw IOException("Could not open video input stream from uri: $uri")
        } catch (e: Exception) {
            if (targetFile.exists()) targetFile.delete()
            Log.e(TAG, "Error saving video to app storage: ${e.message}")
            throw e
        }

        targetFile.absolutePath
    }

    suspend fun saveGifToAppStorage(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val mediaDir = File(context.filesDir, "media").apply {
            if (!exists()) mkdirs()
        }

        val fileSize = getFileSize(context, uri)
        if (fileSize > 50L * 1024L * 1024L) {
            Log.w(TAG, "Large GIF file selected: ${fileSize / (1024 * 1024)}MB. Copying to app storage...")
        }

        // Always use .gif extension so decoders identify it properly
        val targetFile = File(mediaDir, "${UUID.randomUUID()}.gif")
        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                FileOutputStream(targetFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            } ?: throw IOException("Could not open GIF input stream from uri: $uri")
        } catch (e: Exception) {
            if (targetFile.exists()) targetFile.delete()
            Log.e(TAG, "Error saving GIF to app storage: ${e.message}")
            throw e
        }

        targetFile.absolutePath
    }

    suspend fun savePauseScreenMediaToAppStorage(
        context: Context,
        uri: Uri,
        previousPath: String? = null
    ): String = withContext(Dispatchers.IO) {
        val savedPath = saveImageToAppStorage(context, uri)
        if (!previousPath.isNullOrBlank() && previousPath != savedPath) {
            deleteMediaFile(context, previousPath)
        }
        savedPath
    }

    fun isGifMedia(pathOrUri: String): Boolean {
        if (pathOrUri.isBlank()) return false
        if (pathOrUri.lowercase().endsWith(".gif")) return true
        return try {
            val file = File(pathOrUri)
            if (!file.exists() || !file.canRead()) return false
            val header = ByteArray(6)
            file.inputStream().use { input ->
                val read = input.read(header)
                if (read >= 6) {
                    val sig = String(header, Charsets.US_ASCII)
                    sig == "GIF87a" || sig == "GIF89a"
                } else false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteMediaFile(context: Context, pathOrUri: String) {
        if (pathOrUri.isEmpty()) return
        try {
            val file = File(pathOrUri)
            val mediaDir = File(context.filesDir, "media")
            if (file.exists() && file.canonicalPath.startsWith(mediaDir.canonicalPath)) {
                file.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error deleting media file $pathOrUri: ${e.message}")
        }
    }

    fun getSourceMediaUri(sourceType: com.zerolag.livestudio.data.models.SourceType, configJson: String): String {
        return try {
            val json = org.json.JSONObject(configJson)
            when (sourceType) {
                com.zerolag.livestudio.data.models.SourceType.IMAGE -> json.optString("imageUri", "")
                com.zerolag.livestudio.data.models.SourceType.VIDEO -> json.optString("videoUri", "")
                com.zerolag.livestudio.data.models.SourceType.GIF -> {
                    json.optString("gifUri").takeIf { it.isNotEmpty() } ?: json.optString("imageUri", "")
                }
                else -> ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun getSourceMediaFileName(configJson: String): String {
        return try {
            org.json.JSONObject(configJson).optString("mediaFileName", "")
        } catch (_: Exception) {
            ""
        }
    }

    fun isSourceMediaMissing(source: com.zerolag.livestudio.data.models.SourceEntity): Boolean {
        if (source.sourceType != com.zerolag.livestudio.data.models.SourceType.IMAGE &&
            source.sourceType != com.zerolag.livestudio.data.models.SourceType.VIDEO &&
            source.sourceType != com.zerolag.livestudio.data.models.SourceType.GIF
        ) {
            return false
        }
        val raw = getSourceMediaUri(source.sourceType, source.configJson).trim()
        if (raw.isEmpty()) return true
        return try {
            val parsed = Uri.parse(raw)
            val scheme = parsed.scheme
            if (scheme.isNullOrEmpty() || scheme == "file") {
                val path = parsed.path ?: raw
                val file = File(path)
                !file.exists() || !file.canRead() || file.length() <= 0L
            } else {
                false
            }
        } catch (_: Exception) {
            true
        }
    }
}
