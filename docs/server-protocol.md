# Lyrics in the Sky – server protocol, version 1

[Deutsche Fassung](server-protocol.de.md)

For server owners who want to see what players with the mod are listening to (in the tab list, with `/np`) or play a
song for everyone whose lyrics then run in every player's sky. Paper, Spigot and Fabric servers can all do it: it is
three plugin channels with a little JSON.

**Status:** test build, not released yet. Version 1 of the protocol is meant to stay; later additions come as new
fields, which version 1 servers simply ignore.

## In short

| Channel | Direction | What |
|---|---|---|
| `lyricsinthesky:hello` | server → mod, then mod → server | the server says hello first; the mod answers with its version and what the player allowed |
| `lyricsinthesky:nowplaying` | mod → server | what plays: artist, title, album, length, position, playing or paused |
| `lyricsinthesky:event` | both ways | from the mod: a song starts, the line being sung, a song Hörgenau learned; from the server: a karaoke song |

- **Every message is one JSON object**, sent as its bare UTF-8 bytes, without a length in front. In a Bukkit or Paper
  plugin that is `json.getBytes(UTF_8)` and `new String(message, UTF_8)`.
- **Every message has `"v": 1`**, the protocol version. Fields a side does not know are ignored.
- **The mod sends nothing at all before the server's hello.** On servers that never say hello it is silent.
- **Nothing about the player goes out before they allowed it on your server.** The mod asks them once in chat; the
  answer is kept per server address. Until then, and after a "No", your server only gets the answer to its hello.
- **Never trust what arrives**: any client can send anything on these channels. Check types and cut long texts.
- The mod drops messages from the server that are bigger than 16 KiB or not readable, and logs a few of them.

## Handshake: `lyricsinthesky:hello`

The server says hello as soon as the mod can hear it, which is when the client registers the channel (in Paper:
`PlayerRegisterChannelEvent` for `lyricsinthesky:hello`; a message sent in `PlayerJoinEvent` can come too early and is
dropped by the server).

```json
{"v": 1, "features": ["nowplaying", "events"]}
```

| Field | Meaning |
|---|---|
| `v` | protocol version of the server, a whole number ≥ 1. A newer server still gets answered in version 1. |
| `features` | optional: what the server wants to read. `nowplaying` – the channel of that name; `events` – the mod's events. Without the field (a bare `{"v": 1}`) it wants both. An empty list wants nothing from the player: then the mod does not ask them, but karaoke still works. |

The mod answers right away on the same channel:

```json
{"v": 1, "mod": "1.4.0+mc26.3", "share": false, "lyrics": false, "karaoke": false}
```

