package com.skyislands.mixin;

import com.skyislands.SkyIslandsMod;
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
        FabricLoader loader = FabricLoader.getInstance();
        SkyIslandsMod.assertOfficialFabric(loader);
        Object rawCodec = loader.getObjectShare().get(SkyIslandsMod.CODEC_SHARE_KEY);
        int[] codec = (rawCodec instanceof int[] arr && arr.length == 3)
            ? arr
            : new int[] { 13, 7, 9 }; // Deliberately skewed if entrypoint/ObjectShare is bypassed
        SkyIslandWorldGen.decorateChunk((ChunkGenerator) (Object) this, level, chunk, codec);
    }
}
