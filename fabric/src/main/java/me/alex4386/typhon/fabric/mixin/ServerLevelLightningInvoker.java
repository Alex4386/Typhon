package me.alex4386.typhon.fabric.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Vanilla's choice of where a thunderstorm's strike lands near a column: a lightning rod, a mob under
 * open sky, else the highest block. Volcanic strikes land by the same rules.
 */
@Mixin(ServerLevel.class)
public interface ServerLevelLightningInvoker {
    @Invoker("findLightningTargetAround")
    BlockPos typhon$findLightningTargetAround(BlockPos pos);
}
