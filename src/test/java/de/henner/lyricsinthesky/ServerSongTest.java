package de.henner.lyricsinthesky;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.channels.KaraokeSession;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import de.henner.lyricsinthesky.nowplaying.NowPlayingSource;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerSongTest {
    @Test
    void aServersKaraokeSongIsShownInPlaceOfThePlayersOwnWhichStaysWhatIsShared(@TempDir Path dir) {
        SkyLyricsConfig config = SkyLyricsConfig.load(dir.resolve("lyricsinthesky.json"));
        // Nothing is looked up in this test: the timeline still names the song it follows.
        config.lrclibAllowed = false;
        long start = System.currentTimeMillis();
        NowPlaying own = new NowPlaying("Spotify", "One More Time", "Daft Punk", "Discovery", true, 1_000, 320_000, start);
        NowPlayingSource source = new NowPlayingSource() {
            @Override
            public void start() {}

            @Override
            public void stop() {}

            @Override
            public NowPlaying current() {
                return own;
            }
        };
        LyricsController controller = new LyricsController(source, null, null, null, null, null, null, config, null, null);
        controller.tick();
        assertEquals("One More Time", controller.timeline(System.currentTimeMillis()).title());

        KaraokeSession waterloo = new KaraokeSession("ABBA", "Waterloo", "", 168_000, start - 5_000);
        controller.showServerSong(() -> waterloo.at(System.currentTimeMillis()));
        controller.tick();
        LyricsController.Timeline timeline = controller.timeline(System.currentTimeMillis());
        assertEquals("Waterloo", timeline.title());
        assertEquals("ABBA", timeline.artist());
        assertTrue(timeline.playing());
        assertTrue(timeline.positionMs() >= 5_000 && timeline.positionMs() < 15_000, timeline.positionMs() + " ms");
        assertSame(own, controller.ownTrack());

        controller.showServerSong(() -> null);
        controller.tick();
        assertEquals("One More Time", controller.timeline(System.currentTimeMillis()).title());
        assertSame(own, controller.ownTrack());
    }
}
