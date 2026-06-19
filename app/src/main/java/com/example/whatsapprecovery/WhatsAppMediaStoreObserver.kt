package com.example.whatsapprecovery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class WhatsAppMediaStoreObserver(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onMediaDetected: suspend (BackedUpMedia) -> Unit
) : ContentObserver(Handler(Looper.getMainLooper())) {

    companion object {
        private const val TAG = "WhatsAppMediaObserver"

        // Search only recently added files after MediaStore sends a change.
        private const val RECENT_FILE_WINDOW_SECONDS = 5 * 60L

        // Prevent the same file from being processed repeatedly.
        private const val PROCESSED_CACHE_LIFETIME_MS = 10 * 60 * 1000L

        private const val MAX_ROWS_TO_CHECK = 40
        private const val COPY_ATTEMPTS = 3
        private const val COPY_RETRY_DELAY_MS = 1_500L
    }

    private val resolver: ContentResolver
        get() = context.contentResolver

    private val filesUri: Uri =
        MediaStore.Files.getContentUri("external")

    /*
     * Key: MediaStore URI + file size + modification time
     * Value: time when the file was processed
     */
    private val processedFiles =
        ConcurrentHashMap<String, Long>()

    private val filesBeingProcessed =
        ConcurrentHashMap.newKeySet<String>()

    private var isRegistered = false

    /**
     * Start observing shared Android media.
     */
    fun register() {
        if (isRegistered) {
            return
        }

        try {
            /*
             * Registering all collections improves reliability because
             * different devices may send the callback through different URIs.
             */
            resolver.registerContentObserver(
                filesUri,
                true,
                this
            )

            resolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                this
            )

            resolver.registerContentObserver(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                true,
                this
            )

            resolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                this
            )

            isRegistered = true

            Log.d(
                TAG,
                "✅ WhatsApp MediaStore observer registered"
            )

        } catch (exception: Exception) {
            Log.e(
                TAG,
                "❌ Could not register MediaStore observer",
                exception
            )
        }
    }

    /**
     * Stop observing MediaStore.
     */
    fun unregister() {
        if (!isRegistered) {
            return
        }

        try {
            /*
             * One unregister call removes all registrations associated
             * with this ContentObserver instance.
             */
            resolver.unregisterContentObserver(this)

            Log.d(
                TAG,
                "WhatsApp MediaStore observer unregistered"
            )

        } catch (exception: Exception) {
            Log.e(
                TAG,
                "Error while unregistering MediaStore observer",
                exception
            )

        } finally {
            isRegistered = false
        }
    }

    override fun onChange(selfChange: Boolean) {
        super.onChange(selfChange)

        handleMediaStoreChange(null)
    }

    override fun onChange(
        selfChange: Boolean,
        uri: Uri?
    ) {
        super.onChange(selfChange, uri)

        handleMediaStoreChange(uri)
    }

    /**
     * Called when Android reports a MediaStore change.
     */
    private fun handleMediaStoreChange(changedUri: Uri?) {
        Log.d(
            TAG,
            "MediaStore changed: ${changedUri ?: "unknown URI"}"
        )

        scope.launch(Dispatchers.IO) {
            try {
                cleanProcessedCache()

                val rows = queryRecentWhatsAppMedia()

                for (row in rows) {
                    processMediaRow(row)
                }

            } catch (securityException: SecurityException) {
                Log.e(
                    TAG,
                    "❌ Media permission denied. " +
                            "Check READ_MEDIA permissions.",
                    securityException
                )

            } catch (exception: Exception) {
                Log.e(
                    TAG,
                    "❌ MediaStore processing error",
                    exception
                )
            }
        }
    }

    /**
     * Query recently created WhatsApp and WhatsApp Business media.
     */
    @Suppress("DEPRECATION")
    private fun queryRecentWhatsAppMedia(): List<MediaRow> {
        val pathColumn =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.MediaColumns.RELATIVE_PATH
            } else {
                MediaStore.MediaColumns.DATA
            }

        val projection = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            pathColumn,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.MediaColumns.IS_PENDING)
        }

        val minimumDateAdded =
            (System.currentTimeMillis() / 1000L) -
                    RECENT_FILE_WINDOW_SECONDS

        val selection = buildString {
            append("(")
            append("$pathColumn LIKE ?")
            append(" OR $pathColumn LIKE ?")
            append(" OR $pathColumn LIKE ?")
            append(" OR $pathColumn LIKE ?")
            append(")")
            append(" AND ")
            append("${MediaStore.MediaColumns.DATE_ADDED} >= ?")
        }

        val selectionArgs = arrayOf(
            "%Android/media/com.whatsapp/WhatsApp/Media/%",
            "%Android/media/com.whatsapp.w4b/WhatsApp Business/Media/%",
            "%/WhatsApp/Media/%",
            "%/WhatsApp Business/Media/%",
            minimumDateAdded.toString()
        )

        val sortOrder =
            "${MediaStore.MediaColumns.DATE_ADDED} DESC"

        val results = mutableListOf<MediaRow>()

        resolver.query(
            filesUri,
            projection.toTypedArray(),
            selection,
            selectionArgs,
            sortOrder
        )?.use { cursor ->

            val idIndex =
                cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns._ID
                )

            val nameIndex =
                cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.DISPLAY_NAME
                )

            val mimeTypeIndex =
                cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.MIME_TYPE
                )

            val pathIndex =
                cursor.getColumnIndexOrThrow(pathColumn)

            val dateAddedIndex =
                cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.DATE_ADDED
                )

            val dateModifiedIndex =
                cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.DATE_MODIFIED
                )

            val sizeIndex =
                cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.SIZE
                )

            val pendingIndex =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(
                        MediaStore.MediaColumns.IS_PENDING
                    )
                } else {
                    -1
                }

            var checkedRows = 0

            while (
                cursor.moveToNext() &&
                checkedRows < MAX_ROWS_TO_CHECK
            ) {
                checkedRows++

                val id = cursor.getLong(idIndex)

                val displayName =
                    cursor.getString(nameIndex)
                        ?: "whatsapp_media_$id"

                val mimeType =
                    cursor.getString(mimeTypeIndex)

                val path =
                    cursor.getString(pathIndex)

                val dateAdded =
                    cursor.getLong(dateAddedIndex)

                val dateModified =
                    cursor.getLong(dateModifiedIndex)

                val size =
                    cursor.getLong(sizeIndex)

                val isPending =
                    pendingIndex >= 0 &&
                            cursor.getInt(pendingIndex) == 1

                /*
                 * A pending file may still be downloading or being written.
                 */
                if (isPending) {
                    Log.d(
                        TAG,
                        "Ignored pending file: $displayName"
                    )
                    continue
                }

                if (!isAcceptedWhatsAppPath(path)) {
                    continue
                }

                if (isRejectedFile(displayName, path)) {
                    continue
                }

                if (size <= 0L) {
                    Log.d(
                        TAG,
                        "Ignored empty file: $displayName"
                    )
                    continue
                }

                val mediaKind = detectMediaKind(
                    mimeType = mimeType,
                    path = path,
                    displayName = displayName
                ) ?: continue

                val contentUri =
                    ContentUris.withAppendedId(
                        filesUri,
                        id
                    )

                results.add(
                    MediaRow(
                        id = id,
                        contentUri = contentUri,
                        displayName = displayName,
                        mimeType = mimeType,
                        sourcePath = path,
                        dateAddedSeconds = dateAdded,
                        dateModifiedSeconds = dateModified,
                        sizeBytes = size,
                        kind = mediaKind
                    )
                )
            }
        }

        return results
    }

    /**
     * Process one MediaStore file and copy it to private app storage.
     */
    private suspend fun processMediaRow(row: MediaRow) {
        val key = row.uniqueKey

        if (processedFiles.containsKey(key)) {
            return
        }

        /*
         * Prevent two ContentObserver callbacks from processing
         * the same file simultaneously.
         */
        if (!filesBeingProcessed.add(key)) {
            return
        }

        try {
            val copiedMedia =
                copyToAppStorageWithRetry(row)
                    ?: return

            processedFiles[key] =
                System.currentTimeMillis()

            Log.d(
                TAG,
                "📦 WhatsApp media copied: " +
                        "name=${copiedMedia.displayName}, " +
                        "kind=${copiedMedia.kind}, " +
                        "path=${copiedMedia.localPath}"
            )

            onMediaDetected(copiedMedia)

        } finally {
            filesBeingProcessed.remove(key)
        }
    }

    /**
     * Retry because MediaStore can send a callback while WhatsApp
     * is still finishing the file.
     */
    private suspend fun copyToAppStorageWithRetry(
        row: MediaRow
    ): BackedUpMedia? {

        repeat(COPY_ATTEMPTS) { attemptIndex ->
            val attempt = attemptIndex + 1

            try {
                val result = copyToAppStorage(row)

                if (result != null) {
                    return result
                }

            } catch (securityException: SecurityException) {
                throw securityException

            } catch (exception: Exception) {
                Log.e(
                    TAG,
                    "Copy attempt $attempt failed for " +
                            "${row.displayName}",
                    exception
                )
            }

            if (attempt < COPY_ATTEMPTS) {
                delay(COPY_RETRY_DELAY_MS)
            }
        }

        Log.e(
            TAG,
            "❌ Could not copy media after " +
                    "$COPY_ATTEMPTS attempts: ${row.displayName}"
        )

        return null
    }

    /**
     * Copy a WhatsApp media file from MediaStore into:
     *
     * filesDir/captured_media/image
     * filesDir/captured_media/video
     * filesDir/captured_media/voice
     * filesDir/captured_media/gif
     */
    private fun copyToAppStorage(
        row: MediaRow
    ): BackedUpMedia? {

        val destinationDirectory = File(
            context.filesDir,
            "captured_media/" +
                    row.kind.name.lowercase(Locale.ROOT)
        )

        if (
            !destinationDirectory.exists() &&
            !destinationDirectory.mkdirs()
        ) {
            Log.e(
                TAG,
                "Could not create destination folder: " +
                        destinationDirectory.absolutePath
            )
            return null
        }

        val safeFileName =
            sanitizeFileName(row.displayName)

        val destinationFile =
            createUniqueDestinationFile(
                directory = destinationDirectory,
                fileName = safeFileName
            )

        val inputStream =
            resolver.openInputStream(row.contentUri)
                ?: return null

        try {
            inputStream.use { input ->
                destinationFile.outputStream().use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }

            if (!destinationFile.exists()) {
                return null
            }

            if (destinationFile.length() <= 0L) {
                destinationFile.delete()
                return null
            }

            /*
             * If MediaStore knows the original size, make sure the copied
             * file is not smaller because of an incomplete write.
             */
            if (
                row.sizeBytes > 0L &&
                destinationFile.length() < row.sizeBytes
            ) {
                Log.e(
                    TAG,
                    "Incomplete copy: expected=${row.sizeBytes}, " +
                            "actual=${destinationFile.length()}"
                )

                destinationFile.delete()
                return null
            }

            return BackedUpMedia(
                key = row.uniqueKey,
                kind = row.kind,
                localPath = destinationFile.absolutePath,
                originalUri = row.contentUri.toString(),
                displayName = row.displayName,
                relativePath = row.sourcePath,
                detectedAt = System.currentTimeMillis()
            )

        } catch (exception: Exception) {
            if (destinationFile.exists()) {
                destinationFile.delete()
            }

            throw exception
        }
    }

    private fun isAcceptedWhatsAppPath(
        path: String?
    ): Boolean {
        if (path.isNullOrBlank()) {
            return false
        }

        val normalized =
            path.replace("\\", "/")

        return normalized.contains(
            "Android/media/com.whatsapp/WhatsApp/Media/",
            ignoreCase = true
        ) || normalized.contains(
            "Android/media/com.whatsapp.w4b/" +
                    "WhatsApp Business/Media/",
            ignoreCase = true
        ) || normalized.contains(
            "/WhatsApp/Media/",
            ignoreCase = true
        ) || normalized.contains(
            "/WhatsApp Business/Media/",
            ignoreCase = true
        )
    }

    /**
     * Reject sent, temporary, hidden and thumbnail files.
     */
    private fun isRejectedFile(
        displayName: String,
        path: String?
    ): Boolean {
        val normalizedName =
            displayName.lowercase(Locale.ROOT)

        val normalizedPath =
            path
                ?.replace("\\", "/")
                ?.lowercase(Locale.ROOT)
                .orEmpty()

        return normalizedName.endsWith(".tmp") ||
                normalizedName.endsWith(".temp") ||
                normalizedName.endsWith(".nomedia") ||
                normalizedName.startsWith(".") ||
                normalizedPath.contains("/sent/") ||
                normalizedPath.contains("/private/") ||
                normalizedPath.contains("/thumbnails/")
    }

    /**
     * Determine whether the file is an image, video, voice note or GIF.
     */
    private fun detectMediaKind(
        mimeType: String?,
        path: String?,
        displayName: String
    ): MediaKind? {

        val combinedText = buildString {
            append(mimeType.orEmpty())
            append(' ')
            append(path.orEmpty())
            append(' ')
            append(displayName)
        }.lowercase(Locale.ROOT)

        return when {
            /*
             * WhatsApp animated GIFs may be stored as MP4,
             * so check the folder name before checking video MIME.
             */
            combinedText.contains("animated gifs") ||
                    combinedText.contains("animated gif") ||
                    mimeType.equals(
                        "image/gif",
                        ignoreCase = true
                    ) -> {
                MediaKind.GIF
            }

            combinedText.contains("voice notes") ||
                    combinedText.contains("voice note") ||
                    combinedText.contains("ptt-") -> {
                MediaKind.VOICE
            }

            mimeType
                ?.startsWith(
                    "audio/",
                    ignoreCase = true
                ) == true -> {
                MediaKind.VOICE
            }

            mimeType
                ?.startsWith(
                    "video/",
                    ignoreCase = true
                ) == true ||
                    combinedText.contains("whatsapp video") ||
                    combinedText.contains(
                        "whatsapp business video"
                    ) -> {
                MediaKind.VIDEO
            }

            mimeType
                ?.startsWith(
                    "image/",
                    ignoreCase = true
                ) == true ||
                    combinedText.contains("whatsapp images") ||
                    combinedText.contains(
                        "whatsapp business images"
                    ) ||
                    combinedText.contains("stickers") -> {
                MediaKind.IMAGE
            }

            else -> null
        }
    }

    private fun sanitizeFileName(
        originalName: String
    ): String {
        val safeName = originalName
            .replace(
                Regex("""[\\/:*?"<>|]"""),
                "_"
            )
            .trim()

        return if (safeName.isBlank()) {
            "whatsapp_media_${System.currentTimeMillis()}"
        } else {
            safeName
        }
    }

    /**
     * Avoid replacing a previously backed-up file with the same name.
     */
    private fun createUniqueDestinationFile(
        directory: File,
        fileName: String
    ): File {
        val initialFile =
            File(directory, fileName)

        if (!initialFile.exists()) {
            return initialFile
        }

        val extensionIndex =
            fileName.lastIndexOf('.')

        val baseName =
            if (extensionIndex > 0) {
                fileName.substring(
                    0,
                    extensionIndex
                )
            } else {
                fileName
            }

        val extension =
            if (
                extensionIndex > 0 &&
                extensionIndex < fileName.lastIndex
            ) {
                fileName.substring(extensionIndex)
            } else {
                ""
            }

        return File(
            directory,
            "${baseName}_${System.currentTimeMillis()}$extension"
        )
    }

    /**
     * Prevent processedFiles from growing forever.
     */
    private fun cleanProcessedCache() {
        val currentTime =
            System.currentTimeMillis()

        val iterator =
            processedFiles.entries.iterator()

        while (iterator.hasNext()) {
            val entry = iterator.next()

            if (
                currentTime - entry.value >
                PROCESSED_CACHE_LIFETIME_MS
            ) {
                iterator.remove()
            }
        }
    }

    private data class MediaRow(
        val id: Long,
        val contentUri: Uri,
        val displayName: String,
        val mimeType: String?,
        val sourcePath: String?,
        val dateAddedSeconds: Long,
        val dateModifiedSeconds: Long,
        val sizeBytes: Long,
        val kind: MediaKind
    ) {
        val uniqueKey: String
            get() {
                return buildString {
                    append(contentUri)
                    append(':')
                    append(sizeBytes)
                    append(':')
                    append(dateModifiedSeconds)
                }
            }
    }
}