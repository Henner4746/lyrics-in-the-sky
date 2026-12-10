package de.henner.lyricsinthesky;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * "Dein Monat in Lyrics": a few counters per month, kept in {@code config/lyricsinthesky/recap.json} on this PC and
 * never sent anywhere. A song counts as played once it ran for {@link #PLAYED_MS} (skipped songs do not), again when it
 * starts over; whether it had lyrics and word times is noted, and the songs Hoergenau learned that month.
 */
public final class Recap {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** A song counts as played after this long, so a skipped song does not. */
    static final long PLAYED_MS = 30_000;
    /** Months kept; older ones go. */
    static final int MONTHS_KEPT = 13;
    /** Songs shown as the most played. */
    static final int TOP = 5;
    /** Back near the start after this far in: the song plays again (repeat, or started over). */
    private static final long STARTED_OVER_MS = 20_000;
    private static final long MAX_TICK_MS = 1_000;

    /** One song in a month. */
    static final class Song {
        String title = "";
        String artist = "";
        int plays;
        boolean lyrics;
        boolean wordTimes;
    }

    /** One month's counters. */
    static final class Month {
        Map<String, Song> songs = new LinkedHashMap<>();
        Set<String> learned = new LinkedHashSet<>();
    }

    /** A song in the summary. */
    public record Top(String title, String artist, int plays) {}

    /**
     * What a month shows.
     *
     * @param songs      different songs played
     * @param plays      plays of all of them
     * @param withLyrics songs that had lyrics
     * @param wordTimes  songs that ran word by word
     * @param learned    songs Hoergenau learned by listening
     */
    public record Summary(YearMonth month, List<Top> top, int songs, int plays, int withLyrics, int wordTimes, int learned) {
        public boolean isEmpty() {
            return songs == 0 && learned == 0;
        }
    }

    private final Path file;
    private final TreeMap<String, Month> months = new TreeMap<>();
    private boolean loaded;
    private boolean dirty;
    private String playingKey;
    private long playedMs;
    private long lastTickMs;
    private long lastPositionMs;
    private boolean counted;

    public Recap(Path file) {
        this.file = file;
    }

    /**
     * Called every tick with what plays and the lyrics found for it; counts the song once it ran long enough.
     *
     * @param lyrics the lyrics of {@code now} as found, or {@code null}
     */
    public synchronized void observe(NowPlaying now, Lyrics lyrics, long nowMs, YearMonth month) {
        long elapsed = lastTickMs == 0 ? 0 : Math.max(0, Math.min(MAX_TICK_MS, nowMs - lastTickMs));
        lastTickMs = nowMs;
        if (now == null || now.title().isBlank()) {
            return;
        }
        String key = key(now.artist(), now.title());
        long position = now.estimatePositionMs(nowMs);
        boolean startedOver = key.equals(playingKey) && position < STARTED_OVER_MS / 2
                && lastPositionMs - position > STARTED_OVER_MS;
        if (!key.equals(playingKey) || startedOver) {
            playingKey = key;
            playedMs = 0;
            counted = false;
        }
        lastPositionMs = position;
        if (now.playing()) {
            playedMs += elapsed;
        }
        Month counters = month(month);
        if (!counted && playedMs >= PLAYED_MS) {
            counted = true;
            Song song = counters.songs.computeIfAbsent(key, k -> new Song());
            song.title = now.title();
            song.artist = now.artist();
            song.plays++;
            dirty = true;
        }
        Song song = counted ? counters.songs.get(key) : null;
        if (song != null && lyrics != null && !lyrics.isInstrumental() && !lyrics.isEmpty()) {
            boolean wordTimes = lyrics.hasWordTiming();
            if (!song.lyrics || wordTimes && !song.wordTimes) {
                song.lyrics = true;
                song.wordTimes |= wordTimes;
                dirty = true;
            }
        }
    }

    /** Hoergenau learned a song; {@code songKey} is the key the lyrics are kept under (artist, title, album). */
    public synchronized void learned(String songKey, YearMonth month) {
        String[] parts = songKey.split("\u0000", -1);
        String key = parts.length >= 2 ? key(parts[0], parts[1]) : songKey.toLowerCase(Locale.ROOT);
        if (month(month).learned.add(key)) {
            dirty = true;
        }
    }

    /** The month's songs and counts, the most played first. */
    public synchronized Summary summary(YearMonth month) {
        load();
        Month counters = months.getOrDefault(month.toString(), new Month());
        List<Song> songs = new ArrayList<>(counters.songs.values());
        List<Top> top = songs.stream()
                .sorted(Comparator.comparingInt((Song song) -> -song.plays).thenComparing(song -> song.title))
                .limit(TOP)
                .map(song -> new Top(song.title, song.artist, song.plays))
                .toList();
        return new Summary(month, top, songs.size(), songs.stream().mapToInt(song -> song.plays).sum(),
                (int) songs.stream().filter(song -> song.lyrics).count(),
                (int) songs.stream().filter(song -> song.wordTimes).count(), counters.learned.size());
    }

    /** The months with anything in them, oldest first. */
    public synchronized List<YearMonth> months() {
        load();
        return months.entrySet().stream()
                .filter(entry -> !entry.getValue().songs.isEmpty() || !entry.getValue().learned.isEmpty())
                .map(entry -> YearMonth.parse(entry.getKey())).toList();
    }

    /** Writes the counters when something changed; a crash never leaves half a file behind. */
    public synchronized void save() {
        if (!dirty) {
            return;
        }
        while (months.size() > MONTHS_KEPT) {
            months.remove(months.firstKey());
        }
        try {
            Files.createDirectories(file.getParent());
            Path partial = file.resolveSibling(file.getFileName() + ".part");
            Files.writeString(partial, GSON.toJson(months), StandardCharsets.UTF_8);
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            dirty = false;
        } catch (IOException e) {
            LOGGER.warn("Could not keep the monthly recap: {}", e.toString());
        }
    }

    private Month month(YearMonth month) {
        load();
        return months.computeIfAbsent(month.toString(), k -> new Month());
    }

    private void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            Map<String, Month> read = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    new TypeToken<TreeMap<String, Month>>() {}.getType());
            if (read != null) {
                read.forEach((name, counters) -> {
                    if (counters != null && name != null && name.matches("\\d{4}-\\d{2}")) {
                        counters.songs = counters.songs == null ? new LinkedHashMap<>() : counters.songs;
                        counters.songs.values().removeIf(song -> song == null || song.title == null);
                        counters.songs.values().forEach(song -> song.artist = song.artist == null ? "" : song.artist);
                        counters.learned = counters.learned == null ? new LinkedHashSet<>() : counters.learned;
                        months.put(name, counters);
                    }
                });
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.warn("Could not read the monthly recap, starting anew: {}", e.toString());
        }
    }

    /** One song however its app spells the case: artist and title. */
    static String key(String artist, String title) {
        return artist.strip().toLowerCase(Locale.ROOT) + "\u0000" + title.strip().toLowerCase(Locale.ROOT);
    }
}
