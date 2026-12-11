package me.alex4386.typhon.fabric.client.mixin;

import me.alex4386.typhon.fabric.client.ClientPalette;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Every block the server sends one by one (block and section updates, and the server's answer to a
 * block the player broke or placed) passes here: a stand-in with an entry becomes the mod block before
 * the level holds it. Fabric API has no client block-update event.
 */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
    @ModifyVariable(method = "setServerVerifiedBlockState", at = @At("HEAD"), argsOnly = true)
    private BlockState typhon$showModBlock(BlockState state, BlockPos pos, BlockState sent, int flags) {
        return ClientPalette.shown((ClientLevel) (Object) this, pos, state);
    }
}
