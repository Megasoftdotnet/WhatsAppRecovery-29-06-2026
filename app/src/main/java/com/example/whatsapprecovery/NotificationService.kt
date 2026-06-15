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
    private val recentNotifications = mutableMapOf<String, Any>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val packageName = sbn.packageName

        // 1. فلترة: الاستماع للواتساب العادي والبزنس فقط
        if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") {
            return
        }

        val extras = sbn.notification.extras
        val title = extras.getString(Notification.EXTRA_TITLE) ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return

        Log.d("BugTracker", "0. RAW NOTIFICATION TEXT: $text")

        // 2. فلتر أمني مبسط: تجاهل رسائل جاري البحث عن رسائل جديدة فقط
        if (title == "WhatsApp" && text.contains("Checking for new messages", ignoreCase = true)) return
        if (title.contains("calling", ignoreCase = true) || title.contains("مكالمة")) return

        // 3. التقاط اسم الجروب أو المرسل بذكاء
        val groupName = extras.getString(Notification.EXTRA_CONVERSATION_TITLE)
        val rawTitle = groupName ?: title
        val rawCleanTitle = rawTitle.substringBefore(" (").substringBefore(":")

        // تنظيف الرقم من الرموز المخفية
        val cleanTitle = rawCleanTitle.replace(Regex("[\\u200E\\u200F\\u202A\\u202B\\u202C\\u202D\\u202E]"), "").trim()

        val isViewOnce = text.contains("view once", ignoreCase = true) || text.contains("photo", ignoreCase = true)

        // 4. تحديد هل الرسالة ميديا؟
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
                    val pendingNotification = PendingNotification(
                        senderName = cleanTitle,
                        textContent = text,
                        timestamp = sbn.postTime,
                        packageName = packageName,
                        isViewOnce = isViewOnce
                    )
                    db.messageDao().insertPending(pendingNotification)
                    Log.d("BugTracker", "1. Notification Caught! Staged media for: $cleanTitle")

                    // 👇 🌟 انطلاق الصياد القناص (خفيف وسريع جداً) 🌟 👇
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        kotlinx.coroutines.delay(3500L) // انتظار 3.5 ثانية براحة

                        val dirsToHunt = listOf(
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Animated Gifs"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes")
                        )

                        var newestFile: File? = null
                        var maxTime = 0L

                        for (dir in dirsToHunt) {
                            if (dir.exists()) {
                                // 🌟 السر هنا: إذا كان مجلد فويس نوت، نبحث فقط داخل أحدث مجلد أسبوعي!
                                if (dir.name.contains("Voice Notes")) {
                                    val newestSubDir = dir.listFiles { it.isDirectory }?.maxByOrNull { it.lastModified() }
                                    newestSubDir?.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }?.forEach { f ->
                                        if (f.lastModified() > maxTime) {
                                            maxTime = f.lastModified()
                                            newestFile = f
                                        }
                                    }
                                } else {
                                    // إذا كان صور أو GIF نبحث في الملفات المباشرة فقط
                                    dir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }?.forEach { f ->
                                        if (f.lastModified() > maxTime) {
                                            maxTime = f.lastModified()
                                            newestFile = f
                                        }
                                    }
                                }
                            }
                        }

                        if (newestFile != null) {
                            val timeDiff = System.currentTimeMillis() - maxTime

                            if (timeDiff < 20000) {
                                val currentFilePath = newestFile!!.absolutePath
                                val lastSaved = recentNotifications["LAST_SAVED_FILE"] as? String ?: ""
                                val lastSavedTime = recentNotifications["LAST_SAVED_TIME"] as? Long ?: 0L
                                val currentTime = System.currentTimeMillis()

                                if (currentFilePath == lastSaved && (currentTime - lastSavedTime) < 5000) {
                                    Log.d("BugTracker", "🚫 Ignored duplicate: ${newestFile!!.name}")
                                } else {
                                    recentNotifications["LAST_SAVED_FILE"] = currentFilePath
                                    recentNotifications["LAST_SAVED_TIME"] = currentTime
                                    Log.d("BugTracker", "🎯 SNIPER CAUGHT: ${newestFile!!.name}")
                                    CorrelationEngine(applicationContext).onFileDropped(currentFilePath, "WhatsApp Media")
                                }
                            }
                        }
                    }

                } else {
                    // 2️⃣ مسار النصوص والجروبات المباشر
// 2️⃣ مسار النصوص والجروبات المباشر
                    val textMessage = DeletedMessage(
                        id = 0,
                        senderName = cleanTitle,
                        messageText = text,
                        timestamp = sbn.postTime,
                        messageType = "text",
                        mediaFilePath = null,
                        isDeleted = false,
                        isViewOnce = false
                    ) // 👈 مسحنا سطر الـ groupName من هنا
                    db.messageDao().insertMessage(textMessage)
                    Log.d(tag, "💬 Saved Text/Group Message to Vault for: $cleanTitle")
                }
            } catch (e: Exception) {
                Log.e(tag, "Failed to process notification", e)
            }
        }
    }
}