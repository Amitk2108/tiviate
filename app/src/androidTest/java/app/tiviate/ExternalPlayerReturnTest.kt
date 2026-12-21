package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import app.tiviate.player.ExternalPlayer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reddit (Sir-3842): with "Always open channels in another player", coming back from VLC after a hiccup "switched back to
 * the built-in player". Back from another player, Tiviate's own player now stays off; without the setting it resumes (#86).
 */
@RunWith(AndroidJUnit4::class)
class ExternalPlayerReturnTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    private fun start(alwaysExternal: Boolean) {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, alwaysExternalPlayer = alwaysExternal) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    /** As [ExternalPlayer.open] does: another app takes the screen, then Back returns to Tiviate. */
    private fun handOffAndComeBack() {
        ExternalPlayer.handedOff = true
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @After
    fun tearDown() {
        ExternalPlayer.handedOff = false
        runBlocking { graph.settings.update { it.copy(alwaysExternalPlayer = false) } }
        scenario.close()
        fixtures.shutdown()
    }

    @Test
    fun backFromAnotherPlayerTiviatesOwnPlayerStaysOff() {
        start(alwaysExternal = true)
        handOffAndComeBack()
        Thread.sleep(4_000)
        assertNull("nothing plays in Tiviate", graph.player.engine.state.value.channelKey?.takeIf { graph.player.engine.state.value.isPlaying })
    }

    @Test
    fun withoutTheSettingTheChannelComesBack() {
        start(alwaysExternal = false)
        handOffAndComeBack()
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
    }
}
