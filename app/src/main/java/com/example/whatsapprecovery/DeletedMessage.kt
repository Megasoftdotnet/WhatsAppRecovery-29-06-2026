package com.example.whatsapprecovery

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "messages_table")
data class DeletedMessage(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val senderName: String,
    val messageText: String,
    val timestamp: Long,
    val isDeleted: Int = 0,
    val messageType: String = "TEXT",
    val localFilePath: String? = null,

    // 🌟 غيّرنا هيدا السطر من Boolean لـ Int لمنع الـ Mismatch
    val isViewOnce: Int = 0  // 0 = False, 1 = True
)