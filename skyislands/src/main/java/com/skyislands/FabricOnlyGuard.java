package com.skyislands;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Enforces strict official Fabric Loader + Fabric API execution.
 * Deliberately rejects Quilt, Sinytra Connector, Forgified Fabric API, Forge, and NeoForge.
 */
public final class FabricOnlyGuard {
    private static volatile boolean verified = false;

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

    public static void verify() {
        if (verified) return;

        FabricLoader loader = FabricLoader.getInstance();
        String implName = loader.getClass().getName();
        if (!implName.startsWith("net.fabricmc.loader.")) {
            throw new IllegalStateException(
                "[SkyIslands] Unsupported loader implementation '" + implName +
                "'. This mod requires official Fabric Loader only."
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

        verified = true;
    }
}
