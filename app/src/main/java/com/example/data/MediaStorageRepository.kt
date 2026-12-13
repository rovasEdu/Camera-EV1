package com.example.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.example.model.CapturedMediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MediaStorageRepository(private val context: Context) {

    private val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    fun createTimestampTag(): String = fileDateFormat.format(Date())

    fun getAppCaptureDirectory(): File {
        val dir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DCIM) ?: context.filesDir,
            "PhotonLeitz"
        )
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getFreeStorageGb(): Float {
        return runCatching {
            val dir = getAppCaptureDirectory()
            val stat = StatFs(dir.absolutePath)
            val bytes = stat.availableBytes
            bytes / (1024f * 1024f * 1024f)
        }.getOrDefault(0f)
    }

    fun createDngOutputTarget(fileName: String): Pair<Uri, OutputStream>? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/PhotonLeitz")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    val stream = context.contentResolver.openOutputStream(uri)
                    if (stream != null) return uri to stream
                }
            }
            val file = File(getAppCaptureDirectory(), fileName)
            Uri.fromFile(file) to FileOutputStream(file)
        }.getOrNull()
    }

    fun finalizeMediaStoreItem(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content") {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, values, null, null)
            }
        }
    }

    fun createVideoFile(fileName: String): File {
        return File(getAppCaptureDirectory(), fileName)
    }

    fun publishVideoToMediaStore(sourceFile: File, displayName: String, mimeType: String = "video/mp4"): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sourceFile.exists()) {
            val published = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/PhotonLeitz")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { input -> input.copyTo(out) }
                    }
                    finalizeMediaStoreItem(uri)
                    uri
                } else null
            }.getOrNull()
            if (published != null) return published
        }
        return Uri.fromFile(sourceFile)
    }

    fun publishJpegToMediaStore(sourceFile: File, displayName: String): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sourceFile.exists()) {
            val published = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/PhotonLeitz")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { input -> input.copyTo(out) }
                    }
                    finalizeMediaStoreItem(uri)
                    uri
                } else null
            }.getOrNull()
            if (published != null) return published
        }
        return Uri.fromFile(sourceFile)
    }

    fun publishJxlToMediaStore(sourceFile: File, displayName: String): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sourceFile.exists()) {
            val published = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jxl")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/PhotonLeitz")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { input -> input.copyTo(out) }
                    }
                    finalizeMediaStoreItem(uri)
                    uri
                } else null
            }.getOrNull()
            if (published != null) return published
        }
        return Uri.fromFile(sourceFile)
    }

    fun createRawVideoFile(fileName: String): File {
        return File(getAppCaptureDirectory(), fileName)
    }

    fun createDngSequenceDirectory(sessionName: String): File {
        val dir = File(getAppCaptureDirectory(), sessionName)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private val metadataLock = Any()

    private data class CaptureMetaRecord(
        val colorBitDepthPerChannel: Int,
        val hasDcg: Boolean,
        val hasLofic: Boolean,
        val lensName: String? = null,
        val resolution: String? = null
    )

    private fun getMetadataIndexFile(): File = File(getAppCaptureDirectory(), "capture_metadata_index.json")

    fun recordCaptureMetadata(
        fileName: String,
        colorBitDepthPerChannel: Int,
        hasDcg: Boolean,
        hasLofic: Boolean,
        lensName: String? = null,
        resolution: String? = null
    ) {
        synchronized(metadataLock) {
            runCatching {
                val idxFile = getMetadataIndexFile()
                val root = if (idxFile.exists()) {
                    runCatching { org.json.JSONObject(idxFile.readText()) }.getOrElse { org.json.JSONObject() }
                } else {
                    org.json.JSONObject()
                }
                val entry = org.json.JSONObject().apply {
                    put("bits", colorBitDepthPerChannel.coerceIn(8, 16))
                    put("dcg", hasDcg)
                    put("lofic", hasLofic)
                    if (!lensName.isNullOrBlank()) put("lens", lensName)
                    if (!resolution.isNullOrBlank()) put("res", resolution)
                }
                root.put(fileName.trimEnd('/'), entry)
                idxFile.writeText(root.toString())
            }
        }
    }

    private fun removeCaptureMetadata(fileName: String) {
        synchronized(metadataLock) {
            runCatching {
                val idxFile = getMetadataIndexFile()
                if (!idxFile.exists()) return
                val root = org.json.JSONObject(idxFile.readText())
                val key = fileName.substringBefore(" (").trimEnd('/')
                if (root.has(key)) {
                    root.remove(key)
                    idxFile.writeText(root.toString())
                }
            }
        }
    }

    private fun loadMetadataIndex(): Map<String, CaptureMetaRecord> {
        synchronized(metadataLock) {
            return runCatching {
                val idxFile = getMetadataIndexFile()
                if (!idxFile.exists()) return emptyMap()
                val root = org.json.JSONObject(idxFile.readText())
                val out = HashMap<String, CaptureMetaRecord>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = root.optJSONObject(key) ?: continue
                    out[key] = CaptureMetaRecord(
                        colorBitDepthPerChannel = obj.optInt("bits", 8).coerceIn(8, 16),
                        hasDcg = obj.optBoolean("dcg", false),
                        hasLofic = obj.optBoolean("lofic", false),
                        lensName = obj.optString("lens", "").takeIf { it.isNotBlank() },
                        resolution = obj.optString("res", "").takeIf { it.isNotBlank() }
                    )
                }
                out
            }.getOrDefault(emptyMap())
        }
    }

    suspend fun loadRecentCaptures(): List<CapturedMediaItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<CapturedMediaItem>()
        val metaIndex = loadMetadataIndex()
        val localDir = getAppCaptureDirectory()
        localDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                val ext = file.extension.lowercase(Locale.US)
                if (ext in listOf("dng", "jpg", "jpeg", "jxl", "mp4", "mov", "mcraw")) {
                    val upper = file.name.uppercase(Locale.US)
                    val isVideo = ext in listOf("mp4", "mov", "mcraw")
                    val badge = when (ext) {
                        "dng" -> when {
                            upper.contains("_LOSSLESS_") -> "DNG LOSSLESS"
                            upper.contains("_OPT_") -> "DNG OTIMIZ."
                            else -> "RAW DNG"
                        }
                        "jxl" -> "JXL 4:4:4"
                        "mcraw" -> "MCRAW"
                        "mp4", "mov" -> when {
                            upper.contains("HDR10PLUS") -> "HDR10+ 10b"
                            upper.contains("DOLBY84") -> "DOLBY 8.4"
                            upper.contains("HLG10") -> "HLG 10b"
                            upper.contains("LEITZHDR") -> "LEITZ HDR"
                            upper.contains("8K") -> "8K30 LOG"
                            upper.contains("239") -> "2.39:1 LOG"
                            upper.contains("OG") -> "OPEN GATE"
                            else -> "LOG MP4"
                        }
                        else -> when {
                            upper.contains("RELIGHT3D") -> "RELIGHT 3D"
                            upper.contains("MOTLUZ") -> "MOTION+LUZ"
                            upper.contains("NIGHTHDR") -> "NIGHT HDR"
                            upper.contains("HDRZSL") -> "HDR-ZSL"
                            upper.contains("FILMIC") -> "LEITZ FILMIC"
                            upper.contains("UHDR") -> "UltraHDR"
                            upper.contains("DOLBY") -> "DOLBY 8.4"
                            upper.contains("ASTRO") -> "ASTRO 4:4:4"
                            upper.contains("PANO360") -> "PANO 360°"
                            upper.contains("PANO") -> "PANORAMA"
                            upper.contains("STARTR") -> "ESTRELAS"
                            upper.contains("LIGHTP") -> "LIGHT P."
                            upper.contains("TRAILS") -> "URBANO"
                            upper.contains("ND_") -> "ND ÁGUA"
                            upper.contains("NOITE") -> "NOITE 4:4:4"
                            upper.contains("HDR") -> "HDR 4:4:4"
                            upper.contains("MFNR") -> "MFNR 4:4:4"
                            else -> "JPEG 4:4:4"
                        }
                    }
                    val mime = when (ext) {
                        "dng" -> "image/x-adobe-dng"
                        "jxl" -> "image/jxl"
                        "mcraw" -> "application/octet-stream"
                        "mp4" -> "video/mp4"
                        "mov" -> "video/quicktime"
                        else -> "image/jpeg"
                    }
                    val savedMeta = metaIndex[file.name]
                    val (bitsPerCh, hasDcg, hasLofic) = if (savedMeta != null) {
                        Triple(savedMeta.colorBitDepthPerChannel, savedMeta.hasDcg, savedMeta.hasLofic)
                    } else {
                        inferColorAndDcgLofic(file.name, ext)
                    }
                    items += CapturedMediaItem(
                        id = file.absolutePath,
                        displayName = file.name,
                        uri = Uri.fromFile(file),
                        mimeType = mime,
                        sizeBytes = file.length(),
                        timestampMs = file.lastModified(),
                        formatBadge = badge,
                        lensName = savedMeta?.lensName ?: inferLensFromFileName(file.name),
                        resolution = savedMeta?.resolution ?: inferResolutionFromFileName(file.name),
                        colorBitDepthPerChannel = bitsPerCh,
                        hasDcg = hasDcg,
                        hasLofic = hasLofic,
                        isVideo = isVideo
                    )
                }
            } else if (file.isDirectory && file.name.startsWith("RAWSEQ_")) {
                val dngCount = file.listFiles { f -> f.extension.equals("dng", ignoreCase = true) }?.size ?: 0
                val totalBytes = file.listFiles()?.sumOf { it.length() } ?: 0L
                val savedMeta = metaIndex[file.name]
                val (bitsPerCh, hasDcg, hasLofic) = if (savedMeta != null) {
                    Triple(savedMeta.colorBitDepthPerChannel, savedMeta.hasDcg, savedMeta.hasLofic)
                } else {
                    inferColorAndDcgLofic(file.name, "dng")
                }
                items += CapturedMediaItem(
                    id = file.absolutePath,
                    displayName = "${file.name} ($dngCount DNGs)",
                    uri = Uri.fromFile(file),
                    mimeType = "inode/directory",
                    sizeBytes = totalBytes,
                    timestampMs = file.lastModified(),
                    formatBadge = "DNG SEQ",
                    lensName = savedMeta?.lensName ?: inferLensFromFileName(file.name),
                    resolution = "$dngCount quadros",
                    colorBitDepthPerChannel = bitsPerCh,
                    hasDcg = hasDcg,
                    hasLofic = hasLofic,
                    isVideo = true
                )
            }
        }
        items.sortedByDescending { it.timestampMs }
    }

    internal fun inferColorAndDcgLofic(fileName: String, ext: String): Triple<Int, Boolean, Boolean> {
        val upper = fileName.uppercase(Locale.US)
        val explicitBits = Regex("""_(\d{1,2})B(?:_|\.)""").find(upper)?.groupValues?.get(1)?.toIntOrNull()
        val hasLofic = upper.contains("LOFIC") || (upper.contains("DCG") && upper.contains("23MM"))
        val hasDcg = upper.contains("DCG") || hasLofic

        val bitsPerCh = when {
            explicitBits != null && explicitBits in 8..16 -> explicitBits
            ext == "dng" -> if (hasLofic) 14 else if (hasDcg) 12 else 10
            ext == "jxl" -> if (hasLofic) 14 else 16
            ext == "mcraw" -> if (hasDcg) 14 else 12
            ext in listOf("mp4", "mov") -> 10
            upper.contains("UHDR") || upper.contains("DOLBY") || upper.contains("HDRZSL") ||
                upper.contains("MOTLUZ") || upper.contains("NIGHTHDR") || upper.contains("RELIGHT3D") -> 10
            else -> 8
        }
        return Triple(bitsPerCh, hasDcg, hasLofic)
    }

    private fun inferResolutionFromFileName(name: String): String {
        Regex("(\\d{3,5}x\\d{3,5})").find(name)?.let { return it.groupValues[1] }
        Regex("(\\d+MP)").find(name)?.let { return it.groupValues[1] }
        if (name.contains("8K")) return "7680×4320"
        return "Open Gate"
    }

    suspend fun deleteCapture(item: CapturedMediaItem): Boolean = withContext(Dispatchers.IO) {
        val deleted = runCatching {
            if (item.uri.scheme == "file") {
                val target = File(item.uri.path ?: return@runCatching false)
                if (target.isDirectory) target.deleteRecursively() else target.delete()
            } else {
                context.contentResolver.delete(item.uri, null, null) > 0
            }
        }.getOrDefault(false)
        if (deleted) {
            removeCaptureMetadata(item.displayName)
        }
        deleted
    }

    private fun inferLensFromFileName(name: String): String {
        val match = Regex("(\\d+mm)").find(name)
        return match?.groupValues?.getOrNull(1) ?: "Leitz"
    }
}
