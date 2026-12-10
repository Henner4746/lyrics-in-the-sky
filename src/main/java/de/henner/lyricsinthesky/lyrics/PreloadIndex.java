package de.henner.lyricsinthesky.lyrics;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Songs whose lyrics were fetched ahead of time from a playlist, by a looser name than the lyrics are kept under.
 *
 * <p>Lyrics are kept under the song's artist, title and album as the player's music app reports them. A playlist names
 * its songs the way Spotify's Web API does ("A, B" for two artists, the album's name), its embed page without the album;
 * the media session on the PC may name fewer artists or another album. So a preloaded song is also found by its title
 * and first artist, written loosely, and its length, and its lyrics are read from where the preload kept them. Kept in
 * {@code config/lyricsinthesky/preloaded.json}, never sent anywhere.
 */
public final class PreloadIndex {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    private static final Gson GSON = new Gson();
    /** Two reports of one recording differ by a second or two in length; another cut differs by more. */
    static final long SAME_LENGTH_MS = 3_000;
    /** More songs than anyone preloads; the oldest go first. */
    static final int MAX_SONGS = 5_000;

    /** Where a preloaded song's lyrics are kept, and how long it is. */
    record Entry(String key, long durationMs) {}

    private final Path file;
    private final Map<String, List<Entry>> songs = new LinkedHashMap<>();
    private boolean loaded;
    private boolean dirty;

    public PreloadIndex(Path file) {
        this.file = file;
    }

    /** Notes that {@code track}'s lyrics are kept under {@code key}. */
    public synchronized void remember(NowPlaying track, String key) {
        load();
        String loose = looseId(track.artist(), track.title());
        if (loose.isEmpty()) {
            return;
        }
        List<Entry> entries = new ArrayList<>(songs.getOrDefault(loose, List.of()));
        entries.removeIf(entry -> entry.key().equals(key));
        entries.add(0, new Entry(key, track.durationMs()));
        // Re-inserted, so the songs preloaded last are the last to make room.
        songs.remove(loose);
        songs.put(loose, List.copyOf(entries));
        Iterator<String> oldest = songs.keySet().iterator();
        while (songs.size() > MAX_SONGS && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
        dirty = true;
    }

    /**
     * The key a preload kept the lyrics of {@code track} under, when the player's app names it differently than the
     * playlist did: same title and first artist, loosely, and about the same length.
     */
    public synchronized Optional<String> keyFor(NowPlaying track) {
        load();
        List<Entry> entries = songs.get(looseId(track.artist(), track.title()));
        if (entries == null) {
            return Optional.empty();
        }
        for (Entry entry : entries) {
            if (track.durationMs() <= 0 || entry.durationMs() <= 0
                    || Math.abs(track.durationMs() - entry.durationMs()) <= SAME_LENGTH_MS) {
                return Optional.of(entry.key());
            }
        }
        return Optional.empty();
    }

    public synchronized int size() {
        load();
        return songs.size();
    }

    /** Writes what was noted since the last time; a crash never leaves half a file behind. */
    public synchronized void save() {
        if (!dirty) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Path partial = file.resolveSibling(file.getFileName() + ".part");
            Files.writeString(partial, GSON.toJson(songs), StandardCharsets.UTF_8);
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            dirty = false;
        } catch (IOException e) {
            LOGGER.warn("Could not keep the preloaded songs: {}", e.toString());
        }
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
            Map<String, List<Entry>> read = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    new TypeToken<LinkedHashMap<String, List<Entry>>>() {}.getType());
            if (read != null) {
                read.forEach((loose, entries) -> {
                    if (loose != null && entries != null) {
                        List<Entry> valid = entries.stream().filter(entry -> entry != null && entry.key() != null).toList();
                        if (!valid.isEmpty()) {
                            songs.put(loose, valid);
                        }
                    }
                });
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.warn("Could not read the preloaded songs, starting anew: {}", e.toString());
        }
    }

    /**
     * Title and first artist as lower-case words without punctuation, explicit marks and featured artists, e.g.
     * "lanterns|the made up band" for "Lanterns (feat. X) [Explicit]" by "The Made Up Band, X".
     */
    static String looseId(String artist, String title) {
        List<String> titleWords = TrackNames.words(TrackNames.cleanTitle(title == null ? "" : title));
        List<String> artistWords = TrackNames.words(TrackNames.primaryArtist(artist == null ? "" : artist));
        if (titleWords.isEmpty() || artistWords.isEmpty()) {
            return "";
        }
        return String.join(" ", titleWords) + "|" + String.join(" ", artistWords);
    }
}
