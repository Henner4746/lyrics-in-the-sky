package de.henner.lyricsinthesky.spotify;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Spotify playlist, album or track as the player pastes it: a share link such as
 * {@code https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=…}, one with a language in it
 * ({@code /intl-de/playlist/…}), an embed link, or a URI such as {@code spotify:album:…}.
 *
 * @param kind what the link points at
 * @param id   Spotify's base-62 ID of it
 */
public record SpotifyLink(Kind kind, String id) {
    public enum Kind {
        PLAYLIST, ALBUM, TRACK;

        String path() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** IDs are 22 characters of base 62; a little leeway in case Spotify ever makes them longer. */
    private static final String ID = "([A-Za-z0-9]{16,40})";
    private static final Pattern WEB = Pattern.compile(
            "(?:https?://)?(?:open|play)\\.spotify\\.com/(?:intl-[a-z]{2}(?:-[a-z]{2})?/)?(?:embed/)?(?:user/[^/]+/)?"
                    + "(playlist|album|track)/" + ID, Pattern.CASE_INSENSITIVE);
    private static final Pattern URI = Pattern.compile("spotify:(?:user:[^:]+:)?(playlist|album|track):" + ID,
            Pattern.CASE_INSENSITIVE);

    /** The link in {@code text}, which may hold more around it (a pasted message); empty when there is none. */
    public static Optional<SpotifyLink> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String trimmed = text.strip();
        for (Pattern pattern : new Pattern[] {WEB, URI}) {
            Matcher matcher = pattern.matcher(trimmed);
            if (matcher.find()) {
                Kind kind = Kind.valueOf(matcher.group(1).toUpperCase(Locale.ROOT));
                return Optional.of(new SpotifyLink(kind, matcher.group(2)));
            }
        }
        return Optional.empty();
    }

    /** The public page that shows it in other web pages; it lists up to 100 songs without a login. */
    String embedUrl() {
        return "https://open.spotify.com/embed/" + kind.path() + "/" + id;
    }

    /** "Playlist", "Album" or "Song", for the player. */
    public String kindName() {
        return switch (kind) {
            case PLAYLIST -> "Playlist";
            case ALBUM -> "Album";
            case TRACK -> "Song";
        };
    }
}
