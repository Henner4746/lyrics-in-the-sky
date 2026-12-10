package de.henner.lyricsinthesky.lyrics;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import java.io.IOException;
import java.util.Optional;

/**
 * A source asked only when nothing better has the song: no lyrics with times on LRCLIB, no word times from a service and
 * none another player learned. It gets the song's artist and title, and its answer is only taken when it is the song
 * playing (same title, one shared artist, nearly the same length where the source says it).
 */
public interface StandInSource {
    /** Lower-case name as used in the config and the command, e.g. "qqmusic". */
    String key();

    /** Name for the player and the log, e.g. "QQ Music". */
    String name();

    /**
     * The song's lyrics as LRC whose first line marks where they came from ({@link StandInFinder#linesMark},
     * {@link StandInFinder#textMark}); empty when the source does not have them. Throws when it could not be asked.
     */
    Optional<String> find(NowPlaying track) throws IOException, InterruptedException;
}
