package app.tiviate.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.yaml.snakeyaml.Yaml

/**
 * The phone link's API is documented in docs/openapi.yaml (GitHub #140); this keeps the document
 * true: it parses as OpenAPI, it names the endpoints PhoneLink serves, its answers are the ones
 * PhoneLink sends, its fields are the ones the pages send and read, its models are the JSON the
 * code builds, and its actions are exactly the branches of the code that handle them, both ways.
 */
class OpenApiSpecTest {

    private val organiser = "src/main/java/app/tiviate/data/PhoneOrganiser.kt"
    private val assistant = "src/main/java/app/tiviate/ui/assistant/AssistantScreen.kt"
    private val sync = "src/main/java/app/tiviate/data/backup/DeviceSyncManager.kt"
    private val phoneLink = "src/main/java/app/tiviate/data/PhoneLink.kt"

    /** Tests run from app/ (and sometimes the repo root): look in each place the file may start from. */
    private fun file(path: String): File = listOf(path, "../$path", "app/$path").map(::File).firstOrNull { it.exists() }
        ?: throw AssertionError("$path not found")

    private fun spec(): Map<*, *> = Yaml().load(file("docs/openapi.yaml").readText()) as Map<*, *>

    private fun Map<*, *>.at(vararg keys: String): Any {
        var here: Any? = this
        for (k in keys) here = (here as Map<*, *>)[k] ?: throw AssertionError("openapi.yaml has no ${keys.joinToString(".")}")
        return here!!
    }

    private fun strings(value: Any?): Set<String> = (value as? List<*>)?.map { it.toString() }?.toSet().orEmpty()

    /** The strings before `->` in the part of [path] that handles the phone's actions. */
    private fun actions(path: String, after: String): Set<String> {
        val region = file(path).readText().substringAfter(after, "")
        assertTrue("$path no longer has \"$after\"", region.isNotEmpty())
        return Regex("""^\s*"(\w+)" ->""", RegexOption.MULTILINE).findAll(region).map { it.groupValues[1] }.toSet()
    }

    /** One branch's own text: from `"action" ->` to the next branch or `else ->`. */
    private fun branch(path: String, after: String, action: String): String {
        val region = file(path).readText().substringAfter(after, "")
        val start = Regex("""^\s*"$action" ->""", RegexOption.MULTILINE).find(region)
            ?: throw AssertionError("$path no longer has a \"$action\" branch")
        val end = Regex("""^\s*(?:"\w+"|else) ->""", RegexOption.MULTILINE).find(region, start.range.last + 1)
        return region.substring(start.range.last, end?.range?.first ?: region.length)
    }

