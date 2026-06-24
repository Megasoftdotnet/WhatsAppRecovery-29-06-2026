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

    /*
     * Return the inserted row ID.
     *
     * With IGNORE, Room returns -1 when the row was not inserted
     * because of a primary-key or unique-column conflict.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessage(
        message: DeletedMessage
    ): Long

    @Update
    suspend fun updateMessage(
        message: DeletedMessage
    )

    @Query(
        """
        SELECT *
        FROM deleted_messages
        ORDER BY timestamp DESC
        """
    )
    suspend fun getAllMessages(): List<DeletedMessage>

    /*
     * Show:
     * 1. Deleted messages.
     * 2. All messages when includeAll = 1.
     * 3. Captured media that has already been copied, even when it has
     *    not yet been marked as deleted.
     *
     * The third condition is what allows Nancy's newly captured voice
     * message to appear immediately.
     */
    @Query(
        """
        SELECT *
        FROM deleted_messages
        WHERE id IN (
            SELECT MAX(id)
            FROM deleted_messages
            WHERE (
                isDeleted = 1
                OR :includeAll = 1
                OR mediaFilePath IS NOT NULL
            )
            AND LOWER(senderName) NOT LIKE '%whatsapp%'
            AND LOWER(senderName) NOT LIKE '%wa business%'
            AND senderName NOT IN (
                'WhatsApp Media',
                'New WhatsApp Media'
            )
            GROUP BY senderName
        )
        ORDER BY timestamp DESC
        """
    )
    fun getFilteredSendersFlow(
        includeAll: Int
    ): Flow<List<DeletedMessage>>

    @Query("DELETE FROM pending_notifications")
    suspend fun clearAllPendingNotifications()

    @Query(
        """
        SELECT *
        FROM pending_notifications
        WHERE timestamp <= :currentTime
        ORDER BY timestamp DESC
        LIMIT 1
        """
    )
    suspend fun getLatestPendingNotification(
        currentTime: Long
    ): PendingNotification?

    @Delete
    suspend fun deletePending(
        pendingNotification: PendingNotification
    )

    /*
     * Captured media is shown even when isDeleted is still false.
     */
    @Query(
        """
        SELECT *
        FROM deleted_messages
        WHERE (
            senderName = :sender
            OR senderName LIKE :sender || ':%'
        )
        AND (
            isDeleted = 1
            OR :includeAll = 1
            OR mediaFilePath IS NOT NULL
        )
        ORDER BY timestamp ASC
        """
    )
    fun getMessagesForSenderFlow(
        sender: String,
        includeAll: Int
    ): Flow<List<DeletedMessage>>

    /*
     * The NotificationService saves MediaKind.VOICE using:
     *
     * messageType = "VOICE"
     *
     * Therefore this query must explicitly support VOICE.
     */
    @Query(
        """
        SELECT *
        FROM deleted_messages
        WHERE (
            UPPER(messageType) = 'VOICE'
            OR LOWER(messageType) = 'audiomessage'
            OR LOWER(messageType) = 'audio'
            OR LOWER(messageText) LIKE '%voice message%'
            OR LOWER(messageText) LIKE '%voice note%'
            OR messageText LIKE '%رسالة صوتية%'
            OR messageText LIKE '%مقطع صوتي%'
            OR messageText LIKE '%🎤%'
            OR messageText LIKE '%🎙️%'
        )
        AND (
            isDeleted = 1
            OR :includeAll = 1
            OR mediaFilePath IS NOT NULL
        )
        ORDER BY timestamp DESC
        """
    )
    fun getVoiceMessagesFlow(
        includeAll: Int
    ): Flow<List<DeletedMessage>>

    @Query("DELETE FROM deleted_messages WHERE id = :id")
    suspend fun deleteMessageById(id: Int)

    @Query("DELETE FROM deleted_messages")
    suspend fun deleteAllMessages()

    @Query(
        """
        DELETE FROM deleted_messages
        WHERE senderName = :senderName
        OR senderName LIKE :senderName || ':%'
        """
    )
    suspend fun deleteMessagesBySender(
        senderName: String
    )

    @Query(
        """
        SELECT *
        FROM deleted_messages
        WHERE (
            senderName = :sender
            OR senderName LIKE :sender || ':%'
        )
        AND isDeleted = 0
        ORDER BY timestamp DESC
        LIMIT 1
        """
    )
    suspend fun getLatestActiveMessageFromSender(
        sender: String
    ): DeletedMessage?

    @Query(
        """
        SELECT *
        FROM deleted_messages
        WHERE isDeleted = 0
        AND timestamp >= :startTime
        ORDER BY timestamp DESC
        LIMIT 1
        """
    )
    suspend fun getMostRecentMessage(
        startTime: Long
    ): DeletedMessage?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPending(
        notification: PendingNotification
    ): Long

    @Query(
        """
        SELECT *
        FROM pending_notifications
        WHERE timestamp >= :startTime
        AND timestamp <= :endTime
        ORDER BY timestamp DESC
        LIMIT 1
        """
    )
    suspend fun findMatchingNotification(
        startTime: Long,
        endTime: Long
    ): PendingNotification?

    @Query(
        """
        DELETE FROM pending_notifications
        WHERE timestamp < :expirationTime
        """
    )
    suspend fun purgeExpiredPending(
        expirationTime: Long
    )
}