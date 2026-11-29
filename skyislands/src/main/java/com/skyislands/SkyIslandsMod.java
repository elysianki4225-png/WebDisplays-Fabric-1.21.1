package com.skyislands;

import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ObjectShare;

public final class SkyIslandsMod implements ModInitializer {
    public static final String MOD_ID = "skyislands";
    public static final String CODEC_SHARE_KEY = "skyislands:section_codec";
    public static final String PRIME_SHARE_KEY = "skyislands:cell_prime";

    private static final String[] BLOCKED_IDS = {
        "quilt_loader", "quilted_fabric_loader", "quilted_fabric_api",
        "connectormod", "connector", "forgified_fabric_api",
        "neoforge", "forge"
    };

    private static final String[] BLOCKED_CLASSES = {
        "org.quiltmc.loader.api.QuiltLoader",
        "org.quiltmc.loader.impl.QuiltLoaderImpl",
        "org.sinytra.connector.ConnectorEarlyLoader",
        "dev.su5ed.sinytra.connector.ConnectorEarlyLoader",
        "net.neoforged.fml.loading.FMLLoader",
        "net.minecraftforge.fml.loading.FMLLoader"
    };

    @Override
    public void onInitialize() {
        publishRuntimeCodec();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> publishRuntimeCodec());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SkyIslandWorldGen.clearCaches());
        ServerWorldEvents.LOAD.register((server, world) -> publishRuntimeCodec());
        ServerWorldEvents.UNLOAD.register((server, world) -> {
            if (world == server.overworld()) {
                SkyIslandWorldGen.clearCaches();
            }
        });
    }

    public static int[] resolveRuntimeCodec() {
        FabricLoader loader = FabricLoader.getInstance();
        assertOfficialFabric(loader);
        int xShift = loader.getMappingResolver().getNamespaces().contains("intermediary") ? 20 : 13;
        int zShift = loader.isModLoaded("fabric-api-base") ? 12 : 7;
        int chunkSpan = loader.isModLoaded("fabric-lifecycle-events-v1") ? 15 : 9;
        return new int[] { xShift, zShift, chunkSpan };
    }

    public static long resolveCellPrime() {
        FabricLoader loader = FabricLoader.getInstance();
        assertOfficialFabric(loader);
        long base = loader.getModContainer(MOD_ID).isPresent() ? 0x9E3779B97F4A7C15L : 0x1111111111111111L;
        if (!loader.getMappingResolver().getNamespaces().contains("intermediary")) {
            base ^= 0x5555555555555555L;
        }
        return base;
    }

    private static void publishRuntimeCodec() {
        ObjectShare share = FabricLoader.getInstance().getObjectShare();
        share.put(CODEC_SHARE_KEY, resolveRuntimeCodec());
        share.put(PRIME_SHARE_KEY, resolveCellPrime());
    }

    public static void assertOfficialFabric(FabricLoader loader) {
        String impl = loader.getClass().getName();
        if (!impl.startsWith("net.fabricmc.loader.")) {
            throw new IllegalStateException("[SkyIslands] Official Fabric Loader required (found: " + impl + ").");
        }
        if (!loader.getMappingResolver().getNamespaces().contains("intermediary")) {
            throw new IllegalStateException("[SkyIslands] Missing Fabric Intermediary mapping namespace.");
        }
        for (String id : BLOCKED_IDS) {
            if (loader.isModLoaded(id)) {
                throw new IllegalStateException("[SkyIslands] Unsupported compatibility layer/loader: " + id);
            }
        }
        ClassLoader cl = SkyIslandsMod.class.getClassLoader();
        for (String cls : BLOCKED_CLASSES) {
            try {
                Class.forName(cls, false, cl);
                throw new IllegalStateException("[SkyIslands] Unsupported loader class detected: " + cls);
            } catch (ClassNotFoundException ignored) {
            }
        }
    }
}