| Field | Meaning |
|---|---|
| `mod` | the mod's version and Minecraft version |
| `share` | the player allowed your server to see what they listen to: `nowplaying` and events follow |
| `lyrics` | the line being sung comes along too (the player's own switch, off by default) |
| `karaoke` | the player allowed your server's karaoke songs in their sky |

The mod sends this answer again whenever the player changes one of these choices. **When `share` turns `false`, take
down what you show of that player** (tab list, `/np`). When the player switches the server channels off entirely, this
answer with everything `false` is the last thing your server hears from them. A second hello from your server (after a
plugin reload) is answered again and followed by the current song.

## What plays: `lyricsinthesky:nowplaying` (mod → server)

Only on servers the player allowed, and only when your hello wants `nowplaying`.

```json
{"v": 1, "artist": "Daft Punk", "title": "One More Time", "album": "Discovery",
 "durationMs": 320357, "positionMs": 42000, "playing": true}
```

| Field | Meaning |
|---|---|
| `artist`, `title`, `album` | as the player's music app reports them; `album` may be empty; at most 200 characters each. In streamer mode explicit words are hidden as on the player's screen. |
| `durationMs` | length of the song in milliseconds, 0 for a livestream |
| `positionMs` | where the song was when the message was sent; while `playing`, count on from there yourself |
| `playing` | `true` playing, `false` paused |
| `line` | only with the player's lyrics sharing on: the line being sung right then, at most 300 characters |

When nothing plays (the music stopped, the app closed):

```json
{"v": 1, "playing": false}
```

It is sent right after the handshake (or after the player allowed it), and then **when the song changes, pauses,
resumes or jumps by more than 3 seconds** – at most once every 3 seconds. What changes in between goes out together
when it is due, so a quick pause and resume may not be told at all. There is no regular resend; count the position on
yourself.

Never sent: account names, Spotify or other IDs, which app plays, anything about the player's PC.

## Events: `lyricsinthesky:event`

### From the mod (only on allowed servers whose hello wants `events`)

```json
{"v": 1, "type": "song_start", "artist": "Daft Punk", "title": "One More Time", "durationMs": 320357}
{"v": 1, "type": "line", "index": 12, "text": "One more time, we're gonna celebrate"}
{"v": 1, "type": "learned", "artist": "ABBA", "title": "Waterloo"}
```

| Type | When |
|---|---|
| `song_start` | a new song starts playing (not the one already playing when sharing began); at most every 3 seconds |
| `line` | the line being sung changes; **only with the player's lyrics sharing on**; `index` counts the lines of the song's lyrics from 0. At most once a second: lines sung faster are skipped to the one sung then. |
| `learned` | Hörgenau, the mod's optional speech AI, learned the words of a song by listening, so it now runs word by word |

The lyrics have no chorus marks, so there is no chorus event; a line that comes again has the same `text`.

### From the server: karaoke

A song for everyone: the mod finds its lyrics itself (as for the player's own music, from LRCLIB and the other
sources) and shows them in the sky, in sync. **The sound is yours** – a music plugin, a resource pack sound, a note
block song. Send it to each player with the mod after their handshake:

```json
{"v": 1, "type": "karaoke", "artist": "ABBA", "title": "Waterloo", "album": "Waterloo",
 "durationMs": 168000, "startInMs": 5000}
```

| Field | Meaning |
|---|---|
| `artist`, `title` | required; spelled as on streaming services, so the lyrics are found |
| `album` | optional, helps to find the right version |
| `durationMs` | required, the song's real length (1 ms to 1 hour); lyrics are only taken when their length fits within a few seconds |
| `startInMs` | in how many ms the song starts, counted from when the message arrives; 0 or missing: now; negative: it started that long ago (for late joiners). At most 10 minutes ahead. |

The start is counted on the player's own clock from the moment the message arrives, so no clocks have to agree; only
the network delay (usually a few dozen ms) counts.

```json
{"v": 1, "type": "karaoke_stop"}
```

ends it early. It also ends on its own after `durationMs` and when the player leaves.

The first time on a server, the mod asks the player in chat whether your server may show songs in their sky; the song
starts for them as soon as they click Allow, at the right position. Players who said No never see them. A new karaoke
song is taken at most every 5 seconds. Lyrics lookups have to be on in the mod (they are by default).

Events of other types are ignored, so later versions can add some.

## What the player sees and can change

- On the first hello of a server that wants something: *"This server (lennosmp.de) wants to see what you are listening
  to – [Allow] [No]"* (in German or English, like the mod). Allow and No are kept per server address, as typed in the
  server list (`LennoSMP.de:25565` and `lennosmp.de` are one server).
- `/skylyrics server` – status: does this server speak the protocol, what is allowed.
- `/skylyrics server allow` · `deny` – what plays, for the server the player is on.
- `/skylyrics server lyrics on` · `off` – the line being sung as well (off by default, for all allowed servers).
- `/skylyrics server events allow` · `deny` – karaoke songs from this server.
- `/skylyrics server off` · `on` – the main switch: off, the mod ignores every server and sends nothing at all.
- `/skylyrics server forget` – forget all answers; every server asks again.

## Example: a minimal Paper plugin

Shows *♪ Artist – Title* in the tab list, answers `/np` and can start a karaoke song. Gson comes with Paper.

```java
package de.lennosmp.lyrics;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

public final class LyricsBridge extends JavaPlugin implements Listener, PluginMessageListener {
    static final String HELLO = "lyricsinthesky:hello";
    static final String NOWPLAYING = "lyricsinthesky:nowplaying";
    static final String EVENT = "lyricsinthesky:event";

    /** What each player shares right now; only players who allowed it ever get in here. */
    private final Map<UUID, String> playing = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        var messenger = getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(this, HELLO);
        messenger.registerOutgoingPluginChannel(this, EVENT);
        messenger.registerIncomingPluginChannel(this, HELLO, this);
        messenger.registerIncomingPluginChannel(this, NOWPLAYING, this);
        messenger.registerIncomingPluginChannel(this, EVENT, this);
        getServer().getPluginManager().registerEvents(this, this);
    }

    /** The mod registers its channels right after joining: say hello as soon as it listens. */
    @EventHandler
    public void onRegister(PlayerRegisterChannelEvent event) {
        if (event.getChannel().equals(HELLO)) {
            send(event.getPlayer(), HELLO, "{\"v\":1,\"features\":[\"nowplaying\",\"events\"]}");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        playing.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        try {
            JsonObject json = JsonParser.parseString(new String(message, StandardCharsets.UTF_8)).getAsJsonObject();
            switch (channel) {
                // The mod's answer to our hello; "share": false means take down what we show.
                case HELLO -> {
                    if (!bool(json, "share")) {
                        clear(player);
                    }
                }
                case NOWPLAYING -> {
                    if (json.has("title") && bool(json, "playing")) {
                        String song = text(json, "artist") + " – " + text(json, "title");
                        playing.put(player.getUniqueId(), song);
                        player.playerListName(Component.text(player.getName() + "  ♪ " + song));
                    } else {
                        clear(player);
                    }
                }
                // "song_start", "line" (only if the player shares lyrics) and "learned".
                case EVENT -> getLogger().fine(player.getName() + ": " + text(json, "type"));
                default -> { }
            }
        } catch (RuntimeException e) {
            // Anything can arrive on these channels: never trust a client.
        }
    }

    /** /np (declared in plugin.yml): what you share right now. */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player player) {
            String song = playing.get(player.getUniqueId());
            player.sendMessage(song == null ? "Nothing shared right now." : "♪ " + song);
        }
        return true;
    }

    /** A song for everyone with the mod, starting in startInMs; play the sound yourself. */
    public void karaoke(String artist, String title, long durationMs, long startInMs) {
        JsonObject event = new JsonObject();
        event.addProperty("v", 1);
        event.addProperty("type", "karaoke");
        event.addProperty("artist", artist);
        event.addProperty("title", title);
        event.addProperty("durationMs", durationMs);
        event.addProperty("startInMs", startInMs);
        for (Player player : getServer().getOnlinePlayers()) {
            if (player.getListeningPluginChannels().contains(EVENT)) {
                send(player, EVENT, event.toString());
            }
        }
    }

    private void clear(Player player) {
        playing.remove(player.getUniqueId());
        player.playerListName(null);
    }

    private void send(Player player, String channel, String json) {
        player.sendPluginMessage(this, channel, json.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean bool(JsonObject json, String name) {
        return json.has(name) && json.get(name).isJsonPrimitive() && json.get(name).getAsBoolean();
    }

    private static String text(JsonObject json, String name) {
        String value = json.has(name) && json.get(name).isJsonPrimitive() ? json.get(name).getAsString() : "";
        return value.length() > 64 ? value.substring(0, 64) : value;
    }
}
```

On a **Fabric server**, register the three payload types for both directions with a codec that reads all remaining
bytes as UTF-8 and writes the bytes of the text, nothing else; then it is the same.

## Trying it out

- `/skylyrics server` on the client shows whether the server's hello arrived and what is allowed.
- The client log (`logs/latest.log`) has a line *"Server … said hello on the Lyrics in the Sky channels"* and the
  first few unreadable messages.
- Questions and wishes: [issue #1](https://github.com/Henner4746/lyrics-in-the-sky/issues/1) or the Discord.
