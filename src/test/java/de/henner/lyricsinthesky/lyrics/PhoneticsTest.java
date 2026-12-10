package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class PhoneticsTest {
    @Test
    void koreanIsSpelledOutByTheRevisedRomanization() {
        assertEquals("saranghaeyo", Hangul.romanize("사랑해요"));
        assertEquals("hanguk", Hangul.romanize("한국"));
        // A final consonant before a vowel is spoken with it.
        assertEquals("meogeo", Hangul.romanize("먹어"));
        assertEquals("ilgeo", Hangul.romanize("읽어"));
        assertEquals("isseo", Hangul.romanize("있어"));
        assertEquals("joa", Hangul.romanize("좋아"));
        assertEquals("yeongwonhi", Hangul.romanize("영원히"));
        // Two ㄹ make "ll".
        assertEquals("molla", Hangul.romanize("몰라"));
        assertEquals("I love you, saranghae!", Hangul.romanize("I love you, 사랑해!"));
        assertTrue(Hangul.isSyllable("가".codePointAt(0)));
        assertFalse(Hangul.isSyllable('a'));
    }

    @Test
    void chineseBecomesPinyinWithTones() {
        Phonetics phonetics = new Phonetics(() -> true);
        assertEquals("wǒ ài nǐ", phonetics.reading("我爱你", ""));
        assertEquals("yuè liàng dài biǎo wǒ de xīn", phonetics.reading("月亮代表我的心", "zh-CN"));
        assertEquals("wǒ ài nǐ baby", phonetics.reading("我爱你 baby", "zh-CN"));
    }

    @Test
    void japaneseKanaBecomesRomajiAndKanjiStayAsTheyAre() {
        Phonetics phonetics = new Phonetics(() -> true);
        assertEquals("arigatou", phonetics.reading("ありがとう", "ja"));
        assertEquals("kōhī", phonetics.reading("コーヒー", "ja"));
        String mixed = phonetics.reading("君のことがすきだよ", "ja");
        assertTrue(mixed.startsWith("君 no"), mixed);
        assertTrue(mixed.endsWith("sukidayo"), mixed);
        // Kanji only, in a Japanese song: no Chinese reading for it, and no line at all.
        assertNull(phonetics.reading("東京", "ja"));
        assertNull(phonetics.reading("夢見る世界", "ja"));
    }

    @Test
    void linesInLatinLettersGetNothing() {
        Phonetics phonetics = new Phonetics(() -> true);
        assertNull(phonetics.reading("Light the lanterns", "en"));
        assertNull(phonetics.reading("♪", ""));
        assertNull(phonetics.reading("", ""));
    }

    @Test
    void aSongsLinesAreReadInTheBackgroundAndFoundByTheirPlace() throws Exception {
        Lyrics lyrics = Lyrics.parseLrc("[00:05.00]사랑해요\n[00:09.00]Baby baby\n[00:13.00]영원히\n");
        Phonetics phonetics = new Phonetics(() -> true);
        long deadline = System.currentTimeMillis() + 10_000;
        while (phonetics.lineFor(lyrics, 2) == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals("saranghaeyo", phonetics.lineFor(lyrics, 0));
        assertNull(phonetics.lineFor(lyrics, 1));
        assertEquals("yeongwonhi", phonetics.lineFor(lyrics, 2));
        Lyrics upper = lyrics.mapText(text -> text.toUpperCase(Locale.ROOT));
        assertEquals("saranghaeyo", phonetics.lineFor(upper, 0));
        assertTrue(phonetics.version(lyrics) >= 2);
        assertNull(new Phonetics(() -> false).lineFor(lyrics, 0));
    }
}
