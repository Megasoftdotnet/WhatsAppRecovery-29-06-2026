package com.example.whatsapprecovery

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.*
import java.io.File

class NotificationService : NotificationListenerService() {

    class NotificationService : NotificationListenerService() {

        private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        // 🛡️ ذاكرة التخزين المؤقت لمنع التكرار (Deduplication Cache)
        private var lastSender = ""
        private var lastMessage = ""
        private var lastProcessedTime = 0L


        override fun onNotificationPosted(sbn: StatusBarNotification) {
            // 1. فلترة حزم واتساب العادي وواتساب بزنس فقط
            val packageName = sbn.packageName
            if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") return

            // 🛡️ جدار الحماية الثالث (حجب إشعارات التلخيص المجمعة من نظام أندرويد)
            val isSummary = (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            if (isSummary) {
                Log.d("BugTracker", "تم تجاهل إشعار التلخيص (Group Summary)")
                return // ⛔ نوقف الكود هنا ولا نحفظ هذه الرسالة الوهمية!
            }

            val extras = sbn.notification.extras
            val senderName = extras.getString("android.title") ?: return
            val text = extras.getCharSequence("android.text")?.toString() ?: ""

            // 🛡️ فلتر إضافي لمنع تسجيل اسم التطبيق كمرسل أو رسائل التلخيص النصية
            if (senderName == "WhatsApp" || senderName == "WA Business" || text.contains(
                    "messages from",
                    ignoreCase = true
                ) || text.contains("رسائل من", ignoreCase = true)
            ) {
                Log.d("BugTracker", "تم تجاهل إشعار النظام (WhatsApp System Message)")
                return // ⛔ إيقاف الحفظ
            }

            // 👇 🌟 الصق جدار منع التكرار هنا 🌟 👇
            val currentTime = System.currentTimeMillis()
            val timeDifference = currentTime - lastProcessedTime

            // إذا كان نفس المرسل، ونفس النص، ووصلوا خلال أقل من ثانيتين (2000 ملي ثانية) -> هذا تكرار!
            if (senderName == lastSender && text == lastMessage && timeDifference < 2000) {
                Log.d("BugTracker", "♻️ تم حجب إشعار مكرر (WhatsApp Update) من: $senderName")
                return // ⛔ إيقاف التنفيذ فوراً ومنع الدبلة في الداتابيز
            }

            // تحديث الذاكرة بالرسالة الجديدة لكي نقارن بها في المرة القادمة
            lastSender = senderName
            lastMessage = text
            lastProcessedTime = currentTime

            // 2. فحص ذكي: هل الإشعار يحتوي على ملف ميديا؟
            val isVoice = text.contains("Voice", ignoreCase = true) || text.contains(
                "صوتي",
                ignoreCase = true
            ) || text.contains("🎤")
            val isImage = text.contains("Photo", ignoreCase = true) || text.contains(
                "صورة",
                ignoreCase = true
            ) || text.contains(
                "Media",
                ignoreCase = true
            ) || text.contains("📷") || text.contains("🖼️")
            val isVideo = text.contains("Video", ignoreCase = true) || text.contains(
                "فيديو",
                ignoreCase = true
            ) || text.contains("🎥")
            val isGif = text.contains("GIF", ignoreCase = true)


            val isMediaNotification = isVoice || isImage || isVideo || isGif
            if (isMediaNotification) {
                // 🚀 إطلاق الرادار الدوار في الخلفية
                serviceScope.launch {
                    var newestFile: File? = null
                    var maxTime = 0L
                    val maxAllowedAgeMs = 60000L // 60 ثانية كحد أقصى لعمر الملف

                    Log.d("BugTracker", "Media detected. Starting Smart Radar (Up to 3 sweeps)...")

                    // 🔄 نظام المسح المتكرر (3 موجات بحث متتالية)
                    for (attempt in 1..3) {
                        val huntDelay =
                            if (isGif) 6000L else 3000L // ننتظر 6 ثواني للـ GIF و 3 للباقي في كل محاولة
                        Log.d("BugTracker", "Sweep Attempt $attempt: Waiting $huntDelay ms...")
                        delay(huntDelay)

                        // تصفير المتغيرات قبل كل مسحة رادار جديدة
                        maxTime = 0L
                        newestFile = null

                        val dirsToHunt = listOf(
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Animated Gifs"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Video"),
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Images"),
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Voice Notes"),
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Animated Gifs"),
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Video")
                        )

                        for (dir in dirsToHunt) {
                            if (dir.exists() && dir.canRead()) {
                                val dirName = dir.name

                                // 🛡️ جدار الحماية الأول (Routing)
                                if ((isImage || isVideo || isGif) && dirName.contains("Voice Notes")) continue
                                if (isVoice && !dirName.contains("Voice Notes")) continue

                                if (dirName.contains("Voice Notes")) {
                                    val newestSubDir = dir.listFiles { it.isDirectory }
                                        ?.maxByOrNull { it.lastModified() }
                                    newestSubDir?.listFiles { f ->
                                        f.isFile && !f.name.endsWith(".tmp") && !f.absolutePath.contains(
                                            "/Sent/"
                                        )
                                    }?.forEach { f ->
                                        if (f.lastModified() > maxTime) {
                                            maxTime = f.lastModified(); newestFile = f
                                        }
                                    }
                                } else {
                                    dir.listFiles { f ->
                                        f.isFile && !f.name.endsWith(".tmp") && !f.absolutePath.contains(
                                            "/Sent/"
                                        )
                                    }?.forEach { f ->
                                        if (f.lastModified() > maxTime) {
                                            maxTime = f.lastModified(); newestFile = f
                                        }
                                    }
                                }
                            }
                        }

                        // 🛡️ فحص النتيجة بعد الموجة الحالية
                        if (newestFile != null) {
                            val fileAgeMs = System.currentTimeMillis() - newestFile!!.lastModified()
                            if (fileAgeMs <= maxAllowedAgeMs) {
                                Log.d(
                                    "BugTracker",
                                    "🎯 تم التقاط الملف السليم بنجاح في المحاولة رقم $attempt!"
                                )
                                break // وجدنا الملف السليم! نكسر حلقة البحث ونذهب للحفظ
                            } else {
                                Log.e(
                                    "BugTracker",
                                    "⚠️ المحاولة $attempt: الملف الموجود قديم جداً (${fileAgeMs / 1000} ث). جاري إعادة البحث..."
                                )
                                newestFile = null // نلغي الملف لنعطي فرصة للمحاولة التالية
                            }
                        } else {
                            Log.e(
                                "BugTracker",
                                "⚠️ المحاولة $attempt: لم يكتمل تحميل الملف بعد. جاري إعادة البحث..."
                            )
                        }
                    }

                    // 💾 خطوة الحفظ النهائية (بعد انتهاء الـ 3 محاولات)
                    if (newestFile != null) {
                        val finalPath = newestFile?.absolutePath
                        val deletedMessage = DeletedMessage(
                            senderName = senderName,
                            messageText = text,
                            timestamp = System.currentTimeMillis(),
                            messageType = text,
                            mediaFilePath = finalPath,
                            isDeleted = false,
                            isViewOnce = false
                        )
                        try {
                            val db = AppDatabase.getDatabase(applicationContext)
                            db.messageDao().insertMessage(deletedMessage)
                            Log.d("BugTracker", "✅ تم حفظ الميديا بنجاح!")
                        } catch (e: Exception) {
                            Log.e("BugTracker", "❌ خطأ بالحفظ: ${e.message}")
                        }

                    } else {
                        // إذا فشلت المحاولات الثلاثة (الملف مفقود فعلاً أو الإنترنت مقطوع)
                        val deletedMessage = DeletedMessage(
                            senderName = senderName,
                            messageText = text,
                            timestamp = System.currentTimeMillis(),
                            messageType = "$text ⚠️ (لم يكتمل التحميل)",
                            mediaFilePath = null,
                            isDeleted = false,
                            isViewOnce = false
                        )
                        try {
                            val db = AppDatabase.getDatabase(applicationContext)
                            db.messageDao().insertMessage(deletedMessage)
                            Log.e("BugTracker", "تم تسجيل الملف كمفقود بعد استنفاذ المحاولات.")
                        } catch (e: Exception) {
                            Log.e("BugTracker", "❌ خطأ بالحفظ: ${e.message}")
                        }
                    }
                }
            } else {
                // ... (كود الرسائل النصية العادية يبقى كما هو بدون تغيير) ...


                /*
        if (isMediaNotification) {
            // 🚀 إطلاق الصياد في الخلفية للبحث عن الملف
            serviceScope.launch {

                // حل مشكلة الـ Pending للـ GIF عبر تمديد وقت الانتظار
                val huntDelay = if (isGif) 7000L else 4000L
                Log.d("BugTracker", "Media notification detected. Waiting $huntDelay ms for download...")
                delay(huntDelay)

                val dirsToHunt = listOf(
                    // مسارات أندرويد 11+
                    File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
                    File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes"),
                    File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs"),
                    File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video"),
                    // مسارات واتساب بزنس
                    File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"),
                    File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes"),
                    File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Video"),
                    // مسارات أندرويد 10 وما دون (Legacy)
                    File("/storage/emulated/0/WhatsApp/Media/WhatsApp Images"),
                    File("/storage/emulated/0/WhatsApp/Media/WhatsApp Voice Notes"),
                    File("/storage/emulated/0/WhatsApp/Media/WhatsApp Animated Gifs"),
                    File("/storage/emulated/0/WhatsApp/Media/WhatsApp Video")
                )

                var maxTime = 0L
                var newestFile: File? = null

                for (dir in dirsToHunt) {
                    if (dir.exists() && dir.canRead()) {
                        val dirName = dir.name

                        // 🛡️ جدار الحماية الأول (Routing Firewall):
                        // إذا الإشعار ميديا مرئية، تخطى مجلد الصوتيات تماماً لمنع الـ Cross-Talk
                        if ((isImage || isVideo || isGif) && dirName.contains("Voice Notes")) continue
                        // إذا الإشعار فويس، تخطى مجلدات الصور والفيديوهات
                        if (isVoice && !dirName.contains("Voice Notes")) continue

                        if (dirName.contains("Voice Notes")) {
                            val newestSubDir = dir.listFiles { it.isDirectory }?.maxByOrNull { it.lastModified() }

                            // 🛡️ جدار الحماية الثاني: حجب المجلدات المرسلة /Sent/ لتفادي التقاط رسائلك الصادرة
                            newestSubDir?.listFiles { f ->
                                f.isFile &&
                                        !f.name.endsWith(".tmp") &&
                                        !f.absolutePath.contains("/Sent/")
                            }?.forEach { f ->
                                if (f.lastModified() > maxTime) {
                                    maxTime = f.lastModified()
                                    newestFile = f
                                }
                            }
                        } else {
                            // 🛡️ جدار الحماية الثاني للصور والفيديوهات والجيف
                            dir.listFiles { f ->
                                f.isFile &&
                                        !f.name.endsWith(".tmp") &&
                                        !f.absolutePath.contains("/Sent/")
                            }?.forEach { f ->
                                if (f.lastModified() > maxTime) {
                                    maxTime = f.lastModified()
                                    newestFile = f
                                }
                            }
                        }
                    }
                }

                if (newestFile != null) {
                    val fileAgeMs = System.currentTimeMillis() - newestFile!!.lastModified()
                    val maxAllowedAgeMs = 30000L // 60 ثانية

                    // إذا كان أحدث ملف موجود عمره أكثر من دقيقة، فهذا يعني أنه ملف قديم من محادثة سابقة!
                    if (fileAgeMs > maxAllowedAgeMs) {
                        Log.e("BugTracker", "⚠️ تم العثور على ملف قديم جداً (عمره ${fileAgeMs/1000} ثانية). سيتم تجاهله لأنه ليس الـ GIF الجديد!")
                        newestFile = null // نلغي الملف لكي لا يظهر لك الـ GIF الخطأ
                    }
                }
                // 💾 خطوة الحفظ في قاعدة البيانات للميديا
                if (newestFile != null) {
                    Log.d("BugTracker", "File matched successfully: ${newestFile?.absolutePath}")

                    val finalPath = newestFile?.absolutePath
                    val finalType = if (finalPath != null) text else "$text ⚠️ (جاري التحميل/مفقود)"

                    val deletedMessage = DeletedMessage(
                        senderName = senderName,
                        messageText = text,
                        timestamp = System.currentTimeMillis(),
                        messageType = finalType,
                        mediaFilePath = finalPath,
                        isDeleted = false,
                        isViewOnce = false
                    )

                    // 📑 استدعي الـ DAO الخاص بك هنا للحفظ في قاعدة بيانات Room، مثل:
                    try {
                        val db = AppDatabase.getDatabase(applicationContext)
                        db.messageDao().insertMessage(deletedMessage) // ⚠️ تذكر: ضع الاسم الصحيح לדالة الـ insert كما فعلت في قسم النصوص
                        Log.d("BugTracker", "✅ تم حفظ الميديا (Voice/Video) في الداتابيز بنجاح!")
                    } catch (e: Exception) {
                        Log.e("BugTracker", "❌ خطأ في حفظ الميديا: ${e.message}")
                    }

                } else {
                    Log.e("BugTracker", "Media file not found in storage (Dropped or Pending).")
                }
            }
        } else {

         */
                // 💬 رسالة نصية عادية (ليست ميديا): يتم حفظها فوراً بدون الحاجة للبحث في المجلدات
                serviceScope.launch {
                    val deletedMessage = DeletedMessage(
                        senderName = senderName,
                        messageText = text,
                        timestamp = System.currentTimeMillis(),
                        messageType = "Text",
                        mediaFilePath = null,
                        isDeleted = false,
                        isViewOnce = false
                    )
                    // 📑 استدعي الـ DAO الخاص بك هنا لحفظ النص، مثل:
                    try {
                        val db = AppDatabase.getDatabase(applicationContext)
                        db.messageDao().insertMessage(deletedMessage)
                    } catch (e: Exception) {
                        Log.e("BugTracker", "❌ خطأ في حفظ الميديا المفقودة: ${e.message}")
                    }

                }
            }
        }

