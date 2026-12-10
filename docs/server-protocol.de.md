# Lyrics in the Sky – Server-Protokoll, Version 1

[English version](server-protocol.md)

Für Server-Betreiber, die sehen wollen, was Spieler mit der Mod gerade hören (in der Tabliste, mit `/np`), oder einen
Song für alle abspielen wollen, dessen Text dann bei jedem Spieler am Himmel läuft. Paper-, Spigot- und Fabric-Server
können das: Es sind drei Plugin-Kanäle mit ein bisschen JSON.

**Stand:** Testbau, noch nicht veröffentlicht. Version 1 des Protokolls soll bleiben; spätere Erweiterungen kommen als
neue Felder, die Server mit Version 1 einfach übergehen.

## Kurz

| Kanal | Richtung | Was |
|---|---|---|
| `lyricsinthesky:hello` | Server → Mod, dann Mod → Server | der Server meldet sich zuerst; die Mod antwortet mit ihrer Version und dem, was der Spieler erlaubt hat |
| `lyricsinthesky:nowplaying` | Mod → Server | was läuft: Interpret, Titel, Album, Länge, Position, läuft oder pausiert |
| `lyricsinthesky:event` | beide Richtungen | von der Mod: ein Song beginnt, die gesungene Zeile, ein Song, den Hörgenau gelernt hat; vom Server: ein Karaoke-Song |

- **Jede Nachricht ist ein JSON-Objekt**, gesendet als seine bloßen UTF-8-Bytes, ohne Länge davor. In einem Bukkit-
  oder Paper-Plugin also `json.getBytes(UTF_8)` und `new String(message, UTF_8)`.
- **Jede Nachricht hat `"v": 1`**, die Protokollversion. Felder, die eine Seite nicht kennt, übergeht sie.
- **Vor dem Hello des Servers sendet die Mod überhaupt nichts.** Auf Servern, die sich nie melden, bleibt sie still.
- **Nichts über den Spieler geht raus, bevor er es auf deinem Server erlaubt hat.** Die Mod fragt ihn einmal im Chat;
  die Antwort gilt pro Serveradresse. Bis dahin, und nach einem „Nein“, bekommt dein Server nur die Antwort auf sein
  Hello.
- **Trau nichts, was ankommt**: Jeder Client kann auf diesen Kanälen alles schicken. Typen prüfen, lange Texte kürzen.
- Nachrichten vom Server über 16 KiB oder unlesbare verwirft die Mod und schreibt die ersten davon ins Log.

## Handshake: `lyricsinthesky:hello`

Der Server meldet sich, sobald die Mod zuhören kann, also wenn der Client den Kanal anmeldet (in Paper:
`PlayerRegisterChannelEvent` für `lyricsinthesky:hello`; eine Nachricht aus dem `PlayerJoinEvent` kann zu früh kommen
und wird dann vom Server verworfen).

```json
{"v": 1, "features": ["nowplaying", "events"]}
```

| Feld | Bedeutung |
|---|---|
| `v` | Protokollversion des Servers, eine ganze Zahl ≥ 1. Ein neuerer Server bekommt trotzdem eine Antwort in Version 1. |
| `features` | optional: was der Server lesen will. `nowplaying` – der gleichnamige Kanal; `events` – die Events der Mod. Ohne das Feld (ein bloßes `{"v": 1}`) will er beides. Eine leere Liste will nichts vom Spieler: Dann fragt die Mod ihn nicht, Karaoke geht trotzdem. |

Die Mod antwortet sofort auf demselben Kanal:

```json
{"v": 1, "mod": "1.4.0+mc26.3", "share": false, "lyrics": false, "karaoke": false}
```

| Feld | Bedeutung |
|---|---|
| `mod` | Version der Mod und Minecraft-Version |
| `share` | der Spieler hat deinem Server erlaubt zu sehen, was er hört: `nowplaying` und Events folgen |
| `lyrics` | die gesungene Zeile kommt mit (ein eigener Schalter des Spielers, standardmäßig aus) |
| `karaoke` | der Spieler hat die Karaoke-Songs deines Servers an seinem Himmel erlaubt |

Diese Antwort schickt die Mod erneut, sobald der Spieler eine dieser Entscheidungen ändert. **Wird `share` zu `false`,
nimm herunter, was du von diesem Spieler zeigst** (Tabliste, `/np`). Schaltet der Spieler die Server-Kanäle ganz aus,
ist diese Antwort mit allem auf `false` das Letzte, was dein Server von ihm hört. Ein zweites Hello deines Servers (nach
einem Plugin-Reload) wird erneut beantwortet, danach kommt der aktuelle Song.

