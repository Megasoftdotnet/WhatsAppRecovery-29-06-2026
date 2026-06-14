package com.example.whatsapprecovery

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessage(message: DeletedMessage)

    @Update
    suspend fun updateMessage(message: DeletedMessage)

    @Query("SELECT * FROM deleted_messages ORDER BY timestamp DESC")
    suspend fun getAllMessages(): List<DeletedMessage>

    // 🌟 رجعت الاستعلام يستقبل Int كرمال يتوافق 100% مع الـ ViewModel عندك
    @Query("""
    SELECT * FROM deleted_messages 
    WHERE id IN (
        SELECT MAX(id) 
        FROM deleted_messages 
        WHERE (isDeleted = 1 OR :includeAll = 1) 
          AND LOWER(senderName) NOT LIKE '%whatsapp%' 
          AND LOWER(senderName) NOT LIKE '%wa business%' 
          AND senderName NOT IN ('WhatsApp Media', 'New WhatsApp Media')
        GROUP BY senderName
    )
    ORDER BY timestamp DESC
    """)
    fun getFilteredSendersFlow(includeAll: Int): Flow<List<DeletedMessage>>

    // 🌟 أمر مسح جميع الإشعارات العالقة من الجدول
    @Query("DELETE FROM pending_notifications")
    suspend fun clearAllPendingNotifications()

    // 🌟 دالة جلب أحدث إشعار ميديا معلق
    @Query("SELECT * FROM pending_notifications WHERE timestamp <= :currentTime ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestPendingNotification(currentTime: Long): PendingNotification?

    // 🌟 دالة حذف الإشعار بعد أن يتم ربطه بالملف بنجاح
    @Delete
    suspend fun deletePending(pendingNotification: PendingNotification)

    // 🌟 رجعت يستقبل Int لمنع أي Argument type mismatch
    @Query("""
    SELECT * FROM deleted_messages 
    WHERE (senderName = :sender OR senderName LIKE :sender || ':%') 
    AND (isDeleted = 1 OR :includeAll = 1) 
    ORDER BY timestamp ASC
    """)
    fun getMessagesForSenderFlow(sender: String, includeAll: Int): Flow<List<DeletedMessage>>

    // 🌟 رجعت يستقبل Int ودعمنا الـ messageType الجديد للفويسات تبع نانسي وسيمون
    @Query("""
    SELECT * FROM deleted_messages 
    WHERE (messageType = 'audioMessage' OR messageText LIKE '%🎙️ Voice message%' OR messageText LIKE '%رسالة صوتية%' OR messageText LIKE '%🎤%') 
    AND (isDeleted = 1 OR :includeAll = 1) 
    ORDER BY timestamp DESC
    """)
    fun getVoiceMessagesFlow(includeAll: Int): Flow<List<DeletedMessage>>

    @Query("DELETE FROM deleted_messages")
    suspend fun deleteAllMessages()

    @Query("DELETE FROM deleted_messages WHERE senderName = :senderName OR senderName LIKE :senderName || ':%'")
    suspend fun deleteMessagesBySender(senderName: String)

    @Query("""
        SELECT * FROM deleted_messages 
        WHERE (senderName = :sender OR senderName LIKE :sender || ':%') 
        AND isDeleted = 0 
        ORDER BY timestamp DESC 
        LIMIT 1
    """)
    suspend fun getLatestActiveMessageFromSender(sender: String): DeletedMessage?

// --- 🌟 NEW: Staging Queries for the Engine ---

    @Query("""
        SELECT * FROM deleted_messages 
        WHERE isDeleted = 0 
        AND timestamp >= :startTime 
        ORDER BY timestamp DESC 
        LIMIT 1
    """)
    suspend fun getMostRecentMessage(startTime: Long): DeletedMessage?

    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun insertPending(notification: PendingNotification): Long

    // This searches for a notification within a 10-second window
    @androidx.room.Query("""
        SELECT * FROM pending_notifications 
        WHERE timestamp >= :startTime AND timestamp <= :endTime 
        ORDER BY timestamp DESC LIMIT 1
    """)
    suspend fun findMatchingNotification(startTime: Long, endTime: Long): PendingNotification?

    // This cleans up old orphaned notifications so the database doesn't get heavy
    @androidx.room.Query("DELETE FROM pending_notifications WHERE timestamp < :expirationTime")
    suspend fun purgeExpiredPending(expirationTime: Long)


}