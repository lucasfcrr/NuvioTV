package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.nuvio.tv.domain.model.Subtitle

class SubtitleTranslationProgressTest {
    @Test
    fun partialWithProgressLine() {
        val body = "1\n00:00:01,000 --> 00:00:02,000\nOi\n\n2\n00:30:01,000 --> 04:00:00,000\n" +
            "TRADUÇÃO EM ANDAMENTO\nProgresso: 54% (500/923 falas) · traduzido até 00:30:00\nRecarregue"
        val status = SubtitleTranslationProgress.parse(body)!!
        assertEquals(54, status.percent)
        assertEquals("00:30:00", status.translatedUntil)
        assertEquals("Traduzindo legenda: 54%", SubtitleTranslationProgress.label(status))
    }

    @Test
    fun loadingCueWithoutProgressIsZero() {
        val status = SubtitleTranslationProgress.parse("1\n00:00:00,000 --> 04:00:00,000\nTRANSLATION IN PROGRESS\nClick to reload")!!
        assertEquals(0, status.percent)
        assertNull(status.translatedUntil)
    }

    @Test
    fun concurrencyErrorIsQueuedNotComplete() {
        val status = SubtitleTranslationProgress.parse(
            "1\n00:00:00,000 --> 04:00:00,000\nMuitas traduções simultâneas para este usuário (limite: 3).\nPor favor, aguarde"
        )!!
        assertTrue(status.queued)
        assertEquals("Legenda na fila: aguardando outra tradução terminar", SubtitleTranslationProgress.label(status))
    }

    @Test
    fun completeSubtitleHasNoStatus() {
        assertNull(SubtitleTranslationProgress.parse("1\n00:00:01,000 --> 00:00:02,000\nProgresso do personagem: 50%"))
    }

    @Test
    fun onlyTranslateUrlsAreWatched() {
        assertTrue(SubtitleTranslationProgress.isTranslationUrl("https://subs.lucasbay.online/addon/x/v1/translate/abc/pob"))
        assertFalse(SubtitleTranslationProgress.isTranslationUrl("https://subs.lucasbay.online/addon/x/subtitle/abc/pob.srt"))
    }

    @Test
    fun translateButtonsAreNeverAutoSelectable() {
        fun sub(id: String, url: String, lang: String) = Subtitle(id = id, url = url, lang = lang, addonName = "SubMaker", addonLogo = null)
        val button = sub("translate_123_to_pob", "https://subs/addon/x/v1/translate/123/pob.srt", "Make Portuguese (Brazil)")
        val ready = sub("ready_123_pob", "https://subs/addon/x/translate/123/pob.srt?videoId=tt1:1:2", "pob")
        val native = sub("456", "https://subs/addon/x/v1/subtitle/456/pob.srt", "pob")
        assertTrue(button.isOnDemandTranslation())
        assertFalse(ready.isOnDemandTranslation())
        assertTrue(ready.isAddonTranslationUrl())
        assertEquals(listOf("ready_123_pob", "456"), listOf(button, ready, native).autoSelectable().map { it.id })
    }
}
