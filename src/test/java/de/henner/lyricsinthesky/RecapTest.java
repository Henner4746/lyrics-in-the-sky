package de.henner.lyricsinthesky;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.lyrics.Lyrics;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecapTest {
    private static final YearMonth DECEMBER = YearMonth.of(2026, 12);
    private static final Lyrics LINES = Lyrics.parseLrc("[00:05.00]Light the lanterns\n[00:09.00]On the hill\n");
    private static final Lyrics WORDS = Lyrics.parseLrc("[00:05.00]<00:05.00>Light <00:05.50>the <00:06.00>lanterns\n");

    @TempDir
    Path dir;

    /** Plays a song tick by tick (50 ms) from {@code fromMs} for {@code forMs}, as the game would ask. */
    private static long play(Recap recap, String title, String artist, Lyrics lyrics, long startMs, long fromMs, long forMs,
            boolean playing) {
        long now = startMs;
        for (long t = 0; t <= forMs; t += 50) {
            now = startMs + t;
            NowPlaying song = new NowPlaying("test", title, artist, "Album", playing, fromMs + (playing ? t : 0), 200_000,
                    now);
            recap.observe(song, lyrics, now, DECEMBER);
        }
        return now + 50;
    }

    @Test
    void aSongCountsOnceItPlayedHalfAMinuteSkippedOnesDoNot() {
        Recap recap = new Recap(dir.resolve("recap.json"));
        long now = play(recap, "Skipped", "Band", null, 1_000, 0, 10_000, true);
        now = play(recap, "Lanterns", "The Made Up Band", LINES, now, 0, 31_000, true);
        Recap.Summary summary = recap.summary(DECEMBER);
        assertEquals(List.of(new Recap.Top("Lanterns", "The Made Up Band", 1)), summary.top());
        assertEquals(1, summary.songs());
        assertEquals(1, summary.withLyrics());
        assertEquals(0, summary.wordTimes());
    }

    @Test
    void pausedTimeDoesNotCountAndPlayingAgainCountsAgain() {
        Recap recap = new Recap(dir.resolve("recap.json"));
        long now = play(recap, "Lanterns", "Band", WORDS, 1_000, 0, 20_000, true);
        now = play(recap, "Lanterns", "Band", WORDS, now, 20_000, 60_000, false);
        assertEquals(0, recap.summary(DECEMBER).plays());
        now = play(recap, "Lanterns", "Band", WORDS, now, 20_000, 11_000, true);
        assertEquals(1, recap.summary(DECEMBER).plays());
        // Started over from the beginning (repeat): another play.
        now = play(recap, "Lanterns", "Band", WORDS, now, 0, 31_000, true);
        Recap.Summary summary = recap.summary(DECEMBER);
        assertEquals(2, summary.plays());
        assertEquals(1, summary.songs());
        assertEquals(1, summary.wordTimes());
        // Another song in between and back: counted again, the same song however its case is written.
        now = play(recap, "Other", "Band", null, now, 0, 31_000, true);
        play(recap, "LANTERNS", "band", null, now, 0, 31_000, true);
        assertEquals(3, recap.summary(DECEMBER).top().get(0).plays());
    }

    @Test
    void theMostPlayedComeFirstAndOnlyFive() {
        Recap recap = new Recap(dir.resolve("recap.json"));
        long now = 1_000;
        for (int song = 0; song < 7; song++) {
            for (int plays = 0; plays <= song; plays++) {
                now = play(recap, "Song " + song, "Band", null, now, 0, 30_000, true);
                now = play(recap, "Gap", "Nobody", null, now, 0, 100, true);
            }
        }
        List<Recap.Top> top = recap.summary(DECEMBER).top();
        assertEquals(5, top.size());
        assertEquals("Song 6", top.get(0).title());
        assertEquals(7, top.get(0).plays());
        assertEquals("Song 2", top.get(4).title());
    }

    @Test
    void songsHoergenauLearnedAreCountedOnceAndAllIsKeptOverARestart() throws Exception {
        Path file = dir.resolve("recap.json");
        Recap recap = new Recap(file);
        recap.learned("The Made Up Band\u0000Lanterns\u0000Album", DECEMBER);
        recap.learned("the made up band\u0000lanterns\u0000Other Album", DECEMBER);
        play(recap, "Lanterns", "The Made Up Band", LINES, 1_000, 0, 31_000, true);
        recap.save();
        assertTrue(Files.isRegularFile(file));
        Recap again = new Recap(file);
        Recap.Summary summary = again.summary(DECEMBER);
        assertEquals(1, summary.learned());
        assertEquals(1, summary.plays());
        assertEquals(List.of(DECEMBER), again.months());
        assertTrue(again.summary(YearMonth.of(2026, 11)).isEmpty());
        assertFalse(summary.isEmpty());
    }

    @Test
    void aBrokenFileStartsAnew() throws Exception {
        Path file = dir.resolve("recap.json");
        Files.writeString(file, "{ not json");
        Recap recap = new Recap(file);
        assertTrue(recap.summary(DECEMBER).isEmpty());
        assertTrue(recap.months().isEmpty());
    }
}
