package de.henner.lyricsinthesky.lyrics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A song's text without times from lyrics.ovh, a free lyrics API. The last stand-in: only asked when no source has
 * lines with times and LRCLIB has no text either; the text is then spread over the song like LRCLIB's text without
 * times (marked "≈"), and Hoergenau can time it by listening. On unless switched off; the playing song's artist and
 * title go to api.lyrics.ovh.
 */
public final class LyricsOvhClient implements StandInSource {
    private static final String BASE = "https://api.lyrics.ovh/";
    /** A line some of lyrics.ovh's texts start with, naming the song instead of singing it. */
    private static final Pattern HEADER = Pattern.compile("^\\s*(Paroles de la chanson|Lyrics for|Songtext von) .*",
            Pattern.CASE_INSENSITIVE);

    private final WebText web;

    public LyricsOvhClient(String modVersion) {
        this.web = new WebText(modVersion, Duration.ofSeconds(15), "lyrics where LRCLIB has none");
    }

    @Override
    public String key() {
        return "lyricsovh";
    }

    @Override
    public String name() {
        return "lyrics.ovh";
    }

    /**
     * Its search first (Deezer's catalogue, with lengths): only a song with the same title, artist and length is asked
     * for its text, by the names the search gave. lyrics.ovh matches names loosely and would hand out the text of
     * "Roller" for "Roll" as well; asked this way, it is always the song playing.
     */
    @Override
    public Optional<String> find(NowPlaying track) throws IOException, InterruptedException {
        Optional<String> suggestions = web.get(BASE + "suggest/" + WebText.pathPart(SearchHit.searchText(track)));
        if (suggestions.isEmpty()) {
            return Optional.empty();
        }
        for (SearchHit hit : SearchHit.matching(track, hits(suggestions.get()), 1)) {
            Optional<String> body = web.get(BASE + "v1/" + WebText.pathPart(hit.artist()) + "/"
                    + WebText.pathPart(hit.title()));
            Optional<String> text = body.flatMap(LyricsOvhClient::text)
                    .flatMap(plain -> StandInFinder.text(key(), plain, track));
            if (text.isPresent()) {
                return text;
            }
        }
        return Optional.empty();
    }

    /** The songs of a search answer: Deezer's tracks with their main artist and length in seconds. */
    static List<SearchHit> hits(String body) {
        List<SearchHit> hits = new ArrayList<>();
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        if (!root.has("data") || !root.get("data").isJsonArray()) {
            return hits;
        }
        for (JsonElement element : root.getAsJsonArray("data")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject song = element.getAsJsonObject();
            if (song.has("type") && !"track".equals(text(song, "type"))) {
                continue;
            }
            String artist = song.has("artist") && song.get("artist").isJsonObject()
                    ? text(song.getAsJsonObject("artist"), "name") : "";
            long seconds = song.has("duration") && song.get("duration").isJsonPrimitive()
                    ? song.get("duration").getAsLong() : 0;
            hits.add(new SearchHit(text(song, "id"), text(song, "title"), artist, seconds * 1000, ""));
        }
        return hits;
    }

    /** The text of a lyrics answer without a heading line, empty when it has none. */
    static Optional<String> text(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        String lyrics = text(root, "lyrics").replace("\r", "");
        List<String> lines = new ArrayList<>(lyrics.lines().toList());
        while (!lines.isEmpty() && (lines.get(0).isBlank() || HEADER.matcher(lines.get(0)).matches())) {
            lines.remove(0);
        }
        String text = String.join("\n", lines).strip();
        return text.isEmpty() ? Optional.empty() : Optional.of(text);
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }
}
