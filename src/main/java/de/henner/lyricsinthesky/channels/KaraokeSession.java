package de.henner.lyricsinthesky.channels;

import de.henner.lyricsinthesky.nowplaying.NowPlaying;

/**
 * A song a server plays for everyone, on this PC's clock: it starts {@code startInMs} after the server's message came
 * in, so no clocks need to agree. Shown like a song of the player's own: the mod finds its lyrics as usual.
 *
 * @param startAtMs wall-clock time on this PC at which the song starts
 */
public record KaraokeSession(String artist, String title, String album, long durationMs, long startAtMs) {
    /** How the media "app" of a server's song is named, e.g. in {@code /skylyrics status}. */
    public static final String APP = "server karaoke";

    public static KaraokeSession of(Protocol.Karaoke song, long receivedAtMs) {
        return new KaraokeSession(song.artist(), song.title(), song.album(), song.durationMs(),
                receivedAtMs + song.startInMs());
    }

    /** The song at {@code nowMs}: standing at its start until it begins, then playing. */
    public NowPlaying at(long nowMs) {
        boolean playing = nowMs >= startAtMs;
        long position = Math.max(0, Math.min(durationMs, nowMs - startAtMs));
        return new NowPlaying(APP, title, artist, album, playing, position, durationMs, nowMs);
    }

    public boolean over(long nowMs) {
        return nowMs >= startAtMs + durationMs;
    }
}
