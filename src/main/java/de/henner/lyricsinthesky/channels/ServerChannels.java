package de.henner.lyricsinthesky.channels;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import de.henner.lyricsinthesky.Lang;
import de.henner.lyricsinthesky.LyricsController;
import de.henner.lyricsinthesky.SkyLyricsConfig;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import de.henner.lyricsinthesky.nowplaying.NowPlaying;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Joins {@link ServerLink} to the game: the Fabric channels, the connection, the chat questions to the player, the
 * command {@code /skylyrics server} and the karaoke song shown by the {@link LyricsController}.
 */
public final class ServerChannels {
    private static final Logger LOGGER = LoggerFactory.getLogger("lyricsinthesky");

    private final LyricsController controller;
    private final SkyLyricsConfig config;
    private final Consent consent;
    private final ServerLink link;
    /** The karaoke song shown now; read by the controller on every tick. */
    private volatile KaraokeSession karaoke;
    /** The connection {@link #link} belongs to, so an old connection's end never ends a newer one. */
    private ClientPacketListener connection;
    private boolean tickFailed;

    public ServerChannels(LyricsController controller, SkyLyricsConfig config, String modVersion) {
        this.controller = controller;
        this.config = config;
        this.consent = new Consent(config);
        this.link = new ServerLink(consent, modVersion, ServerChannels::send, new ChatScreen());
    }

