package de.henner.lyricsinthesky.channels;

import java.util.function.Function;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * The three channels as Fabric payloads, each carrying one JSON text as bare UTF-8 bytes ({@link JsonBytes}), the same
 * on 26.2 and 26.3. {@code hello} and {@code event} go both ways, {@code nowplaying} only to the server.
 */
public final class Payloads {
    private Payloads() {}

    public record HelloPayload(String json) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HelloPayload> TYPE = channel(Protocol.HELLO);
        static final StreamCodec<FriendlyByteBuf, HelloPayload> CODEC = codec(HelloPayload::new, HelloPayload::json);

        @Override
        public CustomPacketPayload.Type<HelloPayload> type() {
            return TYPE;
        }
    }

    public record NowPlayingPayload(String json) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<NowPlayingPayload> TYPE = channel(Protocol.NOWPLAYING);
        static final StreamCodec<FriendlyByteBuf, NowPlayingPayload> CODEC = codec(NowPlayingPayload::new,
                NowPlayingPayload::json);

        @Override
        public CustomPacketPayload.Type<NowPlayingPayload> type() {
            return TYPE;
        }
    }

    public record EventPayload(String json) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<EventPayload> TYPE = channel(Protocol.EVENT);
        static final StreamCodec<FriendlyByteBuf, EventPayload> CODEC = codec(EventPayload::new, EventPayload::json);

        @Override
        public CustomPacketPayload.Type<EventPayload> type() {
            return TYPE;
        }
    }

    /** Once, before any receiver is registered. */
    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(HelloPayload.TYPE, HelloPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(HelloPayload.TYPE, HelloPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(NowPlayingPayload.TYPE, NowPlayingPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(EventPayload.TYPE, EventPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(EventPayload.TYPE, EventPayload.CODEC);
    }

    /** The payload of a message to the server. */
    public static CustomPacketPayload of(ServerLink.Channel channel, String json) {
        return switch (channel) {
            case HELLO -> new HelloPayload(json);
            case NOWPLAYING -> new NowPlayingPayload(json);
            case EVENT -> new EventPayload(json);
        };
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> channel(String name) {
        return new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath(Protocol.NAMESPACE, name));
    }

    private static <T> StreamCodec<FriendlyByteBuf, T> codec(Function<String, T> make, Function<T, String> json) {
        return StreamCodec.of((FriendlyByteBuf buf, T payload) -> JsonBytes.write(buf, json.apply(payload)),
                (FriendlyByteBuf buf) -> make.apply(JsonBytes.read(buf)));
    }
}
