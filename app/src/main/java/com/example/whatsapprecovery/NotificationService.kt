package com.example.whatsapprecovery

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class NotificationService : NotificationListenerService() {

    private val tag = "NotificationService"
    private val serviceScope = CoroutineScope(Dispatchers.IO)
    private val mediaObservers = mutableListOf<WhatsAppMediaObserver>()

    // 🌟 تعريف الذاكرة لمنع التكرار (Debounce) يجب أن يكون هنا في الأعلى
    private val recentNotifications = mutableMapOf<String, Any>()

    override fun onCreate() {
        super.onCreate()
        Log.d(tag, "NotificationService Created")
        setupMediaObservers()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val packageName = sbn.packageName

        // فلترة: الاستماع للواتساب العادي والبزنس فقط
        if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") {
            return
        }

        val extras = sbn.notification.extras
        val title = extras.getString(Notification.EXTRA_TITLE)
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

        Log.d("BugTracker", "0. RAW NOTIFICATION TEXT: $text")

        if (title == null || text == null) return

        // تجاهل إشعارات النظام
        if (title == "WhatsApp" || title.contains("messages") || title.contains("calling")) return

        // استخراج اسم المرسل أو اسم المجموعة
        val cleanTitle = title.substringBefore(" (").substringBefore(":")
        val isViewOnce = text.contains("view once", ignoreCase = true) || text.contains("photo", ignoreCase = true)

        // الفحص الذكي لمعرفة ما إذا كانت الرسالة تحتوي على ميديا أم نص فقط
        val isMedia = text.contains("Voice message", ignoreCase = true) ||
                text.contains("Audio", ignoreCase = true) ||
                text.contains("Photo", ignoreCase = true) ||
                text.contains("Video", ignoreCase = true) ||
                text.contains("GIF", ignoreCase = true) ||
                text.contains("Sticker", ignoreCase = true) ||
                text.contains("Document", ignoreCase = true) ||
                text.contains("صورة") ||
                text.contains("مقطع صوتي") ||
                text.contains("فيديو") ||
                text.contains("رسالة صوتية") ||
                text.contains("ملف") ||
                text.contains("0:")

        serviceScope.launch {
            try {
                val db = AppDatabase.getDatabase(applicationContext)

                if (isMedia) {
                    // 1️⃣ مسار الميديا: نرسل الإشعار لجدول الـ Pending
                    val pendingNotification = PendingNotification(
                        senderName = cleanTitle,
                        textContent = text,
                        timestamp = sbn.postTime,
                        packageName = packageName,
                        isViewOnce = isViewOnce
                    )
                    db.messageDao().insertPending(pendingNotification)
                    Log.d("BugTracker", "1. Notification Caught! Staged media for: $cleanTitle")

                    // 👇 🌟 إطلاق الصياد النشط للميديا فقط (في المكان الصحيح) 🌟 👇
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        // 1. ننتظر 2.5 ثانية لإعطاء الواتساب وقتاً
                        kotlinx.coroutines.delay(2500L)

                        val dirsToHunt = listOf(
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Animated Gifs"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs")
                        )

                        val allRecentFiles = mutableListOf<File>()

                        for (dir in dirsToHunt) {
                            if (dir.exists() && dir.isDirectory) {
                                dir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }?.let { files ->
                                    allRecentFiles.addAll(files)
                                }
                            }
                        }

                        val newestFile = allRecentFiles.maxByOrNull { it.lastModified() }

                        if (newestFile != null) {
                            val timeDiff = System.currentTimeMillis() - newestFile.lastModified()

                            // إذا كان الملف حديثاً (آخر 15 ثانية)
                            if (timeDiff < 15000) {
                                val currentFilePath = newestFile.absolutePath

                                // 🌟 ذاكرة منع التكرار 🌟
                                val lastSaved = recentNotifications["LAST_SAVED_FILE"] as? String ?: ""
                                val lastSavedTime = recentNotifications["LAST_SAVED_TIME"] as? Long ?: 0L
                                val currentTime = System.currentTimeMillis()

                                if (currentFilePath == lastSaved && (currentTime - lastSavedTime) < 5000) {
                                    Log.d("BugTracker", "🚫 Hunter ignored duplicate file: ${newestFile.name}")
                                } else {
                                    recentNotifications["LAST_SAVED_FILE"] = currentFilePath
                                    recentNotifications["LAST_SAVED_TIME"] = currentTime
                                    Log.d("BugTracker", "🎯 ACTIVE HUNTER CAUGHT FILE: ${newestFile.name}")
                                    CorrelationEngine(applicationContext).onFileDropped(currentFilePath, "WhatsApp Images")
                                }
                            } else {
                                Log.d("BugTracker", "⚠️ Active Hunter found a file, but it's too old: ${newestFile.name}")
                            }
                        } else {
                            Log.d("BugTracker", "❌ Active Hunter found no files at all!")
                        }
                    }
                    // 👆 🌟 نهاية كود الصياد النشط 🌟 👆

                } else {
                    // 2️⃣ المسار السريع (للنصوص والجروبات)
                    val textMessage = DeletedMessage(
                        id = 0,
                        senderName = cleanTitle,
                        messageText = text,
                        timestamp = sbn.postTime,
                        messageType = "text",
                        mediaFilePath = null,
                        isDeleted = false,
                        isViewOnce = false
                    )
                    db.messageDao().insertMessage(textMessage)
                    Log.d(tag, "💬 Saved Text/Group Message directly to Vault for: $cleanTitle")
                }
            } catch (e: Exception) {
                Log.e(tag, "Failed to process notification", e)
            }
        }
    }

    // 🚀 الحارس القديم للفويس نوت (Voice Notes) فقط!
    private fun setupMediaObservers() {
        // تمسحنا مسارات الصور والـ GIF لأن "الصياد النشط" يتكفل بها الآن.
        val paths = listOf(
            Pair("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes", "WhatsApp Voice Notes"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes", "WhatsApp Voice Notes")
        )

        val engine = CorrelationEngine(applicationContext)

        paths.forEach { (path, folder) ->
            val dir = File(path)
            if (dir.exists()) {
                val observer = WhatsAppMediaObserver(path, folder) { fullPath, caughtFolder ->
                    serviceScope.launch {
                        Log.d(tag, "📂 File dropped to Engine: $fullPath")
                        engine.onFileDropped(fullPath, caughtFolder)
                    }
                }
                observer.start()
                mediaObservers.add(observer)
                Log.d(tag, "👀 Observer armed for: $folder")
            } else {
                Log.d(tag, "⚠️ Path not found (will be created by WhatsApp later): $path")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaObservers.forEach { it.stop() }
        mediaObservers.clear()
        Log.d(tag, "NotificationService Destroyed")
    }
}