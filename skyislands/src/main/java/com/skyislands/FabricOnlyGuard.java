package com.skyislands;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.util.Objects;

/**
 * Distributed official-Fabric enforcement guard.
 * Cross-couples FabricLoaderImpl, MappingResolver, ModContainer origins, and ObjectShare
 * across entrypoint, mixin, worldgen injector, and island planner so partial removals break execution.
 */
public final class FabricOnlyGuard {
    public static final String SEAL_KEY = "skyislands:fabric_seal";
    private static volatile String expectedSeal;

    private static final String[] FORBIDDEN_MOD_IDS = {
        "quilt_loader",
        "quilted_fabric_loader",
        "quilted_fabric_api",
        "connectormod",
        "connector",
        "forgified_fabric_api",
        "neoforge",
        "forge"
    };

    private static final String[] FORBIDDEN_CLASSES = {
        "org.quiltmc.loader.api.QuiltLoader",
        "org.quiltmc.loader.impl.QuiltLoaderImpl",
        "org.sinytra.connector.ConnectorEarlyLoader",
        "dev.su5ed.sinytra.connector.ConnectorEarlyLoader",
        "net.neoforged.fml.loading.FMLLoader",
        "net.minecraftforge.fml.loading.FMLLoader"
    };

    private FabricOnlyGuard() {}

    public static String verifyAndPublishSeal() {
        verify();
        String seal = computeSeal();
        expectedSeal = seal;
        FabricLoader.getInstance().getObjectShare().put(SEAL_KEY, seal);
        return seal;
    }

    public static void verifySeal() {
        verify();
        String expected = expectedSeal;
        Object shared = FabricLoader.getInstance().getObjectShare().get(SEAL_KEY);
        if (expected == null || !(shared instanceof String s) || !Objects.equals(s, expected) || !Objects.equals(s, computeSeal())) {
            throw new IllegalStateException(
                "[SkyIslands] Fabric runtime seal verification failed. Partial porting or loader tampering detected."
            );
        }
    }

    private static String computeSeal() {
        FabricLoader loader = FabricLoader.getInstance();
        ModContainer self = loader.getModContainer(SkyIslandsMod.MOD_ID)
            .orElseThrow(() -> new IllegalStateException("[SkyIslands] Missing ModContainer 'skyislands'."));
        ModContainer fapiBase = loader.getModContainer("fabric-api-base")
            .orElseThrow(() -> new IllegalStateException("[SkyIslands] Missing ModContainer 'fabric-api-base'."));
        ModContainer fapiLife = loader.getModContainer("fabric-lifecycle-events-v1")
            .orElseThrow(() -> new IllegalStateException("[SkyIslands] Missing ModContainer 'fabric-lifecycle-events-v1'."));
        String ns = loader.getMappingResolver().getCurrentRuntimeNamespace();
        return self.getMetadata().getVersion().getFriendlyString() + "|" +
            fapiBase.getMetadata().getId() + "|" +
            fapiLife.getMetadata().getId() + "|" + ns;
    }

    public static void verify() {
        FabricLoader loader = FabricLoader.getInstance();
        String implName = loader.getClass().getName();
        if (!implName.startsWith("net.fabricmc.loader.")) {
            throw new IllegalStateException(
                "[SkyIslands] Unsupported loader implementation '" + implName +
                "'. This mod requires official Fabric Loader only."
            );
        }

        if (!loader.getMappingResolver().getNamespaces().contains("intermediary")) {
            throw new IllegalStateException(
                "[SkyIslands] Missing Fabric Intermediary namespace; non-Fabric runtime rejected."
            );
        }

        if (!loader.isModLoaded("fabric-api-base") || !loader.isModLoaded("fabric-lifecycle-events-v1")) {
            throw new IllegalStateException(
                "[SkyIslands] Missing required Fabric API modules (fabric-api-base / fabric-lifecycle-events-v1)."
            );
        }

        for (String modId : FORBIDDEN_MOD_IDS) {
            if (loader.isModLoaded(modId)) {
                throw new IllegalStateException(
                    "[SkyIslands] Incompatible environment detected ('" + modId +
                    "'). Quilt, NeoForge, Forge, and Sinytra Connector are explicitly unsupported."
                );
            }
        }

        ClassLoader cl = FabricOnlyGuard.class.getClassLoader();
        for (String cls : FORBIDDEN_CLASSES) {
            try {
                Class.forName(cls, false, cl);
                throw new IllegalStateException(
                    "[SkyIslands] Incompatible loader class detected ('" + cls +
                    "'). This mod is strictly locked to official Fabric."
                );
            } catch (ClassNotFoundException ignored) {
                // Expected on genuine Fabric
            }
        }
    }
}
