package de.henner.lyricsinthesky;

import de.henner.lyricsinthesky.lyrics.PreloadIndex;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import de.henner.lyricsinthesky.spotify.SpotifyLink;
import de.henner.lyricsinthesky.spotify.SpotifyTracks;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * "Playlist vorladen": the lyrics of every song of a Spotify playlist, album or single song fetched ahead of time and
 * kept on disk, so they show later without internet, on a train or a plane. Each song goes through the same lookup as
 * when it plays ({@link LyricsController#preload}): the same sources in the same order with the same checks, word times
 * included. One song at a time with a pause between them, so the free services are never rushed; when LRCLIB is busy
 * the song waits as long as a song playing would, and when it stays unreachable the run stops instead of hammering it.
 */
public final class Preloader {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    /** Pause between two songs, on top of each service's own second between requests. */
    static final long PAUSE_MS = 1_500;
    /** A song is asked this often while LRCLIB fails, with the waits of a song playing in between (5 s, 15 s). */
    static final int TRIES_PER_SONG = 3;
    /** This many songs in a row that LRCLIB never answered for: the connection is gone, the run stops. */
    static final int GIVE_UP_AFTER_SONGS = 2;
    private static final int TOAST_CHARS = 40;

    /** Where the run shows how far it is and what came out. */
    public interface Notifier {
        /** A short note that replaces the last one, e.g. a toast. */
        void progress(String title, String detail);

        /**
         * The outcome: {@code brief} for a toast, {@code message} in full for chat; {@code ok} false when the run could not
         * finish.
         */
        void finished(String brief, String message, boolean ok);
    }

    public enum State { IDLE, READING, RUNNING, DONE, STOPPED, FAILED }

    /** How the songs turned out, for the summary; {@code failed} could not be asked. */
    public record Tally(Map<LyricsController.Preloaded, Integer> kinds, int failed, int done, int total) {
        public int count(LyricsController.Preloaded kind) {
            return kinds.getOrDefault(kind, 0);
        }
    }

    private final LyricsController controller;
    private final SpotifyTracks spotify;
    private final PreloadIndex index;
    private final Notifier notifier;
    private Thread worker;
    private volatile State state = State.IDLE;
    private volatile String name = "";
    private volatile int done;
    private volatile int total;
    /** The last outcome or problem, in the player's language; empty before the first run. */
    private volatile String last = "";

    public Preloader(LyricsController controller, SpotifyTracks spotify, PreloadIndex index, Notifier notifier) {
        this.controller = controller;
        this.spotify = spotify;
        this.index = index;
        this.notifier = notifier;
    }

    /**
     * Starts preloading the link in {@code text}; returns what to tell the player right away, in their language. One run
     * at a time.
     */
    public synchronized String start(String text) {
        Optional<SpotifyLink> link = SpotifyLink.parse(text);
        if (link.isEmpty()) {
            return Lang.of("Das ist kein Spotify-Link. Kopiere in Spotify „Teilen › Link kopieren“ einer Playlist, eines "
                    + "Albums oder Songs.", "That is no Spotify link. In Spotify, use “Share › Copy link” on a playlist, "
                    + "album or song.");
        }
        if (!Boolean.TRUE.equals(controller.config().lrclibAllowed)) {
            return Lang.of("Songtexte sind aus. Erst einschalten: /skylyrics lrclib on",
                    "Lyrics are switched off. Switch them on first: /skylyrics lrclib on");
        }
        if (running()) {
            return Lang.f("Es lädt schon „%s“ vor (%d/%d). Abbrechen: /skylyrics vorladen stop",
                    "Already preloading “%s” (%d/%d). To stop: /skylyrics preload stop", name, done, total);
        }
        state = State.READING;
        name = link.get().kindName();
        done = 0;
        total = 0;
        worker = new Thread(() -> run(link.get()), "LyricsInTheSky-Preload");
        worker.setDaemon(true);
        worker.start();
        return Lang.of("Lese die Songs von Spotify …", "Reading the songs from Spotify …");
    }

    /** Stops a run after the song it is on; what was loaded stays. Whether one was running. */
    public synchronized boolean stop() {
        if (!running()) {
            return false;
        }
        state = State.STOPPED;
        worker.interrupt();
        return true;
    }

    public boolean running() {
        return state == State.READING || state == State.RUNNING;
    }

    /** One line for the menu and {@code /skylyrics vorladen}, in the player's language. */
    public String statusText() {
        return switch (state) {
            case IDLE -> Lang.of("Noch nichts vorgeladen.", "Nothing preloaded yet.");
            case READING -> Lang.of("Lese die Songs von Spotify …", "Reading the songs from Spotify …");
            case RUNNING -> Lang.f("Lade „%s“ vor: %d von %d Songs", "Preloading “%s”: %d of %d songs", name, done, total);
            default -> last;
        };
    }

    private void run(SpotifyLink link) {
        SpotifyTracks.Listing listing;
        try {
            listing = spotify.read(link);
        } catch (SpotifyTracks.Unreadable e) {
            fail(e.getMessage());
            return;
        } catch (InterruptedException e) {
            stopped();
            return;
        } catch (Exception e) {
            LOGGER.warn("Could not read the songs of {} {}: {}", link.kind(), link.id(), e.toString());
            fail(Lang.of("Spotify war nicht erreichbar. Ist das Internet da?", "Spotify could not be reached. Is the "
                    + "internet there?"));
            return;
        }
        name = listing.name().isBlank() ? link.kindName() : listing.name();
        total = listing.tracks().size();
        if (!begin()) {
            stopped();
            return;
        }
        LOGGER.info("Preloading the lyrics of '{}': {} songs from {}{}", name, total, listing.via(),
                listing.maybeMore() ? ", maybe cut" : "");
        if (listing.maybeMore() && listing.via() == SpotifyTracks.Via.EMBED) {
            notifier.progress(Lang.t("Nur die ersten 100 Songs"), cutNote());
        }
        Map<LyricsController.Preloaded, Integer> kinds = new EnumMap<>(LyricsController.Preloaded.class);
        int failed = 0;
        int unansweredInARow = 0;
        try {
            for (SpotifyTracks.Track track : listing.tracks()) {
                if (state != State.RUNNING) {
                    break;
                }
                notifier.progress(Lang.f("Vorladen %d/%d", "Preloading %d/%d", done + 1, total),
                        shortened(track.title() + " – " + track.artist()));
                Optional<LyricsController.Preloaded> kind = preload(track);
                if (kind.isPresent()) {
                    kinds.merge(kind.get(), 1, Integer::sum);
                    unansweredInARow = 0;
                } else {
                    failed++;
                    if (++unansweredInARow >= GIVE_UP_AFTER_SONGS) {
                        index.save();
                        Tally tally = new Tally(kinds, failed, done + 1, total);
                        finish(State.FAILED, Lang.t("lrclib.net antwortet nicht"), Lang.t("lrclib.net antwortet nicht, "
                                + "Vorladen angehalten. Starte es später noch einmal, was schon da ist, geht dann schnell.")
                                + " " + summary(tally, listing), false);
                        return;
                    }
                }
                done++;
                if (done % 10 == 0) {
                    index.save();
                }
                Thread.sleep(PAUSE_MS);
            }
        } catch (InterruptedException e) {
            // Stopped by the player: what is loaded stays.
        }
        index.save();
        Tally tally = new Tally(kinds, failed, done, total);
        boolean stopped = state == State.STOPPED || done < total;
        finish(stopped ? State.STOPPED : State.DONE, brief(tally), (stopped ? Lang.t("Vorladen abgebrochen.") + " " : "")
                + summary(tally, listing), true);
    }

    /** One song, asked again after a wait while LRCLIB fails; empty when it never answered. */
    private Optional<LyricsController.Preloaded> preload(SpotifyTracks.Track track) throws InterruptedException {
        NowPlaying song = new NowPlaying("Spotify (Vorladen)", track.title(), track.artist(), track.album(), false, 0,
                track.durationMs(), 0);
        for (int attempt = 1; attempt <= TRIES_PER_SONG; attempt++) {
            try {
                return Optional.of(controller.preload(song));
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                LOGGER.info("Preloading '{}' failed ({}. time): {}", track.title(), attempt, e.toString());
                if (attempt < TRIES_PER_SONG) {
                    Thread.sleep(LyricsController.retryDelayMs(attempt));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * "„Mein Mix“: 48 Songs – 20 mit Wortzeiten, 18 mit Zeilen, 6 nur Text, 4 ohne Songtext." and what was left out, in
     * the player's language.
     */
    static String summary(Tally tally, SpotifyTracks.Listing listing) {
        StringBuilder text = new StringBuilder(Lang.f("„%s“: %d von %d Songs vorgeladen – %d mit Wortzeiten, %d mit Zeilen, "
                        + "%d nur Text, %d ohne Songtext.", "“%s”: %d of %d songs preloaded – %d word by word, %d with "
                        + "lines, %d text only, %d without lyrics.", listing.name().isBlank() ? "Spotify" : listing.name(),
                tally.done(), tally.total(), tally.count(LyricsController.Preloaded.WORD_TIMES),
                tally.count(LyricsController.Preloaded.LINES), tally.count(LyricsController.Preloaded.TEXT),
                tally.count(LyricsController.Preloaded.NOTHING) + tally.count(LyricsController.Preloaded.INSTRUMENTAL)
                        + tally.failed()));
        if (tally.count(LyricsController.Preloaded.INSTRUMENTAL) > 0) {
            text.append(' ').append(Lang.f("Davon %d instrumental.", "%d of them instrumental.",
                    tally.count(LyricsController.Preloaded.INSTRUMENTAL)));
        }
        if (tally.failed() > 0) {
            text.append(' ').append(Lang.f("%d nicht erreicht, die kommen beim Abspielen.",
                    "%d not reached, those come when they play.", tally.failed()));
        }
        if (listing.skipped() > 0) {
            text.append(' ').append(Lang.f("%d Podcast-Folgen und Ähnliches übersprungen.",
                    "%d podcast episodes and the like skipped.", listing.skipped()));
        }
        if (listing.maybeMore()) {
            text.append(' ').append(listing.via() == SpotifyTracks.Via.EMBED ? cutNote()
                    : Lang.f("Nur die ersten %d Songs.", "Only the first %d songs.", listing.tracks().size()));
        }
        return text.toString();
    }

    /** At most {@value #TOAST_CHARS} characters, so the toast keeps its width. */
    static String shortened(String text) {
        return text.length() <= TOAST_CHARS ? text : text.substring(0, TOAST_CHARS - 1).stripTrailing() + "…";
    }

    /** "48 Songs: 20 Wortzeiten, 18 Zeilen, 6 Text, 4 ohne", for the toast. */
    static String brief(Tally tally) {
        return Lang.f("%d Songs: %d Wortzeiten, %d Zeilen, %d Text, %d ohne", "%d songs: %d word times, %d lines, %d text, "
                + "%d none", tally.done(), tally.count(LyricsController.Preloaded.WORD_TIMES),
                tally.count(LyricsController.Preloaded.LINES), tally.count(LyricsController.Preloaded.TEXT),
                tally.count(LyricsController.Preloaded.NOTHING) + tally.count(LyricsController.Preloaded.INSTRUMENTAL)
                        + tally.failed());
    }

    /** Why a playlist read from the embed page may lack songs, and what helps. */
    static String cutNote() {
        return Lang.t("Spotifys öffentliche Seite zeigt höchstens 100 Songs; was danach kommt, fehlt. Mit verbundenem "
                + "Spotify gehen eigene Playlists ganz.");
    }

    /** From reading the list to loading the songs, unless the player stopped it meanwhile. */
    private synchronized boolean begin() {
        if (state != State.READING) {
            return false;
        }
        state = State.RUNNING;
        return true;
    }

    private void fail(String message) {
        finish(State.FAILED, Lang.of("Nicht geklappt", "Did not work"), message, false);
    }

    private void stopped() {
        String message = Lang.of("Vorladen abgebrochen.", "Preloading stopped.");
        finish(State.STOPPED, message, message, true);
    }

    private synchronized void finish(State end, String brief, String message, boolean ok) {
        last = message;
        state = end;
        LOGGER.info("Preload: {}", message);
        notifier.finished(brief, message, ok);
    }
}
