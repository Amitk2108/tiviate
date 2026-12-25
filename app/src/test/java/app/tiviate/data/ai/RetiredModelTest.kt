package app.tiviate.data.ai

import androidx.test.core.app.ApplicationProvider
import app.tiviate.TiviateApp
import app.tiviate.data.AppSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Reports 417, 423-428: Gemini retired the chosen model ("no longer available to new users") and named another. */
@RunWith(RobolectricTestRunner::class)
class RetiredModelTest {
    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val server = MockWebServer()
    private val asked = mutableListOf<String>()

    private fun gemini(working: Set<String>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.endsWith("/models") -> MockResponse().setBody(
                    """{"data":[{"id":"models/gemini-2.5-flash"},{"id":"models/gemini-2.5-pro"},{"id":"models/gemini-3.5-flash-lite"},{"id":"models/gemini-3.5-flash"},{"id":"models/gemini-3.8-flash"}]}""",
                )
                else -> {
                    val model = JSONObject(request.body.readUtf8()).getString("model")
                    asked += model
                    if (model in working) {
                        MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"Hello"},"finish_reason":"stop"}]}""")
                    } else {
                        MockResponse().setResponseCode(404).setBody(
                            """{"error":{"message":"This model $model is no longer available to new users. Please update your code to use models/gemini-3.5-flash-lite for the latest features and improvements."}}""",
                        )
                    }
                }
            }
        }
        server.start()
        runBlocking {
            app.graph.settings.update {
                AppSettings().copy(aiService = AiService.GEMINI, aiKey = "k", aiAddress = server.url("/v1").toString(), aiModel = "models/gemini-2.5-flash")
            }
        }
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun theModelTheServiceNamesIsUsedAndKept() = runBlocking {
        gemini(working = setOf("models/gemini-3.5-flash-lite"))
        val turn = Assistant(app.graph, app).ask("hi")
        assertNull(turn.error)
        assertEquals("Hello", turn.answer)
        assertEquals(listOf("models/gemini-2.5-flash", "models/gemini-3.5-flash-lite"), asked)
        assertEquals("models/gemini-3.5-flash-lite", app.graph.settings.settings.first().aiModel)
    }

    @Test
    fun whenTheNamedOneFailsTooTheNewestOtherIsTried() = runBlocking {
        gemini(working = setOf("models/gemini-3.8-flash"))
        val turn = Assistant(app.graph, app).ask("hi")
        assertNull(turn.error)
        assertEquals(listOf("models/gemini-2.5-flash", "models/gemini-3.5-flash-lite", "models/gemini-3.8-flash"), asked)
        assertEquals("models/gemini-3.8-flash", app.graph.settings.settings.first().aiModel)
    }

    @Test
    fun nothingWorksSoTheViewerIsAskedToChoose() = runBlocking {
        gemini(working = emptySet())
        val turn = Assistant(app.graph, app).ask("hi")
        assertEquals(AiException.Kind.MODEL, turn.error?.kind)
        assertTrue("a few models tried, not the whole list: $asked", asked.size in 2..4)
    }
}
