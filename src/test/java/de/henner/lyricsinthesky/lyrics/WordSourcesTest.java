package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;

/** The parsers of the word time services, with made-up lyrics. */
class WordSourcesTest {
    @Test
    void readsBetterLyricsTtmlWithSyllablesAndWithoutBackgroundVocals() {
        String ttml = "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\"><body><div>"
                + "<p begin=\"0:05.200\" end=\"0:07.000\"><span begin=\"0:05.200\" end=\"0:05.600\">Light</span> "
                + "<span begin=\"0:05.650\" end=\"0:05.900\">the</span> <span begin=\"0:06.100\" end=\"0:06.300\">lan</span>"
                + "<span begin=\"0:06.300\" end=\"0:06.700\">terns</span> <span ttm:role=\"x-bg\" begin=\"0:06.400\">"
                + "<span begin=\"0:06.400\">(oh)</span></span></p>"
                + "<p begin=\"9.000s\"><span begin=\"9.000s\">Paper</span> <span begin=\"9.400s\">boats</span></p>"
                + "</div></body></tt>";
        String body = "{\"ttml\":" + com.google.gson.JsonParser.parseString("\"\"").toString().replace("\"\"", "\""
                + ttml.replace("\"", "\\\"") + "\"") + "}";
        TimedWords words = BetterLyricsClient.parse(body).orElseThrow();
        assertEquals(2, words.lines().size());
        assertEquals("Light the lanterns", words.lines().get(0).text());
        assertEquals(List.of(5200L, 5650L, 6100L),
                words.lines().get(0).words().stream().map(TimedWords.Word::startMs).toList());
        assertEquals(9400L, words.lines().get(1).words().get(1).startMs());
        assertEquals(3_723_400L, BetterLyricsClient.time("1:02:03.4"));
        assertEquals(-1L, BetterLyricsClient.time("soon"));
    }

    @Test
    void readsSyncLrcKaraokeAndIgnoresLinesOnly() {
        String karaoke = """
                {"type":"karaoke","format":"lrc","lyrics":"[00:05.20]<00:05.20>Light {agent:v1}<00:05.65>the <00:06.10>lanterns\\n[00:09.00]<00:09.00>Paper <00:09.40>boats"}""";
        TimedWords words = SyncLrcClient.parse(karaoke).orElseThrow();
        assertEquals("SyncLRC", words.source());
        assertEquals(2, words.lines().size());
        assertEquals("Light the lanterns", words.lines().get(0).text());
        assertEquals(List.of(5200L, 5650L, 6100L),
                words.lines().get(0).words().stream().map(TimedWords.Word::startMs).toList());
        // Without karaoke lyrics SyncLRC hands out lines or plain text; those have no word times.
        assertTrue(SyncLrcClient.parse("""
                {"type":"synced","format":"lrc","lyrics":"[00:05.20]Light the lanterns"}""").isEmpty());
        assertTrue(SyncLrcClient.parse("""
                {"type":"karaoke","format":"lrc","lyrics":null}""").isEmpty());
    }

    @Test
    void readsNeteaseYrcAndSkipsCredits() {
        String yrc = """
                {"t":0,"c":[{"tx":"作词: "},{"tx":"Somebody"}]}
                [0,1000](0,1000,0)作词 : Somebody
                [12000,3000](12000,400,0)Pa(12400,300,0)per (12700,500,0)boats (13200,800,0)float
                [16000,2000](16000,500,0)Down(0,0,0) (16600,700,0)stream
                """;
        TimedWords words = NeteaseClient.parseYrc(yrc).orElseThrow();
        assertEquals(2, words.lines().size());
        TimedWords.Line first = words.lines().get(0);
        assertEquals("Paper boats float", first.text());
        assertEquals(12000, first.words().get(0).startMs());
        assertEquals(12700, first.words().get(1).startMs());
        // A lone space marked at 0 ms only separates words.
        assertEquals("Down stream", words.lines().get(1).text());
        assertEquals(16600, words.lines().get(1).words().get(1).startMs());
    }

    @Test
    void neteaseAnswerWithoutYrcHasNoWordTimes() {
        assertTrue(NeteaseClient.parse("{\"lrc\":{\"lyric\":\"[00:01.00]only lines\"}}").isEmpty());
    }

    @Test
    void unpacksAndReadsKugouKrc() throws Exception {
        String krc = """
                [ti:Lanterns]
                [ar:The Made Up Band]
                [0,2000]<0,1000,0>The Made Up Band - <1000,1000,0>Lanterns
                [20000,3000]<0,500,0>Light <500,400,0>the <900,800,0>lan<1700,600,0>terns
                [24000,2000]<0,700,0>Hold <700,900,0>on
                """;
        String back = KugouClient.decode(pack(krc));
        assertEquals(krc, back);
        TimedWords words = KugouClient.parseKrc(back).orElseThrow().withoutTitleLine("Lanterns");
        // The "Artist - Title" line is not sung and is left out.
        assertEquals(2, words.lines().size());
        assertEquals("Light the lanterns", words.lines().get(0).text());
        assertEquals(20900, words.lines().get(0).words().get(2).startMs());
        assertEquals(24700, words.lines().get(1).words().get(1).startMs());
    }

