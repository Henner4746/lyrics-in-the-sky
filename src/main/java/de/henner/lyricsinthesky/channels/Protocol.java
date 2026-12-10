package de.henner.lyricsinthesky.channels;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * The plugin channels a server can talk to the mod on, protocol version 1; written up for server owners in
 * {@code docs/server-protocol.md}. Every message is one JSON object, sent as its bare UTF-8 bytes like a Bukkit plugin
 * message, with the protocol version in {@code "v"}:
 * <ul>
 * <li>{@code lyricsinthesky:hello}, both ways: the server says hello first, with what it would like to get; the mod
 *     answers with its version and what the player allowed. Before that, the mod sends nothing at all.</li>
 * <li>{@code lyricsinthesky:nowplaying}, mod to server: what plays, only on a server the player allowed it.</li>
 * <li>{@code lyricsinthesky:event}, both ways: from the mod a song starting, the line being sung (only with sharing
 *     the lyrics on as well) and a song Hörgenau learned; from the server a song for everyone (karaoke).</li>
 * </ul>
 * Plain Java and Gson, so the tests need no game. Parsing never throws: what cannot be read comes back empty.
 */
public final class Protocol {
    public static final int VERSION = 1;
    public static final String NAMESPACE = "lyricsinthesky";
    public static final String HELLO = "hello";
    public static final String NOWPLAYING = "nowplaying";
    public static final String EVENT = "event";
    /** The server reads {@code nowplaying}. */
    public static final String FEATURE_NOWPLAYING = "nowplaying";
    /** The server reads the mod's {@code event}s. */
    public static final String FEATURE_EVENTS = "events";
    /** What a server gets when its hello lists nothing: a bare {@code {"v":1}} as first agreed. */
    static final Set<String> ALL_FEATURES = Set.of(FEATURE_NOWPLAYING, FEATURE_EVENTS);
    /** Bigger messages from a server are dropped unread. */
    public static final int MAX_BYTES = 16 * 1024;
    /** Longest artist, title or album sent or taken, in characters; longer ones are cut. */
    static final int MAX_NAME = 200;
    /** Longest line of lyrics sent. */
    static final int MAX_LINE = 300;
    /** Longest karaoke song a server may start, and how far ahead it may announce it. */
    static final long MAX_DURATION_MS = 60 * 60 * 1000L;
    static final long MAX_LEAD_MS = 10 * 60 * 1000L;

    private Protocol() {}

    /**
     * The server's hello.
     *
     * @param version  the server's protocol version; the mod answers in its own, {@link #VERSION}
     * @param features what the server would like to get, among {@link #ALL_FEATURES}
     */
    public record ServerHello(int version, Set<String> features) {
        public boolean wants(String feature) {
            return features.contains(feature);
        }
    }

    /** What a server sends on {@code lyricsinthesky:event}. */
    public sealed interface ServerEvent permits Karaoke, KaraokeStop, Unknown {}

    /**
     * A song the server plays for everyone, whose lyrics the mod finds and shows in the sky.
     *
     * @param startInMs in how many ms from now the song starts; 0 now, negative when it started that long ago
     */
    public record Karaoke(String artist, String title, String album, long durationMs, long startInMs)
            implements ServerEvent {}

    /** The server's karaoke song ends early. */
    public record KaraokeStop() implements ServerEvent {}

    /** An event of a newer protocol or another type; left alone. */
    public record Unknown(String type) implements ServerEvent {}

    /** A server's hello, or empty when it is no valid hello of any version. */
    public static Optional<ServerHello> parseHello(String json) {
        Optional<JsonObject> root = object(json);
        if (root.isEmpty()) {
            return Optional.empty();
        }
        int version = version(root.get());
        if (version < 1) {
            return Optional.empty();
        }
        JsonElement listed = root.get().get("features");
        if (listed == null || listed.isJsonNull()) {
            return Optional.of(new ServerHello(version, ALL_FEATURES));
        }
        if (!listed.isJsonArray()) {
            return Optional.empty();
        }
        Set<String> features = new LinkedHashSet<>();
        for (JsonElement feature : listed.getAsJsonArray()) {
            // Features of later versions are left out, not an error.
            if (feature.isJsonPrimitive() && feature.getAsJsonPrimitive().isString()
                    && ALL_FEATURES.contains(feature.getAsString())) {
                features.add(feature.getAsString());
            }
        }
        return Optional.of(new ServerHello(version, Set.copyOf(features)));
    }

    /** An event from the server, or empty when it is broken: no object, no version, a karaoke song without a title. */
    public static Optional<ServerEvent> parseEvent(String json) {
        Optional<JsonObject> root = object(json);
        if (root.isEmpty() || version(root.get()) < 1) {
            return Optional.empty();
        }
        JsonObject event = root.get();
        String type = string(event, "type", 64);
        if (type.isEmpty()) {
            return Optional.empty();
        }
        return switch (type) {
            case "karaoke" -> karaoke(event);
            case "karaoke_stop" -> Optional.of(new KaraokeStop());
            default -> Optional.of(new Unknown(type));
        };
    }

