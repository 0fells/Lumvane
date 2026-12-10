package com.lumvane.android.ui.log

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import com.lumvane.android.R
import com.lumvane.android.config.model.TrojanBean
import com.lumvane.android.data.AppDatabase
import com.lumvane.android.data.PlainCipher
import com.lumvane.android.data.Repositories
import com.lumvane.android.ui.AppGraph
import com.lumvane.android.ui.theme.LumvaneTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xxhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StatsPanelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private var db: AppDatabase? = null
    private var queryExecutor: ExecutorService? = null

    @After
    fun tearDown() {
        db?.close()
        queryExecutor?.shutdownNow()
    }

    @Test
    fun monthlyStatsCanDisplayProfilesWithTheSameName() {
        val name = "Office"
        val database = Room.inMemoryDatabaseBuilder(compose.activity.application, AppDatabase::class.java)
            .addCallback(AppDatabase.SeedCallback)
            .build()
        db = database
        val repos = Repositories(database, PlainCipher)
        AppGraph.useRepositories(repos)
        runBlocking {
            val now = System.currentTimeMillis() / 1000
            for ((n, daysAgo) in listOf(1 to 10, 2 to 20)) {
                val id = repos.profiles.add(1, name, TrojanBean(server = "192.0.2.$n", serverPort = 443))
                val profile = checkNotNull(repos.profiles.get(id))
                repos.traffic.touchConfigMeta(profile, "Default")
                repos.traffic.addConfigTraffic(id, 64L * n, 128L * n, now - daysAgo * 86_400L)
            }
            repos.traffic.maintain(retentionDays = 30, nowSecs = now)
        }

        compose.setContent { LumvaneTheme(darkTheme = false, dynamicColor = false) { StatsPanel() } }
        val empty = compose.activity.getString(R.string.stats_empty)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(empty).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.stats_30d)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(name).fetchSemanticsNodes().size == 2 }
        compose.onAllNodesWithText(name).assertCountEquals(2)
        compose.onNodeWithText("Default · 192.0.2.1:443").assertIsDisplayed()
        compose.onNodeWithText("Default · 192.0.2.2:443").assertIsDisplayed()
    }

    @Test
    fun statsCanBeRetriedAfterADatabaseReadFailure() {
        val database = Room.inMemoryDatabaseBuilder(compose.activity.application, AppDatabase::class.java)
            .addCallback(AppDatabase.SeedCallback)
            .allowMainThreadQueries()
            .build()
        db = database
        val sql = database.openHelper.writableDatabase
        sql.execSQL("ALTER TABLE config_traffic RENAME TO unavailable_traffic")
        AppGraph.useRepositories(Repositories(database, PlainCipher))

        compose.setContent { LumvaneTheme(darkTheme = false, dynamicColor = false) { StatsPanel() } }
        val failure = compose.activity.getString(R.string.stats_load_failed)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(failure).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(failure).assertIsDisplayed()

        sql.execSQL("ALTER TABLE unavailable_traffic RENAME TO config_traffic")
        compose.onNodeWithText(compose.activity.getString(R.string.stats_retry)).performClick()
        val empty = compose.activity.getString(R.string.stats_empty)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(empty).assertIsDisplayed()
    }

    @Test
    fun changingPeriodShowsLoadingInsteadOfPreviousRows() {
        val pause = AtomicBoolean(false)
        val continueReading = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        queryExecutor = executor
        val database = Room.inMemoryDatabaseBuilder(compose.activity.application, AppDatabase::class.java)
            .addCallback(AppDatabase.SeedCallback)
            .setQueryExecutor { query ->
                executor.execute {
                    if (pause.get()) continueReading.await(10, TimeUnit.SECONDS)
                    query.run()
                }
            }
            .build()
        db = database
        val repos = Repositories(database, PlainCipher)
        AppGraph.useRepositories(repos)
        runBlocking {
            repos.traffic.addConfigTraffic(42, 64, 128, System.currentTimeMillis() / 1000 - 120)
        }

        compose.setContent { LumvaneTheme(darkTheme = false, dynamicColor = false) { StatsPanel() } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("#42").fetchSemanticsNodes().isNotEmpty() }
        pause.set(true)
        try {
            compose.onNodeWithText(compose.activity.getString(R.string.stats_7d)).performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.stats_loading)).assertIsDisplayed()
            compose.onNodeWithText("#42").assertDoesNotExist()
        } finally {
            continueReading.countDown()
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("#42").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("#42").assertIsDisplayed()
    }
}
