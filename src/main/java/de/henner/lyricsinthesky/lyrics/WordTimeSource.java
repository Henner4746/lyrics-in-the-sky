package de.henner.lyricsinthesky.lyrics;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.util.Optional;

/**
 * A service asked for word times when the player switched on "Wortgenau". All of them are unofficial; they only get
 * the song's title, artist, album and length, and what they send back is checked by {@link WordTimeTransfer} before it
 * is shown over LRCLIB's lines.
 */
public interface WordTimeSource {
    /** Short name for the log and the cache, e.g. "NetEase". */
    String name();

    /** Word-timed lyrics of the song, empty when the service has none; throws when it could not be asked. */
    Optional<TimedWords> find(NowPlaying track) throws IOException, InterruptedException;

    /**
     * Until when (epoch milliseconds) the service is left alone because it answers but holds its word times back from
     * everyone asking the way the mod does, such as Deezer keeping lyrics for subscribers; 0 while it is asked as
     * usual. Meanwhile it has "nothing" for every song, which is no failure, and the status says so.
     */
    default long refusingUntilMs() {
        return 0;
    }

    /**
     * The service has no answer for this song right now but may have one later, e.g. it has not timed it yet. Unlike a
     * failure the service is not rested, and unlike "nothing" it is not kept as "no word times" for two weeks.
     */
    final class Later extends IOException {
        public Later(String message) {
            super(message);
        }
    }
}
