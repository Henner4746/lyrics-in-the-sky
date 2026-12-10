package de.henner.lyricsinthesky.channels;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.henner.lyricsinthesky.SkyLyricsConfig;
import de.henner.lyricsinthesky.channels.ServerLink.Channel;
import de.henner.lyricsinthesky.channels.ServerLink.Listening;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerLinkTest {
    private static final String SERVER = "lennosmp.de";
    private static final String KARAOKE = "{\"v\":1,\"type\":\"karaoke\",\"artist\":\"ABBA\",\"title\":\"Waterloo\","
            + "\"durationMs\":168000,\"startInMs\":2000}";

    private record Sent(Channel channel, JsonObject json) {
        String type() {
            return json.has("type") ? json.get("type").getAsString() : "";
        }
    }

    private SkyLyricsConfig config;
    private Consent consent;
    private final List<Sent> sent = new ArrayList<>();
    private final List<String> askedShare = new ArrayList<>();
    private final List<Protocol.Karaoke> askedKaraoke = new ArrayList<>();
    /** Every call of {@link ServerLink.Screen#karaoke}, {@code null} for a stop. */
    private final List<KaraokeSession> shown = new ArrayList<>();
    private ServerLink link;

    @BeforeEach
    void connect(@TempDir Path dir) {
        config = SkyLyricsConfig.load(dir.resolve("lyricsinthesky.json"));
        consent = new Consent(config);
        link = new ServerLink(consent, "1.4.0+mc26.3",
                (channel, json) -> sent.add(new Sent(channel, JsonParser.parseString(json).getAsJsonObject())),
                new ServerLink.Screen() {
                    @Override
                    public void askShare(String server) {
                        askedShare.add(server);
                    }

                    @Override
                    public void askKaraoke(String server, Protocol.Karaoke song) {
                        askedKaraoke.add(song);
                    }

                    @Override
                    public void karaoke(KaraokeSession session) {
                        shown.add(session);
                    }
                });
        link.join("LennoSMP.de:25565");
    }

    private static Listening song(String title, long positionMs, boolean playing) {
        return new Listening("Daft Punk", title, "Discovery", 320_000, positionMs, playing, -1, null);
    }

    private static Listening singing(Listening song, int index, String line) {
        return new Listening(song.artist(), song.title(), song.album(), song.durationMs(), song.positionMs(),
                song.playing(), index, line);
    }

    private void tick(Listening now, long atMs) {
        link.tick(() -> now, atMs);
    }

    /** Plays one song from {@code fromMs} to {@code toMs}, a tick every 50 ms, its position running with the clock. */
    private void play(String title, long startedAtMs, long fromMs, long toMs) {
        for (long t = fromMs; t <= toMs; t += 50) {
            tick(song(title, t - startedAtMs, true), t);
        }
    }

    private List<Sent> on(Channel channel) {
        return sent.stream().filter(message -> message.channel() == channel).toList();
    }

    private void allow(long atMs) {
        consent.setShare(SERVER, true);
        link.choicesChanged(atMs);
    }

    @Test
    void nothingGoesOutBeforeTheServerSaysHelloEvenWhenAllowed() {
        consent.setShare(SERVER, true);
        consent.setKaraoke(SERVER, true);
        link.choicesChanged(0);
        play("One More Time", 0, 0, 10_000);
        link.learned("Daft Punk", "One More Time");
        link.onEvent(KARAOKE, 10_000);
        assertEquals(List.of(), sent);
        assertEquals(List.of(), askedShare);
        assertEquals(List.of(), shown);
    }

    @Test
    void theHelloIsAnsweredAtOnceButWhatPlaysWaitsForThePlayer() {
        link.onHello("{\"v\":1}");
        assertEquals(1, sent.size());
        JsonObject answer = sent.get(0).json();
        assertEquals(Channel.HELLO, sent.get(0).channel());
        assertEquals(1, answer.get("v").getAsInt());
        assertEquals("1.4.0+mc26.3", answer.get("mod").getAsString());
        assertFalse(answer.get("share").getAsBoolean());
        assertFalse(answer.get("lyrics").getAsBoolean());
        assertFalse(answer.get("karaoke").getAsBoolean());
        assertEquals(List.of(SERVER), askedShare);
        play("One More Time", 0, 0, 10_000);
        link.learned("Daft Punk", "One More Time");
        assertEquals(1, sent.size());
        // A second hello (the plugin reloaded) is answered again, but the player is asked once per connection.
        link.onHello("{\"v\":1}");
        assertEquals(2, on(Channel.HELLO).size());
        assertEquals(List.of(SERVER), askedShare);
    }

    @Test
    void withTheChannelsOffAHelloIsNotEvenAnsweredUntilTheyAreOn() {
        config.serverChannels = false;
        link.onHello("{\"v\":1}");
        play("One More Time", 0, 0, 5_000);
        assertEquals(List.of(), sent);
        assertEquals(List.of(), askedShare);
        config.serverChannels = true;
        link.choicesChanged(5_000);
        assertEquals(1, on(Channel.HELLO).size());
        assertEquals(List.of(SERVER), askedShare);
    }

    @Test
    void aDeniedServerGetsTheAnswerButNeverWhatPlays() {
        consent.setShare(SERVER, false);
        link.onHello("{\"v\":1}");
        play("One More Time", 0, 0, 10_000);
        assertEquals(1, sent.size());
        assertEquals(List.of(), askedShare);
    }

    @Test
    void allowingTellsTheServerAtOnceAndThenWhatPlays() {
        link.onHello("{\"v\":1}");
        allow(1_000);
        Sent answer = sent.get(sent.size() - 1);
        assertEquals(Channel.HELLO, answer.channel());
        assertTrue(answer.json().get("share").getAsBoolean());
        tick(song("One More Time", 42_000, true), 1_000);
        List<Sent> playing = on(Channel.NOWPLAYING);
        assertEquals(1, playing.size());
        JsonObject message = playing.get(0).json();
        assertEquals(java.util.Set.of("v", "artist", "title", "album", "durationMs", "positionMs", "playing"),
                message.keySet());
        assertEquals("One More Time", message.get("title").getAsString());
        assertEquals(42_000, message.get("positionMs").getAsLong());
        assertTrue(message.get("playing").getAsBoolean());
    }

    @Test
    void songChangesGoOutAtMostEveryThreeSeconds() {
        link.onHello("{\"v\":1,\"features\":[\"nowplaying\"]}");
        allow(0);
        tick(song("A", 0, true), 0);
        tick(song("B", 0, true), 1_000);
        tick(song("C", 0, true), 2_000);
        tick(song("C", 999, true), 2_999);
        assertEquals(1, on(Channel.NOWPLAYING).size());
        tick(song("C", 1_000, true), 3_000);
        assertEquals(2, on(Channel.NOWPLAYING).size());
        // The songs skipped over in between are never told: the one playing when it was due is.
        assertEquals("C", on(Channel.NOWPLAYING).get(1).json().get("title").getAsString());
        tick(song("D", 0, true), 3_050);
        assertEquals(2, on(Channel.NOWPLAYING).size());
        tick(song("D", 2_950, true), 6_000);
        assertEquals(3, on(Channel.NOWPLAYING).size());
    }

    @Test
    void aPauseIsToldOnceDueAndAPauseAndResumeInsideTheGapNotAtAll() {
        link.onHello("{\"v\":1}");
        allow(0);
        tick(song("A", 0, true), 0);
        tick(song("A", 1_000, false), 1_000);
        tick(song("A", 1_000, true), 2_000);
        play("A", 1_000, 2_000, 8_000);
        assertEquals(1, on(Channel.NOWPLAYING).size());
        // A pause that lasts is told as soon as it is due.
        tick(song("A", 7_100, false), 8_100);
        tick(song("A", 7_100, false), 9_000);
        assertEquals(2, on(Channel.NOWPLAYING).size());
        assertFalse(on(Channel.NOWPLAYING).get(1).json().get("playing").getAsBoolean());
        tick(song("A", 7_100, false), 10_500);
        tick(song("A", 7_100, true), 11_000);
        assertEquals(2, on(Channel.NOWPLAYING).size());
        tick(song("A", 7_200, true), 11_100);
        assertEquals(3, on(Channel.NOWPLAYING).size());
        assertTrue(on(Channel.NOWPLAYING).get(2).json().get("playing").getAsBoolean());
    }

    @Test
    void playingOnIsNoChangeButAJumpWithinTheSongIs() {
        link.onHello("{\"v\":1}");
        allow(0);
        play("A", 0, 0, 20_000);
        assertEquals(1, on(Channel.NOWPLAYING).size());
        // Reports wobble by a second or two: still no change.
        tick(song("A", 22_500, true), 20_050);
        assertEquals(1, on(Channel.NOWPLAYING).size());
        tick(song("A", 90_000, true), 20_100);
        assertEquals(2, on(Channel.NOWPLAYING).size());
        assertEquals(90_000, on(Channel.NOWPLAYING).get(1).json().get("positionMs").getAsLong());
        assertTrue(ServerLink.differs(song("A", 0, false), song("A", 5_000, false), 10_000));
        assertFalse(ServerLink.differs(song("A", 5_000, false), song("A", 5_000, false), 60_000));
        assertTrue(ServerLink.differs(null, song("A", 0, true), 0));
        assertFalse(ServerLink.differs(null, null, 0));
    }

    @Test
    void whenTheMusicStopsTheServerHearsNothingPlays() {
        link.onHello("{\"v\":1}");
        allow(0);
        tick(song("A", 0, true), 0);
        tick(null, 5_000);
        List<Sent> playing = on(Channel.NOWPLAYING);
        assertEquals(2, playing.size());
        assertEquals("{\"v\":1,\"playing\":false}", playing.get(1).json().toString());
        tick(null, 10_000);
        assertEquals(2, on(Channel.NOWPLAYING).size());
    }

    @Test
    void songStartIsOnlyForSongsThatStartWhileSharing() {
        link.onHello("{\"v\":1}");
        allow(0);
        tick(song("A", 30_000, true), 0);
        assertEquals(List.of(), on(Channel.EVENT));
        tick(song("B", 0, true), 4_000);
        List<Sent> events = on(Channel.EVENT);
        assertEquals(1, events.size());
        assertEquals("song_start", events.get(0).type());
        assertEquals("B", events.get(0).json().get("title").getAsString());
        assertEquals(320_000, events.get(0).json().get("durationMs").getAsLong());
        // A paused song coming back is no new start.
        tick(song("B", 1_000, false), 8_000);
        tick(song("B", 1_000, true), 12_000);
        assertEquals(1, on(Channel.EVENT).size());
    }

    @Test
    void theLyricLineNeedsItsOwnSwitchAndComesAtMostOnceASecond() {
        link.onHello("{\"v\":1}");
        allow(0);
        Listening a = song("A", 0, true);
        tick(singing(a, 0, "One more time"), 0);
        assertFalse(on(Channel.NOWPLAYING).get(0).json().has("line"));
        assertTrue(on(Channel.EVENT).stream().noneMatch(event -> event.type().equals("line")));

        config.serverShareLyrics = true;
        link.choicesChanged(100);
        Sent answer = sent.get(sent.size() - 1);
        assertEquals(Channel.HELLO, answer.channel());
        assertTrue(answer.json().get("lyrics").getAsBoolean());
        tick(singing(song("A", 100, true), 0, "One more time"), 100);
        tick(singing(song("A", 600, true), 1, "We're gonna celebrate"), 600);
        tick(singing(song("A", 1_000, true), 2, "Oh yeah, all right"), 1_000);
        tick(singing(song("A", 1_100, true), 2, "Oh yeah, all right"), 1_100);
        tick(singing(song("A", 1_200, true), 2, "Oh yeah, all right"), 1_200);
        List<Sent> lines = on(Channel.EVENT).stream().filter(event -> event.type().equals("line")).toList();
        assertEquals(2, lines.size());
        assertEquals(0, lines.get(0).json().get("index").getAsInt());
        assertEquals("Oh yeah, all right", lines.get(1).json().get("text").getAsString());
        // The next nowplaying carries the line being sung.
        tick(singing(song("B", 0, true), 0, "Harder, better"), 4_000);
        JsonObject last = on(Channel.NOWPLAYING).get(on(Channel.NOWPLAYING).size() - 1).json();
        assertEquals("B", last.get("title").getAsString());
        assertEquals("Harder, better", last.get("line").getAsString());

        config.serverShareLyrics = false;
        link.choicesChanged(5_000);
        tick(singing(song("B", 6_000, true), 3, "Faster, stronger"), 6_000);
        assertEquals(3, on(Channel.EVENT).stream().filter(event -> event.type().equals("line")).count());
    }

    @Test
    void denyingLaterTellsTheServerAndEndsEverything() {
        link.onHello("{\"v\":1}");
        allow(0);
        play("A", 0, 0, 3_000);
        int before = sent.size();
        consent.setShare(SERVER, false);
        link.choicesChanged(3_000);
        assertEquals(before + 1, sent.size());
        assertFalse(sent.get(sent.size() - 1).json().get("share").getAsBoolean());
        tick(song("B", 0, true), 10_000);
        link.learned("Daft Punk", "B");
        assertEquals(before + 1, sent.size());
        // Allowed again: the server is told at once what plays.
        allow(20_000);
        tick(song("B", 10_000, true), 20_000);
        assertEquals(2, on(Channel.NOWPLAYING).size());
        assertEquals("B", on(Channel.NOWPLAYING).get(on(Channel.NOWPLAYING).size() - 1).json().get("title").getAsString());
    }

    @Test
    void switchingTheChannelsOffSaysOneLastWordThenNothing() {
        consent.setKaraoke(SERVER, true);
        link.onHello("{\"v\":1}");
        allow(0);
        tick(song("A", 0, true), 0);
        link.onEvent(KARAOKE, 0);
        assertNotNull(link.karaoke());
        int before = sent.size();
        config.serverChannels = false;
        link.choicesChanged(1_000);
        assertEquals(before + 1, sent.size());
        JsonObject last = sent.get(sent.size() - 1).json();
        assertFalse(last.get("share").getAsBoolean());
        assertFalse(last.get("karaoke").getAsBoolean());
        assertNull(link.karaoke());
        tick(song("B", 0, true), 10_000);
        link.learned("Daft Punk", "B");
        link.onEvent(KARAOKE.replace("Waterloo", "SOS"), 20_000);
        link.choicesChanged(21_000);
        assertEquals(before + 1, sent.size());
        assertNull(link.karaoke());
    }

    @Test
    void aServerOnlyReadingNowPlayingGetsNoEventsAndOneWantingNothingIsNotAsked() {
        link.onHello("{\"v\":1,\"features\":[\"nowplaying\"]}");
        allow(0);
        tick(song("A", 0, true), 0);
        tick(song("B", 0, true), 5_000);
        link.learned("Daft Punk", "B");
        assertEquals(List.of(), on(Channel.EVENT));
        assertEquals(2, on(Channel.NOWPLAYING).size());

        link.join("quiet.example");
        link.onHello("{\"v\":1,\"features\":[]}");
        assertEquals(List.of(SERVER), askedShare);
    }

    @Test
    void aServerOnlyReadingEventsGetsNoNowPlaying() {
        link.onHello("{\"v\":1,\"features\":[\"events\"]}");
        allow(0);
        tick(song("A", 0, true), 0);
        tick(song("B", 0, true), 5_000);
        link.learned("Daft Punk", "B");
        assertEquals(List.of(), on(Channel.NOWPLAYING));
        assertEquals(List.of("song_start", "learned"), on(Channel.EVENT).stream().map(Sent::type).toList());
    }

    @Test
    void brokenMessagesAreIgnoredWithoutThrowing() {
        assertDoesNotThrow(() -> {
            link.onHello("garbage");
            link.onHello(null);
            link.onHello("");
        });
        assertEquals(List.of(), sent);
        assertNull(link.hello());
        link.onHello("{\"v\":1}");
        int before = sent.size();
        assertDoesNotThrow(() -> {
            link.onEvent("garbage", 0);
            link.onEvent(null, 0);
            link.onEvent("{\"v\":1,\"type\":\"karaoke\"}", 0);
            link.onEvent("{\"v\":1,\"type\":\"fireworks\"}", 0);
        });
        assertEquals(before, sent.size());
        assertEquals(List.of(), askedKaraoke);
        assertEquals(List.of(), shown);
    }

    @Test
    void aKaraokeSongWaitsForThePlayersAnswerAndRunsOnThisPcsClock() {
        link.onHello("{\"v\":1}");
        link.onEvent(KARAOKE, 10_000);
        assertEquals(1, askedKaraoke.size());
        assertEquals("Waterloo", askedKaraoke.get(0).title());
        assertEquals(List.of(), shown);
        consent.setKaraoke(SERVER, true);
        link.choicesChanged(11_000);
        assertEquals(1, shown.size());
        KaraokeSession session = shown.get(0);
        assertEquals(12_000, session.startAtMs());
        assertTrue(sent.get(sent.size() - 1).json().get("karaoke").getAsBoolean());
        NowPlaying before = session.at(11_000);
        assertFalse(before.playing());
        assertEquals(0, before.positionMs());
        NowPlaying during = session.at(22_000);
        assertTrue(during.playing());
        assertEquals(10_000, during.positionMs());
        assertEquals("Waterloo", during.title());
        assertEquals("ABBA", during.artist());
        assertEquals(168_000, during.durationMs());
        tick(null, 12_000 + 167_999);
        assertEquals(1, shown.size());
        tick(null, 12_000 + 168_000);
        assertEquals(2, shown.size());
        assertNull(shown.get(1));
        assertNull(link.karaoke());
    }

    @Test
    void aKaraokeSongThatEndedWhileWaitingIsNotStartedLater() {
        link.onHello("{\"v\":1}");
        link.onEvent(KARAOKE, 0);
        tick(null, 200_000);
        consent.setKaraoke(SERVER, true);
        link.choicesChanged(200_000);
        assertEquals(List.of(), shown);
    }

    @Test
    void anAllowedServerStartsAndStopsItsSongsButNotBackToBack() {
        consent.setKaraoke(SERVER, true);
        link.onHello("{\"v\":1}");
        link.onEvent(KARAOKE, 0);
        assertEquals(List.of(), askedKaraoke);
        assertEquals("Waterloo", link.karaoke().title());
        link.onEvent(KARAOKE.replace("Waterloo", "SOS"), 1_000);
        assertEquals("Waterloo", link.karaoke().title());
        link.onEvent(KARAOKE.replace("Waterloo", "SOS"), ServerLink.KARAOKE_GAP_MS);
        assertEquals("SOS", link.karaoke().title());
        link.onEvent("{\"v\":1,\"type\":\"karaoke_stop\"}", 6_000);
        assertNull(link.karaoke());
        assertNull(shown.get(shown.size() - 1));
    }

    @Test
    void aDeniedServerNeverShowsSongsAndIsNotAsked() {
        consent.setKaraoke(SERVER, false);
        link.onHello("{\"v\":1}");
        link.onEvent(KARAOKE, 0);
        assertEquals(List.of(), askedKaraoke);
        assertEquals(List.of(), shown);
        // Denying while one plays stops it.
        consent.setKaraoke(SERVER, true);
        link.choicesChanged(10_000);
        link.onEvent(KARAOKE, 10_000);
        assertNotNull(link.karaoke());
        consent.setKaraoke(SERVER, false);
        link.choicesChanged(11_000);
        assertNull(link.karaoke());
    }

    @Test
    void leavingEndsTheKaraokeAndTheNextServerStartsFromNothing() {
        consent.setKaraoke(SERVER, true);
        consent.setShare(SERVER, true);
        link.onHello("{\"v\":1}");
        link.onEvent(KARAOKE, 0);
        link.leave();
        assertNull(shown.get(shown.size() - 1));
        assertNull(link.server());
        int before = sent.size();
        link.join("other.net");
        consent.setShare("other.net", true);
        play("A", 0, 0, 5_000);
        link.onEvent(KARAOKE, 5_000);
        assertEquals(before, sent.size());
        assertNull(link.karaoke());
        assertEquals("other.net", link.server());
    }

    @Test
    void songsHoergenauLearnedAreToldWhereAllowed() {
        link.onHello("{\"v\":1}");
        link.learned("ABBA", "Waterloo");
        assertEquals(List.of(), on(Channel.EVENT));
        allow(0);
        link.learned("ABBA", "Waterloo");
        List<Sent> events = on(Channel.EVENT);
        assertEquals(1, events.size());
        assertEquals("learned", events.get(0).type());
        assertEquals("Waterloo", events.get(0).json().get("title").getAsString());
    }

    @Test
    void theLyricLineIsWorkedOutOnlyWhenItWouldGoOut() {
        assertFalse(link.sharesLyrics());
        config.serverShareLyrics = true;
        consent.setShare(SERVER, true);
        assertFalse(link.sharesLyrics());
        link.onHello("{\"v\":1}");
        assertTrue(link.sharesLyrics());
        // Nothing is asked of the game before the server said hello.
        link.join("other.net");
        link.tick(() -> {
            throw new AssertionError("asked before hello");
        }, 0);
    }
}
