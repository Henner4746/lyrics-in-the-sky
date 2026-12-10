package de.henner.lyricsinthesky.channels;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProtocolTest {
    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void aBareHelloAsFirstAgreedWantsWhatPlaysAndEvents() {
        Protocol.ServerHello hello = Protocol.parseHello("{\"v\": 1}").orElseThrow();
        assertEquals(1, hello.version());
        assertTrue(hello.wants("nowplaying"));
        assertTrue(hello.wants("events"));
    }

    @Test
    void aHelloListsWhatTheServerWantsAndUnknownWishesAreLeftOut() {
        Protocol.ServerHello hello = Protocol.parseHello("{\"v\":1,\"features\":[\"nowplaying\",\"teleport\",3,null]}")
                .orElseThrow();
        assertEquals(Set.of("nowplaying"), hello.features());
        assertEquals(Set.of(), Protocol.parseHello("{\"v\":1,\"features\":[]}").orElseThrow().features());
        // A newer server is still answered; it falls back to what the mod speaks.
        Protocol.ServerHello newer = Protocol.parseHello("{\"v\":2,\"features\":[\"events\"],\"motd\":{\"a\":[1]}}")
                .orElseThrow();
        assertEquals(2, newer.version());
        assertEquals(Set.of("events"), newer.features());
        assertEquals(1, Protocol.parseHello("{\"v\":1.0}").orElseThrow().version());
    }

    @Test
    void brokenHellosAreDroppedWithoutThrowing() {
        for (String json : List.of("", "   ", "hello", "[]", "{}", "null", "{\"v\":0}", "{\"v\":-3}", "{\"v\":\"1\"}",
                "{\"v\":1.5}", "{\"v\":true}", "{\"v\":1,\"features\":\"nowplaying\"}", "{\"v\":1", "{\"v\":1}}}",
                "\u0000\u0001")) {
            assertTrue(Protocol.parseHello(json).isEmpty(), json);
        }
        assertTrue(Protocol.parseHello(null).isEmpty());
        assertTrue(Protocol.parseHello("{\"v\":1,\"pad\":\"" + "x".repeat(Protocol.MAX_BYTES) + "\"}").isEmpty());
        String deep = "{\"v\":1,\"x\":" + "[".repeat(4000) + "]".repeat(4000) + "}";
        assertDoesNotThrow(() -> Protocol.parseHello(deep));
        assertDoesNotThrow(() -> Protocol.parseEvent(deep));
    }

    @Test
    void theAnswerTellsTheModsVersionAndWhatThePlayerAllowed() {
        JsonObject hello = json(Protocol.clientHello("1.4.0+mc26.3", true, false, true));
        assertEquals(Set.of("v", "mod", "share", "lyrics", "karaoke"), hello.keySet());
        assertEquals(1, hello.get("v").getAsInt());
        assertEquals("1.4.0+mc26.3", hello.get("mod").getAsString());
        assertTrue(hello.get("share").getAsBoolean());
        assertFalse(hello.get("lyrics").getAsBoolean());
        assertTrue(hello.get("karaoke").getAsBoolean());
    }

    @Test
    void nowPlayingCarriesTheSongAndNothingElse() {
        JsonObject message = json(Protocol.nowPlaying(
                new Protocol.Song("Daft Punk", "One More Time", "Discovery", 320_357, 42_000, true), null));
        assertEquals(Set.of("v", "artist", "title", "album", "durationMs", "positionMs", "playing"), message.keySet());
        assertEquals(1, message.get("v").getAsInt());
        assertEquals("Daft Punk", message.get("artist").getAsString());
        assertEquals("One More Time", message.get("title").getAsString());
        assertEquals("Discovery", message.get("album").getAsString());
        assertEquals(320_357, message.get("durationMs").getAsLong());
        assertEquals(42_000, message.get("positionMs").getAsLong());
        assertTrue(message.get("playing").getAsBoolean());
    }

    @Test
    void theLineGoesWithItOnlyWhenThereIsOne() {
        Protocol.Song song = new Protocol.Song("A", "B", "", 1000, 10, false);
        assertEquals("One more time", json(Protocol.nowPlaying(song, "One more time")).get("line").getAsString());
        assertFalse(json(Protocol.nowPlaying(song, "  ")).has("line"));
        assertFalse(json(Protocol.nowPlaying(song, null)).has("line"));
    }

    @Test
    void nothingPlayingIsJustThat() {
        assertEquals("{\"v\":1,\"playing\":false}", Protocol.nowPlaying(null, "a line"));
    }

    @Test
    void quotesUmlautsEmojisAndLongNamesSurviveTheTrip() {
        String title = "Ätherwind \"live\" \\ 🎵\nzwei";
        JsonObject message = json(Protocol.nowPlaying(new Protocol.Song("x".repeat(500), title, "", 1, -5, true), null));
        assertEquals(title, message.get("title").getAsString());
        assertEquals(Protocol.MAX_NAME, message.get("artist").getAsString().length());
        assertEquals(0, message.get("positionMs").getAsLong());
        String emojis = "a" + "🎵".repeat(150);
        String cut = Protocol.cut(emojis, Protocol.MAX_NAME);
        assertEquals(Protocol.MAX_NAME - 1, cut.length());
        assertFalse(Character.isHighSurrogate(cut.charAt(cut.length() - 1)));
        assertEquals("", Protocol.cut(null, 5));
    }

    @Test
    void eventsFromTheMod() {
        JsonObject start = json(Protocol.songStart("ABBA", "Waterloo", 168_000));
        assertEquals(Set.of("v", "type", "artist", "title", "durationMs"), start.keySet());
        assertEquals("song_start", start.get("type").getAsString());
        assertEquals("Waterloo", start.get("title").getAsString());
        JsonObject line = json(Protocol.line(3, "My my, at Waterloo Napoleon did surrender"));
        assertEquals(Set.of("v", "type", "index", "text"), line.keySet());
        assertEquals("line", line.get("type").getAsString());
        assertEquals(3, line.get("index").getAsInt());
        JsonObject learned = json(Protocol.learned("ABBA", "Waterloo"));
        assertEquals("learned", learned.get("type").getAsString());
        assertEquals("ABBA", learned.get("artist").getAsString());
        assertEquals(1, learned.get("v").getAsInt());
    }

    @Test
    void aKaraokeSongFromTheServer() {
        Protocol.ServerEvent event = Protocol.parseEvent("{\"v\":1,\"type\":\"karaoke\",\"artist\":\"ABBA\","
                + "\"title\":\"Waterloo\",\"album\":\"Waterloo\",\"durationMs\":168000,\"startInMs\":5000}").orElseThrow();
        assertEquals(new Protocol.Karaoke("ABBA", "Waterloo", "Waterloo", 168_000, 5_000), event);
        // Without album and start: the song starts now.
        assertEquals(new Protocol.Karaoke("ABBA", "Waterloo", "", 168_000, 0), Protocol.parseEvent(
                "{\"v\":1,\"type\":\"karaoke\",\"artist\":\"ABBA\",\"title\":\"Waterloo\",\"durationMs\":168000}")
                .orElseThrow());
        // Started a minute ago, still running.
        assertEquals(-60_000, ((Protocol.Karaoke) Protocol.parseEvent("{\"v\":1,\"type\":\"karaoke\",\"artist\":\"A\","
                + "\"title\":\"B\",\"durationMs\":168000,\"startInMs\":-60000}").orElseThrow()).startInMs());
        // Formatting signs and control characters a server put in never reach the chat.
        Protocol.Karaoke clean = (Protocol.Karaoke) Protocol.parseEvent("{\"v\":1,\"type\":\"karaoke\","
                + "\"artist\":\"§cABBA\",\"title\":\" Water\\u0007loo§k \",\"durationMs\":168000}").orElseThrow();
        assertEquals("ABBA", clean.artist());
        assertEquals("Waterloo", clean.title());
    }

    @Test
    void brokenKaraokeSongsAreDropped() {
        String rest = "\"type\":\"karaoke\",\"artist\":\"ABBA\"";
        for (String json : List.of(
                "{\"v\":1," + rest + ",\"durationMs\":168000}",
                "{\"v\":1," + rest + ",\"title\":\"W\"}",
                "{\"v\":1," + rest + ",\"title\":\"W\",\"durationMs\":0}",
                "{\"v\":1," + rest + ",\"title\":\"W\",\"durationMs\":\"168000\"}",
                "{\"v\":1," + rest + ",\"title\":\"W\",\"durationMs\":7200000}",
                "{\"v\":1," + rest + ",\"title\":\"W\",\"durationMs\":168000,\"startInMs\":1200000}",
                "{\"v\":1," + rest + ",\"title\":\"W\",\"durationMs\":168000,\"startInMs\":-168000}",
                "{\"v\":1," + rest + ",\"title\":\"§§\",\"durationMs\":168000}",
                "{" + rest + ",\"title\":\"W\",\"durationMs\":168000}",
                "{\"v\":0," + rest + ",\"title\":\"W\",\"durationMs\":168000}")) {
            assertTrue(Protocol.parseEvent(json).isEmpty(), json);
        }
    }

    @Test
    void stopAndEventsOfLaterVersions() {
        assertInstanceOf(Protocol.KaraokeStop.class, Protocol.parseEvent("{\"v\":1,\"type\":\"karaoke_stop\"}").orElseThrow());
        assertEquals(new Protocol.Unknown("fireworks"), Protocol.parseEvent("{\"v\":2,\"type\":\"fireworks\",\"x\":1}")
                .orElseThrow());
        assertTrue(Protocol.parseEvent("{\"v\":1}").isEmpty());
        assertTrue(Protocol.parseEvent("{\"v\":1,\"type\":7}").isEmpty());
        assertTrue(Protocol.parseEvent("[{\"v\":1,\"type\":\"karaoke_stop\"}]").isEmpty());
    }
}
