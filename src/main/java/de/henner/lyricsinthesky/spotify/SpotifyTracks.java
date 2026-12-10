package de.henner.lyricsinthesky.spotify;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.henner.lyricsinthesky.Lang;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The songs of a Spotify playlist, album or single song, so their lyrics can be fetched ahead of time.
 *
 * <p>With the player's Spotify login the Web API is asked first; the login's scopes are enough for it, so nobody has to
 * log in again. It lists albums and songs in full, and playlists the player made: since February 2026 an app in
 * development mode, like the mod's, gets the songs of no other playlists. Without a login, or where the Web API gives
 * nothing, Spotify's public embed page is read, the one other web pages show a playlist with: it lists the first 100 songs
 * of a public playlist or album. Either way only the link's ID goes to Spotify.
 */
public final class SpotifyTracks {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    private static final String API = "https://api.spotify.com/v1/";
    /** The embed page shows no more songs than this; a list this long may have been cut. */
    public static final int EMBED_LIMIT = 100;
    /** Far beyond any playlist someone would preload; it keeps a mistake from asking for thousands of songs. */
    static final int MAX_TRACKS = 1_000;
    private static final Pattern NEXT_DATA = Pattern.compile(
            "<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", Pattern.DOTALL);
    private static final long MAX_RETRY_AFTER_S = 30;

    /** One song as Spotify names it; {@code album} is empty where the embed page does not tell it. */
    public record Track(String title, String artist, String album, long durationMs) {}

    /** Where the list came from. */
    public enum Via { ACCOUNT, EMBED }

    /**
     * @param name      the playlist's or album's name, the song's title for a single song
     * @param maybeMore read from the embed page, which shows only the first {@value #EMBED_LIMIT}: there may be more
     * @param skipped   podcast episodes and the like, which have no lyrics
     */
    public record Listing(String name, List<Track> tracks, boolean maybeMore, Via via, int skipped) {}

    /** Spotify gave no songs for the link; the message is for the player, in their language. */
    public static final class Unreadable extends IOException {
        public Unreadable(String message) {
            super(message);
        }
    }

    private final SpotifyAccount account;
    private final String userAgent;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public SpotifyTracks(SpotifyAccount account, String modVersion) {
        this.account = account;
        this.userAgent = "LyricsInTheSky/" + modVersion + " (Minecraft mod; playlist preload)";
    }

