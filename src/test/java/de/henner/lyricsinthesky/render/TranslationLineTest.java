package de.henner.lyricsinthesky.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.SkyLyricsConfig;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import de.henner.lyricsinthesky.lyrics.Translations;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TranslationLineTest {
    @TempDir
    Path dir;

    @AfterEach
    void noTranslations() {
        SubLines.translateWith(null);
    }

    @Test
    void theTranslationShowsUnderItsLineOnlyWhenSwitchedOn() throws Exception {
        Lyrics lyrics = Lyrics.parseLrc("""
                [00:05.00]I know that you are waiting for me
                [00:09.00]And it's all we have in the night
                [00:13.00]We are the ones who never sleep
                """);
        SkyLyricsConfig config = new SkyLyricsConfig();
        Translations translations = new Translations(dir, (text, from, to) -> Optional.of("übersetzt: " + text),
                () -> config.translate, () -> "de");
        SubLines.translateWith(translations);
        assertTrue(SubLines.under(lyrics, 0, config).isEmpty());
        int off = SubLines.version(lyrics, config);
        config.translate = true;
        long deadline = System.currentTimeMillis() + 10_000;
        while (SubLines.under(lyrics, 2, config).isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        List<SubLines.Sub> under = SubLines.under(lyrics, 0, config);
        assertEquals(1, under.size());
        assertEquals(SubLines.Kind.TRANSLATION, under.get(0).kind());
        assertEquals("übersetzt: I know that you are waiting for me", under.get(0).text());
        assertEquals(5_000, under.get(0).timeOf(0, 5_000));
        // The stack lays itself out anew when translations come in or the switch changes.
        assertNotEquals(off, SubLines.version(lyrics, config));
        // In capitals like the lyrics.
        config.uppercase = true;
        assertEquals("ÜBERSETZT: I KNOW THAT YOU ARE WAITING FOR ME", SubLines.under(lyrics, 0, config).get(0).text());
    }
}
