package com.lumvane.android.sub

import androidx.room.Room
import com.lumvane.android.config.model.TrojanBean
import com.lumvane.android.data.AppDatabase
import com.lumvane.android.data.AppSettings
import com.lumvane.android.data.PlainCipher
import com.lumvane.android.data.Repositories
import com.lumvane.android.data.SecretBox
import com.lumvane.android.data.SecretCipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefreshStorageTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        SecretBox.migrationStarted.set(true)
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .addCallback(AppDatabase.SeedCallback)
            .build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun failedSubscriptionWriteRestoresExistingProfiles() = runBlocking {
        val repos = Repositories(db, object : SecretCipher by PlainCipher {
            override fun encrypt(plain: String): String {
                check("192.0.2.2" !in plain) { "Profile write failed" }
                return plain
            }
        })
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("trojan://pw@192.0.2.2:443#New"))
            val id = repos.groups.create("Group", server.url("/sub").toString())
            val old = repos.profiles.add(id, "Old", TrojanBean(server = "192.0.2.1", serverPort = 443))
            val before = repos.groups.get(id)

            val result = SubscriptionUpdater(repos).updateGroup(id, AppSettings(subClear = true))

            assertEquals("Profile write failed", assertNotNull(result.exceptionOrNull()).message)
            assertEquals(listOf(old), repos.profiles.getByGroup(id).map { it.id })
            assertEquals(before, repos.groups.get(id))
        }
    }

    @Test
    fun subscriptionResponseIsDiscardedWhenUrlChanges() = runBlocking {
        val repos = Repositories(db, PlainCipher)
        MockWebServer().use { server ->
            val id = repos.groups.create("Group", server.url("/old").toString())
            val newUrl = server.url("/new").toString()
            val old = repos.profiles.add(id, "Old", TrojanBean(server = "192.0.2.1", serverPort = 443))
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path != "/old") return MockResponse().setResponseCode(404)
                    runBlocking {
                        val group = checkNotNull(repos.groups.get(id))
                        repos.groups.update(group.copy(url = newUrl))
                    }
                    return MockResponse().setBody("trojan://pw@192.0.2.2:443#New")
                }
            }

            val result = SubscriptionUpdater(repos).updateGroup(id, AppSettings(subClear = true))

            assertIs<RefreshSourceChangedException>(result.exceptionOrNull())
            assertEquals(listOf(old), repos.profiles.getByGroup(id).map { it.id })
            assertEquals(newUrl, repos.groups.get(id)?.url)
        }
    }

    @Test
    fun remoteRouteResponseIsDiscardedWhenRouteBecomesLocal() = runBlocking {
        val repos = Repositories(db, PlainCipher)
        val id = repos.routes.createProfile("Local name")
        val remote = checkNotNull(repos.routes.getProfile(id))
            .copy(isRemote = true, remoteUrl = "https://example.com/route")
        repos.routes.updateProfile(remote)

        val result = RemoteRouteUpdater(repos) {
            repos.routes.updateProfile(remote.copy(isRemote = false, isRaw = true, rawRoute = "{}"))
            """[{"domain":["example.com"],"action":"route","outbound":"direct"}]"""
        }.update(id)

        assertIs<RefreshSourceChangedException>(result.exceptionOrNull())
        val current = checkNotNull(repos.routes.getProfile(id))
        assertEquals(true, current.isRaw)
        assertEquals("{}", current.rawRoute)
        assertEquals(0, repos.routes.getRules(id).size)
    }

    @Test
    fun remoteRouteRefreshesFromDifferentInstancesAreSerialized() = runBlocking {
        val repos = Repositories(db, PlainCipher)
        val id = repos.routes.createProfile("Remote")
        val route = checkNotNull(repos.routes.getProfile(id))
        repos.routes.updateProfile(route.copy(isRemote = true, remoteUrl = "https://example.com/route"))
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val first = async {
            RemoteRouteUpdater(repos) {
                firstStarted.complete(Unit)
                releaseFirst.await()
                """[{"domain":["old.example.com"],"action":"route","outbound":"direct"}]"""
            }.update(id)
        }
        firstStarted.await()
        val second = async {
            RemoteRouteUpdater(repos) {
                secondStarted.complete(Unit)
                """[{"domain":["new.example.com"],"action":"route","outbound":"direct"}]"""
            }.update(id)
        }
        val earlyStart = withTimeoutOrNull(250) { secondStarted.await() }
        releaseFirst.complete(Unit)
        first.await().getOrThrow()
        second.await().getOrThrow()

        assertNull(earlyStart)
        assertEquals(listOf("new.example.com"), repos.routes.getRules(id).single().domain)
    }
}
