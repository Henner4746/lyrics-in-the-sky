package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Deezer asked for real, with the mod's own client, for well-known songs it used to time word by word. Run with
 * {@code DEEZER_LIVE=1}; it prints what came back. Since late 2026 Deezer holds lyrics back from sessions without a
 * subscription ("not available with your offer"); then every song gives nothing and the client rests after three.
 */
@EnabledIfEnvironmentVariable(named = "DEEZER_LIVE", matches = ".+")
class DeezerLiveTest {
    private static final List<NowPlaying> SONGS = List.of(
            new NowPlaying("test", "In the End", "Linkin Park", "Hybrid Theory", true, 0, 216_000, 0),
            new NowPlaying("test", "Roller", "Apache 207", "Roller", true, 0, 158_000, 0),
            new NowPlaying("test", "Bohemian Rhapsody", "Queen", "A Night At The Opera", true, 0, 354_000, 0),
            new NowPlaying("test", "Shape of You", "Ed Sheeran", "Shape of You", true, 0, 233_000, 0));

    @Test
    void songsDeezerUsedToTimeWordByWord() throws Exception {
        DeezerClient deezer = new DeezerClient("1.4.0-live-test");
        int timed = 0;
        for (NowPlaying song : SONGS) {
            boolean restingBefore = deezer.refusingUntilMs() > 0;
            Optional<TimedWords> words = deezer.find(song);
            timed += words.isPresent() ? 1 : 0;
            System.out.printf("  %s by %s: %s%n", song.title(), song.artist(), words
                    .map(found -> found.lines().size() + " lines word by word" + (found.otherCut() ? ", other cut" : ""))
                    .orElse(restingBefore ? "not asked, Deezer rests" : "nothing"));
        }
        boolean resting = deezer.refusingUntilMs() > 0;
        System.out.printf("  Deezer %s%n", resting ? "rests: it held the lyrics back from an anonymous session"
                : "is asked as usual");
        // Either Deezer times songs again, or it held them back and the client stopped asking.
        assertTrue(timed > 0 || resting, "Deezer neither timed a song nor held lyrics back");
    }
}
