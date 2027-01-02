package app.tiviate

import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.sync.PlaylistSyncer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Play the existing 12 s ClearKey fixture through the actual device MediaDrm and MediaCodec. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class KodiVodPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val graph = (instrumentation.targetContext.applicationContext as TiviateApp).graph
    @Test fun directMovie() = checkPlayback(episode = false)
    @Test fun directEpisode() = checkPlayback(episode = true)

    private fun checkPlayback(episode: Boolean) {
        val server = FixtureServer().start()
        val title = if (episode) "type=\"series\",Show S01E01" else "type=\"movie\",Film"
        val list = """
            #EXTM3U
            #EXTINF:-1 $title
            #KODIPROP:inputstream.adaptive.manifest_type=mpd
            #KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey
            #KODIPROP:inputstream.adaptive.license_key=${FixtureServer.DRM_KID}:${FixtureServer.DRM_KEY}
            ${server.url("/drm/manifest")}
        """.trimIndent()
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            val play = runBlocking {
                val id = graph.db.playlists().insert(PlaylistEntity(name = "Test", type = PlaylistType.M3U_FILE, url = "test.m3u"))
                val sync = PlaylistSyncer(graph.db, graph.http, { list.byteInputStream() })
                assertEquals(0, sync.sync(id).channels)
                val p = graph.db.playlists().get(id)!!
                if (episode) {
                    val s = graph.db.vod().findSeries(id, "Show").single()
                    val e = graph.library.seriesInfo(p, s.seriesId).episodes.single()
                    graph.library.episodePlay(p, s.seriesId, s.name, e, null, 2_000)
                } else graph.library.moviePlay(p, graph.db.vod().findMovies(id, "Film").single(), 2_000)
            }
            val controller = graph.player
            instrumentation.runOnMainSync {
                controller.foreground = true
                controller.engine.player.setVideoSurface(surface)
                controller.playVod(play.url, play.itemKey, play.startAtMs, play.userAgent, playback = play.playback)
            }
            val engine = controller.engine
            fun playingAfter(at: Long) {
                val end = SystemClock.elapsedRealtime() + 25_000
                while (SystemClock.elapsedRealtime() < end) {
                    var ok = false
                    instrumentation.runOnMainSync {
                        val seek = engine.seekInfo()
                        ok = engine.state.value.isPlaying && seek != null && !seek.live &&
                            seek.durationMs in 11_900..12_200 && seek.positionMs >= at &&
                            (engine.player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    }
                    if (ok) return
                    SystemClock.sleep(100)
                }
                throw AssertionError("Playback at $at failed: ${engine.state.value}")
            }
            playingAfter(2_100)
            instrumentation.runOnMainSync {
                assertTrue(engine.player.currentPosition in 2_000..6_999)
                engine.seekTo(8_000)
            }
            playingAfter(8_200)
        } finally {
            instrumentation.runOnMainSync {
                graph.player.stopVod()
                graph.player.engine.player.clearVideoSurface(surface)
            }
            surface.release()
            texture.release()
            server.shutdown()
        }
    }
}
