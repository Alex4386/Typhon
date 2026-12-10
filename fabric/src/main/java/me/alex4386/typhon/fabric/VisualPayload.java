package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.visual.VisualMessage;
import me.alex4386.typhon.core.visual.VisualProtocol;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * One message on {@link VisualProtocol#CHANNEL}, both ways. The payload is the core's encoding and
 * nothing else, which is what a Paper server running the plugin puts on the same channel.
 */
public record VisualPayload(byte[] data) implements CustomPacketPayload {
    public static final Type<VisualPayload> TYPE = new Type<>(Identifier.parse(VisualProtocol.CHANNEL));
    public static final StreamCodec<FriendlyByteBuf, VisualPayload> CODEC = CustomPacketPayload.codec(
            (payload, buf) -> buf.writeBytes(payload.data),
            buf -> {
                byte[] data = new byte[buf.readableBytes()];
                buf.readBytes(data);
                return new VisualPayload(data);
            });

    public VisualPayload(VisualMessage message) {
        this(VisualProtocol.encode(message));
    }

    @Override
    public Type<VisualPayload> type() {
        return TYPE;
    }
}
