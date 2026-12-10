package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class VoicesTest {
    private static String fixture(String name) throws IOException {
        try (InputStream in = VoicesTest.class.getResourceAsStream("/standin/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void aDuetsTtmlNamesTheSingerOfEveryLineAndKeepsBackgroundVocalsApart() throws Exception {
        TimedWords words = BetterLyricsClient.fromTtml("AMLL", fixture("amll-duet.ttml"));
        assertEquals(List.of("I light the way", "You keep the fire", "We sing it together", "And then alone"),
                words.lines().stream().map(TimedWords.Line::text).toList());
        // The singers in the order the head names them; the group of both sings together (0).
        assertEquals(List.of(new Voices.Turn(5_000, 1), new Voices.Turn(9_000, 2), new Voices.Turn(13_000, 0),
                new Voices.Turn(17_000, 2)), words.voices().turns());
        assertEquals(2, words.voices().singers());
        assertEquals(1, words.voices().background().size());
        assertEquals("(the way)", words.voices().background().get(0).text());
        assertEquals(7_200, words.voices().background().get(0).startMs());
    }

    @Test
    void oneSingerIsNoDuetButBackgroundVocalsStay() throws Exception {
        TimedWords words = BetterLyricsClient.fromTtml("AMLL", fixture("amll.ttml"));
        assertTrue(words.voices().turns().isEmpty());
        assertEquals(List.of("(oh)"), words.voices().background().stream().map(TimedWords.Line::text).toList());
        // Lyrics without any of it have none at all.
        assertEquals(Voices.NONE, new TimedWords("Deezer", words.lines()).voices());
    }

    @Test
    void standInLyricsCarryTheirSingersAndBackgroundVocalsOnDisk() throws Exception {
        TimedWords words = BetterLyricsClient.fromTtml("AMLL", fixture("amll-duet.ttml"));
        WordTimeFinder.Taken taken = WordTimeFinder.decide(null, List.of(words)).orElseThrow();
        // As kept on disk and read again after a restart.
        Lyrics lyrics = Lyrics.parseLrc(taken.lyrics().lrc());
        assertEquals(4, lyrics.lines().size());
        assertEquals(2, lyrics.singers());
        assertArrayEquals(new int[] {1, 2, 0, 2}, new int[] {lyrics.voice(0), lyrics.voice(1), lyrics.voice(2),
                lyrics.voice(3)});
        assertEquals("(the way)", lyrics.background(0).text());
        assertArrayEquals(new long[] {7_200, 7_500}, lyrics.background(0).wordStartsMs());
        assertNull(lyrics.background(1));
        assertTrue(lyrics.hasWordTiming());
        assertTrue(lyrics.lrc().contains("[re:voice 00:09.000 2]"), lyrics.lrc());
    }

    @Test
    void olderVersionsSkipTheVoiceLinesAndLyricsWithoutThemHaveNoSingers() {
        String lrc = "[re:wordtimes AMLL]\n[00:05.000]<00:05.000>I <00:05.500>light\n[00:09.000]<00:09.000>You "
                + "<00:09.500>keep\n[re:voice 00:05.000 1]\n[re:voice 00:09.000 2]\n[re:bg][00:07.200]<00:07.200>(the "
                + "<00:07.500>way)\n";
        Lyrics lyrics = Lyrics.parseLrc(lrc);
        // The voice and background lines are no lines of the song.
        assertEquals(List.of("I light", "You keep"), lyrics.lines().stream().map(Lyrics.Line::text).toList());
        assertEquals(2, lyrics.voice(1));
        Lyrics plain = Lyrics.parseLrc("[00:05.00]I light\n[00:09.00]You keep\n");
        assertEquals(0, plain.singers());
        assertEquals(0, plain.voice(0));
        assertFalse(plain.hasBackground());
        assertEquals(0, plain.voice(-1));
        assertNull(plain.background(5));
    }

    @Test
    void capitalsAndStreamerModeKeepTheSingersAndChangeTheBackgroundVocalsToo() {
        Lyrics lyrics = Lyrics.parseLrc("[00:05.000]<00:05.000>I <00:05.500>light\n[00:09.000]<00:09.000>You "
                + "<00:09.500>keep\n[re:voice 00:05.000 1]\n[re:voice 00:09.000 2]\n[re:bg][00:07.200]<00:07.200>(the "
                + "<00:07.500>way)\n");
        Lyrics upper = lyrics.mapText(text -> text.toUpperCase(java.util.Locale.ROOT));
        assertEquals("(THE WAY)", upper.background(0).text());
        assertEquals(2, upper.voice(1));
        assertEquals(2, upper.singers());
    }

    @Test
    void mendedSpellingKeepsWhoSings() {
        Lyrics base = Lyrics.parseLrc("[00:05.00]Fünf Lichter brennen\n[00:09.00]Wir zählen sie\n[00:12.00]Über "
                + "dem Fluss");
        Lyrics timed = Lyrics.parseLrc("[re:wordtimes LyricsPlus]\n[00:05.000]<00:05.000>ff <00:05.400>lichter "
                + "<00:05.900>brennen\n[00:09.000]<00:09.000>wir <00:09.400>z <00:09.600>hlen <00:09.900>sie\n"
                + "[00:12.000]<00:12.000>ber <00:12.300>dem <00:12.600>Fluss\n[re:voice 00:05.000 1]\n"
                + "[re:voice 00:09.000 2]\n");
        Lyrics mended = Spelling.mend(timed, base);
        assertEquals(2, mended.voice(1));
        assertEquals(1, mended.voice(0));
    }
}
