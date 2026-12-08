package com.qiyu.browser.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/** 一条 AI 调用用量记录。 */
@Entity(tableName = "usage_stats", indices = [Index("ts"), Index("provider"), Index("model")])
data class UsageStats(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long = System.currentTimeMillis(),
    val provider: String,
    val model: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val totalTokens: Int,
    val cachedTokens: Int = 0
)

/** 聚合行：分组名 + 次数 + token 合计。 */
data class AggRow(val grp: String, val cnt: Int, val tokens: Long)

@Dao
interface UsageStatsDao {
    @Insert
    suspend fun insert(u: UsageStats)

    @Query("SELECT COUNT(*) FROM usage_stats")
    suspend fun totalCount(): Int

    @Query("SELECT COALESCE(SUM(totalTokens),0) FROM usage_stats")
    suspend fun totalTokens(): Long

    @Query("SELECT COALESCE(SUM(promptTokens),0) FROM usage_stats")
    suspend fun totalPrompt(): Long

    @Query("SELECT COALESCE(SUM(completionTokens),0) FROM usage_stats")
    suspend fun totalCompletion(): Long

    @Query("SELECT provider AS grp, COUNT(*) AS cnt, COALESCE(SUM(totalTokens),0) AS tokens FROM usage_stats GROUP BY provider ORDER BY tokens DESC")
    suspend fun byProvider(): List<AggRow>

    @Query("SELECT model AS grp, COUNT(*) AS cnt, COALESCE(SUM(totalTokens),0) AS tokens FROM usage_stats GROUP BY model ORDER BY tokens DESC")
    suspend fun byModel(): List<AggRow>

    @Query("SELECT * FROM usage_stats ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<UsageStats>

    @Query("SELECT * FROM usage_stats WHERE ts >= :since ORDER BY ts DESC")
    suspend fun sinceTs(since: Long): List<UsageStats>

    @Query("DELETE FROM usage_stats")
    suspend fun clear()
}
