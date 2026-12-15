package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.FabricAshFog;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every chunk vanilla sends a player carries its real biomes: the ash fog painted there before is gone on the
 * client, also for a chunk that left the view and came back before the painter forgot it.
 */
@Mixin(PlayerChunkSender.class)
abstract class PlayerChunkSenderMixin {
    @Inject(method = "sendChunk", at = @At("TAIL"))
    private static void typhon$chunkSent(ServerGamePacketListenerImpl connection, ServerLevel level, LevelChunk chunk, CallbackInfo ci) {
        FabricAshFog.chunkSent(connection.player, chunk.getPos().x(), chunk.getPos().z());
    }
}
