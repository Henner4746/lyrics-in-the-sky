package de.henner.lyricsinthesky.channels;

import de.henner.lyricsinthesky.SkyLyricsConfig;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the player allowed which server, kept in the settings per server address. Nothing is allowed until the player
 * says so: a server never asked is {@link Answer#ASK}, which shares nothing. The main switch
 * ({@link SkyLyricsConfig#serverChannels}) goes above every answer; off, no server gets anything.
 */
public final class Consent {
    /** The key of a world on this PC (singleplayer) or a connection without an address. */
    public static final String LOCAL = "local";

    public enum Answer { ASK, ALLOWED, DENIED }

    private final SkyLyricsConfig config;

    public Consent(SkyLyricsConfig config) {
        this.config = config;
    }

    /** The main switch: servers may talk to the mod at all. */
    public boolean channelsOn() {
        return config.serverChannels;
    }

    /** Whether this server may see what the player listens to. */
    public Answer share(String server) {
        return answer(config.serverShare, server);
    }

    /** Whether this server may show its songs in the player's sky. */
    public Answer karaoke(String server) {
        return answer(config.serverEvents, server);
    }

    public boolean mayShare(String server) {
        return channelsOn() && share(server) == Answer.ALLOWED;
    }

    /** The line being sung goes only where what plays may go, and only with sharing the lyrics switched on. */
    public boolean mayShareLyrics(String server) {
        return mayShare(server) && config.serverShareLyrics;
    }

    public boolean mayShowKaraoke(String server) {
        return channelsOn() && karaoke(server) == Answer.ALLOWED;
    }

    public void setShare(String server, boolean allowed) {
        config.serverShare.put(key(server), allowed);
    }

    public void setKaraoke(String server, boolean allowed) {
        config.serverEvents.put(key(server), allowed);
    }

    /** Forgets every server's answers, so each one asks again; returns how many servers had one. */
    public int forgetAll() {
        int servers = remembered();
        config.serverShare.clear();
        config.serverEvents.clear();
        return servers;
    }

    /** How many servers have an answer of any kind. */
    public int remembered() {
        Set<String> servers = new LinkedHashSet<>(config.serverShare.keySet());
        servers.addAll(config.serverEvents.keySet());
        return servers.size();
    }

    private static Answer answer(Map<String, Boolean> answers, String server) {
        Boolean allowed = answers.get(key(server));
        return allowed == null ? Answer.ASK : allowed ? Answer.ALLOWED : Answer.DENIED;
    }

    /**
     * A server address as the answers are kept under: as typed in the server list, in lower case, without the
     * standard port and a final dot, so {@code LennoSMP.de:25565} and {@code lennosmp.de} are one server. Other ports
     * stay: two servers on one host are two servers.
     */
    public static String key(String address) {
        if (address == null || address.isBlank()) {
            return LOCAL;
        }
        String key = address.strip().toLowerCase(Locale.ROOT);
        if (key.endsWith(":25565")) {
            key = key.substring(0, key.length() - ":25565".length());
        }
        while (key.endsWith(".")) {
            key = key.substring(0, key.length() - 1);
        }
        return key.isEmpty() ? LOCAL : key;
    }
}
