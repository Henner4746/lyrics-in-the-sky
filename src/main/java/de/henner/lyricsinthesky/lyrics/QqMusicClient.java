package de.henner.lyricsinthesky.lyrics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * Lines with times from QQ Music's web lyrics, which it hands out without an account: a search by artist and title
 * gives the song's ID and length, then the lyrics come as base64 LRC. Only line times: QQ Music's word times ("QRC")
 * are encrypted and are not used. A stand-in, asked only when nothing better has the song; on unless switched off.
 * The playing song's artist and title go to c.y.qq.com.
 */
public final class QqMusicClient implements StandInSource {
    private static final String SEARCH = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?";
    private static final String LYRIC = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?";
    /** QQ Music hands out lyrics only to its own web player's pages; without this it answers -1310. */
    private static final String REFERER = "https://y.qq.com/";
    /** QQ Music's answer for a song it has no lyrics of. */
    static final int NO_LYRICS = -1901;
    private static final int SEARCH_RESULTS = 10;
    /** Songs found under the same name are tried one after the other, but not endlessly. */
    private static final int TRIES = 2;

    private final WebText web;

    public QqMusicClient(String modVersion) {
        this.web = new WebText(modVersion, Duration.ofSeconds(10), "lyrics where LRCLIB has none");
    }

    @Override
    public String key() {
        return "qqmusic";
    }

    @Override
    public String name() {
        return "QQ Music";
    }

    @Override
    public Optional<String> find(NowPlaying track) throws IOException, InterruptedException {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("w", SearchHit.searchText(track));
        query.put("format", "json");
        query.put("p", "1");
        query.put("n", Integer.toString(SEARCH_RESULTS));
        Optional<String> found = web.get(SEARCH + WebText.query(query), "Referer", REFERER);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        for (SearchHit hit : SearchHit.matching(track, hits(found.get()), TRIES)) {
            Map<String, String> lyric = new LinkedHashMap<>();
            lyric.put("songmid", hit.id());
            lyric.put("format", "json");
            Optional<String> body = web.get(LYRIC + WebText.query(lyric), "Referer", REFERER);
            Optional<String> lines = body.isEmpty() ? Optional.empty() : lrc(body.get())
                    .flatMap(text -> StandInFinder.lines(key(), text, track));
            if (lines.isPresent()) {
                return lines;
            }
        }
        return Optional.empty();
    }

    /** The songs of a search answer; throws when QQ Music refused the search. */
    static List<SearchHit> hits(String body) throws IOException {
        JsonObject root = json(body);
        checkCode(root);
        List<SearchHit> hits = new ArrayList<>();
        JsonObject data = object(root, "data");
        JsonObject song = data == null ? null : object(data, "song");
        if (song == null || !song.has("list") || !song.get("list").isJsonArray()) {
            return hits;
        }
        for (JsonElement element : song.getAsJsonArray("list")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject entry = element.getAsJsonObject();
            String id = text(entry, "songmid");
            if (id.isEmpty()) {
                continue;
            }
            StringJoiner singers = new StringJoiner(", ");
            if (entry.has("singer") && entry.get("singer").isJsonArray()) {
                entry.getAsJsonArray("singer").forEach(singer -> {
                    if (singer.isJsonObject()) {
                        singers.add(StandInFinder.unescape(text(singer.getAsJsonObject(), "name")));
                    }
                });
            }
            long seconds = entry.has("interval") && entry.get("interval").isJsonPrimitive()
                    ? entry.get("interval").getAsLong() : 0;
            hits.add(new SearchHit(id, StandInFinder.unescape(text(entry, "songname")), singers.toString(), seconds * 1000,
                    ""));
        }
        return hits;
    }

    /**
     * The LRC of a lyrics answer, empty when QQ Music has none for the song; throws when it refused, so the source rests
     * instead of keeping "nothing found".
     */
    static Optional<String> lrc(String body) throws IOException {
        JsonObject root = json(body);
        int code = code(root);
        if (code == NO_LYRICS) {
            return Optional.empty();
        }
        if (code != 0) {
            throw new IOException("QQ Music refused the lyrics: code " + code);
        }
        String lyric = text(root, "lyric");
        if (lyric.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new String(Base64.getMimeDecoder().decode(lyric), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new IOException("QQ Music's lyrics are not base64", e);
        }
    }

    private static void checkCode(JsonObject root) throws IOException {
        int code = code(root);
        if (code != 0) {
            throw new IOException("QQ Music refused the search: code " + code);
        }
    }

    /** {@code retcode} where the answer has one (lyrics), else {@code code}; 0 means fine. */
    private static int code(JsonObject root) {
        for (String key : List.of("retcode", "code")) {
            if (root.has(key) && root.get(key).isJsonPrimitive()) {
                return root.get(key).getAsInt();
            }
        }
        return 0;
    }

    /** The JSON of an answer, also when it comes wrapped as JSONP ({@code callback({...})}). */
    static JsonObject json(String body) throws IOException {
        int start = body.indexOf('{');
        int end = body.lastIndexOf('}');
        if (start < 0 || end < start) {
            throw new IOException("QQ Music answered without JSON");
        }
        return JsonParser.parseString(body.substring(start, end + 1)).getAsJsonObject();
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : null;
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }
}
