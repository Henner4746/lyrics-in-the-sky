package de.henner.lyricsinthesky;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import de.henner.lyricsinthesky.channels.ServerChannels;
import de.henner.lyricsinthesky.dev.LiveTest;
import de.henner.lyricsinthesky.dev.SelfTest;
import de.henner.lyricsinthesky.dev.Showcase;
import de.henner.lyricsinthesky.gui.GlassMenuScreen;
import de.henner.lyricsinthesky.gui.HoergenauIntroScreen;
import de.henner.lyricsinthesky.gui.LanguageScreen;
import de.henner.lyricsinthesky.gui.RecapScreen;
import de.henner.lyricsinthesky.hoergenau.Hoergenau;
import de.henner.lyricsinthesky.hoergenau.SharedLearned;
import de.henner.lyricsinthesky.lyrics.SongCatalog;
import de.henner.lyricsinthesky.hoergenau.WhisperEngine;
import de.henner.lyricsinthesky.lyrics.AmllClient;
import de.henner.lyricsinthesky.lyrics.BetterLyricsClient;
import de.henner.lyricsinthesky.lyrics.LrclibClient;
import de.henner.lyricsinthesky.lyrics.LyricsCache;
import de.henner.lyricsinthesky.lyrics.DeezerClient;
import de.henner.lyricsinthesky.lyrics.KugouClient;
import de.henner.lyricsinthesky.lyrics.LyricsOvhClient;
import de.henner.lyricsinthesky.lyrics.LyricsPlusClient;
import de.henner.lyricsinthesky.lyrics.MyMemoryClient;
import de.henner.lyricsinthesky.lyrics.NeteaseClient;
import de.henner.lyricsinthesky.lyrics.Phonetics;
import de.henner.lyricsinthesky.lyrics.PreloadIndex;
import de.henner.lyricsinthesky.lyrics.QqMusicClient;
import de.henner.lyricsinthesky.lyrics.StandInFinder;
import de.henner.lyricsinthesky.lyrics.SyncLrcClient;
import de.henner.lyricsinthesky.lyrics.Translations;
import de.henner.lyricsinthesky.lyrics.WordTimeFinder;
import de.henner.lyricsinthesky.nowplaying.NowPlayingSource;
import de.henner.lyricsinthesky.nowplaying.PreferredNowPlayingSource;
import de.henner.lyricsinthesky.render.GlyphWarmup;
import de.henner.lyricsinthesky.render.NowPlayingHud;
import de.henner.lyricsinthesky.render.ScreenLyrics;
import de.henner.lyricsinthesky.render.SkyLyricsRenderer;
import de.henner.lyricsinthesky.render.SubLines;
import de.henner.lyricsinthesky.spotify.SpotifyAccount;
import de.henner.lyricsinthesky.spotify.SpotifyNowPlayingSource;
import de.henner.lyricsinthesky.spotify.SpotifyTracks;
import de.henner.lyricsinthesky.timing.SongTimings;
import de.henner.lyricsinthesky.timing.TimingTracker;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;
import java.util.function.Consumer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LyricsInTheSkyClient implements ClientModInitializer {
    public static final String MOD_ID = "lyricsinthesky";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static LyricsController controller;
    private static SkyLyricsConfig config;
    private static SpotifyAccount spotify;
    private static ServerChannels channels;
    private static Preloader preloader;
    private static KeyMapping settingsKey;
    private static KeyMapping toggleKey;
    private static KeyMapping earlierKey;
    private static KeyMapping laterKey;
    /** Ticks until the settings open; set by the command, which runs while the chat screen is still closing. */
    private static int openSettingsIn = -1;

    /** {@code null} until the client is initialized. */
    public static LyricsController controller() {
        return controller;
    }

    private static Recap recap;
    /** Ticks until the recap is written to disk again, when something changed. */
    private static int recapSaveIn;
    /** Ticks until the recap opens; set by the command, which runs while the chat screen is still closing. */
    private static int openRecapIn = -1;

    /** "Dein Monat in Lyrics"; {@code null} until the client is initialized. */
    public static Recap recap() {
        return recap;
    }

    /** Counts what plays for the month's recap; written to disk once a minute at most. */
    private static void countForRecap() {
        if (SelfTest.isEnabled() || LiveTest.isEnabled() || Showcase.isEnabled()) {
            return;
        }
        recap.observe(controller.nowPlaying(), controller.currentLyrics(), System.currentTimeMillis(), YearMonth.now());
        if (--recapSaveIn <= 0) {
            recapSaveIn = 20 * 60;
            recap.save();
        }
    }

    /** Opens "Dein Monat in Lyrics" on top of whatever is shown now. */
    public static void openRecap(Minecraft client) {
        client.gui.setScreen(new RecapScreen(client.gui.screen(), recap));
    }

    /** "Playlist vorladen"; {@code null} until the client is initialized. */
    public static Preloader preloader() {
        return preloader;
    }

    private static Translations translations;

    /** What the translation under the lines does now, in the player's language. */
    public static String translationStatus() {
        Translations.Status status = translations.status();
        int limit = Translations.Status.dailyChars();
        return switch (status.kind()) {
            case OFF -> Lang.of("Aus", "Off");
            case READY -> Lang.f("An · heute %d von %d Zeichen", "On · today %d of %d characters", status.chars(), limit);
            case WORKING -> Lang.f("Übersetze: %d von %d Zeilen · heute %d von %d Zeichen",
                    "Translating: %d of %d lines · today %d of %d characters", status.done(), status.lines(),
                    status.chars(), limit);
            case RESTING -> Lang.of("MyMemory antwortet nicht, neuer Versuch in ein paar Minuten",
                    "MyMemory does not answer, trying again in a few minutes");
            case USED_UP -> Lang.f("Für heute aufgebraucht (%d Zeichen), morgen geht es weiter",
                    "Used up for today (%d characters), it goes on tomorrow", limit);
        };
    }

    /**
     * Switches the translation under the lines; switching it on says what is sent where. Shown at once where a line is
     * laid out anew.
     */
    public static void setTranslate(SkyLyricsConfig settings, boolean on) {
        boolean was = settings.translate;
        settings.translate = on;
        if (on && !was) {
            tell(Lang.t("Übersetzung ist an. Die Zeilen von Songs in anderer Sprache gehen an MyMemory (translated.net), "
                    + "eine Zeile nach der anderen; dort können sie gespeichert werden. Ohne Konto reicht es für etwa zwei "
                    + "bis drei Songs am Tag, Übersetztes bleibt auf deinem PC."));
        }
    }

    @Override
    public void onInitializeClient() {
        Path configDir = FabricLoader.getInstance().getConfigDir();
        String version = FabricLoader.getInstance().getModContainer(MOD_ID)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");
        config = SkyLyricsConfig.load(configDir.resolve(MOD_ID + ".json"));
        Lang.follow(() -> config.language, () -> Minecraft.getInstance().options.languageCode);

        // Without login: the OS media session (Spotify, Amazon Music, browsers on this PC). Optional login: the
        // Spotify account, which also covers music playing on a phone or console.
        spotify = new SpotifyAccount(configDir.resolve(MOD_ID).resolve("spotify.json"), () -> config.spotifyClientId);
        NowPlayingSource spotifySource = new SpotifyNowPlayingSource(spotify);
        NowPlayingSource osSource = NowPlayingSource.forCurrentOs(configDir.resolve(MOD_ID));
        if (osSource == null) {
            LOGGER.warn("No media session support on this OS; only a connected Spotify account will work.");
        }
        NowPlayingSource source = osSource == null ? spotifySource : new PreferredNowPlayingSource(spotifySource, osSource);
        LrclibClient lrclib = new LrclibClient(version);
        SongTimings timings = new SongTimings(configDir.resolve(MOD_ID).resolve("song-timing.json"));
        // The self test plays songs with made-up timing; nothing of it goes to the tracker.
        TimingTracker tracker = new TimingTracker(timings, () -> config.shareTiming && !SelfTest.isEnabled(),
                config.installId, version);
        LyricsPlusClient lyricsPlus = new LyricsPlusClient(version);
        NeteaseClient netease = new NeteaseClient(version);
        // In the order measured best: Deezer fitted most songs, LyricsPlus (Apple, QQ) and NetEase add others, Kugou few;
        // SyncLRC and Better Lyrics came last and only have songs someone asked for before. The AMLL database, on unless
        // switched off, is weighed last: it has few western songs and must not change what the others decide.
        WordTimeFinder wordTimes = new WordTimeFinder(List.of(new DeezerClient(version), lyricsPlus, netease,
                new KugouClient(version), new SyncLrcClient(version), new BetterLyricsClient(version),
                new AmllClient(version)));
        // Where nothing better has a song: lines from QQ Music, then NetEase; the bare text from lyrics.ovh comes last.
        StandInFinder standInLines = new StandInFinder(List.of(new QqMusicClient(version), netease.lines()));
        StandInFinder standInText = new StandInFinder(List.of(new LyricsOvhClient(version)));
        LyricsCache store = new LyricsCache(configDir.resolve(MOD_ID).resolve("lyrics"));
        controller = new LyricsController(source, lrclib, wordTimes, lyricsPlus, standInLines, standInText, store, config,
                timings, tracker);
        // Servers that say hello on the plugin channels; nothing goes to one before the player allowed it there.
        channels = new ServerChannels(controller, config, version);
        channels.register();
        // "Dein Monat in Lyrics": counters per month on this PC, never sent; not in the tests, which play made-up songs.
        recap = new Recap(configDir.resolve(MOD_ID).resolve("recap.json"));
        // Off unless switched on; listens only on Windows and only to songs nobody has word times for.
        Hoergenau hoergenau = new Hoergenau(configDir.resolve(MOD_ID).resolve("hoergenau"), config, store,
                new Hoergenau.Notifier() {
                    @Override
                    public void toast(String title, String detail) {
                        LyricsInTheSkyClient.toast(title, detail);
                    }

                    @Override
                    public void chat(String message) {
                        tell(message);
                    }
                }, key -> {
                    controller.forget(key);
                    channels.learned(key);
                    if (!SelfTest.isEnabled()) {
                        recap.learned(key, YearMonth.now());
                    }
                });
        controller.listenWith(hoergenau);
        // What anyone's Hoergenau learned counts for all: shared through the tracker, unless switched off.
        SharedLearned shared = new SharedLearned(() -> config.shareLearned, config.installId, version);
        hoergenau.shareWith(shared);
        hoergenau.fixSyncWith(controller::applyHeardOffset);
        // Only songs are written down: no livestream, video or podcast, whose words are nobody's lyrics.
        hoergenau.checkSongsWith(new SongCatalog(version)::knows);
        // Only the player's own sound when Windows can tell it apart: no voice chat, videos or game sounds in it.
        hoergenau.recordFrom(source::localPlayer);
        controller.shareLearnedWith(shared);
        // A translation under the lines, off unless switched on: the lines go to MyMemory, the result stays on this PC.
        translations = new Translations(configDir.resolve(MOD_ID).resolve("translations"), new MyMemoryClient(version),
                () -> config.translate, () -> Lang.english() ? "en" : "de");
        SubLines.translateWith(translations);
        // How Chinese, Japanese and Korean lines are read, in Latin letters; worked out on this PC.
        SubLines.readWith(new Phonetics(() -> config.phonetic));
        // "Playlist vorladen": the lyrics of a whole playlist fetched ahead of time, for playing without internet.
        PreloadIndex preloads = new PreloadIndex(configDir.resolve(MOD_ID).resolve("preloaded.json"));
        controller.rememberPreloadsIn(preloads);
        preloader = new Preloader(controller, new SpotifyTracks(spotify, version), preloads, new Preloader.Notifier() {
            @Override
            public void progress(String title, String detail) {
                toast(PRELOAD_TOAST, title, detail);
            }

            @Override
            public void finished(String brief, String message, boolean ok) {
                toast(PRELOAD_TOAST, ok ? "Vorladen fertig" : "Vorladen", brief);
                tell(message);
            }
        });

        // Started on the first world join rather than at launch: nothing to show in menus, and it keeps the
        // helper process out of the busy resource-loading phase.
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> source.start());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> source.stop());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> recap.save());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            controller.tick();
            countForRecap();
            handleKeys(client);
            offerLyricsPlus(client);
            introduceHoergenau(client);
            if (client.player != null) {
                GlyphWarmup.lyrics(controller.currentLyrics(), controller.config().font);
                GlyphWarmup.tick(client);
            }
        });
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            GlyphWarmup.usualLetters(controller.config().font);
            noteLrclib(client);
            noteExtraSources(client);
            noteTiming(client);
            noteLearned(client);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> SkyLyricsRenderer.INSTANCE.reset());
        HudElementRegistry.attachElementBefore(VanillaHudElements.BOSS_BAR,
                Identifier.fromNamespaceAndPath(MOD_ID, "now_playing"), new NowPlayingHud());
        HudElementRegistry.attachElementBefore(VanillaHudElements.BOSS_BAR,
                Identifier.fromNamespaceAndPath(MOD_ID, "screen_lyrics"), new ScreenLyrics());
        registerKeys();
        registerCommands();
        if (SelfTest.isEnabled()) {
            SelfTest.register(controller, lrclib);
        }
        if (LiveTest.isEnabled()) {
            LiveTest.register(controller, spotify);
        }
        if (Showcase.isEnabled()) {
            Showcase.register(controller);
        }
    }

    private static void registerKeys() {
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
        int unbound = InputConstants.UNKNOWN.getValue();
        settingsKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.lyricsinthesky.settings", InputConstants.KEY_RSHIFT, category));
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.lyricsinthesky.toggle", unbound, category));
        earlierKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.lyricsinthesky.earlier", unbound, category));
        laterKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.lyricsinthesky.later", unbound, category));
    }

    /**
     * Opens the settings screen on top of whatever is shown now; the first time, after asking German or English (not
     * in the tests, which show that question on their own).
     */
    public static void openSettings(Minecraft client) {
        Screen parent = client.gui.screen();
        if (!config.languageChosen && !SelfTest.isEnabled() && !LiveTest.isEnabled() && !Showcase.isEnabled()) {
            client.gui.setScreen(new LanguageScreen(config,
                    () -> client.gui.setScreen(new GlassMenuScreen(parent, controller, spotify))));
            return;
        }
        // One menu with the same pages and options in every look; the look is drawn by the menu itself.
        client.gui.setScreen(new GlassMenuScreen(parent, controller, spotify));
    }

    private static void handleKeys(Minecraft client) {
        if (openSettingsIn >= 0 && openSettingsIn-- == 0 && client.gui.screen() == null) {
            openSettings(client);
        }
        if (openRecapIn >= 0 && openRecapIn-- == 0 && client.gui.screen() == null) {
            openRecap(client);
        }
        while (settingsKey.consumeClick()) {
            openSettings(client);
        }
        while (toggleKey.consumeClick()) {
            config.enabled = !config.enabled;
            config.save();
            client.gui.hud.getChat().addClientSystemMessage(prefix().append(config.enabled ? Lang.of("an", "on")
                    : Lang.of("aus", "off")));
        }
        while (earlierKey.consumeClick()) {
            changeOffset(client, 100);
        }
        while (laterKey.consumeClick()) {
            changeOffset(client, -100);
        }
    }

    /** While a song with lyrics plays, the keys correct that song only; else they move all lyrics. */
    private static void changeOffset(Minecraft client, int deltaMs) {
        LyricsController.Song song = controller.currentSong();
        if (song != null) {
            controller.setSongOffset(song, controller.timings().offsetFor(song.id()) + deltaMs);
            client.gui.hud.getChat().addClientSystemMessage(prefix().append(songOffsetText(song)));
            return;
        }
        config.offsetMs += deltaMs;
        config.save();
        client.gui.hud.getChat().addClientSystemMessage(prefix().append(offsetText()));
    }

    private static String songOffsetText(LyricsController.Song song) {
        int offset = controller.timings().offsetFor(song.id());
        boolean own = controller.timings().own(song.id()).isPresent();
        return own ? Lang.f("Timing für „%s“: %+d ms, nur dieser Song. Positiv = Lyrics früher.",
                "Timing for “%s”: %+d ms, this song only. Positive = lyrics earlier.", song.title(), offset)
                : Lang.f("Timing für „%s“: %+d ms (gemeinsame Korrektur), nur dieser Song. Positiv = Lyrics früher.",
                        "Timing for “%s”: %+d ms (shared correction), this song only. Positive = lyrics earlier.",
                        song.title(), offset);
    }

    private static int songOffset(CommandContext<FabricClientCommandSource> context, Integer offsetMs) {
        LyricsController.Song song = controller.currentSong();
        if (song == null) {
            return reply(context, "Gerade läuft kein Song mit Songtext. Für alle Songs: /skylyrics offset <ms>.");
        }
        controller.setSongOffset(song, offsetMs);
        return reply(context, songOffsetText(song));
    }

    /**
     * First world join with sharing on: say once that timing corrections are shared and that the mod asks the tracker
     * about every song with lyrics, and offer to switch the sharing off.
     */
    private static void noteTiming(Minecraft client) {
        if (config.timingNoticeShown || !config.shareTiming || SelfTest.isEnabled()) {
            return;
        }
        MutableComponent message = prefix()
                .append(Lang.t("Korrigierst du das Timing eines Songs, wird das anonym mit henrik.click geteilt: eine "
                        + "zufällige Kennung, der Song nur als Prüfsumme. Was Hörgenau misst, passt sofort für alle; von "
                        + "Hand gilt es, wenn 10 Spieler einen Song gleich korrigiert haben. Die Mod fragt dort bei jedem "
                        + "Song mit Songtext nach.") + " ")
                .append(button("[Ausschalten]", "/skylyrics share off", ChatFormatting.GRAY));
        client.gui.hud.getChat().addClientSystemMessage(message);
        config.timingNoticeShown = true;
        config.save();
    }

    /**
     * First world join with sharing learned songs on: say once that songs other players' Hoergenau learned come from
     * the tracker, and what is sent for that, and offer to switch it off.
     */
    private static void noteLearned(Minecraft client) {
        if (config.learnedNoticeShown || !config.shareLearned || SelfTest.isEnabled()) {
            return;
        }
        MutableComponent message = prefix()
                .append(Lang.t("Songs ohne Wortzeiten, die Hörgenau bei anderen Spielern gelernt hat, holt die Mod von "
                        + "henrik.click; gefragt wird mit einer Prüfsumme des Songs. Was dein Hörgenau lernt, wird dort "
                        + "auch geteilt.") + " ")
                .append(button("[Ausschalten]", "/skylyrics sharelearned off", ChatFormatting.GRAY));
        client.gui.hud.getChat().addClientSystemMessage(message);
        config.learnedNoticeShown = true;
        config.save();
    }

    /**
     * First world join after install: lyrics lookups are on from the start, so say once what is sent to lrclib.net
     * and offer to switch them off.
     */
    private static void noteLrclib(Minecraft client) {
        if (config.lrclibNoticeShown || !Boolean.TRUE.equals(config.lrclibAllowed) || SelfTest.isEnabled()) {
            return;
        }
        MutableComponent message = prefix()
                .append(Lang.t("Songtexte kommen von lrclib.net. Gesendet werden nur Titel, Künstler, Album und Länge "
                        + "des laufenden Songs.") + " ")
                .append(button("[Ausschalten]", "/skylyrics lrclib off", ChatFormatting.GRAY));
        client.gui.hud.getChat().addClientSystemMessage(message);
        config.lrclibNoticeShown = true;
        config.save();
    }

    /**
     * First world join with the extra sources on (also after an update that brought them): say once which they are and
     * what they get, and offer to switch them off.
     */
    private static void noteExtraSources(Minecraft client) {
        if (config.extraSourcesNoticeShown || !config.extraSources() || !Boolean.TRUE.equals(config.lrclibAllowed)
                || SelfTest.isEnabled()) {
            return;
        }
        MutableComponent message = prefix()
                .append(Lang.t("Wo lrclib.net nichts hat, springen weitere Quellen ein: Zeilen von QQ Music und NetEase, "
                        + "der Text von lyrics.ovh. Sie bekommen Künstler und Titel. Wortzeiten kommen zusätzlich aus der "
                        + "offenen AMLL-Sammlung auf GitHub, deren Verzeichnis die Mod einmal am Tag lädt.") + " ")
                .append(button("[Ausschalten]", "/skylyrics extras off", ChatFormatting.GRAY));
        client.gui.hud.getChat().addClientSystemMessage(message);
        config.extraSourcesNoticeShown = true;
        config.save();
    }

    /**
     * A song LRCLIB has no timed lyrics for, with the word time services off: offer them once per game session, since
     * they find many of those songs. Nothing is sent to them until the player clicks.
     */
    private static void offerLyricsPlus(Minecraft client) {
        if (config.wordTimesOffered || config.wordTimes() || client.player == null || SelfTest.isEnabled()) {
            return;
        }
        LyricsController.Timeline timeline = controller.timeline(System.currentTimeMillis());
        if (timeline == null || timeline.trackKey().startsWith("demo")) {
            return;
        }
        boolean missing = timeline.state() == LyricsController.LookupState.NOT_FOUND
                || timeline.lyrics() != null && timeline.lyrics().isEstimated();
        if (!missing) {
            return;
        }
        config.wordTimesOffered = true;
        config.save();
        MutableComponent message = prefix()
                .append(Lang.f("Für „%s“ hat lrclib.net keine Lyrics mit Zeiten. „Wortgenau“ fragt zusätzlich inoffizielle "
                        + "Dienste (Grauzone: Deezer, LyricsPlus, NetEase, Kugou) und schickt ihnen Titel, Künstler, Album "
                        + "und Länge. Sie können jederzeit wegfallen. ",
                        "lrclib.net has no timed lyrics for “%s”. “Word by word” also asks unofficial services (grey "
                        + "area: Deezer, LyricsPlus, NetEase, Kugou) and sends them title, artist, album and length. They "
                        + "may go away at any time. ", timeline.title()))
                .append(button("[Einschalten]", "/skylyrics wortgenau on", ChatFormatting.GREEN));
        client.gui.hud.getChat().addClientSystemMessage(message);
    }

    private static MutableComponent button(String label, String command, ChatFormatting color) {
        return Component.literal(Lang.t(label)).withStyle(style -> style.withColor(color).withUnderlined(true)
                .withClickEvent(new ClickEvent.RunCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(command))));
    }

    /** Switches streamer mode; the lines in the sky are laid out anew, so the one showing changes at once too. */
    public static void setStreamerMode(SkyLyricsConfig settings, boolean on) {
        settings.streamerMode = on;
        SkyLyricsRenderer.INSTANCE.reset();
    }

    /**
     * Switches Hoergenau; switching it on says once what it does and costs. A failed download is tried again.
     */
    public static void setHoergenau(SkyLyricsConfig settings, boolean on) {
        settings.hoergenau = on;
        Hoergenau listener = controller.hoergenau();
        if (on && listener != null) {
            listener.reset();
            tell(Lang.t("Hörgenau ist an. Bei Songs ohne Wortzeiten hört es dein Musikprogramm mit (nur im Speicher) und "
                    + "lernt die Wörter im Hintergrund. Hörst du einen Song nur zum Teil, hört es beim nächsten Mal den "
                    + "Rest dazu; danach läuft er Wort für Wort.")
                    + (settings.shareLearned ? " " + Lang.t("Geteilt werden Wortzeiten; Text nur bei Songs, für die es keinen gibt.")
                            : ""));
        }
    }

    /** Hoergenau's notes share one toast, so a new one replaces the last instead of piling up. */
    private static final SystemToast.SystemToastId HOERGENAU_TOAST = new SystemToast.SystemToastId(6_000L);
    /** The preload's progress, one toast that counts up song by song and then shows the outcome. */
    private static final SystemToast.SystemToastId PRELOAD_TOAST = new SystemToast.SystemToastId(8_000L);

    /** A short note in the top corner, from any thread. */
    private static void toast(String title, String detail) {
        toast(HOERGENAU_TOAST, title, detail);
    }

    private static void toast(SystemToast.SystemToastId id, String title, String detail) {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> SystemToast.addOrUpdate(client.gui.toastManager(), id,
                Component.literal(Lang.t(title)), Component.literal(Lang.t(detail))));
    }

    /** Ticks in a world since the introduction could be shown; it waits until the world has settled. */
    private static int introTicks;

    /**
     * Once ever, on Windows with Hoergenau off: a few seconds into a world, the introduction to Hoergenau. Kept in the
     * settings, so it never comes again, also not after an update; whoever has Hoergenau on already knows it.
     */
    private static void introduceHoergenau(Minecraft client) {
        // Only where one click sets it up: on Linux whisper.cpp is built by the player.
        if (config.hoergenauIntroShown || client.player == null || SelfTest.isEnabled() || !WhisperEngine.windows()) {
            introTicks = 0;
            return;
        }
        if (config.hoergenau) {
            config.hoergenauIntroShown = true;
            config.save();
            return;
        }
        if (client.gui.screen() != null || ++introTicks < 100) {
            return;
        }
        config.hoergenauIntroShown = true;
        config.save();
        client.gui.setScreen(new HoergenauIntroScreen(config, LyricsInTheSkyClient::switchOnHoergenau));
    }

    /** Switches Hoergenau on with a model, as the introduction's buttons do. */
    public static void switchOnHoergenau(SkyLyricsConfig settings, String model) {
        settings.hoergenauModel = model;
        setHoergenau(settings, true);
        settings.save();
    }

    /** A message in chat from any thread, e.g. Hoergenau's background work. */
    private static void tell(String message) {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            if (client.player != null) {
                client.gui.hud.getChat().addClientSystemMessage(prefix().append(Lang.t(message)));
            }
        });
    }

    private static MutableComponent prefix() {
        return Component.literal("[Lyrics in the Sky] ").withStyle(ChatFormatting.AQUA);
    }

    private static String offsetText() {
        return Lang.f("Offset %+d ms (positiv = Lyrics früher)", "Offset %+d ms (positive = lyrics earlier)", config.offsetMs);
    }

    private static void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            LiteralArgumentBuilder<FabricClientCommandSource> root = ClientCommands.literal("skylyrics")
                    .executes(context -> reply(context, Lang.of("Einstellungen: Rechte Umschalttaste oder "
                            + "/skylyrics settings. Befehle: ", "Settings: right Shift or /skylyrics settings. Commands: ")
                            + "status, demo, on, off, mode <sky|around>, style <elegant|natural|flow|classic>, "
                            + "offset <ms>, songoffset <ms|reset>, share <on|off>, opacity <0.1-1>, scale <0.3-3>, "
                            + "height <10-70>, palette <name>, "
                            + "font <sans|script|minecraft>, follow <on|off>, title <on|off>, hud <on|off>, "
                            + "behind <on|off>, beat <on|off>, along <on|off>, preset <standard|sky|around|party|calm>, "
                            + "bar <pill|karaoke|plain|title>, barpos <top|bottom>, theme <classic|glass>, "
                            + "barsize <0.75-1.5>, barbg <0-1>, barround <0-1>, glow <0-2>, "
                            + "lrclib <on|off>, wortgenau <on|off>, source <deezer|lyricsplus|netease|kugou> <on|off>, "
                            + "spotify <connect|disconnect>, language <auto|de|en>, sky <name|off>, "
                            + "server <on|off|allow|deny|lyrics|events|forget>" + ", "
                            + Lang.of("vorladen <Spotify-Link|stop>", "preload <Spotify link|stop>")
                            + Lang.of(", uebersetzen <on|off>, lautschrift <on|off>, monat",
                                    ", translate <on|off>, phonetic <on|off>, recap")))
                    .then(ClientCommands.literal("status").executes(context ->
                            reply(context, controller.status() + " | " + spotify.statusText() + (config.translate
                                    ? " | " + Lang.of("Übersetzung: ", "Translation: ") + translationStatus() : ""))))
                    .then(ClientCommands.literal("language")
                            .then(language("auto"))
                            .then(language("de"))
                            .then(language("en")))
                    .then(ClientCommands.literal("settings").executes(context -> {
                        openSettingsIn = 1;
                        return 1;
                    }))
                    .then(ClientCommands.literal("demo").executes(context -> {
                        controller.startDemo();
                        return reply(context, "Demo läuft 37 Sekunden – schau in den Himmel.");
                    }))
                    .then(choice("mode", SkyLyricsConfig.MODES, (c, value) -> c.mode = value, "Anzeige"))
                    .then(choice("style", SkyLyricsConfig.STYLES, (c, value) -> c.style = value, "Stil"))
                    .then(ClientCommands.literal("spotify")
                            .then(ClientCommands.literal("connect").executes(context -> {
                                if (config.spotifyClientId.isBlank()) {
                                    return reply(context, "Erst die Client-ID deiner Spotify-App eintragen (Rechte Umschalttaste).");
                                }
                                spotify.connect();
                                return reply(context, "Spotify öffnet sich im Browser – dort anmelden und zustimmen.");
                            }))
                            .then(ClientCommands.literal("disconnect").executes(context -> {
                                spotify.disconnect();
                                return reply(context, "Spotify getrennt.");
                            })))
                    .then(ClientCommands.literal("on").executes(context -> set(context, c -> c.enabled = true, Lang.of("an", "on"))))
                    .then(ClientCommands.literal("off").executes(context -> set(context, c -> c.enabled = false, Lang.of("aus", "off"))))
                    .then(ClientCommands.literal("offset")
                            .then(ClientCommands.argument("ms", IntegerArgumentType.integer(-10_000, 10_000))
                                    .executes(context -> {
                                        config.offsetMs = IntegerArgumentType.getInteger(context, "ms");
                                        config.save();
                                        return reply(context, offsetText());
                                    })))
                    .then(ClientCommands.literal("songoffset")
                            .then(ClientCommands.literal("reset").executes(context -> songOffset(context, null)))
                            .then(ClientCommands.argument("ms", IntegerArgumentType.integer(-SongTimings.MAX_OFFSET_MS,
                                    SongTimings.MAX_OFFSET_MS))
                                    .executes(context -> songOffset(context, IntegerArgumentType.getInteger(context, "ms")))))
                    .then(toggle("share", (c, value) -> c.shareTiming = value, "Timing-Korrekturen teilen"))
                    .then(ClientCommands.literal("opacity")
                            .then(ClientCommands.argument("value", FloatArgumentType.floatArg(0.1f, 1f))
                                    .executes(context -> set(context, c -> c.opacity = FloatArgumentType.getFloat(context, "value"),
                                            Lang.f("Deckkraft %s", "Opacity %s", FloatArgumentType.getFloat(context, "value"))))))
                    .then(ClientCommands.literal("scale")
                            .then(ClientCommands.argument("value", FloatArgumentType.floatArg(0.3f, 3f))
                                    .executes(context -> set(context, c -> c.scale = FloatArgumentType.getFloat(context, "value"),
                                            Lang.f("Größe %s", "Size %s", FloatArgumentType.getFloat(context, "value"))))))
                    .then(ClientCommands.literal("spacing")
                            .then(ClientCommands.argument("value", FloatArgumentType.floatArg(0.5f, 3f))
                                    .executes(context -> set(context, c -> c.wordSpacing = FloatArgumentType.getFloat(context, "value"),
                                            Lang.f("Wortabstand %s", "Word spacing %s", FloatArgumentType.getFloat(context, "value"))))))
                    .then(ClientCommands.literal("height")
                            .then(ClientCommands.argument("degrees", FloatArgumentType.floatArg(10f, 70f))
                                    .executes(context -> set(context, c -> c.elevationDeg = FloatArgumentType.getFloat(context, "degrees"),
                                            Lang.f("Höhe %s°", "Height %s°", FloatArgumentType.getFloat(context, "degrees"))))))
                    .then(choice("palette", SkyLyricsConfig.PALETTES, (c, value) -> c.palette = value, "Farben"))
                    .then(choice("font", SkyLyricsConfig.FONTS, (c, value) -> c.font = value, "Schrift"))
                    .then(toggle("follow", (c, value) -> c.followView = value, "Zeilen folgen dem Blick"))
                    .then(toggle("title", (c, value) -> c.showTitleCard = value, "Songtitel am Himmel"))
                    .then(toggle("hud", (c, value) -> c.showHud = value, "Now-Playing-Anzeige"))
                    .then(toggle("behind", (c, value) -> c.skyBehindTerrain = value, "Am Himmel hinter Bergen"))
                    .then(toggle("beat", (c, value) -> c.beatBounce = value, "Im Takt wackeln"))
                    .then(toggle("along", (c, value) -> c.followAlong = value, "Mitdrehen"))
                    .then(choice("preset", SkyLyricsConfig.PRESETS, SkyLyricsConfig::applyPreset, "Vorlage"))
                    .then(choice("theme", SkyLyricsConfig.THEMES, (c, value) -> c.theme = value, "Theme"))
                    .then(choice("menu", SkyLyricsConfig.MENU_STYLES, (c, value) -> c.menuStyle = value, "Menü"))
                    .then(choice("sky", SkyLyricsConfig.SKIES, (c, value) -> c.sky = value, "Himmel"))
                    .then(toggle("streamer", LyricsInTheSkyClient::setStreamerMode,
                            "Streamer-Modus (explizite Wörter versteckt)"))
                    .then(number("barsize", 0.75f, 1.5f, (c, value) -> c.hudScale = value, "Leistengröße"))
                    .then(number("barbg", 0f, 1f, (c, value) -> c.hudOpacity = value, "Hintergrund der Leiste"))
                    .then(number("barround", 0f, 1f, (c, value) -> c.hudRoundness = value, "Rundung der Leiste"))
                    .then(number("glow", 0f, 2f, (c, value) -> c.glow = value, "Leuchten"))
                    .then(choice("bar", SkyLyricsConfig.HUD_STYLES, (c, value) -> {
                        c.hudStyle = value;
                        c.showHud = true;
                    }, "Leiste"))
                    .then(choice("barpos", SkyLyricsConfig.HUD_ANCHORS, (c, value) -> {
                        c.hudAnchor = value;
                        c.hudOffsetX = 0;
                        c.hudOffsetY = 0;
                    }, "Leiste"))
                    .then(toggle("lrclib", (c, value) -> {
                        c.lrclibAllowed = value;
                        controller.retryLookups();
                    }, "Songtexte von lrclib.net"))
                    .then(toggle("wortgenau", (c, value) -> {
                        c.setWordTimes(value);
                        controller.refreshWordTimes();
                    }, "Wortgenau (alle Grauzonen-Dienste)"))
                    .then(toggle("grauzone", (c, value) -> {
                        c.setWordTimes(value);
                        controller.refreshWordTimes();
                    }, "Grauzone (alle inoffiziellen Dienste)"))
                    .then(toggle("extras", (c, value) -> {
                        c.setExtraSources(value);
                        controller.refreshSources();
                    }, "Weitere Quellen (AMLL, QQ Music, NetEase-Zeilen, lyrics.ovh)"))
                    .then(toggle("hoergenau", (c, value) -> setHoergenau(c, value),
                            "Hörgenau (Mithören für Songs ohne Wortzeiten, Windows und Linux)"))
                    .then(toggle("sharelearned", (c, value) -> c.shareLearned = value,
                            "Gelerntes teilen (Wortzeiten; Text nur, wo es keinen gibt)"))
                    .then(toggle("lyricsplus", (c, value) -> {
                        c.setWordSource("lyricsplus", value);
                        controller.refreshWordTimes();
                    }, "Wortzeiten von LyricsPlus"))
                    .then(sources())
                    .then(channels.command())
                    .then(toggle("phonetic", (c, value) -> c.phonetic = value, "Lautschrift (Pinyin, Romaji, Koreanisch)"))
                    .then(toggle("lautschrift", (c, value) -> c.phonetic = value, "Lautschrift (Pinyin, Romaji, Koreanisch)"))
                    .then(toggle("translate", LyricsInTheSkyClient::setTranslate, "Übersetzung unter der Zeile"))
                    .then(toggle("uebersetzen", LyricsInTheSkyClient::setTranslate, "Übersetzung unter der Zeile"))
                    .then(ClientCommands.literal("monat").executes(context -> {
                        openRecapIn = 1;
                        return 1;
                    }))
                    .then(ClientCommands.literal("recap").executes(context -> {
                        openRecapIn = 1;
                        return 1;
                    }))
                    .then(preload("vorladen"))
                    .then(preload("preload"));
            dispatcher.register(root);
        });
    }

    /**
     * {@code vorladen <link>} (or {@code preload}): the lyrics of a Spotify playlist, album or song fetched ahead of time;
     * {@code vorladen stop} stops, {@code vorladen} alone tells how far it is.
     */
    private static LiteralArgumentBuilder<FabricClientCommandSource> preload(String name) {
        return ClientCommands.literal(name)
                .executes(context -> reply(context, preloader.statusText() + " " + Lang.of(
                        "Vorladen: /skylyrics vorladen <Spotify-Link>, abbrechen: /skylyrics vorladen stop",
                        "Preload: /skylyrics preload <Spotify link>, stop: /skylyrics preload stop")))
                .then(ClientCommands.literal("stop").executes(context -> reply(context, preloader.stop()
                        ? Lang.of("Vorladen wird abgebrochen; was schon geladen ist, bleibt.",
                                "Preloading stops; what is loaded stays.")
                        : Lang.of("Gerade wird nichts vorgeladen.", "Nothing is being preloaded."))))
                .then(ClientCommands.argument("link", StringArgumentType.greedyString())
                        .executes(context -> reply(context, preloader.start(StringArgumentType.getString(context, "link")))));
    }

    /** {@code source <name> <on|off>}: one word time service or extra source at a time. */
    private static LiteralArgumentBuilder<FabricClientCommandSource> sources() {
        LiteralArgumentBuilder<FabricClientCommandSource> node = ClientCommands.literal("source");
        for (String name : SkyLyricsConfig.WORD_SOURCES) {
            node.then(toggle(name, (c, value) -> {
                c.setWordSource(name, value);
                controller.refreshWordTimes();
            }, "Wortzeiten von " + WordSourceInfo.label(name)));
        }
        for (String name : SkyLyricsConfig.EXTRA_SOURCES) {
            node.then(toggle(name, (c, value) -> {
                c.setExtraSource(name, value);
                controller.refreshSources();
            }, "Weitere Quelle " + WordSourceInfo.label(name)));
        }
        return node;
    }

    /** {@code name <value>} for a setting between {@code min} and {@code max}; replies with the value in percent. */
    private static LiteralArgumentBuilder<FabricClientCommandSource> number(String name, float min, float max,
            Setter<Float> setter, String label) {
        return ClientCommands.literal(name)
                .then(ClientCommands.argument("value", FloatArgumentType.floatArg(min, max))
                        .executes(context -> {
                            float value = FloatArgumentType.getFloat(context, "value");
                            return set(context, c -> setter.apply(c, value), Lang.t(label) + " " + Math.round(value * 100) + " %");
                        }));
    }

    private interface Setter<T> {
        void apply(SkyLyricsConfig config, T value);
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> toggle(String name, Setter<Boolean> setter, String label) {
        return ClientCommands.literal(name)
                .then(ClientCommands.literal("on").executes(context -> set(context, c -> setter.apply(c, true),
                        Lang.t(label) + Lang.of(": an", ": on"))))
                .then(ClientCommands.literal("off").executes(context -> set(context, c -> setter.apply(c, false),
                        Lang.t(label) + Lang.of(": aus", ": off"))));
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> choice(String name, List<String> values,
            Setter<String> setter, String label) {
        LiteralArgumentBuilder<FabricClientCommandSource> node = ClientCommands.literal(name);
        for (String value : values) {
            node.then(ClientCommands.literal(value).executes(context -> set(context, c -> setter.apply(c, value),
                    Lang.t(label) + " " + value)));
        }
        return node;
    }

    /** {@code language <auto|de|en>}: the language the mod speaks in, as on the page "Menü". */
    private static LiteralArgumentBuilder<FabricClientCommandSource> language(String code) {
        return ClientCommands.literal(code).executes(context -> set(context, c -> {
            c.language = code;
            c.languageChosen = true;
        }, Lang.of("Sprache: ", "Language: ") + Lang.t(SkyLyricsConfig.LANGUAGE_NAMES.get(code))));
    }

    private static int set(CommandContext<FabricClientCommandSource> context, Consumer<SkyLyricsConfig> change, String feedback) {
        change.accept(config);
        config.save();
        return reply(context, feedback);
    }

    private static int reply(CommandContext<FabricClientCommandSource> context, String text) {
        context.getSource().sendFeedback(prefix().append(Lang.t(text)));
        return 1;
    }
}
