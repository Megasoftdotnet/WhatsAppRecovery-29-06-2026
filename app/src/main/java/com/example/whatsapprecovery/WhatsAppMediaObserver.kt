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
        // 🌟 التحديث 1: استبدال CREATE بـ CLOSE_WRITE و MOVED_TO لضمان اكتمال تحميل الصورة من واتساب
        return object : FileObserver(File(path), CREATE or CLOSE_WRITE or MOVED_TO) {

            override fun onEvent(event: Int, pathInside: String?) {
                if (pathInside == null || pathInside.endsWith(".tmp")) return

                val fullPath = "$path/$pathInside"
                val file = File(fullPath)

                if (file.isDirectory) {
                    // If WhatsApp creates a new weekly folder dynamically, observe it immediately!
                    Log.d(TAG, "📁 New weekly folder detected dynamically: $pathInside")
                    startWatchingSubDir(fullPath)
                } else {
                    // تحويل الاسم لحروف صغيرة لتفادي الأخطاء
                    val lowerName = file.name.lowercase()

                    // 🌟 التحديث 2: إضافة صيغ المستندات (pdf, doc) والملصقات (webp) والـ GIF (mp4)
                    if (lowerName.endsWith(".opus") || lowerName.endsWith(".m4a") || lowerName.contains("ptt") ||
                        lowerName.endsWith(".mp3") || lowerName.endsWith(".wav") || lowerName.endsWith(".aac") ||
                        lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png") ||

                        lowerName.endsWith(".mp4") || lowerName.endsWith(".pdf") || lowerName.endsWith(".doc") ||
                        lowerName.endsWith(".docx") || lowerName.endsWith(".webp")
                    ) {
                        Log.d(TAG, "🎯 Media file creation event caught: ${file.name}")
                        onFileDetected(fullPath, folderName)
                    }
                }
            }
        }
    }

    private fun startWatchingSubDir(subDirPath: String) {
        if (!subObservers.containsKey(subDirPath)) {
            try {
                // 🌟 التحديث 1 (يطبق أيضاً على المجلدات الفرعية)
                val subObserver = object : FileObserver(File(subDirPath), CLOSE_WRITE or MOVED_TO) {
                    override fun onEvent(event: Int, pathInside: String?) {
                        if (pathInside == null || pathInside.endsWith(".tmp")) return
                        val fullPath = "$subDirPath/$pathInside"
                        val file = File(fullPath)

                        // تحويل الاسم لحروف صغيرة
                        val lowerName = file.name.lowercase()

                        // 🌟 التحديث 2 (يطبق أيضاً على المجلدات الفرعية)
                        if (file.isFile && (
                                    lowerName.endsWith(".opus") || lowerName.endsWith(".m4a") || lowerName.contains("ptt") ||
                                            lowerName.endsWith(".mp3") || lowerName.endsWith(".wav") || lowerName.endsWith(".aac") ||
                                            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png") ||
                                            lowerName.endsWith(".mp4") || lowerName.endsWith(".pdf") || lowerName.endsWith(".doc") ||
                                            lowerName.endsWith(".docx") || lowerName.endsWith(".webp")
                                    )) {
                            Log.d(TAG, "🎯 Target Media discovered inside subfolder: ${file.name}")
                            onFileDetected(fullPath, folderName)
                        }
                    }
                }
                subObserver.startWatching()
                subObservers[subDirPath] = subObserver
                Log.d(TAG, "🔍 Nested subfolder observer armed for: ${File(subDirPath).name}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to attach observer to subfolder: $subDirPath", e)
            }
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