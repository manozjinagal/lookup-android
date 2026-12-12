package com.lookup.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryTest {

    @Test
    fun detectsHindi() {
        assertTrue(Dictionary.isHindi("खुशी"))
        assertFalse(Dictionary.isHindi("happy"))
    }

    @Test
    fun cleansSelection() {
        assertEquals("serendipity", Dictionary.cleanQuery("  “serendipity,”\n"))
        assertEquals("खुशी", Dictionary.cleanQuery("खुशी।"))
        assertEquals("ice cream", Dictionary.cleanQuery("ice   cream."))
        assertEquals("", Dictionary.cleanQuery(null))
    }

    @Test
    fun parsesDictionaryEntry() {
        val body = """
            [{"word":"run","phonetic":"/ɹʌn/",
              "phonetics":[{"text":"/ɹʌn/","audio":""},
                           {"text":"/ɹʌn/","audio":"https://example.com/run-uk.mp3"},
                           {"audio":"https://example.com/run-us.mp3"}],
              "meanings":[
                {"partOfSpeech":"verb","synonyms":["sprint"],
                 "definitions":[{"definition":"To move swiftly on foot.","example":"She runs every day.","synonyms":["jog"]},
                                {"definition":"To manage.","synonyms":[]},
                                {"definition":"To flow."},{"definition":"To work."},{"definition":"Fifth."}]},
                {"partOfSpeech":"noun","definitions":[{"definition":"An act of running."}]}]},
             {"word":"run","meanings":[{"partOfSpeech":"verb","definitions":[{"definition":"To move swiftly on foot."}]}]}]
        """.trimIndent()
        val entry = Dictionary.parseDictionary(body)
        assertNotNull(entry)
        entry!!
        assertEquals("run", entry.word)
        assertEquals("/ɹʌn/", entry.phonetic)
        assertEquals("https://example.com/run-us.mp3", entry.audioUrl)
        assertEquals(listOf("verb", "noun"), entry.groups.map { it.pos })
        val verb = entry.groups[0]
        assertEquals(4, verb.senses.size)
        assertEquals("She runs every day.", verb.senses[0].example)
        assertNull(verb.senses[1].example)
        assertEquals(listOf("sprint", "jog"), verb.synonyms)
    }

    @Test
    fun notFoundGivesNull() {
        assertNull(Dictionary.parseDictionary("""{"title":"No Definitions Found"}"""))
    }

    @Test
    fun parsesTranslationWithDictionary() {
        val body = """[[["दौड़ना","run",null,null,10]],[["verb",["चलाना","दौड़ना"],[["चलाना",["run"]]],"run",2],["noun",["दौड़"],[],"run",1]],"en"]"""
        val t = Dictionary.parseTranslation(body)
        assertEquals("दौड़ना", t.text)
        assertEquals(2, t.groups.size)
        assertEquals("verb", t.groups[0].pos)
        assertEquals(listOf("चलाना", "दौड़ना"), t.groups[0].words)
        assertEquals("क्रिया", Dictionary.hindiPos(t.groups[0].pos))
    }

    @Test
    fun joinsMultiLineTranslation() {
        val body = """[[["एक।\n","One.\n",null,null,3],["दो।","Two.",null,null,3]],null,"en"]"""
        assertEquals(listOf("एक।", "दो।"), Dictionary.parseTranslation(body).text.split('\n'))
    }
}
