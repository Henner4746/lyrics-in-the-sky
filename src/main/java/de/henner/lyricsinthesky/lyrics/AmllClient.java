package de.henner.lyricsinthesky.lyrics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Word times from the AMLL TTML Database (github.com/amll-dev/amll-ttml-db), a community collection of lyrics timed
 * word by word as TTML, shared under CC0 for what its contributors timed. Its index lists every file with the song's
 * name and artists; it is fetched at most once a day and searched on this PC, so nothing about the song playing is
 * sent anywhere. Only when a song is in it, its one file is fetched from GitHub. On unless switched off.
 */
public final class AmllClient implements WordTimeSource {
    private static final String BASE = "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main/";
    private static final String INDEX = BASE + "metadata/raw-lyrics-index.jsonl";
    private static final long INDEX_MAX_AGE_MS = 24 * 60 * 60 * 1000;
    /** Files of the same song, newest first, are tried one after the other, but not endlessly. */
    private static final int TRIES = 2;

    /**
     * One lyrics file of the database.
     *
     * @param names   the song's names, e.g. "Wicked Games" and "Wicked Games (Explicit)"
     * @param artists the artists under all the names they go by
     * @param file    the file in {@code raw-lyrics/}
     */
    record Entry(List<String> names, List<String> artists, String file) {}

    private record Index(List<Entry> entries, long fetchedAtMs) {}

    private final WebText web;
    /**
     * The index is fetched on a thread of its own: when another service decides first and the question to AMLL is
     * called off, the download still finishes, instead of starting over with the next song.
     */
    private final ExecutorService indexer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "LyricsInTheSky-AmllIndex");
        thread.setDaemon(true);
        return thread;
    });
    private Index index;
    private Future<Index> loading;

    public AmllClient(String modVersion) {
        this.web = new WebText(modVersion, Duration.ofSeconds(30), "lyrics from the AMLL TTML database");
    }

    @Override
    public String name() {
        return "AMLL";
    }

    @Override
    public Optional<TimedWords> find(NowPlaying track) throws IOException, InterruptedException {
        List<Entry> candidates = matching(track, entries(), TRIES);
        for (Entry entry : candidates) {
            Optional<TimedWords> words = web.get(BASE + "raw-lyrics/" + WebText.pathPart(entry.file()))
                    .map(ttml -> BetterLyricsClient.fromTtml("AMLL", ttml))
                    .filter(found -> fits(found, track));
            if (words.isPresent()) {
                return words;
            }
        }
        return Optional.empty();
    }

    /** The index, fetched again after a day; one download at a time, however many songs ask for it. */
    private List<Entry> entries() throws IOException, InterruptedException {
        Future<Index> pending;
        synchronized (this) {
            if (index != null && System.currentTimeMillis() - index.fetchedAtMs() < INDEX_MAX_AGE_MS) {
                return index.entries();
            }
            if (loading == null) {
                loading = indexer.submit(this::fetchIndex);
            }
            pending = loading;
        }
        try {
            return pending.get().entries();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException failure ? failure : new IOException(e.getCause());
        }
    }

    private Index fetchIndex() throws IOException, InterruptedException {
        try {
            Optional<String> body = web.get(INDEX);
            if (body.isEmpty()) {
                throw new IOException("the AMLL index is gone");
            }
            Index fresh = new Index(parseIndex(body.get()), System.currentTimeMillis());
            synchronized (this) {
                index = fresh;
            }
            return fresh;
        } finally {
            synchronized (this) {
                loading = null;
            }
        }
    }

    /** The index's entries, oldest first, as the file lists them; lines it cannot read are left out. */
    static List<Entry> parseIndex(String jsonl) {
        List<Entry> entries = new ArrayList<>();
        for (String line : jsonl.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                JsonObject root = JsonParser.parseString(line).getAsJsonObject();
                String file = root.has("rawLyricFile") ? root.get("rawLyricFile").getAsString() : "";
                List<String> names = new ArrayList<>();
                List<String> artists = new ArrayList<>();
                if (root.has("metadata") && root.get("metadata").isJsonArray()) {
                    for (JsonElement pair : root.getAsJsonArray("metadata")) {
                        if (!pair.isJsonArray() || pair.getAsJsonArray().size() < 2) {
                            continue;
                        }
                        JsonArray values = pair.getAsJsonArray().get(1).isJsonArray()
                                ? pair.getAsJsonArray().get(1).getAsJsonArray() : new JsonArray();
                        switch (pair.getAsJsonArray().get(0).getAsString()) {
                            case "musicName" -> values.forEach(value -> names.add(value.getAsString()));
                            case "artists" -> values.forEach(value -> artists.add(value.getAsString()));
                            default -> { }
                        }
                    }
                }
                if (!file.isBlank() && !names.isEmpty() && !artists.isEmpty()) {
                    entries.add(new Entry(List.copyOf(names), List.copyOf(artists), file));
                }
            } catch (RuntimeException e) {
                // One odd line does not spoil the index.
            }
        }
        return entries;
    }

    /**
     * Files of the song playing, at most {@code max}: those named exactly as the title first, then those named as the
     * title without version notes, each newest first. The index has no lengths, so the names have to fit closely: one of
     * the song's names is its title (without "[Explicit]", featured artists or version notes such as "- Remastered
     * 2011"), one of its artists is one of the track's, and a live take, remix or the like only for a title that says so
     * too, and the other way round. A re-recording such as "(Taylor's Version)" is another title.
     */
    static List<Entry> matching(NowPlaying track, List<Entry> entries, int max) {
        List<String> clean = TrackNames.words(TrackNames.cleanTitle(track.title()));
        List<String> core = TrackNames.words(SearchHit.coreTitle(track.title()));
        Set<List<String>> artists = new LinkedHashSet<>();
        TrackNames.artists(track.artist()).forEach(artist -> artists.add(TrackNames.words(artist)));
        artists.remove(List.of());
        boolean otherTake = SearchHit.OTHER_TAKE.matcher(track.title()).find();
        List<Entry> exact = new ArrayList<>();
        List<Entry> loose = new ArrayList<>();
        Set<String> files = new LinkedHashSet<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            boolean artist = entry.artists().stream().anyMatch(name -> artists.contains(TrackNames.words(name)));
            boolean take = otherTake == entry.names().stream().anyMatch(name -> SearchHit.OTHER_TAKE.matcher(name).find());
            if (!artist || !take) {
                continue;
            }
            List<List<String>> names = entry.names().stream().map(name -> TrackNames.words(TrackNames.cleanTitle(name)))
                    .filter(words -> !words.isEmpty()).toList();
            if (names.contains(clean) && files.add(entry.file())) {
                exact.add(entry);
            } else if (names.contains(core) && files.add(entry.file())) {
                loose.add(entry);
            }
        }
        List<Entry> found = new ArrayList<>(exact);
        found.addAll(loose);
        return List.copyOf(found.subList(0, Math.min(max, found.size())));
    }

    /**
     * Whether the timed words can belong to the song playing: some lines, and none sung after its end, which would be a
     * longer version.
     */
    static boolean fits(TimedWords words, NowPlaying track) {
        if (words.lines().isEmpty()) {
            return false;
        }
        long end = words.lines().stream().flatMap(line -> line.words().stream()).mapToLong(TimedWords.Word::startMs)
                .max().orElse(0);
        return track.durationMs() <= 0 || end <= track.durationMs() + SearchHit.MAX_DURATION_DIFF_MS;
    }
}
