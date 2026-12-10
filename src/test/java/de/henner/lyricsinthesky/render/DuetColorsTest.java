package de.henner.lyricsinthesky.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.SkyLyricsConfig;
import de.henner.lyricsinthesky.lyrics.Lyrics;
import java.util.List;
import org.junit.jupiter.api.Test;

class DuetColorsTest {
    @Test
    void theFirstSingerAndLinesSungTogetherKeepThePalette() {
        assertSame(Palette.ROSE, Palette.ROSE.forVoice(0));
        assertSame(Palette.ROSE, Palette.ROSE.forVoice(1));
    }

    @Test
    void theOtherSingersTurnRoundTheColorWheelKeepingBrightness() {
        Palette second = Palette.ROSE.forVoice(2);
        Palette third = Palette.ROSE.forVoice(3);
        assertNotEquals(Palette.ROSE.accentStart, second.accentStart);
        assertNotEquals(second.accentStart, third.accentStart);
        float[] before = Palette.hsv(Palette.ROSE.text);
        float[] after = Palette.hsv(second.text);
        assertEquals(before[2], after[2], 0.02f);
        float turn = (after[0] - before[0] + 1f) % 1f;
        assertEquals(0.42f, turn, 0.02f);
    }

    @Test
    void whiteLettersOfAnotherSingerTakeATintOfTheirAccent() {
        Palette second = Palette.WHITE.forVoice(2);
        assertNotEquals(0xFFFFFF, second.text);
        // Still light enough to read: a tint, not a color of its own.
        float[] hsv = Palette.hsv(second.text);
        assertTrue(hsv[2] > 0.85f && hsv[1] < 0.4f, second.text + "");
    }

    @Test
    void hsvOfPlainColors() {
        assertEquals(0f, Palette.hsv(0xFF0000)[0], 0.001f);
        assertEquals(1f / 3f, Palette.hsv(0x00FF00)[0], 0.001f);
        assertEquals(2f / 3f, Palette.hsv(0x0000FF)[0], 0.001f);
        assertEquals(0f, Palette.hsv(0xFFFFFF)[1], 0.001f);
    }

    @Test
    void underADuetLineItsBackgroundVocalsShowAndOnlyThere() {
        Lyrics lyrics = Lyrics.parseLrc("[00:05.000]<00:05.000>I <00:05.500>light\n[00:09.000]<00:09.000>You "
                + "<00:09.500>keep\n[re:voice 00:05.000 1]\n[re:voice 00:09.000 2]\n[re:bg][00:07.200]<00:07.200>(the "
                + "<00:07.500>way)\n");
        SkyLyricsConfig config = new SkyLyricsConfig();
        List<SubLines.Sub> under = SubLines.under(lyrics, 0, config);
        assertEquals(1, under.size());
        assertEquals(SubLines.Kind.BACKGROUND, under.get(0).kind());
        assertEquals(7_500, under.get(0).timeOf(1, 5_000));
        assertTrue(under.get(0).scale() < 1f && under.get(0).alpha() < 1f);
        assertTrue(SubLines.under(lyrics, 1, config).isEmpty());
        assertSame(Palette.ROSE, SubLines.voiced(Palette.ROSE, lyrics, 0));
        assertEquals(Palette.ROSE.forVoice(2).text, SubLines.voiced(Palette.ROSE, lyrics, 1).text);
        // Lyrics without singers are left as they are.
        Lyrics plain = Lyrics.parseLrc("[00:05.00]I light\n[00:09.00]You keep\n");
        assertSame(Palette.ROSE, SubLines.voiced(Palette.ROSE, plain, 1));
        assertTrue(SubLines.under(plain, 0, config).isEmpty());
    }
}
