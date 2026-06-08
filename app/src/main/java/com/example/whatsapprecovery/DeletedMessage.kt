package com.example.whatsapprecovery

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "deleted_messages")
data class DeletedMessage(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    @ColumnInfo(name = "senderName") val senderName: String,
    @ColumnInfo(name = "messageText") val messageText: String,
    @ColumnInfo(name = "timestamp") val timestamp: Long,
    @ColumnInfo(name = "messageType") val messageType: String,
    @ColumnInfo(name = "mediaFilePath") val mediaFilePath: String?,
    @ColumnInfo(name = "isDeleted") val isDeleted: Boolean = false, // 👈 جرب حوّلها لـ Boolean إذا الـ DAO عندك عم يطلبها Boolean
    @ColumnInfo(name = "isViewOnce") val isViewOnce: Boolean = false
)