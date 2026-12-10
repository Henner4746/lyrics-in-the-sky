package de.henner.lyricsinthesky.lyrics;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Who sings when in lyrics timed with their singers, as the AMLL TTML database and Apple Music's TTML have them: each
 * line names its singer ({@code ttm:agent}), and background vocals sung over a line are spans of their own
 * ({@code ttm:role="x-bg"}). Lyrics without that information have {@link #NONE}.
 *
 * <p>Kept in the LRC on disk as lines the LRC parser of older versions skips, so a downgrade still reads the lyrics:
 * {@code [re:voice 00:15.800 2]} – from 0:15.8 on the second singer sings, 0 for lines sung together – and
 * {@code [re:bg][00:15.000]<00:15.000>(oh) <00:15.400>yeah} for background vocals with their word times.
 *
 * @param turns      from when on which singer sings, in time order: voice 1, 2, … in the order the song names its
 *                   singers, 0 for lines sung together or by nobody named
 * @param background background vocals, each with its word times
 */
public record Voices(List<Turn> turns, List<TimedWords.Line> background) {
    public static final Voices NONE = new Voices(List.of(), List.of());
    static final String VOICE_PREFIX = "[re:voice ";
    static final String BACKGROUND_PREFIX = "[re:bg]";
    private static final Pattern VOICE = Pattern.compile("\\[re:voice (\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))? (\\d{1,2})]");

    /** From {@code startMs} on, {@code voice} sings: 1, 2, … or 0 for together. */
    public record Turn(long startMs, int voice) {}

    public Voices {
        turns = List.copyOf(turns);
        background = List.copyOf(background);
    }

    public boolean isEmpty() {
        return turns.isEmpty() && background.isEmpty();
    }

    /** How many singers the lines name, not counting lines sung together. */
    public int singers() {
        return (int) turns.stream().mapToInt(Turn::voice).filter(voice -> voice > 0).distinct().count();
    }

    /** The same with every time moved by {@code shiftMs}, as word times taken from a service are. */
    Voices shifted(long shiftMs) {
        if (shiftMs == 0 || isEmpty()) {
            return this;
        }
        List<Turn> moved = turns.stream().map(turn -> new Turn(turn.startMs() + shiftMs, turn.voice())).toList();
        List<TimedWords.Line> lines = background.stream().map(line -> new TimedWords.Line(line.startMs() + shiftMs,
                line.words().stream().map(word -> new TimedWords.Word(word.startMs() + shiftMs, word.text())).toList()))
                .toList();
        return new Voices(moved, lines);
    }

    /** Only what starts before {@code untilMs}, for word times that stop where another cut of the song goes on. */
    Voices before(long untilMs) {
        return new Voices(turns.stream().filter(turn -> turn.startMs() < untilMs).toList(),
                background.stream().filter(line -> line.startMs() < untilMs).toList());
    }

    /** The lines kept in the LRC, each ending with a line break; empty without voices. */
    String lrc() {
        StringBuilder lrc = new StringBuilder();
        int last = -1;
        for (Turn turn : turns) {
            if (turn.voice() != last) {
                lrc.append(VOICE_PREFIX).append(WordTimeTransfer.stamp(turn.startMs())).append(' ').append(turn.voice())
                        .append("]\n");
                last = turn.voice();
            }
        }
        for (TimedWords.Line line : background) {
            lrc.append(BACKGROUND_PREFIX).append('[').append(WordTimeTransfer.stamp(line.startMs())).append(']');
            for (int w = 0; w < line.words().size(); w++) {
                TimedWords.Word word = line.words().get(w);
                lrc.append(w > 0 ? " " : "").append('<').append(WordTimeTransfer.stamp(word.startMs())).append('>')
                        .append(word.text());
            }
            lrc.append('\n');
        }
        return lrc.toString();
    }

    /** The voice turn in one line of LRC, or {@code null} when it is none. */
    static Turn turnOf(String raw) {
        Matcher matcher = VOICE.matcher(raw.strip());
        if (!matcher.matches()) {
            return null;
        }
        long minutes = Long.parseLong(matcher.group(1));
        long seconds = Long.parseLong(matcher.group(2));
        String fraction = matcher.group(3);
        long millis = fraction == null ? 0 : Long.parseLong((fraction + "00").substring(0, 3));
        return new Turn((minutes * 60 + seconds) * 1000 + millis, Integer.parseInt(matcher.group(4)));
    }

    /** Every line of {@code lrc} that holds voices, to carry them over when the LRC is written anew. */
    static String linesOf(String lrc) {
        StringBuilder kept = new StringBuilder();
        for (String raw : lrc.split("\\R")) {
            if (raw.startsWith(VOICE_PREFIX) || raw.startsWith(BACKGROUND_PREFIX)) {
                kept.append(raw).append('\n');
            }
        }
        return kept.toString();
    }

    /** Builder for the TTML reader: one call per paragraph, in order. */
    static final class Collector {
        private final List<Turn> turns = new ArrayList<>();
        private final List<TimedWords.Line> background = new ArrayList<>();

        void line(long startMs, int voice) {
            turns.add(new Turn(startMs, voice));
        }

        void background(TimedWords.Line line) {
            background.add(line);
        }

        /** {@link #NONE} unless at least two singers take turns or there are background vocals. */
        Voices build() {
            Voices voices = new Voices(turns, background);
            if (voices.singers() < 2) {
                voices = new Voices(List.of(), background);
            }
            return voices.isEmpty() ? NONE : voices;
        }
    }
}
