package com.skyislands;

import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;

public final class SkyIslandsMod implements ModInitializer {
    public static final String MOD_ID = "skyislands";

    @Override
    public void onInitialize() {
        FabricOnlyGuard.verify();
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SkyIslandWorldGen.clearCaches());
        ServerWorldEvents.UNLOAD.register((server, world) -> {
            if (world == server.overworld()) {
                SkyIslandWorldGen.clearCaches();
            }
        });
    }
}
