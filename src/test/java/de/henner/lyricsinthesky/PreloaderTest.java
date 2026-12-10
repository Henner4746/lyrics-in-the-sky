package de.henner.lyricsinthesky;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.LyricsController.Preloaded;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import de.henner.lyricsinthesky.spotify.SpotifyTracks;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PreloaderTest {
    @AfterEach
    void backToGerman() {
        Lang.follow(() -> "auto", () -> "de_de");
    }

    private static SpotifyTracks.Listing listing(int songs, boolean maybeMore, SpotifyTracks.Via via, int skipped) {
        List<SpotifyTracks.Track> tracks = java.util.stream.IntStream.range(0, songs)
                .mapToObj(i -> new SpotifyTracks.Track("Song " + i, "Band", "", 180_000)).toList();
        return new SpotifyTracks.Listing("Road Trip", tracks, maybeMore, via, skipped);
    }

    @Test
    void theSummaryCountsWhatEachSongGot() {
        Preloader.Tally tally = new Preloader.Tally(Map.of(Preloaded.WORD_TIMES, 20, Preloaded.LINES, 18, Preloaded.TEXT, 6,
                Preloaded.NOTHING, 3, Preloaded.INSTRUMENTAL, 1), 0, 48, 48);
        assertEquals("„Road Trip“: 48 von 48 Songs vorgeladen – 20 mit Wortzeiten, 18 mit Zeilen, 6 nur Text, 4 ohne "
                + "Songtext. Davon 1 instrumental.", Preloader.summary(tally, listing(48, false, SpotifyTracks.Via.ACCOUNT, 0)));
        assertEquals("48 Songs: 20 Wortzeiten, 18 Zeilen, 6 Text, 4 ohne", Preloader.brief(tally));
        Lang.follow(() -> "en", () -> "de_de");
        assertEquals("48 songs: 20 word times, 18 lines, 6 text, 4 none", Preloader.brief(tally));
    }

    @Test
    void aPlaylistCutAtAHundredSongsSaysSoClearly() {
        Preloader.Tally tally = new Preloader.Tally(Map.of(Preloaded.LINES, 100), 0, 100, 100);
        String summary = Preloader.summary(tally, listing(100, true, SpotifyTracks.Via.EMBED, 2));
        assertTrue(summary.contains("höchstens 100 Songs"), summary);
        assertTrue(summary.contains("2 Podcast-Folgen und Ähnliches übersprungen"), summary);
        Preloader.Tally unreached = new Preloader.Tally(Map.of(Preloaded.LINES, 3), 2, 5, 10);
        assertTrue(Preloader.summary(unreached, listing(10, false, SpotifyTracks.Via.EMBED, 0))
                .contains("2 nicht erreicht"));
    }

    @Test
    void eachSongCountsAsWhatItShows() {
        assertEquals(Preloaded.NOTHING, LyricsController.kindOf(Optional.empty()));
        assertEquals(Preloaded.INSTRUMENTAL, LyricsController.kindOf(Optional.of(Lyrics.instrumental())));
        assertEquals(Preloaded.WORD_TIMES, LyricsController.kindOf(Optional.of(
                Lyrics.parseLrc("[00:01.00]<00:01.00>Hello <00:01.50>world"))));
        assertEquals(Preloaded.LINES, LyricsController.kindOf(Optional.of(Lyrics.parseLrc("[00:01.00]Hello world"))));
        assertEquals(Preloaded.TEXT, LyricsController.kindOf(Optional.of(Lyrics.estimated("Hello world\nAgain", 180_000))));
    }

    @Test
    void longSongNamesKeepTheToastNarrow() {
        assertEquals("Short – Band", Preloader.shortened("Short – Band"));
        String shortened = Preloader.shortened("A very long song title that goes on and on – Some Band With A Long Name");
        assertEquals(40, shortened.length());
        assertTrue(shortened.endsWith("…"));
    }
}
