package com.example.whatsapprecovery

import androidx.room.Dao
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
}