## Was läuft: `lyricsinthesky:nowplaying` (Mod → Server)

Nur auf Servern, die der Spieler erlaubt hat, und nur, wenn dein Hello `nowplaying` will.

```json
{"v": 1, "artist": "Daft Punk", "title": "One More Time", "album": "Discovery",
 "durationMs": 320357, "positionMs": 42000, "playing": true}
```

| Feld | Bedeutung |
|---|---|
| `artist`, `title`, `album` | wie das Musikprogramm des Spielers sie meldet; `album` kann leer sein; je höchstens 200 Zeichen. Im Streamer-Modus sind explizite Wörter versteckt wie auf dem Bildschirm des Spielers. |
| `durationMs` | Länge des Songs in Millisekunden, 0 bei einem Livestream |
| `positionMs` | wo der Song beim Senden war; solange `playing`, zählst du selbst weiter |
| `playing` | `true` läuft, `false` pausiert |
| `line` | nur, wenn der Spieler das Teilen der Songzeile eingeschaltet hat: die Zeile, die gerade gesungen wird, höchstens 300 Zeichen |

Wenn nichts läuft (Musik aus, Programm zu):

```json
{"v": 1, "playing": false}
```

Gesendet wird gleich nach dem Handshake (oder nachdem der Spieler es erlaubt hat) und dann, **wenn der Song wechselt,
pausiert, weiterläuft oder um mehr als 3 Sekunden springt** – höchstens einmal alle 3 Sekunden. Was sich dazwischen
ändert, geht zusammen raus, sobald es fällig ist; ein kurzes Pausieren und Weiterspielen kommt also womöglich gar nicht
an. Regelmäßig neu gesendet wird nicht; zähl die Position selbst weiter.

Nie gesendet: Kontonamen, Spotify- oder andere IDs, welches Programm spielt, irgendetwas über den PC des Spielers.

## Events: `lyricsinthesky:event`

### Von der Mod (nur auf erlaubten Servern, deren Hello `events` will)

```json
{"v": 1, "type": "song_start", "artist": "Daft Punk", "title": "One More Time", "durationMs": 320357}
{"v": 1, "type": "line", "index": 12, "text": "One more time, we're gonna celebrate"}
{"v": 1, "type": "learned", "artist": "ABBA", "title": "Waterloo"}
```

| Typ | Wann |
|---|---|
| `song_start` | ein neuer Song beginnt (nicht der, der beim Erlauben schon lief); höchstens alle 3 Sekunden |
| `line` | die gesungene Zeile wechselt; **nur mit eingeschaltetem Teilen der Songzeile**; `index` zählt die Zeilen des Songtexts ab 0. Höchstens einmal pro Sekunde: schneller gesungene Zeilen werden übersprungen bis zu der, die dann läuft. |
| `learned` | Hörgenau, die optionale Sprach-KI der Mod, hat die Wörter eines Songs durch Mithören gelernt; er läuft jetzt Wort für Wort |

Die Songtexte haben keine Refrain-Markierung, deshalb gibt es kein Refrain-Event; eine Zeile, die wiederkommt, hat
denselben `text`.

### Vom Server: Karaoke

Ein Song für alle: Die Mod sucht den Songtext selbst (wie bei der eigenen Musik des Spielers, bei LRCLIB und den
weiteren Quellen) und zeigt ihn synchron am Himmel. **Den Ton lieferst du** – ein Musik-Plugin, ein Sound aus dem
Ressourcenpaket, ein Notenblock-Song. Schick es jedem Spieler mit der Mod nach seinem Handshake:

```json
{"v": 1, "type": "karaoke", "artist": "ABBA", "title": "Waterloo", "album": "Waterloo",
 "durationMs": 168000, "startInMs": 5000}
```

| Feld | Bedeutung |
|---|---|
| `artist`, `title` | Pflicht; geschrieben wie bei Streamingdiensten, damit der Songtext gefunden wird |
| `album` | optional, hilft, die richtige Version zu finden |
| `durationMs` | Pflicht, die echte Länge des Songs (1 ms bis 1 Stunde); Songtexte werden nur genommen, wenn ihre Länge auf wenige Sekunden passt |
| `startInMs` | in wie vielen ms der Song beginnt, ab Ankunft der Nachricht; 0 oder fehlt: jetzt; negativ: er läuft schon so lange (für Spieler, die später kommen). Höchstens 10 Minuten voraus. |

Der Start wird mit der Uhr des Spielers ab Ankunft der Nachricht gezählt, keine Uhren müssen übereinstimmen; nur die
Netzlaufzeit (meist ein paar Dutzend ms) zählt.

