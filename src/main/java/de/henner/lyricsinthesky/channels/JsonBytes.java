package de.henner.lyricsinthesky.channels;

import io.netty.buffer.ByteBuf;
import java.nio.charset.StandardCharsets;

/**
 * A message on the wire: the JSON as its bare UTF-8 bytes, without a length in front, so a Bukkit or Paper plugin reads
 * it with {@code new String(message, UTF_8)} and writes it with {@code json.getBytes(UTF_8)}. Reading never throws, so
 * a broken message from a server can never cost the connection: too big gives an empty text, broken UTF-8 gives
 * replacement characters, and both are then dropped as unreadable JSON.
 */
final class JsonBytes {
    private JsonBytes() {}

    static String read(ByteBuf buf) {
        int size = buf.readableBytes();
        if (size > Protocol.MAX_BYTES) {
            buf.skipBytes(size);
            return "";
        }
        byte[] bytes = new byte[size];
        buf.readBytes(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static void write(ByteBuf buf, String json) {
        buf.writeBytes(json.getBytes(StandardCharsets.UTF_8));
    }
}