    @Test
    void titleLinesAreLeftOutButSungLinesWithADashStay() {
        TimedWords words = new TimedWords("X", List.of(
                line(0, "Lanterns (Single Version) - The Made Up Band"),
                line(5000, "Light the lanterns - all of them"),
                line(9000, "Winter＇s night")));
        TimedWords kept = words.withoutTitleLine("Lanterns - 2011 Remaster");
        assertEquals(2, kept.lines().size());
        assertEquals("Light the lanterns - all of them", kept.lines().get(0).text());
        // Full-width forms are made plain.
        assertEquals("Winter's night", TimedWords.line(List.of(new TimedWords.Word(0, "Winter＇s "),
                new TimedWords.Word(300, "night"))).text());
    }

    private static TimedWords.Line line(long start, String text) {
        List<TimedWords.Word> words = new java.util.ArrayList<>();
        for (String word : text.split(" ")) {
            words.add(new TimedWords.Word(start, word));
        }
        return new TimedWords.Line(start, words);
    }

    @Test
    void readsDeezerWordByWordLines() {
        String body = """
                {"data":{"track":{"lyrics":{"synchronizedWordByWordLines":[
                  {"start":5000,"words":[{"start":5000,"word":"Morning"},{"start":5600,"word":"comes"}]},
                  {"start":8000,"words":[{"start":8000,"word":"Slowly"}]}]}}}}
                """;
        TimedWords words = DeezerClient.parse(body).orElseThrow();
        assertEquals("Deezer", words.source());
        assertEquals("Morning comes", words.lines().get(0).text());
        assertEquals(5600, words.lines().get(0).words().get(1).startMs());
        assertTrue(DeezerClient.parse("{\"data\":{\"track\":{\"lyrics\":{\"synchronizedWordByWordLines\":null}}}}").isEmpty());
        assertTrue(DeezerClient.parse("{\"errors\":[{\"message\":\"nope\"}],\"data\":{\"track\":null}}").isEmpty());
    }

    @Test
    void refusalsInsideAnAnswerAreErrors() throws Exception {
        NeteaseClient.checkCode("{\"result\":{\"songs\":[]},\"code\":200}");
        assertThrows(java.io.IOException.class, () -> NeteaseClient.checkCode("{\"code\":-460,\"msg\":\"Cheating\"}"));
        KugouClient.checkStatus("{\"status\":200,\"candidates\":[]}");
        assertThrows(java.io.IOException.class, () -> KugouClient.checkStatus("{\"status\":0,\"errcode\":1}"));
    }

    @Test
    void aRefusedDeezerSessionIsAnErrorButAnUnknownSongIsNot() throws Exception {
        // Answers as Deezer gave them on 2026-12-10.
        assertEquals(DeezerClient.Offer.UNKNOWN, DeezerClient.offerOf(deezer("track-not-found.json")));
        assertEquals(DeezerClient.Offer.UNKNOWN, DeezerClient.offerOf(deezer("no-lyrics.json")));
        assertThrows(java.io.IOException.class, () -> DeezerClient.offerOf(deezer("jwt-invalid.json")));
        // A song with lyrics, only not word by word, as Deezer answered before it kept lyrics for subscribers.
        assertEquals(DeezerClient.Offer.ALLOWED, DeezerClient.offerOf(
                "{\"data\":{\"track\":{\"lyrics\":{\"synchronizedWordByWordLines\":null}}}}"));
    }

    @Test
    void lyricsDeezerHoldsBackFromTheOfferAreNothingForTheSongNotAFailure() throws Exception {
        // Since late 2026 the answer to an anonymous session for every song, from every country tried.
        String body = deezer("not-in-offer.json");
        assertEquals(DeezerClient.Offer.REFUSED, DeezerClient.offerOf(body));
        assertTrue(DeezerClient.parse(body).isEmpty());
        // Held back next to an error of another kind is still that error.
        assertThrows(java.io.IOException.class, () -> DeezerClient.offerOf(
                "{\"errors\":[{\"type\":\"LyricsContentNotAvailableError\"},{\"type\":\"JwtTokenExpiredError\"}],"
                        + "\"data\":{\"track\":null}}"));
    }

