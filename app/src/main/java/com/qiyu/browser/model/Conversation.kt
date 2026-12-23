package com.qiyu.browser.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations", indices = [Index("updatedAt")])
data class Conversation(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "ai_messages", indices = [Index("conversationId")])
data class AiMessage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: String,
    val content: String,
    val image: String? = null,
    val reasoning: String? = null,
    val sources: String? = null,   // JSON 数组：[{i,kind,url,title}]，本次联网用到的来源
    val createdAt: Long = System.currentTimeMillis()
)
