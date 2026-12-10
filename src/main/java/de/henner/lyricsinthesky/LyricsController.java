package de.henner.lyricsinthesky;

import de.henner.lyricsinthesky.hoergenau.Hoergenau;
import de.henner.lyricsinthesky.hoergenau.SharedLearned;
import de.henner.lyricsinthesky.lyrics.Explicit;
import de.henner.lyricsinthesky.lyrics.LrclibClient;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import de.henner.lyricsinthesky.lyrics.LyricsCache;
import de.henner.lyricsinthesky.lyrics.LyricsPlusClient;
import de.henner.lyricsinthesky.lyrics.PreloadIndex;
import de.henner.lyricsinthesky.lyrics.SongId;
import de.henner.lyricsinthesky.lyrics.Spelling;
import de.henner.lyricsinthesky.lyrics.StandInFinder;
import de.henner.lyricsinthesky.lyrics.StandInSource;
import de.henner.lyricsinthesky.lyrics.WordTimeFinder;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import de.henner.lyricsinthesky.nowplaying.NowPlayingSource;
import de.henner.lyricsinthesky.nowplaying.PlaybackClock;
import de.henner.lyricsinthesky.timing.SongTimings;
import de.henner.lyricsinthesky.timing.TimingTracker;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Joins the media session with looked-up lyrics and tells the renderer where the song is. */
public final class LyricsController {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    /** Songs LRCLIB has no lyrics for are asked again after this long, since LRCLIB grows over time. */
    private static final long NEGATIVE_CACHE_MS = 10 * 60 * 1000;
    /** A failed lookup (LRCLIB busy, no connection) is tried again after 5 s, then 15 s, 45 s … up to 2 minutes. */
    private static final long FIRST_RETRY_MS = 5_000;
    private static final long MAX_RETRY_MS = 120_000;
    private static final String DEMO_KEY = "demo";

    public enum LookupState { IDLE, NOT_ALLOWED, SEARCHING, FOUND, INSTRUMENTAL, NOT_FOUND, ERROR }

    /**
     * Everything the renderer needs for one frame.
     *
     * @param lyrics {@code null} while searching or when nothing was found
     */
    public record Timeline(
            String trackKey,
            String title,
            String artist,
            Lyrics lyrics,
            LookupState state,
            long positionMs,
            long durationMs,
            boolean playing) {}

    /**
     * The song playing now, whose timing can be corrected on its own.
     *
     * @param shareable timed lyrics, whose corrections are shared; text spread over the song is corrected only here
     */
    public record Song(String id, String title, boolean shareable) {}

    /** @param failures failed lookups in a row for this song, for spacing out the retries */
    private record CacheEntry(Optional<Lyrics> lyrics, LookupState state, long createdAtMs, int failures) {
        CacheEntry(Optional<Lyrics> lyrics, LookupState state, long createdAtMs) {
            this(lyrics, state, createdAtMs, 0);
        }
    }

    private record SongRef(Lyrics lyrics, String id) {}

