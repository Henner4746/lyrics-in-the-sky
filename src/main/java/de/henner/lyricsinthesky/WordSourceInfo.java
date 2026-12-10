package de.henner.lyricsinthesky;

/** What the player is told about each word time service and each extra source: its name and, honestly, what it gets. */
public final class WordSourceInfo {
    private WordSourceInfo() {}

    public static String label(String name) {
        return switch (name) {
            case "deezer" -> "Deezer";
            case "lyricsplus" -> "LyricsPlus";
            case "netease" -> "NetEase";
            case "kugou" -> "Kugou";
            case "synclrc" -> "SyncLRC";
            case "betterlyrics" -> "Better Lyrics";
            case "amll" -> "AMLL TTML DB";
            case "qqmusic" -> "QQ Music";
            case "neteaselines" -> "NetEase (Zeilen)";
            case "lyricsovh" -> "lyrics.ovh";
            default -> name;
        };
    }

    /** The source's name as the status names it, without notes such as "(Zeilen)". */
    public static String shortLabel(String name) {
        return switch (name) {
            case "neteaselines" -> "NetEase";
            case "amll" -> "AMLL";
            default -> label(name);
        };
    }

    public static String hint(String name) {
        return switch (name) {
            case "deezer" -> "Deezer hat zu vielen Songs Wortzeiten (von Musixmatch, wie Spotify) und passte in Tests am "
                    + "häufigsten. Inoffiziell über den Web-Player mit anonymer Sitzung, ohne Konto. Bekommt Künstler und Titel.";
            case "lyricsplus" -> "LyricsPlus, der Server der Erweiterung YouLy+, liest Wortzeiten von Apple Music und "
                    + "QQ Music. Inoffiziell. Bekommt Titel, Künstler, Album und Länge.";
            case "netease" -> "NetEase Cloud Music (China) hat Wortzeiten auch zu vielen westlichen Songs. Inoffiziell, "
                    + "ohne Konto. Bekommt Künstler und Titel.";
            case "kugou" -> "Kugou Music (China) hat Wortzeiten, oft dieselben wie QQ Music. Inoffiziell, ohne Konto. "
                    + "Bekommt Künstler, Titel und Länge.";
            case "synclrc" -> "SyncLRC ist eine freie Lyrics-API mit Karaoke-Zeiten pro Wort, vor allem für bekannte Songs. "
                    + "Ohne Konto. Bekommt Künstler, Titel, Album und Länge.";
            case "betterlyrics" -> "Better Lyrics (Server der gleichnamigen Erweiterung) hat Wortzeiten meist von Apple Music, "
                    + "ohne Schlüssel nur für Songs, die es schon gespeichert hat. Bekommt Titel, Künstler, Album, Länge.";
            case "amll" -> "Offene Sammlung wortgenauer Songtexte auf GitHub (AMLL TTML DB), vor allem chinesische und "
                    + "japanische Songs. Das Verzeichnis lädt die Mod einmal am Tag und sucht darin auf deinem PC.";
            case "qqmusic" -> "QQ Music (China) springt mit Zeilen ein, wenn sonst niemand den Song mit Zeiten hat. "
                    + "Inoffiziell, ohne Konto. Bekommt Künstler und Titel.";
            case "neteaselines" -> "NetEase Cloud Music springt mit Zeilen ein, wenn sonst niemand den Song mit Zeiten hat. "
                    + "Inoffiziell, ohne Konto. Bekommt Künstler und Titel.";
            case "lyricsovh" -> "lyrics.ovh hat den Text ohne Zeiten; er wird über den Song verteilt (≈), wenn niemand "
                    + "Zeiten hat. Freie API, ohne Konto. Bekommt Künstler und Titel.";
            default -> "";
        };
    }
}
