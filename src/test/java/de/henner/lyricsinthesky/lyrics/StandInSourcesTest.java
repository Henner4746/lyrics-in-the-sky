package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The extra sources with their answers as they come (in {@code /standin}): the searches as recorded, the lyrics in the
 * services' own form but with made-up words.
 */
class StandInSourcesTest {
    private static final NowPlaying ROLLER = new NowPlaying("test", "Roller", "Apache 207", "Roller", true, 0, 157_756, 0);
    private static final NowPlaying LANTERNS = new NowPlaying("test", "Lanterns", "The Made Up Band", "Lanterns", true, 0,
            160_000, 0);

    @Test
    void qqMusicSearchFindsTheSongByTitleArtistAndLength() throws Exception {
        List<SearchHit> hits = QqMusicClient.hits(fixture("qq-search.json"));
        assertEquals(3, hits.size());
        assertEquals(new SearchHit("001fUAZS3EJT86", "Roller (Explicit)", "Apache 207", 158_000, ""), hits.get(0));
        // Another artist's "Roller" and another song of the same artist are left out.
        assertEquals(List.of("001fUAZS3EJT86"), SearchHit.matching(ROLLER, hits, 2).stream().map(SearchHit::id).toList());
        // The same song much longer is another version.
        NowPlaying extended = new NowPlaying("test", "Roller", "Apache 207", "", true, 0, 190_000, 0);
        assertTrue(SearchHit.matching(extended, hits, 2).isEmpty());
    }

    @Test
    void qqMusicLyricsAreBase64AndComeTidied() throws Exception {
        String lrc = QqMusicClient.lrc(fixture("qq-lyric.json")).orElseThrow();
        assertTrue(lrc.startsWith("[ti:Lanterns]"), lrc);
        String lines = StandInFinder.lines("qqmusic", lrc, LANTERNS).orElseThrow();
        assertTrue(lines.startsWith("[re:lines qqmusic]\n"), lines);
        assertEquals(Optional.of("qqmusic"), StandInFinder.sourceOf(lines));
        Lyrics lyrics = Lyrics.parseLrc(lines);
        // No title line, no credits, no empty line; entities and full-width forms made plain.
        assertEquals(7, lyrics.lines().size());
        assertEquals("Light the lanterns on the hill", lyrics.lines().get(0).text());
        assertEquals(12_100, lyrics.lines().get(0).startMs());
        assertEquals("Winter's night and summer rain", lyrics.lines().get(2).text());
        assertEquals("Hold on, hold on", lyrics.lines().get(4).text());
        assertFalse(lyrics.hasWordTiming());
        assertFalse(lyrics.isEstimated());
    }

    @Test
    void qqMusicWithoutLyricsIsNothingButARefusalIsAnError() throws Exception {
        assertTrue(QqMusicClient.lrc(fixture("qq-nolyric.json")).isEmpty());
        assertThrows(IOException.class, () -> QqMusicClient.lrc(fixture("qq-refused.json")));
        assertThrows(IOException.class, () -> QqMusicClient.hits("{\"code\":-1,\"data\":{}}"));
        assertThrows(IOException.class, () -> QqMusicClient.lrc("<html>busy</html>"));
        // Wrapped as JSONP it is still read.
        assertEquals(3, QqMusicClient.hits("callback(" + fixture("qq-search.json").strip() + ")").size());
    }

    @Test
    void placeholdersAreNotLyrics() throws Exception {
        String pure = QqMusicClient.lrc(fixture("qq-puremusic.json")).orElseThrow();
        assertTrue(StandInFinder.lines("qqmusic", pure, LANTERNS).isEmpty());
        assertTrue(NeteaseClient.lineLrc(fixture("ncm-puremusic.json")).isEmpty());
        // A placeholder among real lines spoils the whole answer.
        assertTrue(StandInFinder.lines("x", lrc("Instrumental", "one", "two", "three", "four", "five"), LANTERNS).isEmpty());
        assertTrue(StandInFinder.text("x", "纯音乐，请欣赏\na\nb\nc\nd", LANTERNS).isEmpty());
    }

    @Test
    void linesThatAreTooFewUntimedOrPastTheEndAreNotTaken() throws Exception {
        assertTrue(StandInFinder.lines("x", lrc("one", "two", "three", "four"), LANTERNS).isEmpty());
        assertTrue(StandInFinder.lines("x", lrc("one", "two", "three", "four", "five"), LANTERNS).isPresent());
        // Text put in a list without times: every line at the same moment.
        String untimed = "[00:00.00]one\n[00:00.00]two\n[00:00.00]three\n[00:00.00]four\n[00:00.00]five\n[00:00.00]six\n";
        assertTrue(StandInFinder.lines("x", untimed, LANTERNS).isEmpty());
        // Lines sung after the song has ended belong to a longer version.
        String lrc = QqMusicClient.lrc(fixture("qq-lyric.json")).orElseThrow();
        NowPlaying shortCut = new NowPlaying("test", "Lanterns", "The Made Up Band", "", true, 0, 120_000, 0);
        assertTrue(StandInFinder.lines("qqmusic", lrc, shortCut).isEmpty());
    }

