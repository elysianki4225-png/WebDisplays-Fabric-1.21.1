package com.skyislands;

import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

public final class SkyIslandsMod implements ModInitializer {
    public static final String MOD_ID = "skyislands";

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SkyIslandWorldGen.clearCaches());
    }
}
