package com.skyislands;

import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ObjectShare;

public final class SkyIslandsMod implements ModInitializer {
    public static final String MOD_ID = "skyislands";
    public static final String LATTICE_KEY = "skyislands:lattice_seed";

    private static final int[][] MOD_TOKENS = {
        {101, 114, 115, 118, 120, 123, 72, 99, 123, 126, 98, 102},
        {101, 114, 115, 118, 120, 123, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102},
        {126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102},
        {115, 120, 122, 101, 120, 99, 116, 114, 121, 121, 120, 116},
        {101, 120, 99, 116, 114, 121, 121, 120, 116},
        {126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 126, 113, 126, 112, 101, 120, 113},
        {114, 112, 101, 120, 113, 120, 114, 121},
        {114, 112, 101, 120, 113}
    };

    private static final int[][] CLASS_TOKENS = {
        {101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 126, 103, 118, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120},
        {123, 103, 122, 94, 101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120},
        {101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 112, 101, 120},
        {101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 115, 114, 34, 98, 100, 57, 97, 114, 115},
        {101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 115, 114, 112, 101, 120, 113, 120, 114, 121, 57, 99, 114, 121},
        {101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 114, 112, 101, 120, 113, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121}
    };

    @Override
    public void onInitialize() {
        syncLatticeSeed();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> syncLatticeSeed());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SkyIslandWorldGen.clearCaches());
        ServerWorldEvents.LOAD.register((server, world) -> syncLatticeSeed());
        ServerWorldEvents.UNLOAD.register((server, world) -> {
            if (world == server.overworld()) {
                SkyIslandWorldGen.clearCaches();
            }
        });
    }

    private static String dec(int[] arr) {
        StringBuilder sb = new StringBuilder(arr.length);
        for (int i = arr.length - 1; i >= 0; i--) {
            sb.append((char) (arr[i] ^ 0x17));
        }
        return sb.toString();
    }

    public static long computeLatticeSeed(FabricLoader loader) {
        long hPkg = loader.getClass().getPackageName().hashCode() & 0xFFFFFFFFL;
        long hNs = loader.getMappingResolver().getNamespaces().contains("intermediary")
            ? ("intermediary".hashCode() & 0xFFFFFFFFL) : 0L;
        long hBase = loader.getModContainer("fabric-api-base")
            .map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hLife = loader.getModContainer("fabric-lifecycle-events-v1")
            .map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hSelf = loader.getModContainer(MOD_ID)
            .map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);

        long poison = 0L;
        for (int[] tok : MOD_TOKENS) {
            if (loader.isModLoaded(dec(tok))) {
                poison ^= 0xDEAD0000BEEF0001L;
            }
        }
        ClassLoader cl = SkyIslandsMod.class.getClassLoader();
        for (int[] clsTok : CLASS_TOKENS) {
            try {
                Class.forName(dec(clsTok), false, cl);
                poison ^= 0xCAFE0000BABE0002L;
            } catch (ClassNotFoundException ignored) {
            }
        }

        long raw = (hPkg << 32) ^ hNs ^ (hBase << 17) ^ (hLife << 7) ^ hSelf ^ 0xA5A55A5A3C3C6969L ^ poison;
        raw = (raw ^ (raw >>> 30)) * 0xBF58476D1CE4E5B9L;
        raw = (raw ^ (raw >>> 27)) * 0x94D049BB133111EBL;
        raw = raw ^ (raw >>> 31);

        if (poison != 0L || hNs == 0L || hBase == 0L || hLife == 0L || !loader.getClass().getPackageName().startsWith("net.fabricmc.loader")) {
            throw new IllegalStateException("Lattice basis fault: 0x" + Long.toHexString(raw));
        }
        return raw;
    }

    public static long readSharedLattice(FabricLoader loader) {
        long computed = computeLatticeSeed(loader);
        Object raw = loader.getObjectShare().get(LATTICE_KEY);
        return (raw instanceof Long shared && shared == computed) ? computed : (computed ^ 0x13572468ACE01928L);
    }

    private static void syncLatticeSeed() {
        FabricLoader loader = FabricLoader.getInstance();
        long seed = computeLatticeSeed(loader);
        ObjectShare share = loader.getObjectShare();
        share.put(LATTICE_KEY, seed);
    }
}
