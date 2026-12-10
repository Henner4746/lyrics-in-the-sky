package de.henner.lyricsinthesky.lyrics;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The translation shown under each lyric line, when the player switched it on: a song is translated once, line by line
 * in the background as soon as it plays, and kept on disk ({@code config/lyricsinthesky/translations}), so it is never
 * asked for again. Only songs in another language than the mod's are translated, German songs into English and English
 * ones into German, and songs in the other languages it can tell into the mod's language.
 *
 * <p>The free service gives about 5000 characters a day without an account, two or three songs: the mod counts what it
 * sent and stops before that, and when the service says the day's amount is used up, it waits for the next day. What
 * is not translated yet comes when the song plays again. A service that fails rests for five minutes.
 */
public final class Translations {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    private static final Gson GSON = new Gson();
    /** Below MyMemory's 5000 characters a day for anyone without an account, so the mod never runs into it. */
    static final int DAILY_CHARS = 4_800;
    static final long REST_MS = 5 * 60 * 1000;
    /** Translated lines are written to disk every this many, and when the song is done. */
    private static final int SAVE_EVERY = 5;
    /** Languages translated into the mod's language; others are left as they are. */
    static final Set<String> SOURCES = Set.of("de", "en", "es", "fr", "it", "pt", "nl", "ja", "ko", "zh-CN");

    /** What translates one line; MyMemory in the game, a stand-in in the tests. */
    public interface Service {
        /** The line in language {@code to}; empty when there is none. */
        Optional<String> translate(String text, String from, String to) throws IOException, InterruptedException;
    }

    /** The day's free amount is used up. */
    public static final class DailyLimit extends IOException {
        public DailyLimit(String message) {
            super(message);
        }
    }

    /** One song's translation as kept on disk. */
    private static final class Kept {
        String source = "";
        String target = "";
        boolean complete;
        Map<String, String> lines = new LinkedHashMap<>();
    }

    /** One song: its lines, and their translations as far as they came. */
    private static final class Song {
        final String id;
        final String target;
        final List<String> originals;
        final Map<String, String> translated = new ConcurrentHashMap<>();
        final AtomicInteger version = new AtomicInteger();
        volatile String source = "";
        volatile boolean complete;
        volatile boolean queued;

        Song(String id, String target, List<String> originals) {
            this.id = id;
            this.target = target;
            this.originals = originals;
        }
    }

    private record Quota(String day, int chars) {}