        override fun onDestroy() {
            super.onDestroy()
            // 🛑 تنظيف الـ Scope وإلغاء العمليات المعلقة عند إغلاق الخدمة لحماية النظام
            serviceScope.cancel()
        }
    }
}

/*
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


                    // 👇 🌟 انطلاق الصياد القناص الشامل 🌟 👇
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        kotlinx.coroutines.delay(3500L) // انتظار 3.5 ثانية لتحميل الملف

                        // 🚀 تغطية كل المسارات (أندرويد قديم، جديد، فيديو، صور، فويس)
                        val dirsToHunt = listOf(
                            // مسارات أندرويد 11+
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs"),
                            File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video"),
                            // مسارات واتساب بزنس
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes"),
                            File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Video"),
                            // مسارات أندرويد 10 وما دون (Legacy)
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Images"),
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Voice Notes"),
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Animated Gifs"),
                            File("/storage/emulated/0/WhatsApp/Media/WhatsApp Video")
                        )

                        var newestFile: File? = null
                        var maxTime = 0L

                        Log.d("BugTracker", "🔍 Sniper started hunting...")

                        for (dir in dirsToHunt) {
                            // فحص هل المجلد موجود فعلاً ويحق لنا قراءته؟
                            if (dir.exists() && dir.canRead()) {
                                if (dir.name.contains("Voice Notes")) {
                                    val newestSubDir = dir.listFiles { it.isDirectory }?.maxByOrNull { it.lastModified() }
                                    newestSubDir?.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }?.forEach { f ->
                                        if (f.lastModified() > maxTime) {
                                            maxTime = f.lastModified()
                                            newestFile = f
                                        }
                                    }
                                } else {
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
                            Log.d("BugTracker", "🎯 SNIPER FOUND FILE: ${newestFile!!.absolutePath}")
                            val timeDiff = System.currentTimeMillis() - maxTime

                            if (timeDiff < 20000) { // إذا كان الملف جديداً (أقل من 20 ثانية)
                                val currentFilePath = newestFile!!.absolutePath
                                val lastSaved = recentNotifications["LAST_SAVED_FILE"] as? String ?: ""
                                val lastSavedTime = recentNotifications["LAST_SAVED_TIME"] as? Long ?: 0L
                                val currentTime = System.currentTimeMillis()

                                if (currentFilePath == lastSaved && (currentTime - lastSavedTime) < 5000) {
                                    Log.d("BugTracker", "🚫 Ignored duplicate: ${newestFile!!.name}")
                                } else {
                                    recentNotifications["LAST_SAVED_FILE"] = currentFilePath
                                    recentNotifications["LAST_SAVED_TIME"] = currentTime
                                    Log.d("BugTracker", "✅ Passing to Correlation Engine: ${newestFile!!.name}")
                                    CorrelationEngine(applicationContext).onFileDropped(currentFilePath, "WhatsApp Media")
                                }
                            } else {
                                Log.e("BugTracker", "⏳ File found, but it's too old! Ignoring.")
                            }
                        } else {
                            Log.e("BugTracker", "❌ Sniper found NO FILES! (Check App Permissions or WhatsApp Path)")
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

 */