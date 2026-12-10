package de.henner.lyricsinthesky.lyrics;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Which language a song is sung in, told on this PC from its words alone: Chinese, Japanese and Korean by their letters,
 * the languages written in Latin letters by how many of their most common little words the song has. Good enough to
 * decide whether a song needs a translation at all; nothing is sent anywhere for it.
 */
public final class LanguageGuess {
    /** A song needs this many of a language's little words before it counts as sung in it. */
    static final int MIN_HITS = 6;
    /** ... and this many times as many as the next language, so a mixed or unclear song is left alone. */
    static final double MARGIN = 1.6;
    /** At least this share of the letters in a script for a song to be in that script's language. */
    static final double SCRIPT_SHARE = 0.25;

    /** Little words that are common in a language and rare in the others, as written in lyrics. */
    private static final Map<String, Set<String>> STOPWORDS = Map.of(
            "en", Set.of("the", "and", "you", "i", "me", "my", "is", "it", "to", "of", "in", "that", "your", "on", "we",
                    "what", "with", "this", "be", "are", "was", "just", "all", "know", "when", "but", "she", "he", "they",
                    "can't", "don't", "i'm", "it's", "you're", "love", "never", "now"),
            "de", Set.of("ich", "und", "die", "der", "das", "nicht", "du", "ist", "mich", "mir", "dich", "dir", "wir",
                    "ein", "eine", "auf", "mit", "sich", "auch", "noch", "nur", "wie", "was", "wenn", "aber", "zu", "den",
                    "dem", "im", "bin", "bist", "sind", "hab", "kein", "immer", "doch", "mein", "dein"),
            "es", Set.of("que", "el", "la", "los", "las", "de", "y", "en", "un", "una", "no", "me", "te", "mi", "tu",
                    "por", "con", "para", "como", "pero", "yo", "es", "lo", "se", "más", "si", "quiero", "amor"),
            "fr", Set.of("je", "tu", "le", "la", "les", "et", "est", "pas", "que", "qui", "une", "un", "des", "dans",
                    "pour", "mais", "moi", "toi", "nous", "vous", "il", "elle", "ce", "c'est", "j'ai", "suis", "avec"),
            "it", Set.of("che", "il", "di", "e", "non", "la", "un", "una", "per", "sono", "mi", "ti", "io", "tu", "con",
                    "ma", "come", "più", "anche", "questo", "gli", "del", "della", "sei", "amore"),
            "pt", Set.of("que", "eu", "você", "não", "de", "e", "o", "a", "um", "uma", "com", "para", "meu", "minha",
                    "seu", "mas", "do", "da", "em", "tão", "nós", "é", "sou", "estou", "coração"),
            "nl", Set.of("ik", "je", "het", "een", "en", "de", "niet", "is", "van", "dat", "jij", "mijn", "maar", "wat",
                    "met", "voor", "ze", "zijn", "wij", "wel", "nog", "naar", "ook", "jou", "mij"));

    private LanguageGuess() {}

    /**
     * The language of the lines as a two-letter code ({@code en}, {@code de}, {@code es}, {@code fr}, {@code it},
     * {@code pt}, {@code nl}, {@code ja}, {@code ko}) or {@code zh-CN}; empty when it cannot be told.
     */
    public static Optional<String> of(List<String> lines) {
        int han = 0;
        int kana = 0;
        int hangul = 0;
        int letters = 0;
        for (String line : lines) {
            for (int i = 0; i < line.length(); ) {
                int codepoint = line.codePointAt(i);
                i += Character.charCount(codepoint);
                if (!Character.isLetter(codepoint)) {
                    continue;
                }
                letters++;
                Character.UnicodeScript script = Character.UnicodeScript.of(codepoint);
                switch (script) {
                    case HAN -> han++;
                    case HIRAGANA, KATAKANA -> kana++;
                    case HANGUL -> hangul++;
                    default -> { }
                }
            }
        }
        if (letters == 0) {
            return Optional.empty();
        }
        // Japanese is written with Chinese characters too; kana tell it apart.
        if (hangul >= SCRIPT_SHARE * letters) {
            return Optional.of("ko");
        }
        if (kana >= SCRIPT_SHARE * letters * 0.4 && kana + han >= SCRIPT_SHARE * letters) {
            return Optional.of("ja");
        }
        if (han >= SCRIPT_SHARE * letters) {
            return Optional.of("zh-CN");
        }
        String best = null;
        int bestHits = 0;
        int secondHits = 0;
        for (Map.Entry<String, Set<String>> language : STOPWORDS.entrySet()) {
            int hits = 0;
            for (String line : lines) {
                for (String word : line.toLowerCase(Locale.ROOT).replace('’', '\'').split("[^\\p{L}']+")) {
                    if (language.getValue().contains(word)) {
                        hits++;
                    }
                }
            }
            if (hits > bestHits) {
                secondHits = bestHits;
                bestHits = hits;
                best = language.getKey();
            } else if (hits > secondHits) {
                secondHits = hits;
            }
        }
        if (best == null || bestHits < MIN_HITS || bestHits < MARGIN * secondHits) {
            return Optional.empty();
        }
        return Optional.of(best);
    }
}
