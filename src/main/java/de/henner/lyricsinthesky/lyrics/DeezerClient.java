package de.henner.lyricsinthesky.lyrics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Word times from Deezer, whose lyrics (licensed from Musixmatch, like Spotify's) are often timed word by word. The
 * song is found with Deezer's public search; the lyrics come from the API of Deezer's web player, which hands an
 * anonymous visitor a short session without any account. That session lives only in memory. Optional and off by
 * default; when on, the playing song's artist and title go to api.deezer.com, its Deezer ID to pipe.deezer.com.
 *
 * <p>Deezer keeps its lyrics for paid subscriptions. Since late 2026 its API holds them back from anonymous sessions as
 * well, for every song and from every country tried, with "Lyrics content is not available with your offer". Such an
 * answer means "nothing for this song", not a failure, and after a few songs in a row Deezer is left alone for a day
 * ({@link Refusals}) instead of costing requests on every song.
 */
public final class DeezerClient implements WordTimeSource {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");
    private static final String SEARCH = "https://api.deezer.com/search?limit=10&q=";
    private static final String SESSION = "https://auth.deezer.com/login/anonymous?jo=p&rto=c&i=c";
    private static final String LYRICS = "https://pipe.deezer.com/api";
    /** A session is fetched again this long before it expires; Deezer's anonymous ones live six minutes. */
    private static final long SESSION_MARGIN_MS = 30_000;
    /** How long a session is used when it does not say when it expires. */
    private static final long SESSION_MS = 5 * 60 * 1000;
    private static final String QUERY = "query Lyrics($id: String!) { track(trackId: $id) { lyrics { "
            + "synchronizedWordByWordLines { start words { start word } } } } }";
    /** The error Deezer gives when it holds lyrics back from the session's offer (no paid subscription). */
    static final String NOT_IN_OFFER = "LyricsContentNotAvailableError";
    private static final int TRIES = 2;

    private final WebText web;
    private final Refusals refusals = new Refusals();
    private String session;
    private long renewAtMs;

    public DeezerClient(String modVersion) {
        this.web = new WebText(modVersion, Duration.ofSeconds(10));
    }

    @Override
    public String name() {
        return "Deezer";
    }

    @Override
    public long refusingUntilMs() {
        return refusals.restingUntilMs(System.currentTimeMillis());
    }

    @Override
    public Optional<TimedWords> find(NowPlaying track) throws IOException, InterruptedException {
        if (refusals.resting(System.currentTimeMillis())) {
            // Deezer held back the lyrics of the last songs from a session without subscription: not asked for now.
            return Optional.empty();
        }
        Optional<String> found = web.get(SEARCH + URLEncoder.encode(SearchHit.searchText(track), StandardCharsets.UTF_8));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        List<SearchHit> hits = hits(found.get());
        for (SearchHit hit : SearchHit.matching(track, hits, TRIES)) {
            Answer answer = lyrics(hit);
            if (answer.offer() == Offer.REFUSED) {
                return refused();
            }
            if (answer.words().isPresent()) {
                return answer.words();
            }
        }
        // Deezer often has word times only for one cut of a song (the radio edit, a remaster that fades earlier).
        for (SearchHit hit : SearchHit.otherCuts(track, hits, TRIES)) {
            Answer answer = lyrics(hit);
            if (answer.offer() == Offer.REFUSED) {
                return refused();
            }
            if (answer.words().isPresent()) {
                return Optional.of(answer.words().get().asOtherCut());
            }
        }
        return Optional.empty();
    }

    /** A song whose lyrics Deezer held back from the session's offer: nothing for it, and maybe a rest for Deezer. */
    private Optional<TimedWords> refused() {
        if (refusals.refused(System.currentTimeMillis())) {
            LOGGER.info("Deezer held back the lyrics of {} songs in a row (\"not available with your offer\": it gives "
                    + "lyrics only with a subscription); not asking it again for {} hours",
                    Refusals.IN_A_ROW, Refusals.REST_MS / 3_600_000);
        }
        return Optional.empty();
    }

    /** One lyrics answer: the word times in it, and what it says about the session's offer. */
    private record Answer(Optional<TimedWords> words, Offer offer) {}

    private Answer lyrics(SearchHit hit) throws IOException, InterruptedException {
        JsonObject request = new JsonObject();
        request.addProperty("query", QUERY);
        JsonObject variables = new JsonObject();
        variables.addProperty("id", hit.id());
        request.add("variables", variables);
        try {
            Optional<String> body = web.postJson(LYRICS, request.toString(), "Authorization", "Bearer " + session());
            if (body.isEmpty()) {
                return new Answer(Optional.empty(), Offer.UNKNOWN);
            }
            Offer offer = offerOf(body.get());
            if (offer == Offer.ALLOWED) {
                refusals.allowed();
            }
            return new Answer(offer == Offer.REFUSED ? Optional.empty() : parse(body.get()), offer);
        } catch (IOException e) {
            // A session Deezer no longer takes is fetched anew next time.
            forgetSession();
            throw e;
        }
    }

    private synchronized String session() throws IOException, InterruptedException {
        if (session == null || System.currentTimeMillis() >= renewAtMs) {
            JsonObject answer = JsonParser.parseString(web.get(SESSION).orElseThrow(
                    () -> new IOException("Deezer gave no session"))).getAsJsonObject();
            if (!answer.has("jwt") || answer.get("jwt").isJsonNull()) {
                throw new IOException("Deezer gave no session");
            }
            session = answer.get("jwt").getAsString();
            renewAtMs = renewAtMs(session, System.currentTimeMillis());
        }
        return session;
    }

    /**
     * When a session fetched at {@code nowMs} is to be replaced: shortly before the lifetime written in it runs out
     * (counted on this PC's clock, so a clock that is off does not matter), else after {@link #SESSION_MS}.
     */
    static long renewAtMs(String jwt, long nowMs) {
        try {
            String[] parts = jwt.split("\\.");
            JsonObject claims = JsonParser.parseString(new String(Base64.getUrlDecoder().decode(parts[1]),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            long lifetimeMs = (claims.get("exp").getAsLong() - claims.get("iat").getAsLong()) * 1000;
            if (lifetimeMs > 0) {
                return nowMs + Math.max(lifetimeMs / 2, lifetimeMs - SESSION_MARGIN_MS);
            }
        } catch (RuntimeException e) {
            // Not a JWT as known: the fixed time below.
        }
        return nowMs + SESSION_MS;
    }

    private synchronized void forgetSession() {
        session = null;
    }

    /** What a lyrics answer says about the session's offer. */
    enum Offer {
        /** The lyrics were held back from it ("not available with your offer"). */
        REFUSED,
        /** The song's lyrics came with it, timed word by word or not. */
        ALLOWED,
        /** Nothing either way, e.g. Deezer has no lyrics for the song or does not know it. */
        UNKNOWN
    }

    /**
     * Deezer answers problems with HTTP 200 and an error list. A song it does not know is no problem, and lyrics held
     * back from the session's offer are "nothing" for this song ({@link Offer#REFUSED}). Anything else (an expired or
     * refused session, a changed API) throws, so that it is not kept as "no word times".
     */
    static Offer offerOf(String body) throws IOException {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        boolean refused = false;
        if (root.has("errors") && root.get("errors").isJsonArray()) {
            for (JsonElement error : root.getAsJsonArray("errors")) {
                String type = error.isJsonObject() ? text(error.getAsJsonObject(), "type") : "";
                if (type.equals(NOT_IN_OFFER)) {
                    refused = true;
                } else if (!type.endsWith("NotFoundError")) {
                    throw new IOException("Deezer refused: " + (type.isEmpty() ? "unknown error" : type));
                }
            }
        }
        if (refused) {
            return Offer.REFUSED;
        }
        JsonElement data = root.get("data");
        JsonElement track = data != null && data.isJsonObject() ? data.getAsJsonObject().get("track") : null;
        JsonElement lyrics = track != null && track.isJsonObject() ? track.getAsJsonObject().get("lyrics") : null;
        return lyrics != null && lyrics.isJsonObject() ? Offer.ALLOWED : Offer.UNKNOWN;
    }

    /**
     * Counts songs in a row whose lyrics Deezer held back from the session's offer. After {@link #IN_A_ROW} of them it
     * rests for {@link #REST_MS}; after the rest one song is tried, and if that is held back too, it rests again at
     * once. Lyrics given for any song start the count anew. Kept in memory only, so a new game start tries again.
     */
    static final class Refusals {
        static final int IN_A_ROW = 3;
        static final long REST_MS = 24 * 60 * 60 * 1000L;

        private int inARow;
        private long restUntilMs;

        synchronized boolean resting(long nowMs) {
            return nowMs < restUntilMs;
        }

        /** Until when Deezer rests, or 0 when it is asked. */
        synchronized long restingUntilMs(long nowMs) {
            return nowMs < restUntilMs ? restUntilMs : 0;
        }

        /** One more song held back; true when that starts a rest. */
        synchronized boolean refused(long nowMs) {
            inARow++;
            if (inARow < IN_A_ROW) {
                return false;
            }
            restUntilMs = nowMs + REST_MS;
            // After the rest one more refusal is enough to rest again.
            inARow = IN_A_ROW - 1;
            return true;
        }

        synchronized void allowed() {
            inARow = 0;
            restUntilMs = 0;
        }
    }

    static List<SearchHit> hits(String body) {
        List<SearchHit> hits = new ArrayList<>();
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        if (!root.has("data") || !root.get("data").isJsonArray()) {
            return hits;
        }
        for (JsonElement element : root.getAsJsonArray("data")) {
            JsonObject song = element.getAsJsonObject();
            String artist = song.has("artist") && song.get("artist").isJsonObject()
                    ? text(song.getAsJsonObject("artist"), "name") : "";
            long duration = song.has("duration") ? song.get("duration").getAsLong() * 1000 : 0;
            hits.add(new SearchHit(text(song, "id"), text(song, "title"), artist, duration, ""));
        }
        return hits;
    }

    /** The word-timed lines of a lyrics answer, empty when Deezer has the song only line by line or not at all. */
    static Optional<TimedWords> parse(String body) {
        JsonElement lyrics = JsonParser.parseString(body);
        for (String key : new String[] {"data", "track", "lyrics", "synchronizedWordByWordLines"}) {
            if (!lyrics.isJsonObject() || !lyrics.getAsJsonObject().has(key)) {
                return Optional.empty();
            }
            lyrics = lyrics.getAsJsonObject().get(key);
        }
        if (!lyrics.isJsonArray()) {
            return Optional.empty();
        }
        List<TimedWords.Line> lines = new ArrayList<>();
        for (JsonElement element : lyrics.getAsJsonArray()) {
            JsonObject line = element.getAsJsonObject();
            if (!line.has("words") || !line.get("words").isJsonArray()) {
                continue;
            }
            JsonArray words = line.getAsJsonArray("words");
            List<TimedWords.Word> syllables = new ArrayList<>();
            for (JsonElement word : words) {
                JsonObject timed = word.getAsJsonObject();
                if (timed.has("start") && !timed.get("start").isJsonNull()) {
                    // Deezer gives whole words without their spaces.
                    syllables.add(new TimedWords.Word(timed.get("start").getAsLong(), text(timed, "word") + " "));
                }
            }
            TimedWords.Line timed = TimedWords.line(syllables);
            if (timed != null) {
                lines.add(timed);
            }
        }
        return lines.isEmpty() ? Optional.empty() : Optional.of(new TimedWords("Deezer", lines));
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }
}
