package de.henner.lyricsinthesky.lyrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TranslationsTest {
    @TempDir
    Path dir;

    private static final Lyrics ENGLISH = Lyrics.parseLrc("""
            [00:05.00]I light the lanterns on the hill
            [00:09.00]And you know that I am waiting
            [00:13.00]Never let the light go out
            [00:17.00]I light the lanterns on the hill
            [00:21.00]♪
            [00:25.00]It's all we have, it's all we are
            [00:29.00]And the night is long but we are here
            """);

    /** A stand-in for MyMemory that writes down what it was asked. */
    private static final class Fake implements Translations.Service {
        final List<String> asked = new CopyOnWriteArrayList<>();

        @Override
        public Optional<String> translate(String text, String from, String to) {
            asked.add(from + ">" + to + ":" + text);
            return Optional.of("[" + to + "] " + text);
        }
    }

    private static void waitFor(BooleanSupplier done) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!done.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(done.getAsBoolean(), "timed out");
    }

    @Test
    void aSongIsTranslatedOnceLineByLineAndTheChorusOnlyOnce() throws Exception {
        Fake fake = new Fake();
        Translations translations = new Translations(dir, fake, () -> true, () -> "de");
        waitFor(() -> translations.lineFor(ENGLISH, 6) != null);
        assertEquals("[de] I light the lanterns on the hill", translations.lineFor(ENGLISH, 0));
        assertEquals("[de] I light the lanterns on the hill", translations.lineFor(ENGLISH, 3));
        // A line without words is not sent, and the chorus only once: five lines asked for seven.
        assertNull(translations.lineFor(ENGLISH, 4));
        assertEquals(5, fake.asked.size());
        assertTrue(fake.asked.get(0).startsWith("en>de:"));
        // Shown in capitals, the lines are found by their place.
        Lyrics upper = ENGLISH.mapText(text -> text.toUpperCase(Locale.ROOT));
        assertEquals("[de] Never let the light go out", translations.lineFor(upper, 2));
        assertTrue(translations.version(ENGLISH) > 0);
    }

    @Test
    void aTranslationIsKeptAndNeverAskedForAgain() throws Exception {
        Fake fake = new Fake();
        Translations first = new Translations(dir, fake, () -> true, () -> "de");
        // Done once the last line is there and the run has ended, which is after the song was written to disk.
        waitFor(() -> first.lineFor(ENGLISH, 6) != null && first.status().kind() == Translations.Status.Kind.READY);
        Fake later = new Fake();
        Translations again = new Translations(dir, later, () -> true, () -> "de");
        assertEquals("[de] And you know that I am waiting", again.lineFor(ENGLISH, 1));
        Thread.sleep(200);
        assertTrue(later.asked.isEmpty(), later.asked.toString());
        assertTrue(again.charsToday() > 0);
    }

    @Test
    void songsInTheModsLanguageOrUnclearOnesAreLeftAlone() throws Exception {
        Fake fake = new Fake();
        Translations translations = new Translations(dir, fake, () -> true, () -> "en");
        assertNull(translations.lineFor(ENGLISH, 0));
        Lyrics hum = Lyrics.parseLrc("[00:05.00]Na na na\n[00:09.00]La la la la\n");
        assertNull(translations.lineFor(hum, 0));
        waitFor(() -> translations.status().kind() == Translations.Status.Kind.READY);
        Thread.sleep(200);
        assertTrue(fake.asked.isEmpty(), fake.asked.toString());
    }

    @Test
    void switchedOffNothingIsSent() throws Exception {
        Fake fake = new Fake();
        AtomicBoolean on = new AtomicBoolean(false);
        Translations translations = new Translations(dir, fake, on::get, () -> "de");
        assertNull(translations.lineFor(ENGLISH, 0));
        Thread.sleep(200);
        assertTrue(fake.asked.isEmpty());
        assertEquals(Translations.Status.Kind.OFF, translations.status().kind());
    }

    @Test
    void whenTheDaysFreeAmountIsUsedUpTheRestWaitsForTomorrow() throws Exception {
        Translations.Service limited = (text, from, to) -> {
            throw new Translations.DailyLimit("used up");
        };
        Translations translations = new Translations(dir, limited, () -> true, () -> "de");
        translations.lineFor(ENGLISH, 0);
        waitFor(translations::usedUp);
        assertEquals(Translations.Status.Kind.USED_UP, translations.status().kind());
        assertNull(translations.lineFor(ENGLISH, 0));
    }

    @Test
    void myMemorysAnswersAreRead() {
        MyMemoryClient.Answer ok = MyMemoryClient.parse("{\"responseData\":{\"translatedText\":\"Zünde die Laternen an\","
                + "\"match\":0.85},\"quotaFinished\":false,\"responseStatus\":200,\"matches\":[]}");
        assertEquals("Zünde die Laternen an", ok.text());
        assertEquals(200, ok.status());
        assertFalse(ok.quotaFinished());
        MyMemoryClient.Answer used = MyMemoryClient.parse("{\"responseData\":{\"translatedText\":\"MYMEMORY WARNING: YOU "
                + "USED ALL AVAILABLE FREE TRANSLATIONS FOR TODAY.\"},\"quotaFinished\":true,\"responseStatus\":429}");
        assertTrue(used.quotaFinished());
        MyMemoryClient.Answer wrong = MyMemoryClient.parse("{\"responseData\":{\"translatedText\":\"'XX' IS AN INVALID "
                + "SOURCE LANGUAGE\"},\"quotaFinished\":null,\"responseStatus\":\"403\",\"matches\":\"\"}");
        assertEquals(403, wrong.status());
        assertFalse(wrong.quotaFinished());
    }

    @Test
    void theLanguageOfASongIsToldFromItsWords() {
        assertEquals(Optional.of("en"), LanguageGuess.of(ENGLISH.lines().stream().map(Lyrics.Line::text).toList()));
        assertEquals(Optional.of("de"), LanguageGuess.of(List.of("Ich hab dich nicht vergessen", "Und du bist immer "
                + "noch bei mir", "Wenn die Nacht auf uns fällt", "Ist das alles, was wir sind")));
        assertEquals(Optional.of("es"), LanguageGuess.of(List.of("Quiero que me digas la verdad", "No hay nada en el "
                + "mundo como tu amor", "Y si te vas, me quedo con la luna")));
        assertEquals(Optional.of("ja"), LanguageGuess.of(List.of("君の名前を呼んでいる", "夜空に光る星のように")));
        assertEquals(Optional.of("ko"), LanguageGuess.of(List.of("너를 사랑해", "우리 함께 걸어가")));
        assertEquals(Optional.of("zh-CN"), LanguageGuess.of(List.of("我爱你在这个夜晚", "月亮代表我的心")));
        assertEquals(Optional.empty(), LanguageGuess.of(List.of("Na na na", "Oh oh oh yeah")));
        assertEquals(Optional.empty(), LanguageGuess.of(List.of("♪", "")));
    }

    @Test
    void eachLineIsSentOnceAndOnlyLinesWithWords() {
        assertEquals(List.of("Hello", "World"), Translations.distinct(List.of("Hello", " Hello ", "World", "♪", "", "...")));
    }
}
