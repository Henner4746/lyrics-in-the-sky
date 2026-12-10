package de.henner.lyricsinthesky.lyrics;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lyrics found before, kept on disk: a song that was found once still has its lyrics when LRCLIB is busy or the
 * connection is gone. One small LRC file per song (and one per source that stood in), the least recently played ones
 * make room after {@link #MAX_ENTRIES}.
 */
public final class LyricsCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    /**
     * Room for a few preloaded playlists besides the songs played: a song takes one to three files of a few KB, so this
     * stays around 10 MB.
     */
    static final int MAX_ENTRIES = 4000;
    private static final String INSTRUMENTAL = "[instrumental]";

    private final Path dir;
    private final int maxEntries;

    public LyricsCache(Path dir) {
        this(dir, MAX_ENTRIES);
    }

    LyricsCache(Path dir, int maxEntries) {
        this.dir = dir;
        this.maxEntries = maxEntries;
    }

    /** Empty when the song was never found or its file cannot be read. */
    public Optional<Lyrics> get(String key) {
        try {
            return read(key).flatMap(text -> {
                if (text.strip().equals(INSTRUMENTAL)) {
                    return Optional.of(Lyrics.instrumental());
                }
                Lyrics lyrics = Lyrics.parseLrc(text);
                return lyrics.isEmpty() ? Optional.empty() : Optional.of(lyrics);
            });
        } catch (RuntimeException e) {
            LOGGER.debug("Cached lyrics unreadable: {}", e.toString());
            return Optional.empty();
        }
    }

    public void put(String key, Lyrics lyrics) {
        if (!lyrics.isInstrumental() && lyrics.lrc().isBlank()) {
            return;
        }
        write(key, lyrics.isInstrumental() ? INSTRUMENTAL : lyrics.lrc());
    }

    /** The text kept for a key as it was written, or empty. */
    public Optional<String> read(String key) {
        Path file = dir.resolve(fileName(key));
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            // Played again: it is the last to make room.
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
            return Optional.of(text);
        } catch (IOException e) {
            LOGGER.debug("Cached lyrics unreadable: {}", e.toString());
            return Optional.empty();
        }
    }

    public void write(String key, String text) {
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve(fileName(key));
            // Written next to it first, so a crash never leaves half a file behind.
            Path partial = dir.resolve(fileName(key) + ".part");
            Files.writeString(partial, text, StandardCharsets.UTF_8);
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            prune();
        } catch (IOException e) {
            LOGGER.debug("Could not keep lyrics on disk: {}", e.toString());
        }
    }

    private void prune() throws IOException {
        List<Path> files;
        try (Stream<Path> listing = Files.list(dir)) {
            files = listing.filter(path -> path.getFileName().toString().endsWith(".lrc")).toList();
        }
        if (files.size() <= maxEntries) {
            return;
        }
        List<Path> oldestFirst = files.stream().sorted(Comparator.comparing(LyricsCache::lastModified)).toList();
        for (Path old : oldestFirst.subList(0, files.size() - maxEntries)) {
            Files.deleteIfExists(old);
        }
    }

    private static FileTime lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException e) {
            return FileTime.fromMillis(0);
        }
    }

    /** A hash of the song, so titles with any characters make valid file names. */
    static String fileName(String key) {
        return idOf(key) + ".lrc";
    }

    /** The song's ID: SHA-256 of its key, the first 16 bytes in hex; the file name here and the key on the tracker. */
    public static String idOf(String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
