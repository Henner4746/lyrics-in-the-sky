package de.henner.lyricsinthesky.render;

import de.henner.lyricsinthesky.SkyLyricsConfig;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import java.util.ArrayList;
import java.util.List;

/**
 * The smaller, fainter lines under a lyric line, the same in every display: background vocals sung over the line. Every
 * look asks here and draws them its own way, below the line it belongs to; lyrics without any show nothing more.
 */
final class SubLines {
    /** What a line under a lyric line is. */
    enum Kind { BACKGROUND }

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
            return BACKGROUND_SCALE;
        }

        /** How much fainter than the lyric line. */
        float alpha() {
            return BACKGROUND_ALPHA;
        }
    }

    /** Background vocals: smaller and fainter than the line they are sung over. */
    static final float BACKGROUND_SCALE = 0.7f;
    static final float BACKGROUND_ALPHA = 0.55f;

    private SubLines() {}

    /** What shows under line {@code index}, in order from the top; empty for most lines of most songs. */
    static List<Sub> under(Lyrics lyrics, int index, SkyLyricsConfig config) {
        if (lyrics == null || index < 0 || index >= lyrics.lines().size()) {
            return List.of();
        }
        List<Sub> subs = new ArrayList<>(1);
        Lyrics.Line sungOver = lyrics.background(index);
        if (sungOver != null && !sungOver.text().isBlank()) {
            subs.add(new Sub(Kind.BACKGROUND, sungOver.text(), sungOver.wordStartsMs()));
        }
        return subs;
    }

    /** The colors of the singer of line {@code index}; the palette itself for lyrics without singers. */
    static Palette voiced(Palette palette, Lyrics lyrics, int index) {
        return lyrics == null ? palette : palette.forVoice(lyrics.voice(index));
    }
}
