package de.henner.lyricsinthesky.lyrics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Line-synced lyrics parsed from LRC text, sorted by start time. */
public final class Lyrics {
    /** One line timestamp such as {@code [01:23.45]}; fraction may have 1-3 digits. */
    private static final Pattern TIME_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    /** Enhanced LRC word timestamp such as {@code <01:23.45>}. */
    private static final Pattern WORD_TAG = Pattern.compile("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?>");
    private static final Pattern OFFSET_TAG = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*]", Pattern.CASE_INSENSITIVE);
    /**
     * Singing pace when a song has too few lines to measure its own: the middle of what LRCLIB lyrics show, from
     * about 50 ms per character (rap) to 130 (ballads).
     */
    static final long DEFAULT_MS_PER_CHAR = 70;

    /**
     * @param wordStartsMs start time per whitespace-separated word of {@code text}, or {@code null} when the
     *                     source only has line timing; entries without their own tag are -1
     */
    public record Line(long startMs, String text, long[] wordStartsMs) {
        public String[] words() {
            String trimmed = text.trim();
            return trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
        }
    }

    private final List<Line> lines;
    private final boolean instrumental;
    /** How fast this song is sung, for spreading words over a line that has no word timing. */
    private final long msPerChar;
    /** The LRC text these lyrics were parsed from, empty for an instrumental. */
    private final String lrc;
    /** Times spread over the song from plain text, so only roughly where the lines are sung. */
    private final boolean estimated;
    /** First line of LRC whose times were estimated rather than timed by anyone. */
    static final String ESTIMATED_MARK = "[re:estimated]";
    /** A background vocal may start this much before the line it is sung over, as the timers set it. */
    private static final long BACKGROUND_LEAD_MS = 250;
    /** Per line: its singer (1, 2, …) when the lyrics name at least two, else 0. */
    private final int[] voices;
    /** How many singers take turns, 0 when the lyrics do not tell or only one sings. */
    private final int singers;
    /** Per line: the background vocals sung over it, or {@code null}. */
    private final Line[] background;

    private Lyrics(List<Line> lines, boolean instrumental, String lrc) {
        this(List.copyOf(lines), instrumental, lrc, new int[lines.size()], 0, new Line[lines.size()]);
    }

    private Lyrics(List<Line> lines, boolean instrumental, String lrc, int[] voices, int singers, Line[] background) {
        this.lines = lines;
        this.instrumental = instrumental;
        this.msPerChar = measurePace(lines);
        this.lrc = lrc;
        this.estimated = lrc.startsWith(ESTIMATED_MARK);
        this.voices = voices;
        this.singers = singers;
        this.background = background;
    }

    /** Lyrics whose lines have singers taking turns ({@code turns}) and background vocals ({@code sungOver}). */
    private static Lyrics withVoices(List<Line> lines, String lrc, List<Voices.Turn> turns, List<Line> sungOver) {
        List<Line> kept = List.copyOf(lines);
        int singers = (int) turns.stream().mapToInt(Voices.Turn::voice).filter(voice -> voice > 0).distinct().count();
        int[] voices = new int[kept.size()];
        if (singers >= 2) {
            for (int i = 0; i < kept.size(); i++) {
                long start = kept.get(i).startMs() + BACKGROUND_LEAD_MS;
                for (Voices.Turn turn : turns) {
                    if (turn.startMs() <= start) {
                        voices[i] = turn.voice();
                    }
                }
            }
        }
        Lyrics lyrics = new Lyrics(kept, false, lrc, voices, singers >= 2 ? singers : 0, new Line[kept.size()]);
        for (Line sung : sungOver) {
            int index = Math.max(0, lyrics.indexAt(sung.startMs() + BACKGROUND_LEAD_MS));
            if (index < lyrics.background.length) {
                Line before = lyrics.background[index];
                lyrics.background[index] = before == null ? sung : joined(before, sung);
            }
        }
        return lyrics;
    }

    /** Two background vocals over one line, as one. */
    private static Line joined(Line first, Line second) {
        long[] times = new long[first.words().length + second.words().length];
        for (int i = 0; i < times.length; i++) {
            long[] from = i < first.words().length ? first.wordStartsMs() : second.wordStartsMs();
            int at = i < first.words().length ? i : i - first.words().length;
            times[i] = from != null && at < from.length ? from[at] : -1;
        }
        return new Line(first.startMs(), first.text() + " " + second.text(), times);
    }

    /**
     * Plain lyrics without any times, spread over the sung part of the song in proportion to the length of each line.
     * Better than nothing when no one has timed the song, but only roughly where the lines are sung. Section labels
     * such as "[Chorus]" are left out.
     */
    public static Lyrics estimated(String plain, long durationMs) {
        return estimated(plain, durationMs, "");
    }

    /**
     * Like {@link #estimated(String, long)}, with a second line {@code marks} kept in the LRC, such as the source the
     * text came from.
     */
    static Lyrics estimated(String plain, long durationMs, String marks) {
        List<String> text = plain.lines().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.matches("[\\[(].*[\\])]"))
                .toList();
        if (text.isEmpty() || durationMs <= 0) {
            return parseLrc("");
        }
        // Most songs start and end without singing; a short song gets less of that.
        long margin = Math.max(4_000, durationMs * 6 / 100);
        long start = Math.min(margin, durationMs / 4);
        long end = Math.max(start + text.size() * 1_000L, durationMs - margin);
        long total = text.stream().mapToLong(line -> line.length() + 12).sum();
        StringBuilder lrc = new StringBuilder(ESTIMATED_MARK).append('\n');
        if (!marks.isEmpty()) {
            lrc.append(marks).append('\n');
        }
        long weight = 0;
        for (String line : text) {
            lrc.append('[').append(WordTimeTransfer.stamp(start + (end - start) * weight / total)).append(']')
                    .append(line).append('\n');
            weight += line.length() + 12;
        }
        return parseLrc(lrc.toString());
    }

    public boolean isEstimated() {
        return estimated;
    }

    /**
     * The same lyrics with each line's text passed through {@code text}, which must keep the words where they are
     * (streamer mode hides words as stars of the same length); times, pace and the LRC they came from stay.
     */
    public Lyrics mapText(UnaryOperator<String> text) {
        List<Line> mapped = new ArrayList<>(lines.size());
        for (Line line : lines) {
            mapped.add(new Line(line.startMs(), text.apply(line.text()), line.wordStartsMs()));
        }
        Line[] sungOver = new Line[background.length];
        for (int i = 0; i < background.length; i++) {
            Line sung = background[i];
            sungOver[i] = sung == null ? null : new Line(sung.startMs(), text.apply(sung.text()), sung.wordStartsMs());
        }
        // The singers stay with their lines: the arrays are never changed after the lyrics are made.
        return new Lyrics(List.copyOf(mapped), instrumental, lrc, voices, singers, sungOver);
    }

    /**
     * Milliseconds per character of this song's singing. A line sung right before the next one shows the pace in
     * its gap; the gaps after other lines also hold breaks, so the pace is a low quantile of all gaps.
     */
    static long measurePace(List<Line> lines) {
        List<Double> perChar = new ArrayList<>();
        for (int i = 0; i + 1 < lines.size(); i++) {
            int chars = lines.get(i).text().length();
            long gap = lines.get(i + 1).startMs() - lines.get(i).startMs();
            if (chars >= 8 && gap > 0) {
                perChar.add(gap / (double) chars);
            }
        }
        if (perChar.size() < 4) {
            return DEFAULT_MS_PER_CHAR;
        }
        Collections.sort(perChar);
        double pace = perChar.get(perChar.size() / 4);
        return Math.round(Math.max(40, Math.min(140, pace)));
    }

    public static Lyrics instrumental() {
        return new Lyrics(List.of(), true, "");
    }

    public static Lyrics parseLrc(String lrc) {
        List<Line> lines = new ArrayList<>();
        List<Line> sungOver = new ArrayList<>();
        List<Voices.Turn> turns = new ArrayList<>();
        long offsetMs = 0;
        for (String raw : lrc.split("\\R")) {
            Matcher offset = OFFSET_TAG.matcher(raw);
            if (offset.find()) {
                offsetMs = Long.parseLong(offset.group(1));
                continue;
            }
            // Who sings and the background vocals, in lines the parser of older versions skips.
            if (raw.startsWith(Voices.VOICE_PREFIX)) {
                Voices.Turn turn = Voices.turnOf(raw);
                if (turn != null) {
                    turns.add(turn);
                }
                continue;
            }
            List<Line> into = lines;
            if (raw.startsWith(Voices.BACKGROUND_PREFIX)) {
                raw = raw.substring(Voices.BACKGROUND_PREFIX.length());
                into = sungOver;
            }
            // A line may carry several timestamps when the same text repeats.
            Matcher tag = TIME_TAG.matcher(raw);
            List<Long> starts = new ArrayList<>();
            int textStart = 0;
            while (tag.find() && tag.start() == textStart) {
                starts.add(toMillis(tag));
                textStart = tag.end();
            }
            if (starts.isEmpty()) {
                continue;
            }
            String body = raw.substring(textStart);
            String text = WORD_TAG.matcher(body).replaceAll("").trim().replaceAll("\\s+", " ");
            long[] wordStarts = wordStarts(body, text);
            for (long start : starts) {
                into.add(new Line(start, text, wordStarts));
            }
        }
        // LRC offset: positive values make lyrics appear earlier.
        long shift = offsetMs;
        List<Voices.Turn> movedTurns = turns.stream()
                .map(turn -> new Voices.Turn(Math.max(0, turn.startMs() - shift), turn.voice()))
                .sorted((a, b) -> Long.compare(a.startMs(), b.startMs())).toList();
        return withVoices(shifted(lines, offsetMs), lrc, movedTurns, shifted(sungOver, offsetMs));
    }

    /** The lines moved earlier by an LRC offset, in time order. */
    private static List<Line> shifted(List<Line> lines, long offsetMs) {
        List<Line> shifted = new ArrayList<>(lines.size());
        for (Line line : lines) {
            long[] words = line.wordStartsMs();
            if (words != null && offsetMs != 0) {
                words = Arrays.stream(words).map(time -> time < 0 ? time : Math.max(0, time - offsetMs)).toArray();
            }
            shifted.add(new Line(Math.max(0, line.startMs() - offsetMs), line.text(), words));
        }
        shifted.sort((a, b) -> Long.compare(a.startMs(), b.startMs()));
        return shifted;
    }

    /** The LRC text these lyrics were parsed from, empty for an instrumental. */
    public String lrc() {
        return lrc;
    }

    /** Word times from enhanced LRC tags, or {@code null} when the line has none. */
    private static long[] wordStarts(String body, String text) {
        Matcher tag = WORD_TAG.matcher(body);
        if (!tag.find()) {
            return null;
        }
        String[] words = text.isEmpty() ? new String[0] : text.split(" ");
        long[] starts = new long[words.length];
        Arrays.fill(starts, -1);
        // Walk the raw body: the last tag before a word's first character is that word's start.
        int wordIndex = 0;
        long pending = -1;
        boolean inWord = false;
        int position = 0;
        while (position < body.length() && wordIndex < words.length) {
            if (tag.find(position) && tag.start() == position) {
                pending = toMillis(tag);
                position = tag.end();
                continue;
            }
            if (Character.isWhitespace(body.charAt(position))) {
                if (inWord) {
                    wordIndex++;
                    inWord = false;
                }
            } else if (!inWord) {
                inWord = true;
                if (pending >= 0) {
                    starts[wordIndex] = pending;
                    pending = -1;
                }
            }
            position++;
        }
        return starts;
    }

    private static long toMillis(Matcher tag) {
        long minutes = Long.parseLong(tag.group(1));
        long seconds = Long.parseLong(tag.group(2));
        String fraction = tag.group(3);
        long millis = 0;
        if (fraction != null) {
            // "5" means 500 ms, "45" means 450 ms, "456" means 456 ms.
            millis = Long.parseLong((fraction + "00").substring(0, 3));
        }
        return (minutes * 60 + seconds) * 1000 + millis;
    }

    long msPerChar() {
        return msPerChar;
    }

    /** Whether any line has its own word timestamps (enhanced LRC), so words are exact rather than estimated. */
    public boolean hasWordTiming() {
        return lines.stream().anyMatch(line -> line.wordStartsMs() != null);
    }

    public boolean isInstrumental() {
        return instrumental;
    }

    /**
     * Who sings line {@code index}: 1, 2, … when the lyrics name at least two singers taking turns (a duet), 0 for a
     * line sung together and for all lines of lyrics that do not tell.
     */
    public int voice(int index) {
        return index >= 0 && index < voices.length ? voices[index] : 0;
    }

    /** How many singers take turns; 0 when the lyrics do not tell or only one sings. */
    public int singers() {
        return singers;
    }

    /** The background vocals sung over line {@code index}, with their word times, or {@code null}. */
    public Line background(int index) {
        return index >= 0 && index < background.length ? background[index] : null;
    }

    /** Whether any line has background vocals. */
    public boolean hasBackground() {
        for (Line sung : background) {
            if (sung != null) {
                return true;
            }
        }
        return false;
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    public List<Line> lines() {
        return lines;
    }

    /** Index of the line playing at {@code positionMs}, or -1 before the first line. */
    public int indexAt(long positionMs) {
        int low = 0;
        int high = lines.size() - 1;
        int found = -1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (lines.get(mid).startMs() <= positionMs) {
                found = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return found;
    }

    /**
     * When the line stops being shown. LRC has no end times, so this is the next line's start, capped so a
     * line does not hang in the sky through a long instrumental break.
     */
    public long endOf(int index, long durationMs) {
        Line line = lines.get(index);
        long cap = line.startMs() + Math.max(5_000, line.text().length() * 140L + 2_500);
        long next = index + 1 < lines.size() ? lines.get(index + 1).startMs() : Math.max(line.startMs() + 4_000, durationMs);
        return Math.min(next, cap);
    }

    /**
     * Start time of every word: exact for enhanced LRC, otherwise spread over the sung part of the line
     * in proportion to word length, at the pace this song is sung.
     */
    public long[] wordTimes(int index, long durationMs) {
        Line line = lines.get(index);
        String[] words = line.words();
        long[] times = new long[words.length];
        if (words.length == 0) {
            return times;
        }
        long end = endOf(index, durationMs);
        // A line is sung at the song's pace; a break before the next line does not stretch it.
        long sung = Math.min((long) ((end - line.startMs()) * 0.92), Math.max(400, line.text().length() * msPerChar));
        int totalWeight = 0;
        for (String word : words) {
            totalWeight += word.length() + 1;
        }
        int weight = 0;
        for (int i = 0; i < words.length; i++) {
            times[i] = line.startMs() + sung * weight / totalWeight;
            weight += words[i].length() + 1;
        }
        long[] exact = line.wordStartsMs();
        if (exact != null) {
            for (int i = 0; i < Math.min(exact.length, times.length); i++) {
                if (exact[i] >= 0) {
                    times[i] = exact[i];
                }
            }
        }
        return times;
    }
}
