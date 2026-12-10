package com.lumvane.android.data

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@SQLiteMode(SQLiteMode.Mode.LEGACY)
class TrafficStatsRepositoryTest {
    @Test
    fun recordsMinutesAndMergesSuccessiveRollupsOnLegacySqlite() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
        try {
            val traffic = Repositories(db, PlainCipher).traffic
            val hour = 360_000L
            val morning = hour + 60
            val later = hour + 1_800
            traffic.addConfigTraffic(1, 10, 20, morning)
            traffic.addConfigTraffic(1, 3, 5, morning)
            traffic.addConfigTraffic(1, 7, 9, later)
            traffic.addConfigTraffic(2, 1, 2, later)
            traffic.addAppTraffic("com.example.first", 2, 3, morning)
            traffic.addAppTraffic("com.example.first", 5, 7, morning)
            traffic.addAppTraffic("com.example.first", 11, 13, later)
            traffic.addAppTraffic("com.example.second", 1, 2, later)
            assertEquals(listOf(ConfigUsage(1, 13, 25)), traffic.configUsage(morning, later))
            assertEquals(listOf(AppUsage("com.example.first", 7, 10)), traffic.appUsage(morning, later))

            val cutoff = hour + TrafficStatsRepository.MINUTE_WINDOW_SECS
            traffic.maintain(retentionDays = 30, nowSecs = cutoff + 120)
            assertEquals(listOf(ConfigUsage(1, 13, 25)), traffic.configUsage(hour, morning))
            assertEquals(listOf(AppUsage("com.example.first", 7, 10)), traffic.appUsage(hour, morning))

            repeat(2) { traffic.maintain(retentionDays = 30, nowSecs = cutoff + 3_600) }
            assertEquals(
                listOf(ConfigUsage(1, 20, 34), ConfigUsage(2, 1, 2)),
                traffic.configUsage(hour, hour + 3_600).sortedBy { it.profileId },
            )
            assertEquals(
                listOf(AppUsage("com.example.first", 18, 23), AppUsage("com.example.second", 1, 2)),
                traffic.appUsage(hour, hour + 3_600).sortedBy { it.processName },
            )
        } finally {
            db.close()
        }
    }
}
