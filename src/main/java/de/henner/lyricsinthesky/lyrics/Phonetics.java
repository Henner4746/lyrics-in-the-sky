package de.henner.lyricsinthesky.lyrics;

import com.ibm.icu.text.Transliterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How a line in a foreign script is read, in Latin letters, shown under it: Pinyin with tone marks for Chinese, Romaji
 * for Japanese kana, the Revised Romanization for Korean. Everything is worked out on this PC, nothing is sent anywhere.
 * Korean is spelled out from its letters ({@link Hangul}); Chinese and Japanese kana use the transliteration rules of
 * ICU, which Minecraft itself ships, so the mod adds no dictionary of its own.
 *
 * <p>Japanese kanji have several readings each that only a large dictionary of words can tell apart, so they stay as
 * they are; a Japanese line gets a reading only when most of it is kana.
 */
public final class Phonetics {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    /** A Japanese line needs this share of kana among its Japanese letters to be worth a line of Romaji. */
    static final double MIN_KANA_SHARE = 0.5;
    /** Songs whose readings are kept in memory at once. */
    private static final int MAX_SONGS = 64;

    /** One song: the reading of each line, as far as it is worked out. */
    private static final class Song {
        final List<String> originals;
        final Map<Integer, String> lines = new ConcurrentHashMap<>();
        final AtomicInteger version = new AtomicInteger();
        volatile boolean started;

        Song(List<String> originals) {
            this.originals = originals;
        }
    }

    private final BooleanSupplier enabled;
    private final Map<String, Song> songs = new ConcurrentHashMap<>();
    /** The rules take a moment to set up and the first song a moment to read: never on the thread that draws. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "LyricsInTheSky-Phonetics");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private volatile String lastLrc;
    private volatile Song lastSong;
    private Transliterator chinese;
    private Transliterator kana;

    public Phonetics(BooleanSupplier enabled) {
        this.enabled = enabled;
    }

    /**
     * The reading of line {@code index}, or {@code null} for a line in none of these scripts or while it is worked out;
     * the first time a song is asked for, its lines are read in the background. Lines are found by their place, so the
     * lyrics may be shown in capitals or with hidden words.
     */
    public String lineFor(Lyrics lyrics, int index) {
        Song song = songFor(lyrics);
        return song == null ? null : song.lines.get(index);
    }

    /** Goes up as the lines of these lyrics are read, so the looks that lay out a whole song do it anew. */
    public int version(Lyrics lyrics) {
        Song song = songFor(lyrics);
        return song == null ? 0 : song.version.get();
    }

    private Song songFor(Lyrics lyrics) {
        if (lyrics == null || lyrics.isEmpty() || lyrics.isInstrumental() || !enabled.getAsBoolean()) {
            return null;
        }
        String lrc = lyrics.lrc();
        Song last = lastSong;
        if (lrc == lastLrc && last != null) {
            return last;
        }
        if (songs.size() > MAX_SONGS) {
            // Read again when they come back; it takes a moment at most.
            songs.clear();
        }
        Song song = songs.computeIfAbsent(lrc, text -> new Song(Lyrics.parseLrc(text).lines().stream()
                .map(Lyrics.Line::text).toList()));
        lastLrc = lrc;
        lastSong = song;
        if (!song.started) {
            song.started = true;
            worker.submit(() -> read(song));
        }
        return song;
    }

    private void read(Song song) {
        Optional<String> language = LanguageGuess.of(song.originals);
        for (int i = 0; i < song.originals.size(); i++) {
            try {
                String reading = reading(song.originals.get(i), language.orElse(""));
                if (reading != null) {
                    song.lines.put(i, reading);
                    song.version.incrementAndGet();
                }
            } catch (RuntimeException | LinkageError e) {
                LOGGER.info("No reading for a line: {}", e.toString());
                return;
            }
        }
    }

    /**
     * How {@code line} is read in Latin letters, or {@code null} when it is in none of these scripts (or a Japanese line
     * mostly in kanji).
     *
     * @param songLanguage the song's language as {@link LanguageGuess} tells it, so a Japanese line of kanji alone is not
     *                     read as Chinese; empty when unknown
     */
    String reading(String line, String songLanguage) {
        int han = 0;
        int kanaCount = 0;
        int hangul = 0;
        for (int i = 0; i < line.length(); ) {
            int codepoint = line.codePointAt(i);
            i += Character.charCount(codepoint);
            switch (Character.UnicodeScript.of(codepoint)) {
                case HAN -> han++;
                case HIRAGANA, KATAKANA -> kanaCount++;
                case HANGUL -> hangul++;
                default -> { }
            }
        }
        String reading;
        if (hangul > 0) {
            reading = Hangul.romanize(line);
        } else if (kanaCount > 0 || han > 0 && "ja".equals(songLanguage)) {
            if (kanaCount < MIN_KANA_SHARE * (kanaCount + han)) {
                return null;
            }
            // The kanji stay, set apart, so the Romaji around them reads as words.
            reading = kana().transliterate(line).replace("~", "").replaceAll("(\\p{IsHan}+)", " $1 ");
        } else if (han > 0) {
            reading = chinese().transliterate(line);
        } else {
            return null;
        }
        String tidy = reading.replaceAll("\\s+", " ").strip();
        return tidy.isEmpty() || tidy.equals(line.strip()) ? null : tidy;
    }

    private synchronized Transliterator chinese() {
        if (chinese == null) {
            chinese = Transliterator.getInstance("Han-Latin");
        }
        return chinese;
    }

    private synchronized Transliterator kana() {
        if (kana == null) {
            // Katakana's long vowel mark becomes a macron; a small vowel after "vu" leaves a tilde, which goes.
            kana = Transliterator.getInstance("Hiragana-Latin; Katakana-Latin");
        }
        return kana;
    }
}
