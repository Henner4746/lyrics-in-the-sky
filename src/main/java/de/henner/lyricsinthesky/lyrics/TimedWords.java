package de.henner.lyricsinthesky.lyrics;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * Lyrics with a start time for every sung word, as one of the word time services timed them. They are only shown after
 * {@link WordTimeTransfer} checked that they were timed for the same recording as the LRCLIB lyrics.
 *
 * @param source   where the words come from, e.g. "Apple" or "NetEase"
 * @param otherCut timed for a shorter or longer cut of the song than the one playing (a radio edit, an earlier fade),
 *                 so only taken where it lines up with LRCLIB from start to end of what it covers
 * @param voices   who sings which line and the background vocals, where the source tells ({@link Voices#NONE} if not)
 */
public record TimedWords(String source, List<Line> lines, boolean otherCut, Voices voices) {
    /** Credit lines some services put before the lyrics, e.g. "作词 : …" or "Composed by: …". */
    private static final Pattern CREDIT = Pattern.compile(
            "^\\s*(作词|作曲|编曲|制作|监制|混音|录音|母带|和声|吉他|贝斯|鼓|词|曲|lyrics|lyricist|composer|composed|written|"
                    + "producer|produced|arranger|arranged|mixed|mastered)( by)?\\s*[:：]", Pattern.CASE_INSENSITIVE);

    public TimedWords(String source, List<Line> lines) {
        this(source, lines, false, Voices.NONE);
    }

    public TimedWords(String source, List<Line> lines, boolean otherCut) {
        this(source, lines, otherCut, Voices.NONE);
    }

    /**
     * Word-timed lyrics from enhanced LRC ({@code [mm:ss.xx]<mm:ss.xx>word <mm:ss.xx>word}); lines without word times are
     * left out. Voice marks like {@code {agent:v1}} or {@code {bg}} some services add are dropped.
     */
    static TimedWords fromLrc(String source, String lrc) {
        Lyrics parsed = Lyrics.parseLrc(lrc.replaceAll("\\{[^}]*}", ""));
        List<Line> lines = new ArrayList<>();
        for (Lyrics.Line line : parsed.lines()) {
            long[] starts = line.wordStartsMs();
            if (starts == null || line.text().isBlank()) {
                continue;
            }
            String[] texts = line.text().split(" ");
            List<Word> words = new ArrayList<>(texts.length);
            long last = line.startMs();
            for (int i = 0; i < texts.length; i++) {
                last = i < starts.length && starts[i] >= 0 ? starts[i] : last;
                words.add(new Word(last, texts[i]));
            }
            lines.add(new Line(words.get(0).startMs(), words));
        }
        return new TimedWords(source, lines);
    }

    /** The same words, marked as timed for another cut of the song. */
    TimedWords asOtherCut() {
        return new TimedWords(source, lines, true, voices);
    }

    /** A sung word and when it starts, in ms of the song as the service timed it. */
    public record Word(long startMs, String text) {}

    public record Line(long startMs, List<Word> words) {
        public String text() {
            StringJoiner text = new StringJoiner(" ");
            words.forEach(word -> text.add(word.text()));
            return text.toString();
        }
    }

    /**
     * Without a line naming the song ("Lanterns - The Band", "The Band - Lanterns (Single Version)") among the first
     * two, which Kugou and QQ Music put before the lyrics although nobody sings it.
     */
    TimedWords withoutTitleLine(String title) {
        List<String> titleWords = WordTimeTransfer.tokens(SearchHit.coreTitle(title));
        List<Line> kept = new ArrayList<>(lines);
        for (int i = Math.min(2, kept.size()) - 1; i >= 0; i--) {
            for (String part : kept.get(i).text().split(" - ")) {
                if (!titleWords.isEmpty() && part.length() < kept.get(i).text().length()
                        && WordTimeTransfer.tokens(SearchHit.coreTitle(part)).equals(titleWords)) {
                    kept.remove(i);
                    break;
                }
            }
        }
        return kept.size() == lines.size() ? this : new TimedWords(source, kept, otherCut, voices);
    }

    /**
     * Syllables joined into words, as the services time syllables: a syllable ending in a space ends its word, one
     * starting with a space begins a new one. A word starts with its first syllable.
     */
    static List<Word> joinSyllables(List<Word> syllables) {
        List<Word> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        long start = -1;
        for (Word syllable : syllables) {
            String text = syllable.text();
            if (!text.isEmpty() && Character.isWhitespace(text.charAt(0))) {
                add(words, start, current);
                start = -1;
            }
            if (start < 0) {
                start = syllable.startMs();
            }
            current.append(text);
            if (!text.isEmpty() && Character.isWhitespace(text.charAt(text.length() - 1))) {
                add(words, start, current);
                start = -1;
            }
        }
        add(words, start, current);
        return words;
    }

    /** The line of joined syllables, or {@code null} when it has no words or is a credit line. */
    static Line line(List<Word> syllables) {
        List<Word> words = joinSyllables(syllables);
        if (words.isEmpty()) {
            return null;
        }
        Line line = new Line(words.get(0).startMs(), words);
        return isCredit(line.text()) ? null : line;
    }

    /** Whether a line names who wrote or produced the song ("作词 : …", "Composed by: …") instead of being sung. */
    static boolean isCredit(String text) {
        return CREDIT.matcher(text).find();
    }

    private static void add(List<Word> words, long start, StringBuilder text) {
        // Full-width forms such as "＇" (NetEase) become plain ones the game's fonts have.
        String word = Normalizer.normalize(text.toString(), Normalizer.Form.NFKC).trim();
        text.setLength(0);
        if (start >= 0 && !word.isEmpty()) {
            // A syllable may hold several words ("The boy "), which then share its time.
            for (String part : word.split("\\s+")) {
                words.add(new Word(start, part));
            }
        }
    }
}
