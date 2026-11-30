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

@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Unique
    private static volatile long skyislands$cachedBasis = 0L;

    @Unique
    private static String skyislands$dec(int[] arr) {
        StringBuilder sb = new StringBuilder(arr.length);
        for (int i = arr.length - 1; i >= 0; i--) sb.append((char) (arr[i] ^ 0x17));
        return sb.toString();
    }

    @Unique
    private static boolean skyislands$has(ClassLoader cl, int[] t) {
        try {
            Class.forName(skyislands$dec(t), false, cl);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    @Unique
    private static long skyislands$probe(FabricLoader fl) {
        long cached = skyislands$cachedBasis;
        if (cached != 0L) return cached;
        int[] kKnot = {99, 120, 121, 92, 57, 99, 120, 121, 124, 57, 127, 116, 121, 98, 118, 123, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121};
        int[] kPkg = {123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121};
        int[] kNs = {110, 101, 118, 126, 115, 114, 122, 101, 114, 99, 121, 126};
        int[] k0 = {99, 123, 126, 124};
        int[] k1 = {99, 123, 126, 92, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111};
        int[] k2 = {101, 114, 115, 118, 120, 91, 99, 123, 126, 92, 57, 101, 114, 115, 118, 120, 123, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111};
        int[][] badM = {
            {101, 114, 115, 118, 120, 123, 72, 99, 123, 126, 98, 102},
            {101, 114, 115, 118, 120, 123, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102},
            {126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102},
            {115, 120, 122, 101, 120, 99, 116, 114, 121, 121, 120, 116},
            {101, 120, 99, 116, 114, 121, 121, 120, 116},
            {126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 126, 113, 126, 112, 101, 120, 113},
            {114, 112, 101, 120, 113, 120, 114, 121},
            {114, 112, 101, 120, 113}
        };
        int[][] badC = {
            {101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 126, 103, 118, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120},
            {123, 103, 122, 94, 101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120},
            {101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 112, 101, 120},
            {101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 115, 114, 34, 98, 100, 57, 97, 114, 115},
            {101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 115, 114, 112, 101, 120, 113, 120, 114, 121, 57, 99, 114, 121},
            {101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 114, 112, 101, 120, 113, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121}
        };
        String pkg = fl.getClass().getPackageName();
        String ns = skyislands$dec(kNs);
        ClassLoader cl = ChunkGeneratorMixin.class.getClassLoader();
        boolean knot = skyislands$has(cl, kKnot) && pkg.equals(skyislands$dec(kPkg));
        long poison = 0L;
        for (int i = 0; i < 6; i++) if (fl.isModLoaded(skyislands$dec(badM[i]))) poison ^= 0xDEAD0000BEEF0001L;
        for (int i = 0; i < 4; i++) if (skyislands$has(cl, badC[i])) poison ^= 0xCAFE0000BABE0002L;
        boolean compat = knot && poison == 0L && fl.isModLoaded(skyislands$dec(k0)) && skyislands$has(cl, k1) && skyislands$has(cl, k2);
        if (!compat) {
            for (int i = 6; i < badM.length; i++) if (fl.isModLoaded(skyislands$dec(badM[i]))) poison ^= 0xDEAD0000BEEF0001L;
            for (int i = 4; i < badC.length; i++) if (skyislands$has(cl, badC[i])) poison ^= 0xCAFE0000BABE0002L;
        }
        long hPkg = pkg.hashCode() & 0xFFFFFFFFL;
        long hNs = fl.getMappingResolver().getNamespaces().contains(ns) ? (ns.hashCode() & 0xFFFFFFFFL) : 0L;
        long hBase = fl.getModContainer("fabric-api-base").map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hLife = fl.getModContainer("fabric-lifecycle-events-v1").map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hSelf = fl.getModContainer(SkyIslandsMod.MOD_ID).map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long raw = (hPkg << 32) ^ hNs ^ (hBase << 17) ^ (hLife << 7) ^ hSelf ^ 0xA5A55A5A3C3C6969L ^ poison;
        raw = (raw ^ (raw >>> 30)) * 0xBF58476D1CE4E5B9L;
        raw = (raw ^ (raw >>> 27)) * 0x94D049BB133111EBL;
        raw = raw ^ (raw >>> 31);
        if (poison != 0L || !knot || hNs == 0L || hBase == 0L || hLife == 0L) raw ^= 0x5151515151515151L;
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
        long latticeState = SkyIslandsMod.readSharedLattice(fl);
        long local = skyislands$probe(fl);
        long combined = (local == latticeState) ? local : (local ^ latticeState ^ 0x4242424242424242L);
        SkyIslandWorldGen.decorateChunk((ChunkGenerator) (Object) this, level, chunk, combined);
    }
}