    private final Path dir;
    private final Service service;
    private final BooleanSupplier enabled;
    private final Supplier<String> target;
    private final Map<String, Song> songs = new ConcurrentHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "LyricsInTheSky-Translate");
        thread.setDaemon(true);
        return thread;
    });
    /** The LRC of the lyrics asked for last and their song, so drawing a frame never hashes the lyrics again. */
    private volatile String lastLrc;
    private volatile Song lastSong;
    private volatile long restUntilMs;
    private volatile Quota quota;
    private volatile String problem = "";
    private volatile Song working;

    /**
     * @param target the language to translate into: {@code de} or {@code en}, as the mod speaks
     */
    public Translations(Path dir, Service service, BooleanSupplier enabled, Supplier<String> target) {
        this.dir = dir;
        this.service = service;
        this.enabled = enabled;
        this.target = target;
    }

    /**
     * The translation of line {@code index} of these lyrics, or {@code null} while there is none (yet). The first time
     * the song is asked for, its translation starts in the background. The lyrics may be shown in capitals or with words
     * hidden: the lines are found by their place, not their text.
     */
    public String lineFor(Lyrics lyrics, int index) {
        Song song = songFor(lyrics);
        if (song == null || index < 0 || index >= song.originals.size()) {
            return null;
        }
        String original = song.originals.get(index);
        String translation = song.translated.get(original);
        return translation == null || translation.equalsIgnoreCase(original) ? null : translation;
    }

    /** Goes up whenever a translation for these lyrics arrives, so the looks that lay out a whole song do it anew. */
    public int version(Lyrics lyrics) {
        Song song = songFor(lyrics);
        return song == null ? 0 : song.version.get();
    }

    private Song songFor(Lyrics lyrics) {
        if (lyrics == null || lyrics.isEmpty() || lyrics.isInstrumental() || !enabled.getAsBoolean()) {
            return null;
        }
        String language = target.get();
        String lrc = lyrics.lrc();
        Song last = lastSong;
        // Identity: lyrics in capitals or with hidden words keep the LRC they were made from.
        if (lrc == lastLrc && last != null && last.target.equals(language)) {
            request(last);
            return last;
        }
        String id = LyricsCache.idOf(lrc + "\u0000" + language);
        Song song = songs.computeIfAbsent(id, key -> load(key, language, Lyrics.parseLrc(lrc)));
        lastLrc = lrc;
        lastSong = song;
        request(song);
        return song;
    }

    /** Starts translating a song that is not done, once at a time, unless the service rests or the day is used up. */
    private void request(Song song) {
        if (song.complete || song.queued || System.currentTimeMillis() < restUntilMs || usedUp()) {
            return;
        }
        song.queued = true;
        worker.submit(() -> {
            try {
                translate(song);
            } finally {
                song.queued = false;
                working = null;
            }
        });
    }

    private void translate(Song song) {
        working = song;
        if (song.source.isEmpty()) {
            song.source = LanguageGuess.of(song.originals).filter(SOURCES::contains).orElse("-");
        }
        if (song.source.equals("-") || song.source.equals(song.target)) {
            // Sung in the mod's language, or in one that cannot be told: nothing to translate.
            song.complete = true;
            save(song);
            return;
        }
        int sinceSaved = 0;
        for (String line : distinct(song.originals)) {
            if (!enabled.getAsBoolean()) {
                break;
            }
            if (song.translated.containsKey(line)) {
                continue;
            }
            if (usedUp() || System.currentTimeMillis() < restUntilMs) {
                break;
            }
            try {
                spend(line.codePointCount(0, line.length()));
                Optional<String> translation = service.translate(line, song.source, song.target);
                song.translated.put(line, translation.orElse(line));
                song.version.incrementAndGet();
                problem = "";
                if (++sinceSaved >= SAVE_EVERY) {
                    save(song);
                    sinceSaved = 0;
                }
            } catch (DailyLimit e) {
                // Someone else on the same connection may have used it too: the day is over for the mod as well.
                quota = new Quota(LocalDate.now().toString(), DAILY_CHARS);
                saveQuota();
                LOGGER.info("Translations: {}", e.getMessage());
                break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException | RuntimeException e) {
                restUntilMs = System.currentTimeMillis() + REST_MS;
                problem = e.toString();
                LOGGER.info("Translation failed, resting for 5 minutes: {}", e.toString());
                break;
            }
        }
        song.complete = song.translated.keySet().containsAll(distinct(song.originals));
        save(song);
    }

    /** The lines to translate: each text once (a chorus is sung many times), without empty ones or bare sounds. */
    static List<String> distinct(List<String> lines) {
        Set<String> seen = new LinkedHashSet<>();
        for (String line : lines) {
            String text = line.strip();
            if (text.codePoints().anyMatch(Character::isLetter)
                    && text.getBytes(StandardCharsets.UTF_8).length <= MyMemoryClient.MAX_BYTES) {
                seen.add(text);
            }
        }
        return new ArrayList<>(seen);
    }

    // ---------------------------------------------------------------------------------------------------------- quota

    /** Whether the characters the mod may send today are used up. */
    boolean usedUp() {
        Quota today = quotaToday();
        return today.chars() >= DAILY_CHARS;
    }

    private void spend(int chars) throws DailyLimit {
        Quota today = quotaToday();
        if (today.chars() + chars > DAILY_CHARS) {
            throw new DailyLimit("the mod's share of today's free amount is used up");
        }
        quota = new Quota(today.day(), today.chars() + chars);
        saveQuota();
    }

    /** Characters sent today; a new day starts at zero. */
    int charsToday() {
        return quotaToday().chars();
    }

    private Quota quotaToday() {
        String today = LocalDate.now().toString();
        Quota known = quota;
        if (known == null) {
            known = loadQuota();
        }
        if (!today.equals(known.day())) {
            known = new Quota(today, 0);
        }
        quota = known;
        return known;
    }

    // ---------------------------------------------------------------------------------------------------------- status

    /** What the translation does now, for the menu and {@code /skylyrics status}. */
    public Status status() {
        if (!enabled.getAsBoolean()) {
            return new Status(Status.Kind.OFF, 0, 0, charsToday());
        }
        if (usedUp()) {
            return new Status(Status.Kind.USED_UP, 0, 0, charsToday());
        }
        if (System.currentTimeMillis() < restUntilMs) {
            return new Status(Status.Kind.RESTING, 0, 0, charsToday());
        }
        Song song = working;
        if (song != null) {
            return new Status(Status.Kind.WORKING, song.translated.size(), distinct(song.originals).size(), charsToday());
        }
        return new Status(Status.Kind.READY, 0, 0, charsToday());
    }

    /**
     * @param done  lines of the song being translated that are done
     * @param lines its lines to translate
     * @param chars characters sent today
     */
    public record Status(Kind kind, int done, int lines, int chars) {
        public enum Kind { OFF, READY, WORKING, RESTING, USED_UP }

        public static int dailyChars() {
            return DAILY_CHARS;
        }
    }

    // ---------------------------------------------------------------------------------------------------------- disk

    private Song load(String id, String language, Lyrics lyrics) {
        List<String> originals = lyrics.lines().stream().map(line -> line.text().strip()).toList();
        Song song = new Song(id, language, originals);
        Path file = dir.resolve(id + ".json");
        if (Files.isRegularFile(file)) {
            try {
                Kept kept = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Kept.class);
                if (kept != null && language.equals(kept.target)) {
                    song.source = kept.source == null ? "" : kept.source;
                    if (kept.lines != null) {
                        kept.lines.forEach((line, translation) -> {
                            if (line != null && translation != null) {
                                song.translated.put(line, translation);
                            }
                        });
                    }
                    song.complete = kept.complete;
                    song.version.incrementAndGet();
                }
            } catch (IOException | JsonParseException e) {
                LOGGER.debug("Kept translation unreadable: {}", e.toString());
            }
        }
        return song;
    }

    private void save(Song song) {
        Kept kept = new Kept();
        kept.source = song.source;
        kept.target = song.target;
        kept.complete = song.complete;
        kept.lines = new LinkedHashMap<>(song.translated);
        write(dir.resolve(song.id + ".json"), GSON.toJson(kept));
    }

    private Quota loadQuota() {
        Path file = dir.resolve("quota.json");
        try {
            if (Files.isRegularFile(file)) {
                Quota kept = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Quota.class);
                if (kept != null && kept.day() != null) {
                    return kept;
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.debug("Translation quota unreadable: {}", e.toString());
        }
        return new Quota("", 0);
    }

    private void saveQuota() {
        Quota today = quota;
        if (today != null) {
            write(dir.resolve("quota.json"), GSON.toJson(today));
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Path partial = file.resolveSibling(file.getFileName() + ".part");
            Files.writeString(partial, text, StandardCharsets.UTF_8);
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOGGER.debug("Could not keep a translation: {}", e.toString());
        }
    }
}
