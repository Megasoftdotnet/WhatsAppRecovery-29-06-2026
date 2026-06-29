package com.example.whatsapprecovery

import android.os.FileObserver
import android.util.Log
import java.io.File

class WhatsAppMediaObserver(
    private val basePath: String,
    private val folderName: String,
    private val onFileDetected: (String, String) -> Unit
) {
    private val TAG = "WhatsAppMediaObserver"
    private var mainObserver: FileObserver? = null
    private val subObservers = mutableMapOf<String, FileObserver>()

    fun start() {
        // 1. Observe the root directory (e.g., WhatsApp Voice Notes)
        mainObserver = createObserver(basePath)
        mainObserver?.startWatching()

        // 2. Crucial for Voice Notes: Scan and observe existing week subfolders instantly
        val rootDir = File(basePath)
        if (rootDir.exists() && rootDir.isDirectory) {
            rootDir.listFiles { file -> file.isDirectory }?.forEach { subDir ->
                startWatchingSubDir(subDir.absolutePath)
            }
        }
    }

    private fun createObserver(path: String): FileObserver {
        // 🌟 Use CREATE, CLOSE_WRITE, and MOVED_TO for maximum speed
        return object : FileObserver(File(path), CREATE or CLOSE_WRITE or MOVED_TO) {

            override fun onEvent(event: Int, pathInside: String?) {
                if (pathInside == null || pathInside.endsWith(".tmp")) return

                val fullPath = "$path/$pathInside"
                val file = File(fullPath)

                if (file.isDirectory) {
                    Log.d(TAG, "📁 New weekly folder detected: $pathInside")
                    startWatchingSubDir(fullPath)
                } else {
                    processDetectedFile(file, fullPath)
                }
            }
        }
    }

    private fun startWatchingSubDir(subDirPath: String) {
        if (!subObservers.containsKey(subDirPath)) {
            try {
                // 🌟 Added CREATE here to catch files before they are even finished writing
                val subObserver = object : FileObserver(File(subDirPath), CREATE or CLOSE_WRITE or MOVED_TO) {
                    override fun onEvent(event: Int, pathInside: String?) {
                        if (pathInside == null || pathInside.endsWith(".tmp")) return
                        val fullPath = "$subDirPath/$pathInside"
                        val file = File(fullPath)

                        if (file.isFile) {
                            processDetectedFile(file, fullPath)
                        }
                    }
                }
                subObserver.startWatching()
                subObservers[subDirPath] = subObserver
                Log.d(TAG, "🔍 Subfolder observer armed: ${File(subDirPath).name}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to attach observer to subfolder: $subDirPath", e)
            }
        }
    }

    private fun processDetectedFile(file: File, fullPath: String) {
        val lowerName = file.name.lowercase()

        if (lowerName.endsWith(".opus") || lowerName.endsWith(".m4a") || lowerName.contains("ptt") ||
            lowerName.endsWith(".mp3") || lowerName.endsWith(".wav") || lowerName.endsWith(".aac") ||
            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png") ||
            lowerName.endsWith(".mp4") || lowerName.endsWith(".pdf") || lowerName.endsWith(".doc") ||
            lowerName.endsWith(".docx") || lowerName.endsWith(".webp")
        ) {
            Log.d(TAG, "🎯 Media discovered: ${file.name}")
            onFileDetected(fullPath, folderName)
        }
    }

    fun stop() {
        mainObserver?.stopWatching()
        for (observer in subObservers.values) {
            observer.stopWatching()
        }
        subObservers.clear()
        Log.d(TAG, "🛑 Observers disarmed for $folderName")
    }
}