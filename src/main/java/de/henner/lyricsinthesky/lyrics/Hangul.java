package de.henner.lyricsinthesky.lyrics;

/**
 * Korean in Latin letters by the Revised Romanization of Korean, worked out from the letters themselves: every Hangul
 * syllable is made of an initial consonant, a vowel and an optional final one, so three small tables are all it takes.
 * A final consonant before a syllable starting with a vowel is spoken with it ({@code 먹어} "meogeo") and two ㄹ make
 * "ll" ({@code 몰라} "molla"); the other sound changes of spoken Korean are left out, as for readers of the script.
 */
public final class Hangul {
    private static final int FIRST = 0xAC00;
    private static final int LAST = 0xD7A3;
    private static final String[] INITIALS = {"g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj",
            "ch", "k", "t", "p", "h"};
    private static final String[] VOWELS = {"a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo",
            "u", "wo", "we", "wi", "yu", "eu", "ui", "i"};
    /** Finals as they sound at the end of a syllable. */
    private static final String[] FINALS = {"", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l", "l", "l", "p", "l",
            "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t"};
    /**
     * Before a vowel: what of the final stays and what is spoken with the next syllable. ㅇ stays, ㅎ goes silent, and
     * of two consonants the second moves on.
     */
    private static final String[][] BEFORE_VOWEL = {{"", ""}, {"", "g"}, {"", "kk"}, {"k", "s"}, {"", "n"}, {"n", "j"},
            {"n", ""}, {"", "d"}, {"", "r"}, {"l", "g"}, {"l", "m"}, {"l", "b"}, {"l", "s"}, {"l", "t"}, {"l", "p"},
            {"l", ""}, {"", "m"}, {"", "b"}, {"p", "s"}, {"", "s"}, {"", "ss"}, {"ng", ""}, {"", "j"}, {"", "ch"},
            {"", "k"}, {"", "t"}, {"", "p"}, {"", ""}};
    private static final int SILENT = 11;
    private static final int RIEUL_INITIAL = 5;
    private static final int RIEUL_FINAL = 8;

    private Hangul() {}

    public static boolean isSyllable(int codepoint) {
        return codepoint >= FIRST && codepoint <= LAST;
    }

    /** {@code text} with every Hangul syllable in Latin letters; everything else stays as it is. */
    public static String romanize(String text) {
        StringBuilder out = new StringBuilder(text.length() * 3);
        int[] codepoints = text.codePoints().toArray();
        // How the next syllable starts when this one hands it a sound; null to start as written.
        String handed = null;
        for (int i = 0; i < codepoints.length; i++) {
            int codepoint = codepoints[i];
            if (!isSyllable(codepoint)) {
                out.appendCodePoint(codepoint);
                handed = null;
                continue;
            }
            int index = codepoint - FIRST;
            int initial = index / 588;
            int last = index % 28;
            out.append(handed != null ? handed : INITIALS[initial]).append(VOWELS[index % 588 / 28]);
            handed = null;
            int next = i + 1 < codepoints.length && isSyllable(codepoints[i + 1]) ? (codepoints[i + 1] - FIRST) / 588 : -1;
            if (last == 0) {
                continue;
            }
            if (next == SILENT) {
                out.append(BEFORE_VOWEL[last][0]);
                handed = BEFORE_VOWEL[last][1];
            } else if (last == RIEUL_FINAL && next == RIEUL_INITIAL) {
                out.append('l');
                handed = "l";
            } else {
                out.append(FINALS[last]);
            }
        }
        return out.toString();
    }
}
