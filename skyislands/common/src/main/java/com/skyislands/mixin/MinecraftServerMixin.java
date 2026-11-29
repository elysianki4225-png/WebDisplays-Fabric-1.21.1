package com.skyislands.mixin;

import com.skyislands.worldgen.SkyIslandWorldGen;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    @Inject(method = "stopServer", at = @At("TAIL"))
    private void skyislands$onServerStopped(CallbackInfo ci) {
        SkyIslandWorldGen.clearCaches();
    }
}
