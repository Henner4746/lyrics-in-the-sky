package de.henner.lyricsinthesky.lyrics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Word times from NetEase Cloud Music, whose "YRC" lyrics time every syllable, also of many western songs. Its public
 * web API answers without an account. Optional and off by default; when on, the playing song's artist and title go to
 * music.163.com, and the length picks the right one of the songs found. Its lines with times are a stand-in source of
 * their own ({@link #lines()}), asked only when nothing better has the song.
 */
public final class NeteaseClient implements WordTimeSource {
    private static final String BASE = "https://music.163.com/api/";
    /** A YRC line: {@code [start,duration]} and then the syllables. */
    private static final Pattern LINE = Pattern.compile("^\\[(\\d+),(\\d+)](.*)$");
    /** A YRC syllable mark: {@code (start,duration,0)}, the syllable's text follows up to the next mark. */
    private static final Pattern SYLLABLE = Pattern.compile("\\((\\d+),(\\d+),-?\\d+\\)");
    private static final int SEARCH_RESULTS = 10;
    /** Songs found under the same name are tried one after the other, but not endlessly. */
    private static final int TRIES = 2;

    /** An answer asked for moments ago is used again: word times and lines of a song come from the same answers. */
    private static final long REUSE_MS = 120_000;

    private final WebText web;
    private final StandInSource lines = new Lines();
    private volatile Kept<List<SearchHit>> lastSearch;
    private volatile Kept<Optional<String>> lastLyric;

    private record Kept<T>(String key, T value, long atMs) {
        boolean fresh(String wanted) {
            return key.equals(wanted) && System.currentTimeMillis() - atMs < REUSE_MS;
        }
    }

    public NeteaseClient(String modVersion) {
        this.web = new WebText(modVersion, Duration.ofSeconds(10));
    }

    @Override
    public String name() {
        return "NetEase";
    }

    @Override
    public Optional<TimedWords> find(NowPlaying track) throws IOException, InterruptedException {
        for (SearchHit hit : search(track)) {
            Optional<TimedWords> words = lyric(hit.id()).flatMap(NeteaseClient::parse);
            if (words.isPresent()) {
                return words;
            }
        }
        return Optional.empty();
    }

    /**
     * NetEase's lines with times (its LRC), as a stand-in source of their own: many songs NetEase has no word times for
     * still have lines there. On unless switched off, apart from the word times, which stay off until switched on.
     */
    public StandInSource lines() {
        return lines;
    }

    private final class Lines implements StandInSource {
        @Override
        public String key() {
            return "neteaselines";
        }

        @Override
        public String name() {
            return "NetEase";
        }

        @Override
        public Optional<String> find(NowPlaying track) throws IOException, InterruptedException {
            for (SearchHit hit : search(track)) {
                Optional<String> found = lyric(hit.id()).flatMap(NeteaseClient::lineLrc)
                        .flatMap(lrc -> StandInFinder.lines(key(), lrc, track));
                if (found.isPresent()) {
                    return found;
                }
            }
            return Optional.empty();
        }
    }

    /** The lyrics answer for a song: its lines, its word times where it has them, and what it says about both. */
    private Optional<String> lyric(String id) throws IOException, InterruptedException {
        Kept<Optional<String>> kept = lastLyric;
        if (kept != null && kept.fresh(id)) {
            return kept.value();
        }
        Optional<String> body = web.get(BASE + "song/lyric/v1?id=" + id + "&lv=-1&yv=-1&tv=0&rv=0&kv=0");
        if (body.isPresent()) {
            checkCode(body.get());
        }
        lastLyric = new Kept<>(id, body, System.currentTimeMillis());
        return body;
    }

    /** NetEase's songs that are the one playing, best first. */
    List<SearchHit> search(NowPlaying track) throws IOException, InterruptedException {
        String text = SearchHit.searchText(track);
        String wanted = text + "\u0000" + track.durationMs();
        Kept<List<SearchHit>> kept = lastSearch;
        if (kept != null && kept.fresh(wanted)) {
            return kept.value();
        }
        Map<String, String> query = new LinkedHashMap<>();
        query.put("s", text);
        query.put("type", "1");
        query.put("limit", Integer.toString(SEARCH_RESULTS));
        Optional<String> body = web.get(BASE + "search/get?" + WebText.query(query));
        if (body.isEmpty()) {
            return List.of();
        }
        checkCode(body.get());
        List<SearchHit> matching = SearchHit.matching(track, hits(body.get()), TRIES);
        lastSearch = new Kept<>(wanted, matching, System.currentTimeMillis());
        return matching;
    }

    /**
     * NetEase answers refusals (too many requests, "cheating") with HTTP 200 and its own code; those must not read as
     * "nothing found".
     */
    static void checkCode(String body) throws IOException {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        if (root.has("code") && root.get("code").isJsonPrimitive() && root.get("code").getAsInt() != 200) {
            throw new IOException("NetEase refused: code " + root.get("code").getAsInt());
        }
    }

    static List<SearchHit> hits(String body) {
        List<SearchHit> hits = new ArrayList<>();
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        if (!root.has("result") || !root.get("result").isJsonObject()
                || !root.getAsJsonObject("result").has("songs")) {
            return hits;
        }
        for (JsonElement element : root.getAsJsonObject("result").getAsJsonArray("songs")) {
            JsonObject song = element.getAsJsonObject();
            StringJoiner artists = new StringJoiner(", ");
            if (song.has("artists") && song.get("artists").isJsonArray()) {
                song.getAsJsonArray("artists").forEach(artist -> artists.add(text(artist.getAsJsonObject(), "name")));
            }
            long duration = song.has("duration") ? song.get("duration").getAsLong() : 0;
            hits.add(new SearchHit(song.get("id").getAsString(), text(song, "name"), artists.toString(), duration, ""));
        }
        return hits;
    }

    /**
     * The LRC (lines) of a lyric answer, empty when NetEase marks the song as having no lyrics, as not collected yet or
     * as instrumental ("pure music").
     */
    static Optional<String> lineLrc(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        for (String flag : List.of("nolyric", "uncollected", "pureMusic")) {
            if (root.has(flag) && root.get(flag).isJsonPrimitive() && root.get(flag).getAsBoolean()) {
                return Optional.empty();
            }
        }
        if (!root.has("lrc") || !root.get("lrc").isJsonObject()) {
            return Optional.empty();
        }
        String lrc = text(root.getAsJsonObject("lrc"), "lyric");
        return lrc.isBlank() ? Optional.empty() : Optional.of(lrc);
    }

    /** The YRC lyrics of a lyric answer, empty when the song has none (most have only line times). */
    static Optional<TimedWords> parse(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        if (!root.has("yrc") || !root.get("yrc").isJsonObject()) {
            return Optional.empty();
        }
        return parseYrc(text(root.getAsJsonObject("yrc"), "lyric"));
    }

    static Optional<TimedWords> parseYrc(String yrc) {
        List<TimedWords.Line> lines = new ArrayList<>();
        for (String raw : yrc.split("\\R")) {
            // Credit lines come as JSON ({"t":0,"c":[…]}) and are left out with everything else that is not a line.
            Matcher line = LINE.matcher(raw.strip());
            if (!line.matches()) {
                continue;
            }
            String body = line.group(3);
            Matcher mark = SYLLABLE.matcher(body);
            List<TimedWords.Word> syllables = new ArrayList<>();
            long start = -1;
            int textFrom = -1;
            while (mark.find()) {
                if (start >= 0) {
                    syllables.add(new TimedWords.Word(start, body.substring(textFrom, mark.start())));
                }
                start = Long.parseLong(mark.group(1));
                textFrom = mark.end();
            }
            if (start >= 0) {
                syllables.add(new TimedWords.Word(start, body.substring(textFrom)));
            }
            TimedWords.Line timed = TimedWords.line(syllables);
            if (timed != null) {
                lines.add(timed);
            }
        }
        return lines.isEmpty() ? Optional.empty() : Optional.of(new TimedWords("NetEase", lines));
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }
}
