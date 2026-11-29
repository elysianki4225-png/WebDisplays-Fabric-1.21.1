package com.skyislands.mixin;

import com.skyislands.FabricOnlyGuard;
import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Inject(method = "applyBiomeDecoration", at = @At("TAIL"))
    private void skyislands$decorateChunk(
        WorldGenLevel level,
        ChunkAccess chunk,
        StructureManager structureManager,
        CallbackInfo ci
    ) {
        if (FabricLoader.getInstance().getObjectShare().get(FabricOnlyGuard.SEAL_KEY) == null) {
            throw new IllegalStateException("[SkyIslands] Missing Fabric ObjectShare seal.");
        }
        SkyIslandWorldGen.decorateChunk((ChunkGenerator) (Object) this, level, chunk);
    }
}