    /** The songs of {@code link}: through the player's login where that works, else from the embed page. */
    public Listing read(SpotifyLink link) throws IOException, InterruptedException {
        if (account != null && account.isConnected()) {
            try {
                Optional<Listing> listing = fromApi(link);
                if (listing.isPresent() && !listing.get().tracks().isEmpty()) {
                    return listing.get();
                }
            } catch (IOException e) {
                LOGGER.info("Spotify's Web API gave no songs for {} {}, reading the embed page: {}", link.kind(),
                        link.id(), e.getMessage());
            }
        }
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(link.embedUrl()))
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", userAgent)
                .header("Accept-Language", "en")
                .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() == 404) {
            throw new Unreadable(Lang.of("Spotify kennt diesen Link nicht.", "Spotify does not know this link."));
        }
        if (response.statusCode() != 200) {
            throw new IOException("open.spotify.com answered HTTP " + response.statusCode());
        }
        return fromEmbed(response.body(), link.kind());
    }

    // ------------------------------------------------------------------------------------------------------ embed page

    /** The songs on an embed page, as the page's own data ({@code __NEXT_DATA__}) lists them. */
    static Listing fromEmbed(String html, SpotifyLink.Kind kind) throws Unreadable {
        Matcher data = NEXT_DATA.matcher(html);
        if (!data.find()) {
            throw unreadablePage();
        }
        JsonObject props;
        try {
            props = JsonParser.parseString(data.group(1)).getAsJsonObject().getAsJsonObject("props")
                    .getAsJsonObject("pageProps");
        } catch (RuntimeException e) {
            throw unreadablePage();
        }
        JsonObject entity = object(object(object(props, "state"), "data"), "entity");
        if (entity == null) {
            // A missing or private playlist: the page says 404 in its data while the page itself answers 200.
            throw new Unreadable(Lang.of("Spotify zeigt die Songs dieses Links nicht. Private Playlists kann die Mod nicht "
                    + "lesen: stell sie in Spotify auf öffentlich.", "Spotify does not show the songs of this link. The mod "
                    + "cannot read private playlists: make it public in Spotify."));
        }
        String name = text(entity, "name").isEmpty() ? text(entity, "title") : text(entity, "name");
        List<Track> tracks = new ArrayList<>();
        int skipped = 0;
        if (kind == SpotifyLink.Kind.TRACK) {
            String artist = names(entity.get("artists"));
            if (!text(entity, "title").isEmpty() && !artist.isEmpty()) {
                tracks.add(new Track(text(entity, "title"), artist, "", number(entity, "duration")));
            }
        } else if (entity.get("trackList") instanceof JsonArray list) {
            // The album's name stands on the page; a playlist's songs come without theirs.
            String album = kind == SpotifyLink.Kind.ALBUM ? name : "";
            for (JsonElement element : list) {
                if (!(element instanceof JsonObject item)) {
                    continue;
                }
                String type = text(item, "entityType");
                String title = text(item, "title");
                String artist = embedArtists(text(item, "subtitle"));
                if (!type.isEmpty() && !"track".equals(type) || title.isEmpty() || artist.isEmpty()) {
                    skipped++;
                    continue;
                }
                tracks.add(new Track(title, artist, album, number(item, "duration")));
            }
            if (list.size() >= EMBED_LIMIT) {
                return new Listing(name, List.copyOf(tracks), true, Via.EMBED, skipped);
            }
        }
        if (tracks.isEmpty()) {
            throw new Unreadable(Lang.of("Unter diesem Link sind keine Songs.", "There are no songs under this link."));
        }
        return new Listing(name, List.copyOf(tracks), false, Via.EMBED, skipped);
    }

    /** The page lists a song's artists as "A,&nbsp;B"; the Web API and the media session as "A, B". */
    static String embedArtists(String subtitle) {
        return subtitle.replace(' ', ' ').replaceAll("\\s*,\\s*", ", ").strip();
    }

    // --------------------------------------------------------------------------------------------------------- Web API

    private Optional<Listing> fromApi(SpotifyLink link) throws IOException, InterruptedException {
        return switch (link.kind()) {
            case TRACK -> api("tracks/" + link.id()).map(json -> {
                Optional<Track> track = apiTrack(json, null);
                return new Listing(text(json, "name"), track.map(List::of).orElse(List.of()), false, Via.ACCOUNT, 0);
            });
            case ALBUM -> {
                Optional<JsonObject> album = api("albums/" + link.id());
                if (album.isEmpty()) {
                    yield Optional.empty();
                }
                String name = text(album.get(), "name");
                List<Track> tracks = new ArrayList<>();
                int skipped = 0;
                JsonObject page = object(album.get(), "tracks");
                while (page != null && tracks.size() < MAX_TRACKS) {
                    skipped += collect(page, name, tracks);
                    page = nextPage(page);
                }
                yield Optional.of(new Listing(name, List.copyOf(tracks), tracks.size() >= MAX_TRACKS, Via.ACCOUNT, skipped));
            }
            case PLAYLIST -> {
                // Only the name: the playlist's songs come from its items, which Spotify hands out for the player's own.
                String name = api("playlists/" + link.id() + "?fields=name").map(json -> text(json, "name")).orElse("");
                List<Track> tracks = new ArrayList<>();
                int skipped = 0;
                JsonObject page = api("playlists/" + link.id() + "/items?limit=50&additional_types=track").orElse(null);
                while (page != null && tracks.size() < MAX_TRACKS) {
                    skipped += collect(page, null, tracks);
                    page = nextPage(page);
                }
                yield Optional.of(new Listing(name, List.copyOf(tracks), tracks.size() >= MAX_TRACKS, Via.ACCOUNT, skipped));
            }
        };
    }

    /** The songs of one page of a Web API list into {@code into}; returns how many were no songs. */
    static int collect(JsonObject page, String album, List<Track> into) {
        int skipped = 0;
        if (!(page.get("items") instanceof JsonArray items)) {
            return 0;
        }
        for (JsonElement element : items) {
            if (!(element instanceof JsonObject entry)) {
                continue;
            }
            // In a playlist each entry holds the song ("item", before February 2026 "track"); in an album it is the song.
            JsonObject song = object(entry, "item") != null ? object(entry, "item")
                    : object(entry, "track") != null ? object(entry, "track") : entry;
            Optional<Track> track = apiTrack(song, album);
            if (track.isPresent()) {
                into.add(track.get());
            } else {
                skipped++;
            }
        }
        return skipped;
    }

    /** A song of the Web API; empty for an episode or an entry without a name. */
    static Optional<Track> apiTrack(JsonObject song, String album) {
        String type = text(song, "type");
        if (!type.isEmpty() && !"track".equals(type)) {
            return Optional.empty();
        }
        String title = text(song, "name");
        String artist = names(song.get("artists"));
        if (title.isEmpty() || artist.isEmpty()) {
            return Optional.empty();
        }
        String albumName = album != null ? album : text(object(song, "album"), "name");
        return Optional.of(new Track(title, artist, albumName, number(song, "duration_ms")));
    }

    private JsonObject nextPage(JsonObject page) throws IOException, InterruptedException {
        String next = text(page, "next");
        if (next.isEmpty() || !next.startsWith(API)) {
            return null;
        }
        return api(next.substring(API.length())).orElse(null);
    }

    /**
     * One Web API answer; empty when Spotify refuses or does not know it (403, 404). A rejected token is renewed and a
     * request to wait is waited for, once each.
     */
    private Optional<JsonObject> api(String path) throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(API + path))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + account.accessToken())
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            switch (response.statusCode()) {
                case 200 -> {
                    return Optional.of(JsonParser.parseString(response.body()).getAsJsonObject());
                }
                case 401 -> account.expireAccessToken();
                case 429 -> {
                    long wait = response.headers().firstValueAsLong("Retry-After").orElse(5);
                    if (wait > MAX_RETRY_AFTER_S) {
                        throw new IOException("Spotify asks to wait " + wait + " s");
                    }
                    Thread.sleep(Math.max(1, wait) * 1000L);
                }
                case 403, 404 -> {
                    return Optional.empty();
                }
                default -> throw new IOException("api.spotify.com answered HTTP " + response.statusCode());
            }
        }
        throw new IOException("api.spotify.com kept refusing");
    }

    // --------------------------------------------------------------------------------------------------------- helpers

    private static Unreadable unreadablePage() {
        return new Unreadable(Lang.of("Spotifys Seite zu diesem Link ließ sich nicht lesen.",
                "Spotify's page for this link could not be read."));
    }

    /** "A, B" from a list of objects with a name, as the Spotify source names a song's artists. */
    private static String names(JsonElement list) {
        if (!(list instanceof JsonArray array)) {
            return "";
        }
        StringJoiner names = new StringJoiner(", ");
        for (JsonElement element : array) {
            if (element instanceof JsonObject artist && !text(artist, "name").isEmpty()) {
                names.add(text(artist, "name"));
            }
        }
        return names.toString();
    }

    private static JsonObject object(JsonObject json, String key) {
        return json != null && json.get(key) instanceof JsonObject inner ? inner : null;
    }

    private static String text(JsonObject json, String key) {
        if (json == null || json.get(key) == null || !json.get(key).isJsonPrimitive()) {
            return "";
        }
        return json.get(key).getAsString().strip();
    }

    private static long number(JsonObject json, String key) {
        try {
            return json.get(key) != null && json.get(key).isJsonPrimitive() ? json.get(key).getAsLong() : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