    @Test
    void neteaseLinesComeWithoutItsCreditLines() throws Exception {
        String body = fixture("ncm-lyric.json");
        // No word times in this answer, only lines.
        assertTrue(NeteaseClient.parse(body).isEmpty());
        String lines = StandInFinder.lines("neteaselines", NeteaseClient.lineLrc(body).orElseThrow(), LANTERNS)
                .orElseThrow();
        Lyrics lyrics = Lyrics.parseLrc(lines);
        assertEquals(6, lyrics.lines().size());
        assertEquals(12_530, lyrics.lines().get(0).startMs());
        assertEquals(Optional.of("neteaselines"), StandInFinder.sourceOf(lines));
    }

    @Test
    void lyricsOvhIsAskedOnlyForTheSongItsSearchFound() throws Exception {
        List<SearchHit> hits = LyricsOvhClient.hits(fixture("ovh-suggest.json"));
        assertEquals(3, hits.size());
        List<SearchHit> matching = SearchHit.matching(ROLLER, hits, 1);
        assertEquals(1, matching.size());
        assertEquals("Roller", matching.get(0).title());
        assertEquals("Apache 207", matching.get(0).artist());
        assertEquals("v1/Apache%20207/Roller", "v1/" + WebText.pathPart(matching.get(0).artist()) + "/"
                + WebText.pathPart(matching.get(0).title()));
        // "Roll" is not "Roller", whatever lyrics.ovh would make of it.
        NowPlaying roll = new NowPlaying("test", "Roll", "Apache 207", "", true, 0, 158_000, 0);
        assertTrue(SearchHit.matching(roll, hits, 1).isEmpty());
    }

    @Test
    void lyricsOvhTextIsSpreadOverTheSongAndNamesItsSource() throws Exception {
        String plain = LyricsOvhClient.text(fixture("ovh-lyrics.json")).orElseThrow();
        assertFalse(plain.startsWith("Paroles"), plain);
        String lrc = StandInFinder.text("lyricsovh", plain, LANTERNS).orElseThrow();
        Lyrics lyrics = Lyrics.parseLrc(lrc);
        assertTrue(lyrics.isEstimated());
        assertEquals(Optional.of("lyricsovh"), StandInFinder.sourceOf(lrc));
        assertEquals(6, lyrics.lines().size());
        // Odd spaces (U+2005) are plain ones.
        assertEquals("Paper boats are floating still", lyrics.lines().get(1).text());
        assertTrue(LyricsOvhClient.text("{\"error\":\"No lyrics found\"}").isEmpty());
        assertTrue(StandInFinder.text("lyricsovh", "only\nthree\nlines", LANTERNS).isEmpty());
    }

    @Test
    void amllIndexIsReadAndOneOddLineSpoilsNothing() throws Exception {
        List<AmllClient.Entry> entries = AmllClient.parseIndex(fixture("amll-index.jsonl"));
        assertEquals(6, entries.size());
        assertEquals(List.of("Lanterns", "Lanterns (Explicit)"), entries.get(5).names());
        assertEquals("1700000005000-1-eeeeeeee.ttml", entries.get(5).file());
    }

    @Test
    void amllTakesOnlyTheSameSongNewestFirst() throws Exception {
        List<AmllClient.Entry> entries = AmllClient.parseIndex(fixture("amll-index.jsonl"));
        NowPlaying track = new NowPlaying("test", "Lanterns - 2011 Remaster", "The Made Up Band, A Guest", "", true, 0,
                160_000, 0);
        // Not the live take, not the re-recording, not another artist's song of the same name.
        assertEquals(List.of("1700000005000-1-eeeeeeee.ttml", "1700000000000-1-aaaaaaaa.ttml"),
                AmllClient.matching(track, entries, 2).stream().map(AmllClient.Entry::file).toList());
        assertEquals(1, AmllClient.matching(track, entries, 1).size());
        // The live take only for a live title.
        NowPlaying live = new NowPlaying("test", "Lanterns (Live)", "The Made Up Band", "", true, 0, 160_000, 0);
        assertEquals("1700000001000-1-bbbbbbbb.ttml", AmllClient.matching(live, entries, 2).get(0).file());
        NowPlaying other = new NowPlaying("test", "Lanterns", "The Made Up Bandits", "", true, 0, 160_000, 0);
        assertTrue(AmllClient.matching(other, entries, 2).isEmpty());
    }

    @Test
    void amllTtmlBecomesWordTimesWithoutTranslationsOrBackgroundVocals() throws Exception {
        TimedWords words = BetterLyricsClient.fromTtml("AMLL", fixture("amll.ttml"));
        assertEquals(3, words.lines().size());
        assertEquals("Light the lanterns on the hill", words.lines().get(0).text());
        assertEquals(List.of(12_100L, 12_550L, 12_900L, 13_900L, 14_200L, 14_500L),
                words.lines().get(0).words().stream().map(TimedWords.Word::startMs).toList());
        assertTrue(AmllClient.fits(words, LANTERNS));
        // Words sung after the end of a shorter song: another version.
        assertFalse(AmllClient.fits(words, new NowPlaying("test", "Lanterns", "The Made Up Band", "", true, 0, 140_000, 0)));
        assertFalse(AmllClient.fits(new TimedWords("AMLL", List.of()), LANTERNS));
    }

