package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PreloadIndexTest {
    @TempDir
    Path dir;

    private static NowPlaying song(String title, String artist, String album, long durationMs) {
        return new NowPlaying("test", title, artist, album, true, 0, durationMs, 0);
    }

    @Test
    void aPreloadedSongIsFoundWhenTheMusicAppNamesItDifferently() {
        PreloadIndex index = new PreloadIndex(dir.resolve("preloaded.json"));
        // As the embed page names it: both artists, no album.
        index.remember(song("Paper Boats (feat. Someone Else)", "The Made Up Band, Someone Else", "", 201_500),
                "The Made Up Band, Someone Else\u0000Paper Boats (feat. Someone Else)\u0000");
        // As Spotify on the PC may report it: the first artist, the album, a slightly other length, an explicit mark.
        NowPlaying playing = song("Paper Boats (feat. Someone Else) [Explicit]", "The Made Up Band", "Hills at Night",
                200_800);
        assertEquals(Optional.of("The Made Up Band, Someone Else\u0000Paper Boats (feat. Someone Else)\u0000"),
                index.keyFor(playing));
        // Another song, or another cut of the same song, is not taken.
        assertTrue(index.keyFor(song("Lanterns", "The Made Up Band", "", 160_000)).isEmpty());
        assertTrue(index.keyFor(song("Paper Boats", "The Made Up Band", "", 260_000)).isEmpty());
        assertTrue(index.keyFor(song("Paper Boats", "Another Band", "", 201_500)).isEmpty());
    }

    @Test
    void theIndexIsKeptOverARestart() throws Exception {
        Path file = dir.resolve("preloaded.json");
        PreloadIndex index = new PreloadIndex(file);
        index.remember(song("Größer als wir", "Die Erfundenen", "", 187_000), "Die Erfundenen\u0000Größer als wir\u0000");
        index.save();
        assertTrue(Files.isRegularFile(file));
        PreloadIndex again = new PreloadIndex(file);
        assertEquals(Optional.of("Die Erfundenen\u0000Größer als wir\u0000"),
                again.keyFor(song("Größer als wir", "Die Erfundenen", "Album", 186_000)));
        assertEquals(1, again.size());
    }

    @Test
    void aBrokenFileStartsAnewAndNamesWithoutWordsAreNotKept() throws Exception {
        Path file = dir.resolve("preloaded.json");
        Files.writeString(file, "{ this is not json");
        PreloadIndex index = new PreloadIndex(file);
        assertEquals(0, index.size());
        index.remember(song("!!!", "???", "", 100_000), "x");
        assertEquals(0, index.size());
        assertEquals("lanterns|the made up band", PreloadIndex.looseId("The Made Up Band & Friends", "Lanterns (feat. X)"));
    }
}
