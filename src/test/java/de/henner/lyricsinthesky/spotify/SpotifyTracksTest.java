package de.henner.lyricsinthesky.spotify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SpotifyTracksTest {
    @Test
    void shareLinksUrisAndEmbedLinksAreAllUnderstood() {
        SpotifyLink playlist = new SpotifyLink(SpotifyLink.Kind.PLAYLIST, "37i9dQZF1DXcBWIGoYBM5M");
        assertEquals(Optional.of(playlist), SpotifyLink.parse("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc123"));
        assertEquals(Optional.of(playlist), SpotifyLink.parse("open.spotify.com/intl-de/playlist/37i9dQZF1DXcBWIGoYBM5M"));
        assertEquals(Optional.of(playlist), SpotifyLink.parse("https://open.spotify.com/embed/playlist/37i9dQZF1DXcBWIGoYBM5M"));
        assertEquals(Optional.of(playlist), SpotifyLink.parse("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"));
        assertEquals(Optional.of(playlist), SpotifyLink.parse("spotify:user:henner:playlist:37i9dQZF1DXcBWIGoYBM5M"));
        // Pasted with a message around it, as from a chat.
        assertEquals(Optional.of(playlist), SpotifyLink.parse("Hör mal: https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"));
        assertEquals(Optional.of(new SpotifyLink(SpotifyLink.Kind.ALBUM, "4aawyAB9vmqN3uQ7FjRGTy")),
                SpotifyLink.parse("https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"));
        assertEquals(Optional.of(new SpotifyLink(SpotifyLink.Kind.TRACK, "3sK8wGT43QFpWrvNQsrQya")),
                SpotifyLink.parse("https://open.spotify.com/intl-pt-br/track/3sK8wGT43QFpWrvNQsrQya?si=x"));
        assertEquals("https://open.spotify.com/embed/album/4aawyAB9vmqN3uQ7FjRGTy",
                SpotifyLink.parse("spotify:album:4aawyAB9vmqN3uQ7FjRGTy").orElseThrow().embedUrl());
    }

    @Test
    void otherLinksAndTextAreNoSpotifyLinks() {
        assertTrue(SpotifyLink.parse("https://open.spotify.com/artist/4q3ewBCX7sLwd24euuV69X").isEmpty());
        assertTrue(SpotifyLink.parse("https://www.youtube.com/playlist?list=PL1234567890abcdef").isEmpty());
        assertTrue(SpotifyLink.parse("my favourite playlist").isEmpty());
        assertTrue(SpotifyLink.parse("").isEmpty());
        assertTrue(SpotifyLink.parse(null).isEmpty());
    }

    @Test
    void theEmbedPageListsThePlaylistsSongsWithoutEpisodes() throws Exception {
        SpotifyTracks.Listing listing = SpotifyTracks.fromEmbed(fixture("embed-playlist.html"), SpotifyLink.Kind.PLAYLIST);
        assertEquals("Road Trip", listing.name());
        assertEquals(SpotifyTracks.Via.EMBED, listing.via());
        assertFalse(listing.maybeMore());
        assertEquals(1, listing.skipped());
        assertEquals(List.of(
                new SpotifyTracks.Track("Lanterns", "The Made Up Band", "", 160_000),
                // Artists as the Web API and Spotify on the PC name them, not with the page's no-break spaces.
                new SpotifyTracks.Track("Paper Boats (feat. Someone Else)", "The Made Up Band, Someone Else", "", 201_500),
                new SpotifyTracks.Track("Größer als wir", "Die Erfundenen", "", 187_000)), listing.tracks());
    }

    @Test
    void aFullEmbedPageMayHaveBeenCutAtAHundredSongs() throws Exception {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < SpotifyTracks.EMBED_LIMIT; i++) {
            items.append(i == 0 ? "" : ",").append("{\"title\":\"Song ").append(i)
                    .append("\",\"subtitle\":\"Band\",\"duration\":180000,\"entityType\":\"track\"}");
        }
        String html = "<script id=\"__NEXT_DATA__\" type=\"application/json\">{\"props\":{\"pageProps\":{\"state\":{\"data\":"
                + "{\"entity\":{\"type\":\"playlist\",\"name\":\"Big\",\"trackList\":[" + items + "]}}}}}}</script>";
        SpotifyTracks.Listing listing = SpotifyTracks.fromEmbed(html, SpotifyLink.Kind.PLAYLIST);
        assertEquals(100, listing.tracks().size());
        assertTrue(listing.maybeMore());
    }

    @Test
    void anAlbumsSongsCarryItsNameAndASingleSongItsArtists() throws Exception {
        String album = "<script id=\"__NEXT_DATA__\" type=\"application/json\">{\"props\":{\"pageProps\":{\"state\":{\"data\":"
                + "{\"entity\":{\"type\":\"album\",\"name\":\"Hills at Night\",\"trackList\":[{\"title\":\"Lanterns\","
                + "\"subtitle\":\"The Made Up Band\",\"duration\":160000,\"entityType\":\"track\"}]}}}}}}</script>";
        assertEquals(List.of(new SpotifyTracks.Track("Lanterns", "The Made Up Band", "Hills at Night", 160_000)),
                SpotifyTracks.fromEmbed(album, SpotifyLink.Kind.ALBUM).tracks());
        String track = "<script id=\"__NEXT_DATA__\" type=\"application/json\">{\"props\":{\"pageProps\":{\"state\":{\"data\":"
                + "{\"entity\":{\"type\":\"track\",\"name\":\"Lanterns\",\"title\":\"Lanterns\",\"artists\":[{\"name\":"
                + "\"The Made Up Band\"},{\"name\":\"Someone Else\"}],\"duration\":160000}}}}}}</script>";
        assertEquals(List.of(new SpotifyTracks.Track("Lanterns", "The Made Up Band, Someone Else", "", 160_000)),
                SpotifyTracks.fromEmbed(track, SpotifyLink.Kind.TRACK).tracks());
    }

    @Test
    void aMissingOrPrivatePlaylistOrAnOddPageSaysSo() throws Exception {
        assertThrows(SpotifyTracks.Unreadable.class,
                () -> SpotifyTracks.fromEmbed(fixture("embed-missing.html"), SpotifyLink.Kind.PLAYLIST));
        assertThrows(SpotifyTracks.Unreadable.class,
                () -> SpotifyTracks.fromEmbed("<html>nothing here</html>", SpotifyLink.Kind.PLAYLIST));
        assertThrows(SpotifyTracks.Unreadable.class, () -> SpotifyTracks.fromEmbed(
                "<script id=\"__NEXT_DATA__\" type=\"application/json\">{not json</script>", SpotifyLink.Kind.ALBUM));
    }

    @Test
    void theWebApiNamesSongsWithAlbumAndAllArtistsAsTheSpotifySourceDoes() throws Exception {
        List<SpotifyTracks.Track> tracks = new ArrayList<>();
        int skipped = SpotifyTracks.collect(JsonParser.parseString(fixture("api-playlist-items.json")).getAsJsonObject(),
                null, tracks);
        // "item" since February 2026, "track" before; the episode and the entry Spotify no longer has are left out.
        assertEquals(List.of(
                new SpotifyTracks.Track("Lanterns", "The Made Up Band", "Hills at Night", 160_000),
                new SpotifyTracks.Track("Paper Boats (feat. Someone Else)", "The Made Up Band, Someone Else",
                        "Hills at Night", 201_500)), tracks);
        assertEquals(2, skipped);
    }

    @Test
    void embedArtistsAreSeparatedLikeTheWebApis() {
        assertEquals("A, B, C", SpotifyTracks.embedArtists("A, B , C"));
        assertEquals("Tyler, The Creator", SpotifyTracks.embedArtists("Tyler, The Creator"));
    }

    private static String fixture(String name) throws IOException {
        try (InputStream in = SpotifyTracksTest.class.getResourceAsStream("/spotify/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
