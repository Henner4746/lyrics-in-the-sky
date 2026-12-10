package de.henner.lyricsinthesky.render;

import de.henner.lyricsinthesky.SkyLyricsConfig;
import de.henner.lyricsinthesky.lyrics.Explicit;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import de.henner.lyricsinthesky.lyrics.Translations;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The smaller, fainter lines under a lyric line, the same in every display: background vocals sung over the line, and
 * its translation when the player switched that on. Every look asks here and draws them its own way, below the line it
 * belongs to; lyrics without any show nothing more.
 */
public final class SubLines {
    /** What a line under a lyric line is. */
    enum Kind { BACKGROUND, TRANSLATION }

    /**
     * One line under a lyric line.
     *
     * @param wordTimes when each word is sung, for background vocals; {@code null} for a line that shows with its lyric
     *                  line as a whole
     */
    record Sub(Kind kind, String text, long[] wordTimes) {
        String[] words() {
            String trimmed = text.trim();
            return trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
        }

        /** When word {@code i} shows: its own time, else with the line. */
        long timeOf(int i, long lineStartMs) {
            return wordTimes != null && i < wordTimes.length && wordTimes[i] >= 0 ? wordTimes[i] : lineStartMs;
        }

        /** How big compared with the lyric line. */
        float scale() {
            return kind == Kind.BACKGROUND ? BACKGROUND_SCALE : SCALE;
        }

        /** How much fainter than the lyric line. */
        float alpha() {
            return kind == Kind.BACKGROUND ? BACKGROUND_ALPHA : ALPHA;
        }
    }

    /** Background vocals: smaller and fainter than the line they are sung over. */
    static final float BACKGROUND_SCALE = 0.7f;
    static final float BACKGROUND_ALPHA = 0.55f;
    /** A translation: small and quiet, to read at a glance without taking over. */
    static final float SCALE = 0.62f;
    static final float ALPHA = 0.7f;

    /** Translations of songs, when the player switched them on; {@code null} until the mod is set up. */
    private static volatile Translations translations;

    private SubLines() {}

    /** Where the translations come from; set once when the mod starts. */
    public static void translateWith(Translations source) {
        translations = source;
    }

    /** What shows under line {@code index}, in order from the top; empty for most lines of most songs. */
    static List<Sub> under(Lyrics lyrics, int index, SkyLyricsConfig config) {
        if (lyrics == null || index < 0 || index >= lyrics.lines().size()) {
            return List.of();
        }
        List<Sub> subs = new ArrayList<>(2);
        Lyrics.Line sungOver = lyrics.background(index);
        if (sungOver != null && !sungOver.text().isBlank()) {
            subs.add(new Sub(Kind.BACKGROUND, sungOver.text(), sungOver.wordStartsMs()));
        }
        Translations source = translations;
        if (config.translate && source != null) {
            String translation = source.lineFor(lyrics, index);
            if (translation != null && !translation.isBlank()) {
                subs.add(new Sub(Kind.TRANSLATION, shown(translation, config), null));
            }
        }
        return subs;
    }

    /** A line added under the lyrics as the lyrics are shown: in capitals, explicit words hidden in streamer mode. */
    static String shown(String text, SkyLyricsConfig config) {
        String shown = config.streamerMode ? Explicit.ANY.hide(text) : text;
        return config.uppercase ? shown.toUpperCase(Locale.ROOT) : shown;
    }

    /**
     * Changes whenever what shows under the lines of these lyrics changes (a translation arrived, it was switched on or
     * off), so the looks that lay out a whole song at once do it anew.
     */
    static int version(Lyrics lyrics, SkyLyricsConfig config) {
        Translations source = translations;
        if (!config.translate || source == null || lyrics == null) {
            return config.translate ? -1 : -2;
        }
        return source.version(lyrics);
    }

    /** The colors of the singer of line {@code index}; the palette itself for lyrics without singers. */
    static Palette voiced(Palette palette, Lyrics lyrics, int index) {
        return lyrics == null ? palette : palette.forVoice(lyrics.voice(index));
    }
}
