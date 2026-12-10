package de.henner.lyricsinthesky.channels;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The mod's side of the conversation with the server it plays on ({@link Protocol}), without any game classes, so the
 * tests can drive it: messages go out through a {@link Wire}, questions to the player and karaoke songs through a
 * {@link Screen}. Used on the client thread only.
 *
 * <p>The rules: nothing goes out before the server said hello on this connection. With the server channels switched off,
 * the hello is not even answered. What plays goes out only after the player allowed it on this server, at most every
 * {@value #NOWPLAYING_GAP_MS} ms, when the song changes, pauses, resumes or jumps; the line being sung only with sharing
 * the lyrics switched on as well. A server's karaoke song shows only where the player allowed it.
 */
public final class ServerLink {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    /** At most one {@code nowplaying} per this many ms; what changed meanwhile goes out together once it is due. */
    public static final long NOWPLAYING_GAP_MS = 3_000;
    /** At most one {@code line} event per this many ms; lines sung faster are skipped to the one sung then. */
    public static final long LINE_GAP_MS = 1_000;
    /** A position this far off where the song should be is a jump within the song, which is told. */
    public static final long SEEK_MS = 3_000;
    /** A server may start a new karaoke song at most this often; more would only send the mod looking up songs. */
    public static final long KARAOKE_GAP_MS = 5_000;
    /** Unreadable messages written to the log per connection; a server sending many is not worth more lines. */
    private static final int MALFORMED_LOGGED = 3;
    private static final long NEVER = Long.MIN_VALUE / 4;

    public enum Channel { HELLO, NOWPLAYING, EVENT }

    /** Sends one message to the server. */
    public interface Wire {
        void send(Channel channel, String json);
    }

    /** What the player sees of the conversation. */
    public interface Screen {
        /** Asks once per connection whether this server may see what the player listens to. */
        void askShare(String server);

        /** Asks once per connection whether this server may show its karaoke song in the player's sky. */
        void askKaraoke(String server, Protocol.Karaoke song);

        /** Starts showing a server's karaoke song in place of the player's own music, or with {@code null} stops. */
        void karaoke(KaraokeSession session);
    }

    /**
     * What plays for the player at one moment, as it may be told: in streamer mode with explicit words hidden.
     *
     * @param lineIndex the line being sung, from 0, or -1 when none is or the lyrics are not shared
     * @param line      its text, or {@code null}
     */
    public record Listening(String artist, String title, String album, long durationMs, long positionMs, boolean playing,
            int lineIndex, String line) {
        boolean sameSong(Listening other) {
            return other != null && Objects.equals(artist, other.artist) && Objects.equals(title, other.title)
                    && Objects.equals(album, other.album);
        }
    }

    private final Consent consent;
    private final String modVersion;
    private final Wire wire;
    private final Screen screen;

    /** The server connected to, as {@link Consent#key}; {@code null} between connections. */
    private String server;
    /** The server's hello on this connection; {@code null} until it said hello, and then nothing is ever sent. */
    private Protocol.ServerHello hello;
    private boolean askedShare;
    private boolean askedKaraoke;
    /** The hello sent last on this connection, so a changed one goes out and the same one never twice. */
    private String lastHello;

    /** The state the server has to be told first, after its hello or after the player allowed it. */
    private boolean fresh = true;
    private Listening sent;
    private long sentAt = NEVER;
    /** The song playing when sharing began, which did not start then; songs after it get a {@code song_start}. */
    private boolean primed;
    private Listening started;
    private long startedAt = NEVER;
    private Listening lineSong;
    private int lineIndex = -1;
    private String lineText;
    private long lineAt = NEVER;

    private KaraokeSession karaoke;
    /** A karaoke song waiting for the player's answer; started if it says yes while the song still runs. */
    private KaraokeSession waiting;
    private long karaokeAt = NEVER;
    private int malformed;

    public ServerLink(Consent consent, String modVersion, Wire wire, Screen screen) {
        this.consent = consent;
        this.modVersion = modVersion;
        this.wire = wire;
        this.screen = screen;
    }

    /** A new connection to {@code server} (a {@link Consent#key}); everything of the one before is forgotten. */
    public void join(String server) {
        leave();
        this.server = Consent.key(server);
    }

    /** The connection ended: a karaoke song stops, and the next server starts from nothing. */
    public void leave() {
        stopKaraoke();
        server = null;
        hello = null;
        askedShare = false;
        askedKaraoke = false;
        lastHello = null;
        waiting = null;
        karaokeAt = NEVER;
        malformed = 0;
        sentAt = NEVER;
        startedAt = NEVER;
        lineAt = NEVER;
        restart();
    }

    /** The server said hello: kept even with the channels off, so switching them on answers it at once. */
    public void onHello(String json) {
        if (server == null) {
            return;
        }
        Optional<Protocol.ServerHello> parsed = Protocol.parseHello(json);
        if (parsed.isEmpty()) {
            malformed(Protocol.HELLO, json);
            return;
        }
        hello = parsed.get();
        LOGGER.info("Server {} said hello on the Lyrics in the Sky channels (protocol {}, wants {})", server,
                hello.version(), hello.features());
        // A second hello (a plugin reloaded) is answered anew, and the server learns what plays anew.
        lastHello = null;
        restart();
        if (consent.channelsOn()) {
            greet();
        }
    }

    /** An event from the server; ignored before its hello and with the channels off. */
    public void onEvent(String json, long nowMs) {
        if (server == null || hello == null || !consent.channelsOn()) {
            return;
        }
        Optional<Protocol.ServerEvent> event = Protocol.parseEvent(json);
        if (event.isEmpty()) {
            malformed(Protocol.EVENT, json);
            return;
        }
        switch (event.get()) {
            case Protocol.Karaoke song -> karaoke(song, nowMs);
            case Protocol.KaraokeStop stop -> {
                waiting = null;
                stopKaraoke();
            }
            case Protocol.Unknown unknown -> LOGGER.debug("Server event '{}' is not known here; ignored", unknown.type());
        }
    }

    /**
     * Every client tick: tells the server what changed, as far as it is due and allowed, and ends a karaoke song that
     * is over. {@code listening} is asked only when something may be sent; it gives {@code null} when nothing plays.
     */
    public void tick(Supplier<Listening> listening, long nowMs) {
        if (karaoke != null && karaoke.over(nowMs)) {
            stopKaraoke();
        }
        if (waiting != null && waiting.over(nowMs)) {
            waiting = null;
        }
        if (hello == null || !consent.mayShare(server)) {
            return;
        }
        Listening now = listening.get();
        if (hello.wants(Protocol.FEATURE_NOWPLAYING) && (fresh || differs(sent, now, nowMs - sentAt))
                && nowMs - sentAt >= NOWPLAYING_GAP_MS) {
            String line = consent.mayShareLyrics(server) && now != null ? now.line() : null;
            wire.send(Channel.NOWPLAYING, Protocol.nowPlaying(song(now), line));
            sent = now;
            sentAt = nowMs;
            fresh = false;
        }
        if (!hello.wants(Protocol.FEATURE_EVENTS)) {
            return;
        }
        boolean playing = now != null && now.playing();
        if (!primed) {
            started = playing ? now : null;
            primed = true;
        } else if (playing && !now.sameSong(started) && nowMs - startedAt >= NOWPLAYING_GAP_MS) {
            wire.send(Channel.EVENT, Protocol.songStart(now.artist(), now.title(), now.durationMs()));
            started = now;
            startedAt = nowMs;
        }
        if (consent.mayShareLyrics(server) && now != null && now.lineIndex() >= 0 && now.line() != null
                && (!now.sameSong(lineSong) || now.lineIndex() != lineIndex || !now.line().equals(lineText))
                && nowMs - lineAt >= LINE_GAP_MS) {
            wire.send(Channel.EVENT, Protocol.line(now.lineIndex(), now.line()));
            lineSong = now;
            lineIndex = now.lineIndex();
            lineText = now.line();
            lineAt = nowMs;
        }
    }

    /** Hörgenau learned a song; told where what plays may be told and the server reads events. */
    public void learned(String artist, String title) {
        if (hello == null || !consent.mayShare(server) || !hello.wants(Protocol.FEATURE_EVENTS)) {
            return;
        }
        wire.send(Channel.EVENT, Protocol.learned(artist, title));
    }

    /**
     * The player changed what is allowed (an answer, the main switch, sharing the lyrics): the server gets a changed
     * hello at once, so it can take down what it shows when sharing ended; a waiting karaoke song starts when allowed.
     */
    public void choicesChanged(long nowMs) {
        if (server == null) {
            return;
        }
        if (!consent.channelsOn()) {
            if (hello != null && lastHello != null) {
                // One last word with everything off, so the server can take down what it showed; then nothing.
                wire.send(Channel.HELLO, Protocol.clientHello(modVersion, false, false, false));
            }
            lastHello = null;
            waiting = null;
            stopKaraoke();
            restart();
            return;
        }
        if (hello == null) {
            return;
        }
        greet();
        if (!consent.mayShare(server)) {
            restart();
        }
        switch (consent.karaoke(server)) {
            case ALLOWED -> {
                if (waiting != null && !waiting.over(nowMs)) {
                    start(waiting);
                }
                waiting = null;
            }
            case DENIED -> {
                waiting = null;
                stopKaraoke();
            }
            case ASK -> {
                // Still waiting for the answer.
            }
        }
    }

    /** The server connected to, or {@code null}. */
    public String server() {
        return server;
    }

    /** The server's hello on this connection, or {@code null} when it said none (yet). */
    public Protocol.ServerHello hello() {
        return hello;
    }

    /** The karaoke song shown now, or {@code null}. */
    public KaraokeSession karaoke() {
        return karaoke;
    }

    /** Whether the line being sung would go out now: only then is it worth working out. */
    public boolean sharesLyrics() {
        return hello != null && consent.mayShareLyrics(server);
    }

    /** Whether the song changed, paused, resumed or jumped since {@code sent} was told, {@code elapsedMs} ago. */
    static boolean differs(Listening sent, Listening now, long elapsedMs) {
        if (sent == null || now == null) {
            return sent != now;
        }
        if (!now.sameSong(sent) || now.playing() != sent.playing() || Math.abs(now.durationMs() - sent.durationMs()) > SEEK_MS) {
            return true;
        }
        long expected = sent.positionMs() + (sent.playing() ? elapsedMs : 0);
        return Math.abs(now.positionMs() - expected) > SEEK_MS;
    }

    private void greet() {
        String json = Protocol.clientHello(modVersion, consent.mayShare(server), consent.mayShareLyrics(server),
                consent.mayShowKaraoke(server));
        if (!json.equals(lastHello)) {
            wire.send(Channel.HELLO, json);
            lastHello = json;
        }
        boolean wantsListening = hello.wants(Protocol.FEATURE_NOWPLAYING) || hello.wants(Protocol.FEATURE_EVENTS);
        if (wantsListening && consent.share(server) == Consent.Answer.ASK && !askedShare) {
            askedShare = true;
            screen.askShare(server);
        }
    }

    /** The server is told what plays as if for the first time; the time of the last message still counts. */
    private void restart() {
        fresh = true;
        sent = null;
        primed = false;
        started = null;
        lineSong = null;
        lineIndex = -1;
        lineText = null;
    }

    private void karaoke(Protocol.Karaoke song, long nowMs) {
        Consent.Answer answer = consent.karaoke(server);
        if (answer == Consent.Answer.DENIED) {
            return;
        }
        if (nowMs - karaokeAt < KARAOKE_GAP_MS) {
            LOGGER.debug("Server {} started karaoke songs too often; '{}' ignored", server, song.title());
            return;
        }
        karaokeAt = nowMs;
        KaraokeSession session = KaraokeSession.of(song, nowMs);
        if (answer == Consent.Answer.ALLOWED) {
            start(session);
            return;
        }
        waiting = session;
        if (!askedKaraoke) {
            askedKaraoke = true;
            screen.askKaraoke(server, song);
        }
    }

    private void start(KaraokeSession session) {
        karaoke = session;
        screen.karaoke(session);
    }

    private void stopKaraoke() {
        if (karaoke != null) {
            karaoke = null;
            screen.karaoke(null);
        }
    }

    private static Protocol.Song song(Listening now) {
        return now == null ? null
                : new Protocol.Song(now.artist(), now.title(), now.album(), now.durationMs(), now.positionMs(), now.playing());
    }

    private void malformed(String channel, String json) {
        if (++malformed <= MALFORMED_LOGGED) {
            LOGGER.warn("Server {} sent an unreadable {} message; ignored: {}", server, channel,
                    Protocol.cut(json == null ? "" : json, 120));
        }
    }
}
