package app.tiviate.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class I18nTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun backToEnglish() = I18n.use(context, "en")

    /** A device in Portuguese gets European Portuguese, except in Brazil (pull request #11). */
    @Test
    fun portugueseOutsideBrazilIsEuropeanPortuguese() {
        assertEquals("pt-PT", I18n.tagFor(Locale("pt", "PT")))
        assertEquals("pt-PT", I18n.tagFor(Locale("pt")))
        assertEquals("pt-BR", I18n.tagFor(Locale("pt", "BR")))
        assertEquals("de", I18n.tagFor(Locale.GERMANY))
    }

    /** Reddit (LAUNCHdano): American English says "program"; other English devices keep "programme". */
    @Test
    fun americanEnglishSaysProgram() {
        assertEquals("en-US", I18n.tagFor(Locale.US))
        assertEquals("en", I18n.tagFor(Locale.UK))
        I18n.use(context, "en-US")
        assertEquals("No program information", t("No programme information"))
        assertEquals("Favorites", t("Favorites"))
        I18n.use(context, "en")
        assertEquals("No programme information", t("No programme information"))
    }

    @Test
    fun upmixHasALabelAndAnExplanationInEveryNonEnglishLanguage() {
        val label = "Upmix stereo to 5.1"
        val help = "Requires 5.1 PCM output. Passthrough skips the effect. Tunneling is suspended while upmix is on."
        for ((tag, _) in I18n.LANGUAGES) {
            if (tag == "en" || tag == "en-US") continue
            I18n.use(context, tag)
            assertTrue(tag, t(label) != label && t(label).contains("5.1"))
            assertTrue(tag, t(help) != help && t(help).contains("PCM"))
        }
    }

    @Test
    fun europeanPortugueseIsOfferedAndLoads() {
        assertTrue(I18n.LANGUAGES.any { it.first == "pt-PT" })
        I18n.use(context, "pt-PT")
        assertEquals("Prima Voltar novamente para sair", t("Press Back again to exit"))
    }

    @Test
    fun mcpStringsExistInEveryNonEnglishLanguage() {
        val label = "MCP server"
        val skillLabel = "Skill server (REST API)"
        val caption = "Lets an external AI assistant on your Wi-Fi configure and control Tiviate using your fixed code. Off by default; turn off when not needed."
        val requireCode = "Set a fixed code first (at least 6 digits)."
        val restoreNotice = "Sent from a device on your network. It replaces the playlists, favourites and settings on this TV."
        for ((tag, _) in I18n.LANGUAGES) {
            if (tag == "en" || tag == "en-US") continue
            I18n.use(context, tag)
            assertTrue(tag, t(label).contains("MCP"))
            assertTrue(tag, t(skillLabel) != skillLabel && t(skillLabel).contains("REST"))
            assertTrue(tag, t(caption) != caption && t(caption).isNotBlank())
            assertTrue(tag, t(requireCode) != requireCode && t(requireCode).contains("6"))
            assertTrue(tag, t(restoreNotice) != restoreNotice && t(restoreNotice).isNotBlank())
        }
    }
}
