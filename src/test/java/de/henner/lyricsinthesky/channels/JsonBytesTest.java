package de.henner.lyricsinthesky.channels;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class JsonBytesTest {
    @Test
    void theJsonGoesAsBareUtf8BytesWithoutALengthInFront() {
        String json = "{\"v\":1,\"title\":\"Für Elise 🎹\"}";
        ByteBuf buf = Unpooled.buffer();
        JsonBytes.write(buf, json);
        // What a Paper plugin gets in onPluginMessageReceived: exactly json.getBytes(UTF_8).
        assertArrayEquals(json.getBytes(StandardCharsets.UTF_8), ByteBufUtil.getBytes(buf));
        assertEquals(json, JsonBytes.read(buf));
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void aPluginMessageAsPaperSendsItIsRead() {
        byte[] message = "{\"v\":1,\"features\":[\"nowplaying\"]}".getBytes(StandardCharsets.UTF_8);
        String json = JsonBytes.read(Unpooled.wrappedBuffer(message));
        assertEquals(java.util.Set.of("nowplaying"), Protocol.parseHello(json).orElseThrow().features());
    }

    @Test
    void aMessageTooBigIsSkippedNotThrown() {
        ByteBuf buf = Unpooled.wrappedBuffer(new byte[Protocol.MAX_BYTES + 1]);
        assertEquals("", JsonBytes.read(buf));
        assertEquals(0, buf.readableBytes());
        assertTrue(Protocol.parseHello("").isEmpty());
    }

    @Test
    void brokenUtf8AndEmptyMessagesNeverThrow() {
        String broken = JsonBytes.read(Unpooled.wrappedBuffer(new byte[] {(byte) 0xC3, (byte) 0x28, (byte) 0xFF, '{'}));
        assertTrue(Protocol.parseHello(broken).isEmpty());
        assertTrue(Protocol.parseEvent(broken).isEmpty());
        assertEquals("", JsonBytes.read(Unpooled.EMPTY_BUFFER));
    }
}