    @Test
    void amllWordTimesLineUpWithLrclibLikeAnyService() throws Exception {
        TimedWords words = BetterLyricsClient.fromTtml("AMLL", fixture("amll.ttml"));
        WordTimeFinder finder = new WordTimeFinder(List.of(fixed("AMLL", words)));
        // Without LRCLIB lyrics it stands in.
        WordTimeFinder.Taken taken = finder.find(LANTERNS, null, Set.of("amll")).taken().orElseThrow();
        assertEquals("AMLL", taken.source());
        assertEquals("stand-in", taken.how());
        assertEquals(Optional.of("amll"), WordTimeFinder.serviceOf(taken.lyrics().lrc()));
        // Switched off, it is not asked.
        assertTrue(finder.find(LANTERNS, null, Set.of("deezer")).taken().isEmpty());
    }

    @Test
    void standInsAreAskedInOrderOneAtATimeAndAFailedOneRests() throws Exception {
        AtomicInteger brokenAsked = new AtomicInteger();
        List<String> asked = new ArrayList<>();
        StandInSource broken = source("broken", () -> {
            brokenAsked.incrementAndGet();
            throw new IOException("down");
        }, asked);
        StandInSource empty = source("empty", Optional::empty, asked);
        StandInSource lines = source("lines", () -> StandInFinder.lines("lines", lrc("a", "b", "c", "d", "e"), LANTERNS),
                asked);
        StandInSource never = source("never", () -> {
            throw new AssertionError("asked after one had the song");
        }, asked);
        StandInFinder finder = new StandInFinder(List.of(broken, empty, lines, never));
        StandInFinder.Outcome first = finder.find(LANTERNS, Set.of("broken", "empty", "lines", "never"));
        assertEquals("lines", first.found().orElseThrow().source());
        assertEquals(List.of("broken", "empty", "lines"), asked);
        // The broken one rests and is not asked again right away; "nothing" must not be kept while it rests.
        StandInFinder.Outcome second = finder.find(LANTERNS, Set.of("broken", "empty"));
        assertEquals(1, brokenAsked.get());
        assertTrue(second.found().isEmpty());
        assertFalse(second.complete());
        // Switched off, a source is not asked; with every one asked, "nothing" can be kept.
        StandInFinder.Outcome third = new StandInFinder(List.of(empty, never)).find(LANTERNS, Set.of("empty"));
        assertTrue(third.found().isEmpty());
        assertTrue(third.complete());
    }

    @Test
    void keptNothingCoversOnlyTheSourcesThatWereAsked() {
        LocalDate day = LocalDate.of(2026, 12, 10);
        String none = WordTimeFinder.noneMarker(day, Set.of("qqmusic", "neteaselines"));
        assertTrue(WordTimeFinder.recentlyNone(none, day.plusDays(1), Set.of("qqmusic")));
        assertFalse(WordTimeFinder.recentlyNone(none, day.plusDays(1), Set.of("qqmusic", "lyricsovh")));
        assertTrue(StandInFinder.sourceOf(none).isEmpty());
        assertTrue(StandInFinder.sourceOf("[re:wordtimes AMLL]\n[00:01.00]<00:01.00>a").isEmpty());
    }

    @Test
    void entitiesAreUnescaped() {
        assertEquals("Winter's \"night\" & <day> é", StandInFinder.unescape("Winter&#39;s &quot;night&quot; &amp; &lt;day&gt; &#xE9;"));
        assertEquals("no entities", StandInFinder.unescape("no entities"));
    }

    private interface Answer {
        Optional<String> get() throws IOException;
    }

    private static StandInSource source(String key, Answer answer, List<String> asked) {
        return new StandInSource() {
            @Override
            public String key() {
                return key;
            }

            @Override
            public String name() {
                return key;
            }

            @Override
            public Optional<String> find(NowPlaying track) throws IOException {
                asked.add(key);
                return answer.get();
            }
        };
    }

    private static WordTimeSource fixed(String name, TimedWords words) {
        return new WordTimeSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Optional<TimedWords> find(NowPlaying track) {
                return Optional.of(words);
            }
        };
    }

    /** LRC with one line every four seconds from 10 s on. */
    private static String lrc(String... lines) {
        StringBuilder lrc = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            lrc.append('[').append(WordTimeTransfer.stamp(10_000 + i * 4_000L)).append(']').append(lines[i]).append('\n');
        }
        return lrc.toString();
    }

    private static String fixture(String name) throws IOException {
        try (InputStream in = StandInSourcesTest.class.getResourceAsStream("/standin/" + name)) {
            if (in == null) {
                throw new IOException("no fixture " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
