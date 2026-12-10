package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The extra sources asked for real, with the mod's own code, for "Roller" by Apache 207 (2:38). Run with
 * {@code EXTRA_SOURCES_LIVE=1}; it prints what each source returned and what the whole chain would show.
 */
@EnabledIfEnvironmentVariable(named = "EXTRA_SOURCES_LIVE", matches = ".+")
class ExtraSourcesLiveTest {
    private static final String VERSION = "1.3.0-live-test";
    private static final NowPlaying ROLLER = new NowPlaying("test", "Roller", "Apache 207", "Roller", true, 0, 157_756, 0);

    @Test
    void rollerFromEachExtraSource() throws Exception {
        LrclibClient.Lookup lrclib = new LrclibClient(VERSION).lookup(ROLLER);
        System.out.printf("  LRCLIB: %s%n", lrclib.synced().map(found -> "synced, " + found.lines().size() + " lines"
                + (found.hasWordTiming() ? ", word times" : "")).orElse(lrclib.plain().isPresent() ? "text only" : "nothing"));

        NeteaseClient netease = new NeteaseClient(VERSION);
        QqMusicClient qq = new QqMusicClient(VERSION);
        Optional<String> qqLines = qq.find(ROLLER);
        report("QQ Music", qqLines);
        Optional<String> neteaseLines = netease.lines().find(ROLLER);
        report("NetEase lines", neteaseLines);
        Optional<String> ovh = new LyricsOvhClient(VERSION).find(ROLLER);
        report("lyrics.ovh", ovh);
        AmllClient amllClient = new AmllClient(VERSION);
        Optional<TimedWords> amll = amllClient.find(ROLLER);
        System.out.printf("  AMLL: %s%n", amll.map(words -> words.lines().size() + " lines word by word")
                .orElse("not in the database"));
        // Roller is not in it; a song that is shows the way through the index works (not asserted: the database changes).
        NowPlaying inDatabase = new NowPlaying("test", "Wicked Games", "The Weeknd", "Trilogy", true, 0, 325_000, 0);
        System.out.printf("  AMLL, Wicked Games by The Weeknd: %s%n", amllClient.find(inDatabase)
                .map(words -> words.lines().size() + " lines word by word, first word at "
                        + words.lines().get(0).words().get(0).startMs() + " ms")
                .orElse("not found"));

        assertTrue(qqLines.isPresent(), "QQ Music has lines for Roller");
        assertTrue(neteaseLines.isPresent(), "NetEase has lines for Roller");
        assertTrue(ovh.isPresent(), "lyrics.ovh has the text of Roller");
        for (Optional<String> lines : List.of(qqLines, neteaseLines)) {
            Lyrics lyrics = Lyrics.parseLrc(lines.get());
            assertFalse(lyrics.isEstimated());
            assertTrue(lyrics.lines().get(lyrics.lines().size() - 1).startMs() <= ROLLER.durationMs());
        }
        assertTrue(Lyrics.parseLrc(ovh.get()).isEstimated());

        // The chain as the mod asks it: QQ Music first, then NetEase, one at a time.
        StandInFinder finder = new StandInFinder(List.of(qq, netease.lines()));
        StandInFinder.Outcome outcome = finder.find(ROLLER, Set.of("qqmusic", "neteaselines"));
        System.out.printf("  Chain (lines): %s%n", outcome.found().map(StandInFinder.Found::source).orElse("nothing"));
        assertTrue(outcome.found().isPresent());
    }

    private static void report(String name, Optional<String> lrc) {
        if (lrc.isEmpty()) {
            System.out.printf("  %s: nothing%n", name);
            return;
        }
        Lyrics lyrics = Lyrics.parseLrc(lrc.get());
        List<Lyrics.Line> lines = lyrics.lines();
        System.out.printf("  %s: %d lines%s, first at %.2f s, last at %.2f s, marked %s%n", name, lines.size(),
                lyrics.isEstimated() ? " (text spread over the song)" : " with times", lines.get(0).startMs() / 1000.0,
                lines.get(lines.size() - 1).startMs() / 1000.0, StandInFinder.sourceOf(lrc.get()).orElse("?"));
    }
}