    private final NowPlayingSource source;
    private final LrclibClient lrclib;
    /** Optional word times, only asked when the player switched services on ("Wortgenau"). */
    private final WordTimeFinder wordTimeFinder;
    /** Also stands in line by line when LRCLIB has no lyrics and no service has word times. */
    private final LyricsPlusClient lyricsPlus;
    /** Extra sources with lines (QQ Music, NetEase), asked when nothing better has the song. */
    private final StandInFinder standInLines;
    /** Extra sources with the bare text (lyrics.ovh), asked last, when not even LRCLIB has the text. */
    private final StandInFinder standInText;
    /** Songs found before, so they still have lyrics when LRCLIB is busy or offline. */
    private final LyricsCache saved;
    private final SkyLyricsConfig config;
    /** Timing corrections per song: the player's own and the ones many players agreed on. */
    private final SongTimings timings;
    /** Shares the player's corrections and asks for the common ones; {@code null} keeps everything on this PC. */
    private final TimingTracker tracker;
    private final ExecutorService lookups = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "LyricsInTheSky-Lookup");
        thread.setDaemon(true);
        return thread;
    });
    /** Word times come in afterwards on a thread of their own, so a slow answer never holds up the next song. */
    private final ExecutorService wordTimes = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "LyricsInTheSky-WordTimes");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();
    /** Smooths the reported positions into one steady clock, so words never flicker on report jitter. */
    private final PlaybackClock clock = new PlaybackClock();

    private volatile NowPlaying track;
    /** What plays for the player: the media session or the account, never a server's song. */
    private volatile NowPlaying ownTrack;
    /** A song a server plays for everyone (karaoke), shown in place of the player's own music while it runs. */
    private volatile Supplier<NowPlaying> serverSong = () -> null;
    private volatile String trackKey;
    private volatile long demoStartedAtMs;
    private volatile NowPlaying simulated;
    private volatile boolean sourcesMuted;
    /** The song ID of the lyrics shown last; worked out once per lyrics, not every frame. */
    private volatile SongRef songRef;
    /** Learns word times by listening for songs nobody timed; {@code null} where it is not set up. */
    private volatile Hoergenau hoergenau;

    public LyricsController(NowPlayingSource source, LrclibClient lrclib, WordTimeFinder wordTimeFinder,
            LyricsPlusClient lyricsPlus, StandInFinder standInLines, StandInFinder standInText, LyricsCache saved,
            SkyLyricsConfig config, SongTimings timings, TimingTracker tracker) {
        this.source = source;
        this.lrclib = lrclib;
        this.wordTimeFinder = wordTimeFinder;
        this.lyricsPlus = lyricsPlus;
        this.standInLines = standInLines;
        this.standInText = standInText;
        this.saved = saved;
        this.config = config;
        this.timings = timings;
        this.tracker = tracker;
    }

    public SkyLyricsConfig config() {
        return config;
    }

    public void listenWith(Hoergenau hoergenau) {
        this.hoergenau = hoergenau;
    }

    public Hoergenau hoergenau() {
        return hoergenau;
    }

    /** A song's kept lyrics changed (Hoergenau learned it): the next play reads them again. */
    public void forget(String key) {
        cache.remove(key);
    }

    public SongTimings timings() {
        return timings;
    }

    /** Development only: pretend this track is playing instead of reading the media session. */
    public void simulate(NowPlaying track) {
        simulated = track;
    }

    /** Development only: ignore whatever really plays on this PC or account, e.g. while recording a video. */
    public void muteSources() {
        sourcesMuted = true;
    }

    /** Where a server's karaoke song comes from; it gives {@code null} while there is none. */
    public void showServerSong(Supplier<NowPlaying> song) {
        serverSong = song;
    }

    /** What plays for the player now, as of the last tick, without a server's karaoke song; {@code null} for nothing. */
    public NowPlaying ownTrack() {
        return ownTrack;
    }

    /** Called every client tick: notices track changes and starts lookups. */
    public void tick() {
        NowPlaying own = simulated != null ? simulated : sourcesMuted ? null : source.current();
        ownTrack = own;
        NowPlaying fromServer = serverSong.get();
        NowPlaying now = fromServer != null ? fromServer : own;
        track = now;
        Hoergenau listener = hoergenau;
        if (fromServer != null && listener != null) {
            // A server's song sounds in the game, not in a music app on this PC: nothing for Hoergenau to hear.
            listener.observe(null, null, null, List.of(), null, null);
            listener = null;
        }
        if (now == null) {
            trackKey = null;
            if (listener != null) {
                listener.observe(null, null, null, List.of(), null, null);
            }
            return;
        }
        String key = key(now);
        CacheEntry cached = cache.get(key);
        trackKey = key;
        if (!Boolean.TRUE.equals(config.lrclibAllowed)) {
            // Lyrics found before stay where they are, so switching the lookup back on shows them again at once.
            return;
        }
        if (listener != null) {
            listener.observe(now, key, shownFor(cached), cached == null ? List.of() : cached.lyrics()
                    .filter(Lyrics::isEstimated).map(found -> found.lines().stream().map(Lyrics.Line::text).toList())
                    .orElse(List.of()), simulated != null ? null : source.otherPlaying(), cached == null ? null
                    : cached.lyrics().filter(found -> !found.isEstimated() && !found.isInstrumental()
                            && !Hoergenau.learned(found)).orElse(null));
        }
        if (cached != null && tracker != null) {
            // Once per song: did other players correct its timing?
            cached.lyrics().filter(LyricsController::shareable).ifPresent(found -> tracker.ask(songId(now, found)));
        }
        long nowMs = System.currentTimeMillis();
        if (cached != null && !lookUpAgain(cached, nowMs)) {
            return;
        }
        if (now.durationMs() <= 0) {
            // Livestreams and videos without a timeline cannot be synced.
            cache.put(key, new CacheEntry(Optional.empty(), LookupState.NOT_FOUND, nowMs));
            return;
        }
        int failures = cached == null ? 0 : cached.failures();
        cache.put(key, new CacheEntry(Optional.empty(), LookupState.SEARCHING, nowMs, failures));
        lookups.submit(() -> lookup(key, now, failures));
    }

    /** What Hoergenau needs to know about a song's lyrics; {@code null} while still looking or after a failure. */
    private static Hoergenau.Shown shownFor(CacheEntry entry) {
        if (entry == null || entry.state() == LookupState.SEARCHING || entry.state() == LookupState.ERROR
                || entry.state() == LookupState.IDLE) {
            return null;
        }
        Optional<Lyrics> lyrics = entry.lyrics().filter(found -> !found.isInstrumental());
        if (entry.state() == LookupState.INSTRUMENTAL) {
            return Hoergenau.Shown.TIMED;  // nothing to sing along to
        }
        if (lyrics.isEmpty()) {
            return Hoergenau.Shown.NOTHING;
        }
        return lyrics.get().isEstimated() ? Hoergenau.Shown.TEXT_ONLY : Hoergenau.Shown.TIMED;
    }

    /**
     * Whether a song's lookup is due again, also while it keeps playing: after a failure soon and then less
     * often, when LRCLIB had nothing after a while, never when lyrics were found or a lookup is running.
     */
    static boolean lookUpAgain(LookupState state, boolean found, long ageMs, int failures) {
        return switch (state) {
            case SEARCHING -> false;
            case ERROR -> ageMs >= retryDelayMs(failures);
            default -> !found && ageMs >= NEGATIVE_CACHE_MS;
        };
    }

    private static boolean lookUpAgain(CacheEntry entry, long nowMs) {
        return lookUpAgain(entry.state(), entry.lyrics().isPresent(), nowMs - entry.createdAtMs(), entry.failures());
    }

    /** 5 s after the first failure, then three times as long each time, at most 2 minutes. */
    static long retryDelayMs(int failures) {
        long delay = FIRST_RETRY_MS;
        for (int i = 1; i < failures && delay < MAX_RETRY_MS; i++) {
            delay *= 3;
        }
        return Math.min(delay, MAX_RETRY_MS);
    }

    /**
     * What the lookup chain found for a song.
     *
     * @param how    where it came from, for the log
     * @param refine LRCLIB's lines (or kept ones), on which word times from the services may still go
     */
    private record Resolved(Optional<Lyrics> lyrics, LookupState state, String how, boolean refine) {
        static Resolved found(Lyrics lyrics, String how) {
            return new Resolved(Optional.of(lyrics), LookupState.FOUND, how, false);
        }
    }

    private void lookup(String key, NowPlaying now, int failuresBefore) {
        // Lyrics fetched ahead of time from a playlist may be kept under the names the playlist gave the song.
        String disk = diskKey(key, now);
        Optional<Lyrics> kept = saved.get(disk);
        // Lyrics learned by listening are kept only until LRCLIB has lines for the song; so LRCLIB is asked again.
        boolean learned = kept.isPresent() && Hoergenau.learned(kept.get());
        if (kept.isPresent() && !learned) {
            cache.put(key, new CacheEntry(kept, stateOf(kept), System.currentTimeMillis()));
            LOGGER.info("Lyrics for '{}' by '{}': {} (saved{})", now.title(), now.artist(), stateOf(kept),
                    disk.equals(key) ? "" : ", preloaded");
            refine(key, disk, now, kept.get());
            return;
        }
        try {
            Resolved resolved = resolve(key, disk, now, kept, learned);
            cache.put(key, new CacheEntry(resolved.lyrics(), resolved.state(), System.currentTimeMillis()));
            LOGGER.info("Lyrics for '{}' by '{}': {}{}", now.title(), now.artist(), resolved.state(), resolved.how());
            if (resolved.refine()) {
                resolved.lyrics().ifPresent(found -> refine(key, disk, now, found));
            }
        } catch (Exception e) {
            int failures = failuresBefore + 1;
            Optional<Resolved> instead = unreachable(disk, now, kept, learned);
            if (instead.isPresent()) {
                cache.put(key, new CacheEntry(instead.get().lyrics(), LookupState.FOUND, System.currentTimeMillis()));
                if (!learned) {
                    LOGGER.warn("Lyrics lookup for '{}' failed ({}),{}", now.title(), e.toString(), instead.get().how());
                }
                return;
            }
            cache.put(key, new CacheEntry(Optional.empty(), LookupState.ERROR, System.currentTimeMillis(), failures));
            LOGGER.warn("Lyrics lookup for '{}' failed ({}. time, next try in {} s): {}", now.title(), failures,
                    retryDelayMs(failures) / 1000, e.toString());
        }
    }

    /** LRCLIB's text without times, kept as it came. */
    private static final String PLAIN = "\u0000plain";
    private static final String LINES_STAND_IN = "\u0000lines-standin";
    private static final String TEXT_STAND_IN = "\u0000text-standin";

    /**
     * The lookup chain after the lyrics kept on disk: LRCLIB's timed lines, then the word time services standing in,
     * what another player learned by listening, lines from the extra sources, and last the text without times. Throws
     * when LRCLIB cannot be asked, so the song is asked again later.
     *
     * @param key     the song as the player's app names it, which other players share learned songs under
     * @param disk    the key the song's lyrics are kept under: {@code key}, or where a preload kept them
     * @param kept    lyrics kept for the song, which are only ever learned ones here
     * @param learned whether {@code kept} was learned by listening; they stay when LRCLIB has no lines
     */
    private Resolved resolve(String key, String disk, NowPlaying now, Optional<Lyrics> kept, boolean learned)
            throws Exception {
        LrclibClient.Lookup lookup = lrclib.lookup(now);
        Optional<Lyrics> lyrics = lookup.synced();
        if (lyrics.isPresent()) {
            saved.put(disk, lyrics.get());
            return new Resolved(lyrics, stateOf(lyrics), "", true);
        }
        if (learned) {
            return Resolved.found(kept.get(), " (learned by Hoergenau)");
        }
        // LRCLIB's text without times is kept too, so it still shows without a connection. LRCLIB is asked first every
        // time all the same, so timed lyrics that turn up there later are found.
        lookup.plain().ifPresent(text -> saved.write(disk + PLAIN, text));
        Optional<Lyrics> standIn = standIn(disk, now);
        if (standIn.isPresent()) {
            return Resolved.found(standIn.get(), " (word time service, LRCLIB has none)");
        }
        // Another player may have learned the song by listening: its word times, put on LRCLIB's text here, run it word
        // by word without listening again. Kept like lyrics learned here, so LRCLIB's lines still replace it once they
        // exist.
        Optional<Lyrics> learnedElsewhere = sharedLearned(key, disk, lookup.plain().orElse(null), now.durationMs());
        if (learnedElsewhere.isPresent()) {
            return Resolved.found(learnedElsewhere.get(), " (learned by another player)");
        }
        // Then lines with times from the extra sources (QQ Music, NetEase): nothing with word times has the song.
        Optional<Lyrics> lines = extraStandIn(standInLines, disk + LINES_STAND_IN, now);
        if (lines.isPresent()) {
            return Resolved.found(lines.get(), " (lines from an extra source, LRCLIB has none)");
        }
        // Last: the text without times, spread over the song, LRCLIB's or else an extra source's.
        Optional<Lyrics> rough = lookup.plain().map(text -> Lyrics.estimated(text, now.durationMs()))
                .filter(found -> !found.isEmpty());
        if (rough.isEmpty()) {
            rough = extraStandIn(standInText, disk + TEXT_STAND_IN, now);
        }
        if (rough.isPresent()) {
            return Resolved.found(rough.get(), " (text without times, spread over the song)");
        }
        return new Resolved(Optional.empty(), LookupState.NOT_FOUND, "", false);
    }

    /**
     * What shows when LRCLIB cannot be reached (busy, or no connection at all): learned lyrics, the word time services
     * standing in, then whatever the chain found before and kept on disk, such as the songs of a preloaded playlist, so
     * they still have lyrics without internet.
     */
    private Optional<Resolved> unreachable(String disk, NowPlaying now, Optional<Lyrics> kept, boolean learned) {
        if (learned) {
            return Optional.of(Resolved.found(kept.get(), " learned by Hoergenau"));
        }
        // With word time services on, theirs show right away instead of after the retry.
        Optional<Lyrics> standIn = standIn(disk, now);
        if (standIn.isPresent()) {
            return Optional.of(Resolved.found(standIn.get(), " a word time service stands in"));
        }
        Optional<Lyrics> lines = keptStandIn(disk + LINES_STAND_IN);
        if (lines.isPresent()) {
            return Optional.of(Resolved.found(lines.get(), " kept lines from an extra source show"));
        }
        Optional<Lyrics> rough = saved.read(disk + PLAIN).map(text -> Lyrics.estimated(text, now.durationMs()))
                .filter(found -> !found.isEmpty()).or(() -> keptStandIn(disk + TEXT_STAND_IN));
        return rough.map(found -> Resolved.found(found, " the kept text without times shows"));
    }

    /** What an extra source found before, as kept on disk, if that source is still switched on; nothing is asked. */
    private Optional<Lyrics> keptStandIn(String savedKey) {
        return saved.read(savedKey).flatMap(known -> StandInFinder.sourceOf(known)
                .filter(config::extraSource)
                .map(from -> Lyrics.parseLrc(known))
                .filter(found -> !found.isEmpty()));
    }

    /**
     * Where the lyrics of the song playing are kept: under its own names, or, when nothing is kept there and a playlist
     * with the song was preloaded, under the names the playlist gave it.
     */
    private String diskKey(String key, NowPlaying now) {
        PreloadIndex index = preloaded;
        if (index == null || saved.read(key).isPresent()) {
            return key;
        }
        return index.keyFor(now).orElse(key);
    }

    /** Songs whose lyrics were fetched ahead of time from a playlist; null until set. */
    private volatile PreloadIndex preloaded;

    public void rememberPreloadsIn(PreloadIndex index) {
        this.preloaded = index;
    }

    /** How a preloaded song turned out, for the summary at the end. */
    public enum Preloaded { WORD_TIMES, LINES, TEXT, INSTRUMENTAL, NOTHING }

    /**
     * Fetches the lyrics of a song that is not playing, so it has them later without internet: the same sources in the
     * same order with the same checks as when it plays, word times from the services included, all kept on disk. Waits
     * for the answers; throws when LRCLIB cannot be reached, so the caller can wait and try again.
     */
    public Preloaded preload(NowPlaying track) throws Exception {
        String key = key(track);
        PreloadIndex index = preloaded;
        if (index != null) {
            index.remember(track, key);
        }
        Optional<Lyrics> kept = saved.get(key);
        boolean learned = kept.isPresent() && Hoergenau.learned(kept.get());
        Optional<Lyrics> found = kept;
        boolean refinable = true;
        if (kept.isEmpty() || learned) {
            Resolved resolved = resolve(key, key, track, kept, learned);
            found = resolved.lyrics();
            refinable = resolved.refine();
        }
        if (found.isPresent() && refinable && refinable(found.get())) {
            try {
                Optional<Lyrics> better = wordTimed(key, track, found.get());
                if (better.isPresent()) {
                    found = better;
                }
            } catch (Exception e) {
                // Not kept as "nothing fitting": a busy service is asked again when the song plays.
                LOGGER.info("Word times for '{}' failed while preloading: {}", track.title(), e.toString());
            }
        }
        // The song playing now, if it is this one and found nothing before, is looked up again with what is kept now.
        cache.computeIfPresent(key, (k, entry) -> entry.lyrics().isEmpty() && entry.state() != LookupState.SEARCHING
                ? null : entry);
        return kindOf(found);
    }

    static Preloaded kindOf(Optional<Lyrics> found) {
        if (found.isEmpty()) {
            return Preloaded.NOTHING;
        }
        Lyrics lyrics = found.get();
        if (lyrics.isInstrumental()) {
            return Preloaded.INSTRUMENTAL;
        }
        if (lyrics.isEmpty()) {
            return Preloaded.NOTHING;
        }
        if (lyrics.hasWordTiming()) {
            return Preloaded.WORD_TIMES;
        }
        return lyrics.isEstimated() ? Preloaded.TEXT : Preloaded.LINES;
    }

    /** Songs other players learned by listening, from the tracker; null until set. */
    private volatile SharedLearned shared;

    public void shareLearnedWith(SharedLearned shared) {
        this.shared = shared;
    }

    private Optional<Lyrics> sharedLearned(String key, String disk, String text, long durationMs) {
        SharedLearned from = shared;
        if (from == null) {
            return Optional.empty();
        }
        // With lrclib.net's text the shared word times go on it; without, what another player wrote down as heard.
        Optional<String> lrc = from.fetch(key, text == null ? null : Lyrics.estimated(text, durationMs));
        lrc.ifPresent(found -> saved.write(disk, found));
        return lrc.map(Lyrics::parseLrc);
    }

    /**
     * With word time services switched on, they stand in when LRCLIB has no lyrics or cannot be reached: the first one
     * that has the song with word times, else LyricsPlus line by line if it is on. They are kept apart from LRCLIB's,
     * so switching the services off brings back the old way, and LRCLIB is still asked first next time.
     */
    private Optional<Lyrics> standIn(String key, NowPlaying now) {
        Set<String> enabled = enabledSources();
        if (enabled.isEmpty() || now.durationMs() <= 0) {
            return Optional.empty();
        }
        String savedKey = key + "\u0000wordtimes-standin";
        Optional<String> known = saved.read(savedKey);
        if (known.isPresent()) {
            if (WordTimeFinder.recentlyNone(known.get(), LocalDate.now(), enabled)) {
                return Optional.empty();
            }
            Optional<String> from = WordTimeFinder.serviceOf(known.get());
            Lyrics lyrics = Lyrics.parseLrc(known.get());
            // LyricsPlus line times kept without a mark came from LyricsPlus.
            if (!lyrics.isEmpty() && enabled.contains(from.orElse("lyricsplus"))) {
                return Optional.of(lyrics);
            }
        }
        try {
            WordTimeFinder.Outcome outcome = wordTimeFinder.find(now, null, enabled);
            if (outcome.taken().isPresent()) {
                WordTimeFinder.Taken taken = outcome.taken().get();
                saved.write(savedKey, taken.lyrics().lrc());
                LOGGER.info("Word times from {} stand in for '{}' by '{}'", taken.source(), now.title(), now.artist());
                return Optional.of(taken.lyrics());
            }
            Optional<String> lines = enabled.contains("lyricsplus") ? lyricsPlus.findLrc(now) : Optional.empty();
            Optional<Lyrics> lyrics = lines.map(Lyrics::parseLrc).filter(found -> !found.isEmpty());
            if (lyrics.isPresent()) {
                saved.write(savedKey, lines.get());
            } else if (outcome.complete()) {
                saved.write(savedKey, WordTimeFinder.noneMarker(LocalDate.now(), enabled));
            }
            LOGGER.info("Stand-in for '{}' by '{}': {}", now.title(), now.artist(),
                    lyrics.isPresent() ? "LyricsPlus line times" : "none");
            return lyrics;
        } catch (Exception e) {
            LOGGER.info("Stand-in for '{}' failed: {}", now.title(), e.toString());
            return Optional.empty();
        }
    }

    /**
     * The extra sources of one finder that the player left on, asked one after the other where nothing better has the
     * song. What they found is kept apart from LRCLIB's lyrics like the word time stand-ins, so LRCLIB is still asked
     * first next time and its lyrics take over once they exist; "nothing found" is kept for two weeks per set of
     * sources asked.
     */
    private Optional<Lyrics> extraStandIn(StandInFinder finder, String savedKey, NowPlaying now) {
        Set<String> enabled = new LinkedHashSet<>(config.enabledExtraSources());
        enabled.retainAll(finder.sources().stream().map(StandInSource::key).toList());
        if (enabled.isEmpty() || now.durationMs() <= 0) {
            return Optional.empty();
        }
        Optional<String> known = saved.read(savedKey);
        if (known.isPresent()) {
            if (WordTimeFinder.recentlyNone(known.get(), LocalDate.now(), enabled)) {
                return Optional.empty();
            }
            Optional<String> from = StandInFinder.sourceOf(known.get());
            Lyrics lyrics = Lyrics.parseLrc(known.get());
            if (from.isPresent() && enabled.contains(from.get()) && !lyrics.isEmpty()) {
                return Optional.of(lyrics);
            }
        }
        try {
            StandInFinder.Outcome outcome = finder.find(now, enabled);
            if (outcome.found().isPresent()) {
                StandInFinder.Found found = outcome.found().get();
                saved.write(savedKey, found.lrc());
                LOGGER.info("{} stands in for '{}' by '{}'", WordSourceInfo.shortLabel(found.source()), now.title(),
                        now.artist());
                return Optional.of(Lyrics.parseLrc(found.lrc()));
            }
            if (outcome.complete()) {
                saved.write(savedKey, WordTimeFinder.noneMarker(LocalDate.now(), enabled));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return Optional.empty();
    }

    /**
     * With word time services switched on (or the AMLL database, which is on unless switched off): looks for word times
     * of the same recording in the background and swaps them in while the song plays. The lyrics shown meanwhile are
     * LRCLIB's, with estimated word times.
     */
    private void refine(String key, String disk, NowPlaying now, Lyrics found) {
        if (!refinable(found)) {
            return;
        }
        wordTimes.submit(() -> {
            try {
                wordTimed(disk, now, found).ifPresent(better -> cache.computeIfPresent(key, (k, entry) ->
                        entry.lyrics().orElse(null) == found
                                ? new CacheEntry(Optional.of(better), LookupState.FOUND, entry.createdAtMs())
                                : entry));
            } catch (Exception e) {
                // Not kept as "nothing fitting": a busy or unreachable service is asked again next time.
                LOGGER.info("Word times for '{}' failed: {}", now.title(), e.toString());
            }
        });
    }

    /** Whether word times from the services may still go on these lyrics. */
    private boolean refinable(Lyrics found) {
        return !enabledSources().isEmpty() && !found.isInstrumental() && !found.hasWordTiming();
    }

    private Optional<Lyrics> wordTimed(String key, NowPlaying now, Lyrics found) throws InterruptedException {
        Set<String> enabled = enabledSources();
        String savedKey = key + "\u0000wordtimes";
        // Word times taken by 1.3.0-dev.1 to dev.3 were kept under the LyricsPlus name.
        Optional<String> known = saved.read(savedKey).or(() -> saved.read(key + "\u0000lyricsplus")
                .filter(kept -> WordTimeFinder.serviceOf(kept).isPresent()));
        if (known.isPresent() && WordTimeFinder.recentlyNone(known.get(), LocalDate.now(), enabled)) {
            return Optional.empty();
        }
        Optional<String> from = known.flatMap(WordTimeFinder::serviceOf);
        if (from.isPresent() && enabled.contains(from.get())) {
            Lyrics lyrics = Lyrics.parseLrc(known.get());
            if (lyrics.hasWordTiming()) {
                // Kept before mangled spelling was mended (up to 1.3.0-dev.9): mended on the way in.
                return Optional.of(Spelling.mend(lyrics, found));
            }
        }
        WordTimeFinder.Outcome outcome = wordTimeFinder.find(now, found, enabled);
        if (outcome.taken().isEmpty()) {
            if (outcome.complete()) {
                saved.write(savedKey, WordTimeFinder.noneMarker(LocalDate.now(), enabled));
            }
            LOGGER.info("Word times for '{}' by '{}': none that fit, estimating instead", now.title(), now.artist());
            return Optional.empty();
        }
        WordTimeFinder.Taken taken = outcome.taken().get();
        // The service's words are shown; where it mangled them (QQ Music loses umlauts), LRCLIB's spelling is put back.
        Lyrics lyrics = Spelling.mend(taken.lyrics(), found);
        saved.write(savedKey, lyrics.lrc());
        LOGGER.info("Word times for '{}' by '{}' from {} ({}{})", now.title(), now.artist(), taken.source(), taken.how(),
                lyrics == taken.lyrics() ? "" : ", spelling mended from LRCLIB");
        return Optional.of(lyrics);
    }

    /** The word time services switched on, with the AMLL database among them unless it was switched off. */
    private Set<String> enabledSources() {
        Set<String> enabled = new LinkedHashSet<>(config.wordSources);
        if (config.extraSource("amll")) {
            enabled.add("amll");
        }
        return enabled;
    }

    /** After word time services were switched on or off: found songs are looked up again, from the saved copies. */
    public void refreshWordTimes() {
        cache.values().removeIf(entry -> entry.state() == LookupState.FOUND);
        trackKey = null;
    }

    /**
     * After extra sources were switched on or off: found songs are looked up again from the saved copies, and songs
     * without lyrics are asked again, so a source switched on is asked at once.
     */
    public void refreshSources() {
        cache.values().removeIf(entry -> entry.state() == LookupState.FOUND
                || entry.lyrics().isEmpty() && entry.state() != LookupState.SEARCHING);
        trackKey = null;
    }

    private static LookupState stateOf(Optional<Lyrics> lyrics) {
        return lyrics.map(found -> found.isInstrumental() ? LookupState.INSTRUMENTAL : LookupState.FOUND)
                .orElse(LookupState.NOT_FOUND);
    }

    /** Plays the built-in demo text for one loop, independent of any media app. */
    public void startDemo() {
        demoStartedAtMs = System.currentTimeMillis();
    }

    /** Ends the demo early; for the self test. */
    public void stopDemo() {
        demoStartedAtMs = 0;
    }

    public boolean isDemoRunning() {
        return demoStartedAtMs > 0 && System.currentTimeMillis() - demoStartedAtMs < DemoLyrics.DURATION_MS;
    }

    /** Where the current song is, or {@code null} when nothing should be shown. */
    public Timeline timeline(long nowMs) {
        if (!config.enabled) {
            return null;
        }
        if (isDemoRunning()) {
            // The demo shows the player's look, capitals included; it is what the menu's live view plays.
            boolean capitals = config.uppercase;
            return new Timeline(DEMO_KEY + demoStartedAtMs, capitals ? "LYRICS IN THE SKY" : "Lyrics in the Sky",
                    capitals ? "DEMO" : "Demo", capitals ? upper(DemoLyrics.LYRICS) : DemoLyrics.LYRICS,
                    LookupState.FOUND, nowMs - demoStartedAtMs, DemoLyrics.DURATION_MS, true);
        }
        NowPlaying now = track;
        if (now == null) {
            return null;
        }
        String key = key(now);
        CacheEntry entry = Boolean.TRUE.equals(config.lrclibAllowed) ? cache.get(key) : null;
        LookupState state = !Boolean.TRUE.equals(config.lrclibAllowed) ? LookupState.NOT_ALLOWED
                : entry == null ? LookupState.IDLE : entry.state();
        Lyrics lyrics = entry == null ? null : entry.lyrics().filter(found -> !found.isInstrumental()).orElse(null);
        long position = clock.at(key, nowMs, now.estimatePositionMs(nowMs), now.playing());
        int songOffset = lyrics == null ? 0 : timings.offsetFor(songId(now, lyrics));
        String title = now.title();
        String artist = now.artist();
        Lyrics shown = lyrics;
        if (config.streamerMode) {
            Explicit filter = lyrics == null ? Explicit.ANY : censored(lyrics).filter();
            title = filter.hide(title);
            artist = filter.hide(artist);
            shown = lyrics == null ? null : censored(lyrics).lyrics();
        }
        if (config.uppercase) {
            title = title.toUpperCase(Locale.ROOT);
            artist = artist.toUpperCase(Locale.ROOT);
            shown = shown == null ? null : upper(shown);
        }
        return new Timeline(key, title, artist, shown, state, position + config.offsetMs + songOffset,
                now.durationMs(), now.playing());
    }

    private record Upper(Lyrics source, Lyrics lyrics) {}

    /** The last lyrics shown in capitals; made once per song, not per frame. */
    private volatile Upper upper;

    private Lyrics upper(Lyrics lyrics) {
        Upper last = upper;
        if (last == null || last.source() != lyrics) {
            // "ß" becomes "SS": a word gets longer, but stays one word, so its time still fits.
            last = new Upper(lyrics, lyrics.mapText(text -> text.toUpperCase(Locale.ROOT)));
            upper = last;
        }
        return last.lyrics();
    }

    /** What plays now as the media session or the Spotify account tells it, or {@code null}; never the demo. */
    public NowPlaying nowPlaying() {
        return track;
    }

    /** The lyrics found for the song playing now, as they are kept (not hidden for streamer mode); else {@code null}. */
    public Lyrics currentLyrics() {
        NowPlaying now = track;
        CacheEntry entry = now == null || !Boolean.TRUE.equals(config.lrclibAllowed) ? null : cache.get(key(now));
        return entry == null ? null : entry.lyrics().orElse(null);
    }

    private record Censored(Lyrics source, Explicit filter, Lyrics lyrics) {}

    /** The last lyrics shown in streamer mode, with explicit words hidden; made once per song, not per frame. */
    private volatile Censored censored;

    private Censored censored(Lyrics lyrics) {
        Censored last = censored;
        if (last == null || last.source() != lyrics) {
            Explicit filter = Explicit.forLyrics(lyrics);
            last = new Censored(lyrics, filter, lyrics.mapText(filter::hide));
            censored = last;
        }
        return last;
    }

    /** The song playing now if it has lyrics, else {@code null}; never the demo. */
    public Song currentSong() {
        NowPlaying now = track;
        if (now == null || isDemoRunning() || !Boolean.TRUE.equals(config.lrclibAllowed)) {
            return null;
        }
        CacheEntry entry = cache.get(key(now));
        Lyrics lyrics = entry == null ? null : entry.lyrics().filter(found -> !found.isInstrumental()).orElse(null);
        return lyrics == null ? null : new Song(songId(now, lyrics), shown(now.title()), shareable(lyrics));
    }

    /** A title or artist as it may be shown: in streamer mode with explicit words hidden. */
    public String shown(String name) {
        return config.streamerMode ? Explicit.ANY.hide(name) : name;
    }

    /**
     * What Hoergenau measured for a song: a correction ({@code 0} when the lyrics fit), which never replaces one the
     * player set. Told to the tracker as measured, where it counts for every player at once.
     */
    public void applyHeardOffset(NowPlaying track, Lyrics lyrics, int offsetMs, int pairs, int spreadMs) {
        String id = SongId.of(track.artist(), track.title(), lyrics);
        if (tracker != null && shareable(lyrics)) {
            tracker.tellMeasured(id, offsetMs, pairs, spreadMs);
        }
        if (offsetMs == 0) {
            return;
        }
        if (timings.own(id).isPresent()) {
            LOGGER.info("Hoergenau's correction of {} ms for '{}' not taken: the player set an own one", offsetMs,
                    track.title());
            return;
        }
        timings.setOwn(id, offsetMs);
    }

    /**
     * The player's own timing for a song; {@code null} forgets it, so the one many players agreed on applies again.
     * Corrections of timed lyrics are shared, unless the player switched that off.
     */

    public void setSongOffset(Song song, Integer offsetMs) {
        timings.setOwn(song.id(), offsetMs);
        if (tracker != null && song.shareable()) {
            OptionalInt own = timings.own(song.id());
            tracker.tell(song.id(), own.isPresent() ? own.getAsInt() : null);
        }
    }

    /** Only timed lyrics are shared; text spread over the song by estimate is off everywhere in its own way. */
    private static boolean shareable(Lyrics lyrics) {
        return !lyrics.isEstimated() && !lyrics.isInstrumental();
    }

    private String songId(NowPlaying now, Lyrics lyrics) {
        SongRef ref = songRef;
        if (ref == null || ref.lyrics() != lyrics) {
            ref = new SongRef(lyrics, SongId.of(now.artist(), now.title(), lyrics));
            songRef = ref;
        }
        return ref.id();
    }

    /** Forgets cached "not found" and failed lookups, e.g. after the player allowed LRCLIB. */
    public void retryLookups() {
        cache.values().removeIf(entry -> entry.lyrics().isEmpty() && entry.state() != LookupState.SEARCHING);
        trackKey = null;
    }

    public String status() {
        NowPlaying now = track;
        if (now == null) {
            return Lang.t("Keine Mediensitzung gefunden. Läuft Spotify, Amazon Music oder ein Browser-Player?");
        }
        CacheEntry entry = cache.get(key(now));
        String state = !Boolean.TRUE.equals(config.lrclibAllowed) ? LookupState.NOT_ALLOWED.name()
                : entry == null ? LookupState.IDLE.name() : entry.state().name();
        if (entry != null && entry.lyrics().map(Hoergenau::learned).orElse(false)) {
            state += Lang.of(" (wortgenau, durch Mithören gelernt)", " (word by word, learned by listening)");
        } else if (entry != null && entry.lyrics().map(Lyrics::hasWordTiming).orElse(false)) {
            state += entry.lyrics().flatMap(found -> WordTimeFinder.sourceOf(found.lrc()))
                    .map(from -> Lang.f(" (wortgenau, %s)", " (word by word, %s)", from))
                    .orElse(Lang.of(" (wortgenau)", " (word by word)"));
        } else if (entry != null && entry.lyrics().map(Lyrics::isEstimated).orElse(false)) {
            state += entry.lyrics().flatMap(found -> StandInFinder.sourceOf(found.lrc()))
                    .map(from -> Lang.f(" (ohne Zeiten, ungefähr, Text von %s)", " (without times, estimated, text from %s)",
                            WordSourceInfo.shortLabel(from)))
                    .orElse(Lang.of(" (ohne Zeiten, ungefähr)", " (without times, estimated)"));
        } else if (entry != null && entry.lyrics().flatMap(found -> StandInFinder.sourceOf(found.lrc())).isPresent()) {
            state += Lang.f(" (Zeilen von %s)", " (lines from %s)", WordSourceInfo.shortLabel(
                    entry.lyrics().flatMap(found -> StandInFinder.sourceOf(found.lrc())).get()));
        }
        Hoergenau listener = hoergenau;
        return Lang.f("%s – %s [%s] %s, Position %d s, Lyrics: %s, Offset %+d ms%s%s",
                "%s – %s [%s] %s, position %d s, lyrics: %s, offset %+d ms%s%s",
                shown(now.artist()), shown(now.title()), now.app(), now.playing() ? Lang.of("spielt", "playing")
                        : Lang.of("pausiert", "paused"),
                now.estimatePositionMs(System.currentTimeMillis()) / 1000, state, config.offsetMs, songTimingText(),
                listener != null && config.hoergenau ? ", " + listener.statusText() : "") + refusingText();
    }

    /**
     * ", Deezer: Songtexte nur mit Abo, nächster Versuch in 23 h" for each word time service switched on that is left
     * alone because it holds its word times back from everyone; nothing otherwise.
     */
    private String refusingText() {
        long nowMs = System.currentTimeMillis();
        StringBuilder text = new StringBuilder();
        wordTimeFinder.refusing(enabledSources()).forEach((name, untilMs) -> {
            long minutes = Math.max(1, (untilMs - nowMs + 59_999) / 60_000);
            String wait = minutes >= 120 ? minutes / 60 + " h" : minutes + " min";
            text.append(", ").append(Lang.f("%s: %s, nächster Versuch in %s", "%s: %s, next try in %s", name,
                    WordSourceInfo.refusal(WordTimeFinder.key(name)), wait));
        });
        return text.toString();
    }

    /** ", dieser Song +300 ms (eigenes)" and the like, or nothing when the song has no correction. */
    private String songTimingText() {
        Song song = currentSong();
        if (song == null) {
            return "";
        }
        SongTimings.Shared common = timings.shared(song.id());
        String players = common != null && common.players() > 0
                ? Lang.f(", %d Spieler haben korrigiert", ", %d players corrected it", common.players()) : "";
        if (timings.own(song.id()).isPresent()) {
            return Lang.f(", dieser Song %+d ms (eigenes%s)", ", this song %+d ms (own%s)", timings.own(song.id()).getAsInt(),
                    players);
        }
        if (common != null && common.offsetMs() != null) {
            return common.measured() > 0
                    ? Lang.f(", dieser Song %+d ms (von Hörgenau gemessen, %d Spieler)",
                            ", this song %+d ms (measured by Hörgenau, %d players)", common.offsetMs(), common.players())
                    : Lang.f(", dieser Song %+d ms (gemeinsam von %d Spielern)", ", this song %+d ms (shared by %d players)",
                            common.offsetMs(), common.players());
        }
        return players.isEmpty() ? "" : players;
    }

    private static String key(NowPlaying track) {
        return track.artist() + "\u0000" + track.title() + "\u0000" + track.album();
    }
}