```json
{"v": 1, "type": "karaoke_stop"}
```

beendet es vorzeitig. Von selbst endet es nach `durationMs` und wenn der Spieler den Server verlässt.

Beim ersten Mal auf einem Server fragt die Mod den Spieler im Chat, ob dein Server Songs an seinem Himmel zeigen darf;
der Song startet für ihn, sobald er auf Erlauben klickt, an der richtigen Stelle. Wer Nein gesagt hat, sieht sie nie.
Einen neuen Karaoke-Song nimmt die Mod höchstens alle 5 Sekunden. Die Songtext-Suche muss in der Mod an sein (ist sie
von Anfang an).

Events anderer Typen werden übergangen, so können spätere Versionen welche dazubringen.

## Was der Spieler sieht und ändern kann

- Beim ersten Hello eines Servers, der etwas will: *„Dieser Server (lennosmp.de) möchte sehen, was du gerade hörst –
  [Erlauben] [Nein]“* (auf Deutsch oder Englisch, wie die Mod). Erlauben und Nein gelten pro Serveradresse, wie sie in
  der Serverliste steht (`LennoSMP.de:25565` und `lennosmp.de` sind ein Server).
- `/skylyrics server` – Stand: spricht dieser Server das Protokoll, was ist erlaubt.
- `/skylyrics server allow` · `deny` – was läuft, für den Server, auf dem man gerade ist.
- `/skylyrics server lyrics on` · `off` – auch die gesungene Zeile (standardmäßig aus, für alle erlaubten Server).
- `/skylyrics server events allow` · `deny` – Karaoke-Songs dieses Servers.
- `/skylyrics server off` · `on` – der Hauptschalter: aus, und die Mod übergeht jeden Server und sendet gar nichts.
- `/skylyrics server forget` – alle Antworten vergessen; jeder Server fragt wieder.

## Beispiel: ein kleines Paper-Plugin

Das Codebeispiel steht in der [englischen Fassung](server-protocol.md#example-a-minimal-paper-plugin): Es zeigt
*♪ Interpret – Titel* in der Tabliste, beantwortet `/np` und kann einen Karaoke-Song starten. Gson bringt Paper mit.
Das Wichtigste daraus:

```java
// In onEnable: Kanäle anmelden.
var messenger = getServer().getMessenger();
messenger.registerOutgoingPluginChannel(this, "lyricsinthesky:hello");
messenger.registerOutgoingPluginChannel(this, "lyricsinthesky:event");
messenger.registerIncomingPluginChannel(this, "lyricsinthesky:hello", this);
messenger.registerIncomingPluginChannel(this, "lyricsinthesky:nowplaying", this);
messenger.registerIncomingPluginChannel(this, "lyricsinthesky:event", this);

// Hello, sobald die Mod zuhört.
@EventHandler
public void onRegister(PlayerRegisterChannelEvent event) {
    if (event.getChannel().equals("lyricsinthesky:hello")) {
        event.getPlayer().sendPluginMessage(this, "lyricsinthesky:hello",
                "{\"v\":1,\"features\":[\"nowplaying\",\"events\"]}".getBytes(StandardCharsets.UTF_8));
    }
}

// Lesen: jede Nachricht ist ein JSON-Objekt in UTF-8.
@Override
public void onPluginMessageReceived(String channel, Player player, byte[] message) {
    try {
        JsonObject json = JsonParser.parseString(new String(message, StandardCharsets.UTF_8)).getAsJsonObject();
        // "lyricsinthesky:nowplaying": artist, title, album, durationMs, positionMs, playing (, line)
        // "lyricsinthesky:hello": die Antwort der Mod; "share": false heißt herunternehmen, was du zeigst
    } catch (RuntimeException e) {
        // Auf diesen Kanälen kann alles ankommen: Clients nie trauen.
    }
}
```

Auf einem **Fabric-Server** meldest du die drei Payload-Typen für beide Richtungen an, mit einem Codec, der alle
restlichen Bytes als UTF-8 liest und die Bytes des Textes schreibt, sonst nichts; dann ist es dasselbe.

## Ausprobieren

- `/skylyrics server` im Client zeigt, ob das Hello des Servers angekommen ist und was erlaubt ist.
- Im Client-Log (`logs/latest.log`) steht eine Zeile *„Server … said hello on the Lyrics in the Sky channels“* und die
  ersten unlesbaren Nachrichten.
- Fragen und Wünsche: [Issue #1](https://github.com/Henner4746/lyrics-in-the-sky/issues/1) oder der Discord.
