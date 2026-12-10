package de.henner.lyricsinthesky.channels;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.henner.lyricsinthesky.SkyLyricsConfig;
import de.henner.lyricsinthesky.channels.Consent.Answer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConsentTest {
    @Test
    void nothingIsAllowedUntilThePlayerSaysSo(@TempDir Path dir) {
        SkyLyricsConfig config = SkyLyricsConfig.load(dir.resolve("lyricsinthesky.json"));
        Consent consent = new Consent(config);
        assertTrue(consent.channelsOn());
        assertFalse(config.serverShareLyrics);
        assertEquals(Answer.ASK, consent.share("lennosmp.de"));
        assertEquals(Answer.ASK, consent.karaoke("lennosmp.de"));
        assertFalse(consent.mayShare("lennosmp.de"));
        assertFalse(consent.mayShareLyrics("lennosmp.de"));
        assertFalse(consent.mayShowKaraoke("lennosmp.de"));
    }

    @Test
    void answersAreKeptPerServerAddressAcrossRestarts(@TempDir Path dir) {
        Path file = dir.resolve("lyricsinthesky.json");
        SkyLyricsConfig config = SkyLyricsConfig.load(file);
        Consent consent = new Consent(config);
        consent.setShare("LennoSMP.de:25565", true);
        consent.setShare("other.net", false);
        consent.setKaraoke("lennosmp.de", false);
        assertEquals(Answer.ALLOWED, consent.share("lennosmp.de"));
        assertEquals(Answer.DENIED, consent.share("other.net"));
        assertEquals(Answer.ASK, consent.share("third.org"));
        assertEquals(Answer.ASK, consent.karaoke("other.net"));
        config.save();
        Consent again = new Consent(SkyLyricsConfig.load(file));
        assertEquals(Answer.ALLOWED, again.share("lennosmp.de"));
        assertEquals(Answer.DENIED, again.share("other.net"));
        assertEquals(Answer.DENIED, again.karaoke("LENNOSMP.DE"));
        assertTrue(again.mayShare("lennosmp.de"));
    }

    @Test
    void theLyricLineNeedsSharingOnThatServerAndItsOwnSwitch(@TempDir Path dir) {
        SkyLyricsConfig config = SkyLyricsConfig.load(dir.resolve("lyricsinthesky.json"));
        Consent consent = new Consent(config);
        config.serverShareLyrics = true;
        assertFalse(consent.mayShareLyrics("lennosmp.de"));
        consent.setShare("lennosmp.de", true);
        assertTrue(consent.mayShareLyrics("lennosmp.de"));
        config.serverShareLyrics = false;
        assertFalse(consent.mayShareLyrics("lennosmp.de"));
        assertTrue(consent.mayShare("lennosmp.de"));
    }

    @Test
    void theMainSwitchGoesAboveEveryAnswerButKeepsThem(@TempDir Path dir) {
        SkyLyricsConfig config = SkyLyricsConfig.load(dir.resolve("lyricsinthesky.json"));
        Consent consent = new Consent(config);
        consent.setShare("lennosmp.de", true);
        consent.setKaraoke("lennosmp.de", true);
        config.serverShareLyrics = true;
        config.serverChannels = false;
        assertFalse(consent.mayShare("lennosmp.de"));
        assertFalse(consent.mayShareLyrics("lennosmp.de"));
        assertFalse(consent.mayShowKaraoke("lennosmp.de"));
        assertEquals(Answer.ALLOWED, consent.share("lennosmp.de"));
        config.serverChannels = true;
        assertTrue(consent.mayShare("lennosmp.de"));
        assertTrue(consent.mayShowKaraoke("lennosmp.de"));
    }

    @Test
    void forgettingMakesEveryServerAskAgain(@TempDir Path dir) {
        SkyLyricsConfig config = SkyLyricsConfig.load(dir.resolve("lyricsinthesky.json"));
        Consent consent = new Consent(config);
        consent.setShare("a.de", true);
        consent.setKaraoke("a.de", true);
        consent.setKaraoke("b.de", false);
        assertEquals(2, consent.remembered());
        assertEquals(2, consent.forgetAll());
        assertEquals(0, consent.remembered());
        assertEquals(Answer.ASK, consent.share("a.de"));
        assertEquals(Answer.ASK, consent.karaoke("b.de"));
    }

    @Test
    void serverAddressesAreKeyedAsTypedWithoutTheStandardPort() {
        assertEquals("lennosmp.de", Consent.key("LennoSMP.de"));
        assertEquals("lennosmp.de", Consent.key(" lennosmp.de:25565 "));
        assertEquals("lennosmp.de", Consent.key("lennosmp.de."));
        assertEquals("play.example.com:25566", Consent.key("play.example.com:25566"));
        assertEquals("192.168.178.20:51234", Consent.key("192.168.178.20:51234"));
        assertEquals("[::1]", Consent.key("[::1]:25565"));
        assertEquals(Consent.LOCAL, Consent.key(null));
        assertEquals(Consent.LOCAL, Consent.key("  "));
        assertEquals(Consent.LOCAL, Consent.key(":25565"));
        assertEquals("lennosmp.de", Consent.key(Consent.key("LennoSMP.de:25565")));
    }

    @Test
    void aHandEditedFileWithEmptyAnswersStillLoads(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("lyricsinthesky.json");
        Files.writeString(file, "{\"serverShare\": {\"a.de\": true, \"b.de\": null, \"\": false}, \"serverEvents\": null}",
                StandardCharsets.UTF_8);
        SkyLyricsConfig config = SkyLyricsConfig.load(file);
        assertEquals(Map.of("a.de", true), config.serverShare);
        assertEquals(Map.of(), config.serverEvents);
        assertTrue(config.serverChannels);
        Consent consent = new Consent(config);
        consent.setKaraoke("a.de", true);
        assertEquals(Answer.ALLOWED, consent.karaoke("a.de"));
    }
}
