package com.asdunion.assist.mixin;

import net.minecraft.network.ClientConnection;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.common.CustomPayloadC2SPacket;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fabric API sends some payloads with the low-level 3-arg send() that bypasses
 * Meteor's PacketEvent. Block modded handshake channels at the connection level.
 */
@Mixin(ClientConnection.class)
public class ClientConnectionMixin {
    @Inject(method = "send(Lnet/minecraft/network/packet/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
        at = @At("HEAD"), cancellable = true)
    private void onLowLevelSend(Packet<?> packet, io.netty.channel.ChannelFutureListener listener,
                                boolean flush, CallbackInfo ci) {
        if (!(packet instanceof CustomPayloadC2SPacket payload)) return;
        Identifier id = payload.payload().getId().id();
        String channel = id.toString();
        if (channel.startsWith("c:") || channel.startsWith("fabric:")
            || channel.contains("meteor") || channel.contains("baritone")) {
            ci.cancel();
        }
    }
}
