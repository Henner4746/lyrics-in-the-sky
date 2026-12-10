package de.henner.lyricsinthesky.lyrics;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the stand-in sources the player left on, one after the other in their order, until one has the song: only one
 * request at a time, never all at once, and a source that failed rests for five minutes like the word time services.
 *
 * <p>What they hand out is checked before it is shown. Lines naming who wrote the song and a first line naming the song
 * are left out; lyrics that are only a placeholder ("pure music, please enjoy"), have too few lines, lines that are not
 * really timed (all at one moment) or lines after the end of the song are not taken at all.
 */
public final class StandInFinder {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    /** First line of LRC whose lines came from a stand-in source, followed by its key. */
    static final String LINES_PREFIX = "[re:lines ";
    /** Second line (after the estimated mark) of a text without times from a stand-in source. */
    static final String TEXT_PREFIX = "[re:text ";
    static final long REST_MS = WordTimeFinder.REST_MS;
    /** Fewer lines than this are a placeholder or a fragment, not a song's lyrics. */
    static final int MIN_LINES = 5;
    /** The last line may start this long after the song's reported end; later ones belong to a longer version. */
    static final long PAST_END_MS = 3_000;
    /** Lyrics whose lines mostly share their times were never timed, only put in a list. */
    static final double MIN_DISTINCT_SHARE = 0.8;
    /** Lines services put where a song has no lyrics: Chinese "pure music, please enjoy", "no lyrics yet" and the like. */
    private static final Pattern PLACEHOLDER = Pattern.compile("^\\W*(此歌曲为没有填词的纯音乐.*|纯音乐.*|純音樂.*|暂无歌词.*|"
            + "暫無歌詞.*|instrumental\\W*|no lyrics.*|lyrics not available.*|we do not have the lyrics.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ENTITY = Pattern.compile("&(#\\d{1,6}|#x[0-9a-fA-F]{1,6}|amp|apos|quot|lt|gt|nbsp);");

    /**
     * @param lrc    what to show, marked with the source
     * @param source the key of the source it came from
     */
    public record Found(String lrc, String source) {}

    /** @param complete false when a source could not be asked, so "nothing found" must not be kept */
    public record Outcome(Optional<Found> found, boolean complete) {}

    private final List<StandInSource> sources;
    private final Map<String, Long> restingUntil = new ConcurrentHashMap<>();

    /** @param sources in the order they are asked */
    public StandInFinder(List<StandInSource> sources) {
        this.sources = List.copyOf(sources);
    }

    public List<StandInSource> sources() {
        return sources;
    }

    /** The first answer of the sources in {@code enabled} (their keys) that has the song. */
    public Outcome find(NowPlaying track, Set<String> enabled) throws InterruptedException {
        boolean complete = true;
        for (StandInSource source : sources) {
            if (!enabled.contains(source.key())) {
                continue;
            }
            Long rest = restingUntil.get(source.key());
            if (rest != null && rest > System.currentTimeMillis()) {
                complete = false;
                continue;
            }
            try {
                Optional<String> lrc = source.find(track);
                if (lrc.isPresent()) {
                    return new Outcome(Optional.of(new Found(lrc.get(), source.key())), true);
                }
                LOGGER.info("{} has nothing for '{}' by '{}'", source.name(), track.title(), track.artist());
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                // Down, changed or refusing: the next one is still asked, this one rests.
                restingUntil.put(source.key(), System.currentTimeMillis() + REST_MS);
                LOGGER.info("{} for '{}' failed, resting it for 5 minutes: {}", source.name(), track.title(), e.toString());
                complete = false;
            }
        }
        return new Outcome(Optional.empty(), complete);
    }

    static String linesMark(String key) {
        return LINES_PREFIX + key + "]";
    }

    static String textMark(String key) {
        return TEXT_PREFIX + key + "]";
    }

    /** The stand-in source (its key) named in kept lyrics, or empty when they hold none. */
    public static Optional<String> sourceOf(String lrc) {
        for (String line : lrc.lines().limit(3).toList()) {
            for (String prefix : List.of(LINES_PREFIX, TEXT_PREFIX)) {
                if (line.startsWith(prefix) && line.endsWith("]") && line.length() > prefix.length() + 1) {
                    return Optional.of(line.substring(prefix.length(), line.length() - 1));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Line-timed lyrics a source handed out, tidied and marked with its key; empty when they are no song's lyrics with
     * times, or not this song's length.
     */
    static Optional<String> lines(String key, String lrc, NowPlaying track) {
        List<Lyrics.Line> lines = new ArrayList<>();
        for (Lyrics.Line line : Lyrics.parseLrc(unescape(lrc)).lines()) {
            String text = tidy(line.text());
            if (text.isEmpty() || TimedWords.isCredit(text)) {
                continue;
            }
            if (PLACEHOLDER.matcher(text).matches()) {
                return Optional.empty();
            }
            lines.add(new Lyrics.Line(line.startMs(), text, null));
        }
        dropTitleLine(lines, track.title());
        if (lines.size() < MIN_LINES) {
            return Optional.empty();
        }
        long distinct = lines.stream().mapToLong(Lyrics.Line::startMs).distinct().count();
        if (distinct < MIN_LINES || distinct < lines.size() * MIN_DISTINCT_SHARE) {
            return Optional.empty();
        }
        if (track.durationMs() > 0 && lines.get(lines.size() - 1).startMs() > track.durationMs() + PAST_END_MS) {
            return Optional.empty();
        }
        StringBuilder out = new StringBuilder(linesMark(key)).append('\n');
        for (Lyrics.Line line : lines) {
            out.append('[').append(WordTimeTransfer.stamp(line.startMs())).append(']').append(line.text()).append('\n');
        }
        return Optional.of(out.toString());
    }

    /**
     * A song's text without times, spread over the song as {@link Lyrics#estimated} does and marked with the source's
     * key; empty when it is a placeholder or too short to be a song's lyrics.
     */
    static Optional<String> text(String key, String plain, NowPlaying track) {
        List<String> lines = unescape(plain).lines().map(StandInFinder::tidy).filter(line -> !line.isEmpty()).toList();
        if (lines.size() < MIN_LINES || lines.stream().anyMatch(line -> PLACEHOLDER.matcher(line).matches())) {
            return Optional.empty();
        }
        Lyrics spread = Lyrics.estimated(String.join("\n", lines), track.durationMs(), textMark(key));
        return spread.isEmpty() ? Optional.empty() : Optional.of(spread.lrc());
    }

    /** Full-width forms and odd spaces (lyrics sites use thin and four-per-em spaces) made plain, one space between words. */
    private static String tidy(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\s+", " ").strip();
    }

    /**
     * Without a line naming the song ("Lanterns (Explicit) - The Band") among the first two, which QQ Music and NetEase
     * put before the lyrics although nobody sings it.
     */
    private static void dropTitleLine(List<Lyrics.Line> lines, String title) {
        List<String> titleWords = WordTimeTransfer.tokens(SearchHit.coreTitle(title));
        for (int i = Math.min(2, lines.size()) - 1; i >= 0; i--) {
            String text = lines.get(i).text();
            for (String part : text.split(" - ")) {
                if (!titleWords.isEmpty() && part.length() < text.length()
                        && WordTimeTransfer.tokens(SearchHit.coreTitle(part)).equals(titleWords)) {
                    lines.remove(i);
                    break;
                }
            }
        }
    }

    /** HTML entities some lyrics come with ("&apos;", "&#39;"), as the characters they stand for. */
    static String unescape(String text) {
        if (text.indexOf('&') < 0) {
            return text;
        }
        Matcher entity = ENTITY.matcher(text);
        StringBuilder out = new StringBuilder();
        while (entity.find()) {
            String name = entity.group(1);
            String replacement = switch (name) {
                case "amp" -> "&";
                case "apos" -> "'";
                case "quot" -> "\"";
                case "lt" -> "<";
                case "gt" -> ">";
                case "nbsp" -> " ";
                default -> {
                    int code = name.startsWith("#x") ? Integer.parseInt(name.substring(2), 16)
                            : Integer.parseInt(name.substring(1));
                    yield Character.isValidCodePoint(code) ? Character.toString(code) : "";
                }
            };
            entity.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        entity.appendTail(out);
        return out.toString();
    }
}
