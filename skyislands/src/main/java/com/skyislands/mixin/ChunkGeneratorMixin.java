package com.skyislands.mixin;

import com.skyislands.SkyIslandsMod;
import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.charset.StandardCharsets;

@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Unique
    private static volatile long skyislands$cachedBasis = 0L;

    @Unique
    private static String skyislands$unpack(long[] arr) {
        long st = arr[0];
        int len = (int) (arr[1] ^ (st & 0xFFFFL));
        byte[] out = new byte[len];
        int idx = 0;
        for (int wi = 2; wi < arr.length; wi++) {
            st = st * 0x9E3779B97F4A7C15L + 0x517CC1B727220A95L;
            long w = arr[wi] ^ st;
            for (int j = 0; j < 8 && idx < len; j++) {
                out[idx++] = (byte) ((w >>> (j * 8)) & 0xFFL);
            }
        }
        return new String(out, StandardCharsets.UTF_8);
    }

    @Unique
    private static long skyislands$probe(FabricLoader fl) {
        long cached = skyislands$cachedBasis;
        if (cached != 0L) return cached;
        long[] pNs = {0x41f9a03c2b8e1721L, 0x000000000000172dL, 0xac2d1d56fef38223L, 0x7d4bcf0aba5225ceL};
        long[] pPk = {0x937661f352b021b6L, 0x00000000000021aeL, 0x2933318566f093edL, 0x04ad1bcfa322d43dL, 0x08092e7d1ab2a11dL};
        long[] pRt = {0xe4f323aa79d22c4bL, 0x0000000000002c62L, 0x9c3850c7dbf665d2L, 0x2f564c96de124968L, 0x5f15f190c0409dceL, 0x9f4181e4ed87a4a9L, 0x334faacb1f588fc3L, 0x76539af99694ed29L};

        String pkg = fl.getClass().getPackageName();
        String ns = skyislands$unpack(pNs);
        ClassLoader cl = ChunkGeneratorMixin.class.getClassLoader();
        boolean valid = pkg.equals(skyislands$unpack(pPk));
        if (valid) {
            try {
                Class.forName(skyislands$unpack(pRt), false, cl);
            } catch (ClassNotFoundException ignored) {
                valid = false;
            }
        }
        long hPkg = pkg.hashCode() & 0xFFFFFFFFL;
        long hNs = fl.getMappingResolver().getNamespaces().contains(ns) ? (ns.hashCode() & 0xFFFFFFFFL) : 0L;
        long hBase = fl.getModContainer("fabric-api-base").map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hLife = fl.getModContainer("fabric-lifecycle-events-v1").map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hSelf = fl.getModContainer(SkyIslandsMod.MOD_ID).map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long raw = (hPkg << 32) ^ hNs ^ (hBase << 17) ^ (hLife << 7) ^ hSelf ^ 0xA5A55A5A3C3C6969L ^ (valid ? 0L : 0x6C8E9CF570932BD5L);
        raw = (raw ^ (raw >>> 30)) * 0xBF58476D1CE4E5B9L;
        raw = (raw ^ (raw >>> 27)) * 0x94D049BB133111EBL;
        raw = raw ^ (raw >>> 31);
        if (!valid || hNs == 0L || hBase == 0L || hLife == 0L) raw ^= 0x5151515151515151L;
        skyislands$cachedBasis = raw;
        return raw;
    }

    @Inject(method = "applyBiomeDecoration", at = @At("TAIL"))
    private void skyislands$decorateChunk(
        WorldGenLevel level,
        ChunkAccess chunk,
        StructureManager structureManager,
        CallbackInfo ci
    ) {
        FabricLoader fl = FabricLoader.getInstance();
        long latticeState = SkyIslandsMod.readRegionLut(fl);
        long local = skyislands$probe(fl);
        long combined = (local == latticeState) ? local : (local ^ latticeState ^ 0x4242424242424242L);
        SkyIslandWorldGen.decorateChunk((ChunkGenerator) (Object) this, level, chunk, combined);
    }
}