    private static Optional<ServerEvent> karaoke(JsonObject event) {
        String artist = string(event, "artist", MAX_NAME);
        String title = string(event, "title", MAX_NAME);
        long duration = number(event, "durationMs", -1);
        long startIn = number(event, "startInMs", 0);
        if (artist.isBlank() || title.isBlank() || duration <= 0 || duration > MAX_DURATION_MS
                || startIn > MAX_LEAD_MS || startIn <= -duration) {
            return Optional.empty();
        }
        return Optional.of(new Karaoke(artist, title, string(event, "album", MAX_NAME), duration, startIn));
    }

    /** The mod's answer to a hello: its version and what the player allowed on this server. */
    public static String clientHello(String modVersion, boolean share, boolean lyrics, boolean karaoke) {
        JsonObject hello = start();
        hello.addProperty("mod", cut(modVersion, 64));
        hello.addProperty("share", share);
        hello.addProperty("lyrics", lyrics);
        hello.addProperty("karaoke", karaoke);
        return hello.toString();
    }

    /** What plays: the song, or {@code null} when nothing plays; {@code line} only when sharing the lyrics is on. */
    public static String nowPlaying(Song song, String line) {
        JsonObject message = start();
        if (song == null) {
            message.addProperty("playing", false);
            return message.toString();
        }
        message.addProperty("artist", cut(song.artist(), MAX_NAME));
        message.addProperty("title", cut(song.title(), MAX_NAME));
        message.addProperty("album", cut(song.album(), MAX_NAME));
        message.addProperty("durationMs", Math.max(0, song.durationMs()));
        message.addProperty("positionMs", Math.max(0, song.positionMs()));
        message.addProperty("playing", song.playing());
        if (line != null && !line.isBlank()) {
            message.addProperty("line", cut(line, MAX_LINE));
        }
        return message.toString();
    }

    /** One song as told to a server; nothing else about the player, their account or their music app. */
    public record Song(String artist, String title, String album, long durationMs, long positionMs, boolean playing) {}

    /** A new song started playing. */
    public static String songStart(String artist, String title, long durationMs) {
        JsonObject event = event("song_start");
        event.addProperty("artist", cut(artist, MAX_NAME));
        event.addProperty("title", cut(title, MAX_NAME));
        event.addProperty("durationMs", Math.max(0, durationMs));
        return event.toString();
    }

    /** The line being sung changed: its number in the song's lyrics, from 0, and its text. */
    public static String line(int index, String text) {
        JsonObject event = event("line");
        event.addProperty("index", index);
        event.addProperty("text", cut(text, MAX_LINE));
        return event.toString();
    }

    /** Hörgenau learned a song by listening, so it now runs word by word. */
    public static String learned(String artist, String title) {
        JsonObject event = event("learned");
        event.addProperty("artist", cut(artist, MAX_NAME));
        event.addProperty("title", cut(title, MAX_NAME));
        return event.toString();
    }

    private static JsonObject start() {
        JsonObject message = new JsonObject();
        message.addProperty("v", VERSION);
        return message;
    }

    private static JsonObject event(String type) {
        JsonObject event = start();
        event.addProperty("type", type);
        return event;
    }

    private static Optional<JsonObject> object(String json) {
        if (json == null || json.isBlank() || json.length() > MAX_BYTES) {
            return Optional.empty();
        }
        try {
            JsonElement root = JsonParser.parseString(json);
            return root.isJsonObject() ? Optional.of(root.getAsJsonObject()) : Optional.empty();
        } catch (RuntimeException | StackOverflowError e) {
            return Optional.empty();
        }
    }

    /** {@code "v"} as a whole number of at least 1, else 0. */
    private static int version(JsonObject root) {
        JsonElement v = root.get("v");
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) {
            return 0;
        }
        double value = v.getAsDouble();
        return value >= 1 && value <= Integer.MAX_VALUE && value == Math.rint(value) ? (int) value : 0;
    }

    /** A text from the server, without control characters and the game's formatting sign, as it may be shown. */
    private static String string(JsonObject object, String name, int max) {
        JsonElement value = object.get(name);
        if (value == null || !value.isJsonPrimitive() || !((JsonPrimitive) value).isString()) {
            return "";
        }
        return cut(value.getAsString().replaceAll("\\p{Cntrl}", "").replaceAll("§.?", "").strip(), max);
    }

    private static long number(JsonObject object, String name, long fallback) {
        JsonElement value = object.get(name);
        if (value == null || !value.isJsonPrimitive() || !((JsonPrimitive) value).isNumber()) {
            return fallback;
        }
        double number = value.getAsDouble();
        return Double.isFinite(number) ? Math.round(number) : fallback;
    }

    /** At most {@code max} characters, never cutting a character outside the BMP in half. */
    static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        if (text.length() <= max) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max;
        return text.substring(0, end);
    }
}