    /** Registers the channels and hooks; once, from the client initializer. */
    public void register() {
        Payloads.register();
        ClientPlayNetworking.registerGlobalReceiver(Payloads.HelloPayload.TYPE, (payload, context) -> safely(() -> {
            if (link.server() == null) {
                join(context.client(), context.client().getConnection());
            }
            link.onHello(payload.json());
        }));
        ClientPlayNetworking.registerGlobalReceiver(Payloads.EventPayload.TYPE, (payload, context) ->
                safely(() -> link.onEvent(payload.json(), System.currentTimeMillis())));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> join(client, handler));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            if (handler == connection) {
                connection = null;
                link.leave();
            }
        }));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            long now = System.currentTimeMillis();
            try {
                link.tick(() -> listening(now), now);
            } catch (RuntimeException e) {
                if (!tickFailed) {
                    tickFailed = true;
                    LOGGER.warn("Server channels failed on a tick: {}", e.toString());
                }
            }
        });
        controller.showServerSong(() -> {
            KaraokeSession song = karaoke;
            return song == null ? null : song.at(System.currentTimeMillis());
        });
    }

    /** Hörgenau learned a song, by its key (artist, title and album, split by NUL); from any thread. */
    public void learned(String key) {
        String[] parts = key == null ? new String[0] : key.split("\u0000", -1);
        if (parts.length < 2) {
            return;
        }
        String artist = shown(parts[0]);
        String title = shown(parts[1]);
        Minecraft.getInstance().execute(() -> safely(() -> link.learned(artist, title)));
    }

    /** {@code /skylyrics server …}: the main switch, the answer for the server played on, and sharing the lyrics. */
    public LiteralArgumentBuilder<FabricClientCommandSource> command() {
        return ClientCommands.literal("server")
                .executes(context -> reply(context, status()))
                .then(ClientCommands.literal("on").executes(context -> change(context, () -> config.serverChannels = true,
                        Lang.of("Server-Kanäle an: Server, die sich melden, fragen dich einmal, bevor sie etwas bekommen.",
                                "Server channels on: servers that say hello ask you once before they get anything."))))
                .then(ClientCommands.literal("off").executes(context -> change(context, () -> config.serverChannels = false,
                        Lang.of("Server-Kanäle aus: Kein Server bekommt etwas, auch keine Antwort.",
                                "Server channels off: no server gets anything, not even an answer."))))
                .then(ClientCommands.literal("allow").executes(context -> share(context, true)))
                .then(ClientCommands.literal("deny").executes(context -> share(context, false)))
                .then(ClientCommands.literal("lyrics")
                        .then(ClientCommands.literal("on").executes(context -> change(context,
                                () -> config.serverShareLyrics = true,
                                Lang.of("Songzeile teilen: an. Server, die sehen dürfen, was du hörst, bekommen auch die "
                                        + "Zeile, die gerade gesungen wird.", "Sharing the lyric line: on. Servers that may "
                                        + "see what you listen to also get the line being sung."))))
                        .then(ClientCommands.literal("off").executes(context -> change(context,
                                () -> config.serverShareLyrics = false,
                                Lang.of("Songzeile teilen: aus.", "Sharing the lyric line: off.")))))
                .then(ClientCommands.literal("events")
                        .then(ClientCommands.literal("allow").executes(context -> events(context, true)))
                        .then(ClientCommands.literal("deny").executes(context -> events(context, false))))
                .then(ClientCommands.literal("forget").executes(context -> {
                    int servers = consent.forgetAll();
                    return change(context, () -> {}, Lang.f("%d Server vergessen; jeder fragt beim nächsten Mal wieder.",
                            "%d servers forgotten; each one asks again next time.", servers));
                }));
    }

    private int share(CommandContext<FabricClientCommandSource> context, boolean allowed) {
        String server = currentServer();
        return change(context, () -> consent.setShare(server, allowed), allowed
                ? Lang.f("%s darf sehen, was du hörst.", "%s may see what you listen to.", server) + offNote()
                : Lang.f("%s bekommt nicht, was du hörst.", "%s does not get what you listen to.", server));
    }

    private int events(CommandContext<FabricClientCommandSource> context, boolean allowed) {
        String server = currentServer();
        return change(context, () -> consent.setKaraoke(server, allowed), allowed
                ? Lang.f("%s darf Songs für alle an deinem Himmel zeigen (Karaoke).",
                        "%s may show songs for everyone in your sky (karaoke).", server) + offNote()
                : Lang.f("%s zeigt keine Songs an deinem Himmel.", "%s shows no songs in your sky.", server));
    }

    private String offNote() {
        return config.serverChannels ? "" : Lang.of(" Die Server-Kanäle sind aber aus: /skylyrics server on",
                " But the server channels are off: /skylyrics server on");
    }

    private int change(CommandContext<FabricClientCommandSource> context, Runnable change, String feedback) {
        change.run();
        config.save();
        link.choicesChanged(System.currentTimeMillis());
        return reply(context, feedback);
    }

    private String status() {
        String server = currentServer();
        Protocol.ServerHello hello = link.hello();
        String said = hello == null ? Lang.of("hat sich nicht gemeldet", "did not say hello")
                : Lang.f("hat sich gemeldet (Protokoll %d)", "said hello (protocol %d)", hello.version());
        return Lang.f("Server-Kanäle: %s | Dieser Server (%s): %s | Was du hörst: %s | Songzeile: %s | Karaoke: %s | "
                        + "Gemerkte Server: %d | Befehle: on, off, allow, deny, lyrics <on|off>, events <allow|deny>, forget",
                "Server channels: %s | This server (%s): %s | What you listen to: %s | Lyric line: %s | Karaoke: %s | "
                        + "Servers remembered: %d | Commands: on, off, allow, deny, lyrics <on|off>, events <allow|deny>, forget",
                config.serverChannels ? Lang.of("an", "on") : Lang.of("aus", "off"), server, said,
                answer(consent.share(server)), config.serverShareLyrics ? Lang.of("an", "on") : Lang.of("aus", "off"),
                answer(consent.karaoke(server)), consent.remembered());
    }

    private static String answer(Consent.Answer answer) {
        return switch (answer) {
            case ALLOWED -> Lang.of("erlaubt", "allowed");
            case DENIED -> Lang.of("abgelehnt", "denied");
            case ASK -> Lang.of("noch nicht beantwortet", "not answered yet");
        };
    }

    /** The server played on, or the one connected to last; {@link Consent#LOCAL} in a world of this PC. */
    private String currentServer() {
        String server = link.server();
        return server != null ? server : Consent.key(address(Minecraft.getInstance()));
    }

    private void join(Minecraft client, ClientPacketListener handler) {
        connection = handler;
        link.join(address(client));
    }

    private static String address(Minecraft client) {
        ServerData server = client.getCurrentServer();
        return server == null ? Consent.LOCAL : server.ip;
    }

    /** What plays for the player, as a server may get it; the line being sung only when it would go out. */
    private ServerLink.Listening listening(long nowMs) {
        NowPlaying own = controller.ownTrack();
        if (own == null) {
            return null;
        }
        int index = -1;
        String line = null;
        if (link.sharesLyrics() && karaoke == null && !controller.isDemoRunning()) {
            LyricsController.Timeline timeline = controller.timeline(nowMs);
            Lyrics lyrics = timeline == null ? null : timeline.lyrics();
            if (lyrics != null && !lyrics.isEmpty()) {
                int at = lyrics.indexAt(timeline.positionMs());
                if (at >= 0 && timeline.positionMs() < lyrics.endOf(at, timeline.durationMs())) {
                    String text = lyrics.lines().get(at).text().strip();
                    if (!text.isEmpty()) {
                        index = at;
                        line = text;
                    }
                }
            }
        }
        return new ServerLink.Listening(shown(own.artist()), shown(own.title()), shown(own.album()), own.durationMs(),
                own.estimatePositionMs(nowMs), own.playing(), index, line);
    }

    /** A name as it may be told: in streamer mode with explicit words hidden, as on the screen. */
    private String shown(String name) {
        return name == null ? "" : controller.shown(name);
    }

    private static void send(ServerLink.Channel channel, String json) {
        try {
            ClientPlayNetworking.send(Payloads.of(channel, json));
        } catch (RuntimeException e) {
            LOGGER.debug("Could not send {} to the server: {}", channel, e.toString());
        }
    }

    private static void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            LOGGER.warn("A server message could not be handled: {}", e.toString());
        }
    }

    private static int reply(CommandContext<FabricClientCommandSource> context, String text) {
        context.getSource().sendFeedback(prefix().append(text));
        return 1;
    }

    private static void chat(Component message) {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) {
            client.gui.hud.getChat().addClientSystemMessage(message);
        }
    }

    private static MutableComponent prefix() {
        return Component.literal("[Lyrics in the Sky] ").withStyle(ChatFormatting.AQUA);
    }

    private static MutableComponent button(String label, String command, ChatFormatting color, String hint) {
        return Component.literal(label).withStyle(style -> style.withColor(color).withUnderlined(true)
                .withClickEvent(new ClickEvent.RunCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(hint + "\n" + command))));
    }

    /** The questions in chat, with buttons that run {@code /skylyrics server …}. */
    private final class ChatScreen implements ServerLink.Screen {
        @Override
        public void askShare(String server) {
            chat(prefix()
                    .append(Lang.f("Dieser Server (%s) möchte sehen, was du gerade hörst – ",
                            "This server (%s) wants to see what you are listening to – ", server))
                    .append(button(Lang.of("[Erlauben]", "[Allow]"), "/skylyrics server allow", ChatFormatting.GREEN,
                            Lang.of("Er bekommt Interpret, Titel, Album, Länge, Position und ob die Musik läuft, nichts "
                                    + "von deinem Konto. Die gesungene Zeile nur mit /skylyrics server lyrics on.",
                                    "It gets artist, title, album, length, position and whether the music plays, nothing "
                                    + "of your account. The line being sung only with /skylyrics server lyrics on.")))
                    .append(" ")
                    .append(button(Lang.of("[Nein]", "[No]"), "/skylyrics server deny", ChatFormatting.GRAY,
                            Lang.of("Er bekommt nichts. Ändern jederzeit mit /skylyrics server.",
                                    "It gets nothing. Change it any time with /skylyrics server."))));
        }

        @Override
        public void askKaraoke(String server, Protocol.Karaoke song) {
            chat(prefix()
                    .append(Lang.f("Dieser Server (%s) startet ein Karaoke: „%s“ von %s. Den Songtext an deinem Himmel "
                            + "zeigen? ", "This server (%s) starts a karaoke: “%s” by %s. Show the lyrics in your sky? ",
                            server, song.title(), song.artist()))
                    .append(button(Lang.of("[Erlauben]", "[Allow]"), "/skylyrics server events allow",
                            ChatFormatting.GREEN, Lang.of("Die Mod sucht den Songtext wie bei deiner Musik und zeigt ihn, "
                                    + "solange der Song läuft. Der Server bekommt dafür nichts von dir.",
                                    "The mod looks up the lyrics as for your own music and shows them while the song "
                                    + "plays. The server gets nothing from you for it.")))
                    .append(" ")
                    .append(button(Lang.of("[Nein]", "[No]"), "/skylyrics server events deny", ChatFormatting.GRAY,
                            Lang.of("Keine Songs von diesem Server an deinem Himmel.", "No songs from this server in your sky."))));
        }

        @Override
        public void karaoke(KaraokeSession session) {
            karaoke = session;
            if (session == null) {
                return;
            }
            String note = Boolean.TRUE.equals(config.lrclibAllowed) ? ""
                    : Lang.of(" Songtexte sind aber aus: /skylyrics lrclib on", " But lyrics are off: /skylyrics lrclib on");
            chat(prefix().append(Lang.f("Karaoke vom Server: „%s“ von %s. Nicht mehr zeigen: /skylyrics server events deny",
                    "Karaoke from the server: “%s” by %s. To stop showing it: /skylyrics server events deny",
                    session.title(), session.artist()) + note));
        }
    }
}