    @Test
    void deezerRestsForADayAfterThreeSongsInARowWereHeldBack() {
        DeezerClient.Refusals refusals = new DeezerClient.Refusals();
        long now = 1_000_000;
        assertFalse(refusals.refused(now));
        assertFalse(refusals.refused(now + 1));
        // Lyrics given for one song start the count anew: a few songs Deezer holds back are no rest.
        refusals.allowed();
        assertFalse(refusals.refused(now + 2));
        assertFalse(refusals.refused(now + 3));
        assertFalse(refusals.resting(now + 3));
        assertEquals(0, refusals.restingUntilMs(now + 3));
        assertTrue(refusals.refused(now + 4));
        long until = now + 4 + DeezerClient.Refusals.REST_MS;
        assertTrue(refusals.resting(now + 5));
        assertEquals(until, refusals.restingUntilMs(now + 5));
        assertFalse(refusals.resting(until));
        // After the rest a single song held back is enough to rest again.
        assertTrue(refusals.refused(until));
        assertTrue(refusals.resting(until + 1));
        refusals.allowed();
        assertFalse(refusals.resting(until + 1));
    }

    @Test
    void aServiceThatHoldsBackFromEveryoneIsNamedForTheStatusOnlyWhenSwitchedOn() {
        WordTimeSource refusing = new WordTimeSource() {
            @Override
            public String name() {
                return "Deezer";
            }

            @Override
            public java.util.Optional<TimedWords> find(NowPlaying track) {
                return java.util.Optional.empty();
            }

            @Override
            public long refusingUntilMs() {
                return 5_000;
            }
        };
        WordTimeFinder finder = new WordTimeFinder(List.of(refusing, new DeezerClient("test")));
        assertEquals(java.util.Map.of("Deezer", 5_000L), finder.refusing(java.util.Set.of("deezer", "netease")));
        assertTrue(finder.refusing(java.util.Set.of("netease")).isEmpty());
        // A client that was never held back is asked as usual.
        assertEquals(0, new DeezerClient("test").refusingUntilMs());
    }

    private static String deezer(String name) throws java.io.IOException {
        try (java.io.InputStream in = WordSourcesTest.class.getResourceAsStream("/deezer/" + name)) {
            if (in == null) {
                throw new java.io.IOException("no fixture " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void aDeezerSessionIsRenewedBeforeItsOwnLifetimeRunsOut() {
        // Deezer's anonymous sessions live six minutes (measured 2026-10-26); asked after ten, every request failed.
        java.util.Base64.Encoder base64 = java.util.Base64.getUrlEncoder().withoutPadding();
        String jwt = base64.encodeToString("{\"alg\":\"HS256\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "."
                + base64.encodeToString("{\"iat\":1793032000,\"exp\":1793032360,\"unlogged\":true}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".signature";
        assertEquals(1_000_000 + 330_000, DeezerClient.renewAtMs(jwt, 1_000_000));
        assertEquals(1_000_000 + 300_000, DeezerClient.renewAtMs("not a jwt", 1_000_000));
    }

    @Test
    void searchHitsMustBeTheSameSongAndLength() {
        NowPlaying track = new NowPlaying("test", "Lanterns - 2011 Remaster", "The Made Up Band", "", true, 0, 200_000, 0);
        List<SearchHit> hits = List.of(
                new SearchHit("1", "Lanterns (Live)", "The Made Up Band", 260_000, ""),
                new SearchHit("2", "Lanterns", "Somebody Else", 200_000, ""),
                new SearchHit("3", "Lanterns", "The Made Up Band", 202_000, ""),
                new SearchHit("4", "Lanterns", "The Made Up Band", 200_500, ""));
        List<SearchHit> matching = SearchHit.matching(track, hits, 5);
        assertEquals(List.of("4", "3"), matching.stream().map(SearchHit::id).toList());
    }

    @Test
    void otherCutsOfASongLeaveOutLiveTakesAndRemixes() {
        NowPlaying track = new NowPlaying("test", "Lanterns - Remastered 2016", "The Made Up Band", "", true, 0, 300_000, 0);
        List<SearchHit> hits = List.of(
                new SearchHit("1", "Lanterns (Live)", "The Made Up Band", 280_000, ""),
                new SearchHit("2", "Lanterns (Radio Edit)", "The Made Up Band", 230_000, ""),
                new SearchHit("3", "Lanterns (Club Remix)", "The Made Up Band", 290_000, ""),
                new SearchHit("4", "Lanterns", "The Made Up Band", 299_000, ""),
                new SearchHit("5", "Lanterns (Remastered)", "The Made Up Band", 260_000, ""),
                new SearchHit("6", "Lanterns Of The Sea", "The Made Up Band", 250_000, ""));
        assertEquals(List.of("5", "2"), SearchHit.otherCuts(track, hits, 2).stream().map(SearchHit::id).toList());
    }

    private static byte[] pack(String text) {
        Deflater deflater = new Deflater();
        deflater.setInput(text.getBytes(StandardCharsets.UTF_8));
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("krc1".getBytes(StandardCharsets.US_ASCII));
        byte[] buffer = new byte[4096];
        byte[] key = {64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, (byte) 206, (byte) 210, 110, 105};
        int i = 0;
        while (!deflater.finished()) {
            int n = deflater.deflate(buffer);
            for (int k = 0; k < n; k++, i++) {
                out.write(buffer[k] ^ key[i % key.length]);
            }
        }
        return out.toByteArray();
    }
}