    /** The JSON fields code puts in an answer: `put("name", …)`. */
    private fun putFields(body: String): Set<String> = Regex("""put\("(\w+)"""").findAll(body).map { it.groupValues[1] }.toSet()

    /** Every property a schema has, nested items and $refs included. */
    private fun properties(spec: Map<*, *>, name: String): Set<String> {
        val schemas = (spec["components"] as Map<*, *>)["schemas"] as Map<*, *>
        fun walk(schema: Any?): Set<String> {
            val s = schema as? Map<*, *> ?: return emptySet()
            (s["\$ref"] as? String)?.let { return walk(schemas[it.substringAfterLast('/')]) }
            val props = (s["properties"] as? Map<*, *>).orEmpty()
            return props.keys.map { it.toString() }.toSet() + walk(s["items"]) + props.values.flatMap { walk(it) }
        }
        return walk(schemas[name])
    }

    /** The paths PhoneLink answers: `path == "…"`. */
    private fun paths(): Set<String> =
        Regex("""path == "([^"]+)"""").findAll(file(phoneLink).readText()).map { it.groupValues[1] }.toSet()

    @Test
    fun theSpecIsAnOpenApiDocumentForThePhoneLink() {
        val spec = spec()
        assertTrue("an OpenAPI 3 document", (spec["openapi"] as String).startsWith("3."))
        assertEquals("Tiviate phone link", spec.at("info", "title"))
        assertEquals("the endpoints PhoneLink serves", paths(), (spec.at("paths") as Map<*, *>).keys)
        assertTrue("the page is a GET", spec.at("paths", "/", "get") is Map<*, *>)
        assertTrue("sending is a POST", spec.at("paths", "/send", "post") is Map<*, *>)
        assertTrue("commands are a POST", spec.at("paths", "/api", "post") is Map<*, *>)
    }

    /** The OpenAPI contract itself (swagger-parser): a 3.0 document whose structure and $refs are all valid. */
    @Test
    fun theSpecFollowsTheOpenApiContract() {
        val result = io.swagger.v3.parser.OpenAPIV3Parser().readContents(file("docs/openapi.yaml").readText(), null, null)
        org.junit.Assert.assertNotNull("parsed as OpenAPI", result.openAPI)
        assertEquals("no problem with the document", emptyList<String>(), result.messages)
        assertEquals("the version PhoneLink's tools understand", "3.0.3", result.openAPI.openapi)
    }

    /** Every answer documented is one PhoneLink sends, and every one it sends is documented. */
    @Test
    fun everyDocumentedAnswerIsOnePhoneLinkSends() {
        val sent = Regex("""respond\(out, (\d+)""").findAll(file(phoneLink).readText()).map { it.groupValues[1] }.toSet()
        assertTrue("PhoneLink answers something", sent.isNotEmpty())
        val documented = mutableSetOf<String>()
        for ((path, item) in (spec()["paths"] as Map<*, *>)) {
            for ((method, operation) in (item as Map<*, *>)) {
                val codes = ((operation as Map<*, *>)["responses"] as Map<*, *>).keys.map { it.toString() }.toSet()
                assertTrue("$method $path documents $codes", sent.containsAll(codes))
                documented += codes
            }
        }
        assertEquals("every answer PhoneLink sends is documented", sent, documented)
    }

    /**
     * The documented actions are exactly the ones the code takes: the organiser, assistant and
     * Wi-Fi sync branches. A new branch without its line in the document, or a line for one that
     * went, fails here.
     */
    @Test
    fun theDocumentedActionsAreTheOnesTheCodeHandles() {
        val documented = strings(spec().at("components", "schemas", "ApiForm", "properties", "action", "enum"))
        val handled = actions(organiser, "class PhoneOrganiser") + actions(assistant, "PhoneLink.Form.ASK") + actions(sync, "inner class LanHost")
        assertEquals(handled, documented)
    }

    /**
     * The request fields documented are the ones the code sends and reads. The pages' inputs (and
     * the two fields their script fills in) are /send; what the action handlers index is /api.
     */
    @Test
    fun theDocumentedFieldsAreTheOnesTheCodeSendsAndReads() {
        val spec = spec()
        val page = file(phoneLink).readText()
        val sent = Regex("""field\((?:"[^"]*"|t\("[^"]*"\)), "(\w+)"""").findAll(page).map { it.groupValues[1] }.toSet() +
            Regex("""data\.set\('(\w+)'""").findAll(page).map { it.groupValues[1] }.toSet()
        assertEquals(
            "the /send fields",
            (spec.at("components", "schemas", "SendForm", "properties") as Map<*, *>).keys.map { it.toString() }.toSet() - "type",
            sent,
        )
        assertEquals(
            "the playlist types",
            strings(spec.at("components", "schemas", "SendForm", "properties", "type", "enum")),
            Regex("""name="type" value="(\w+)"""").findAll(page).map { it.groupValues[1] }.toSet(),
        )

        val handlers = listOf(organiser, assistant, sync).joinToString("\n") { file(it).readText() }
        val read = Regex("""(?:f|fields)\["(\w+)"\]""").findAll(handlers).map { it.groupValues[1] }.toSet() +
            Regex("""need\(f, "(\w+)"\)""").findAll(handlers).map { it.groupValues[1] }.toSet()
        assertEquals(
            "the /api fields",
            (spec.at("components", "schemas", "ApiForm", "properties") as Map<*, *>).keys.map { it.toString() }.toSet() - setOf("code", "action"),
            read - "action",
        )
    }

    /** The answer models documented are the JSON the code builds for them, field by field. */
    @Test
    fun theAnswerModelsAreTheDocumentedOnes() {
        val spec = spec()
        assertEquals("groups", properties(spec, "GroupsAnswer"), putFields(branch(organiser, "class PhoneOrganiser", "groups")))
        assertEquals("channels", properties(spec, "ChannelsAnswer"), putFields(branch(organiser, "class PhoneOrganiser", "channels")))
        assertEquals("favorite", properties(spec, "FavoriteAnswer"), putFields(branch(organiser, "class PhoneOrganiser", "favorite")))
        assertEquals("ask", properties(spec, "Answer"), putFields(branch(assistant, "PhoneLink.Form.ASK", "ask")))
        assertEquals("sync_put", properties(spec, "SyncError"), putFields(branch(sync, "inner class LanHost", "sync_put")))
    }
}
