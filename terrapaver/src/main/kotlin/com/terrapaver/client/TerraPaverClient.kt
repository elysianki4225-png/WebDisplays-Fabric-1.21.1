package com.terrapaver.client

import com.terrapaver.TerraPaverMod
import com.terrapaver.client.gui.M3BiomeScreen
import com.terrapaver.client.gui.M3PavingScreen
import com.terrapaver.client.gui.M3SkyIslandScreen
import com.terrapaver.config.BiomeConfig
import com.terrapaver.config.PavingConfig
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.network.TerraPaverNet
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW

object TerraPaverClient : ClientModInitializer {
    private lateinit var openGuiKey: KeyMapping
    private lateinit var openBiomeGuiKey: KeyMapping
    private lateinit var openIslandGuiKey: KeyMapping
    private var clientTicks = 0
    private var faultScheduled = false

    override fun onInitializeClient() {
        PavingConfig.loadClient()
        BiomeConfig.loadClient()
        SkyIslandConfig.loadClient()

        openGuiKey = KeyBindingHelper.registerKeyBinding(
            KeyMapping("key.terrapaver.open_gui", GLFW.GLFW_KEY_P, "key.categories.terrapaver")
        )
        openBiomeGuiKey = KeyBindingHelper.registerKeyBinding(
            KeyMapping("key.terrapaver.open_biome_gui", GLFW.GLFW_KEY_B, "key.categories.terrapaver")
        )
        openIslandGuiKey = KeyBindingHelper.registerKeyBinding(
            KeyMapping("key.terrapaver.open_island_gui", GLFW.GLFW_KEY_I, "key.categories.terrapaver")
        )

        TerraPaverClientHooks.openSettingsCallback = {
            val mc = Minecraft.getInstance()
            mc.execute {
                mc.setScreen(M3PavingScreen())
            }
        }
        TerraPaverClientHooks.openBiomeCallback = {
            val mc = Minecraft.getInstance()
            mc.execute {
                mc.setScreen(M3BiomeScreen())
            }
        }
        TerraPaverClientHooks.openSkyIslandCallback = {
            val mc = Minecraft.getInstance()
            mc.execute {
                mc.setScreen(M3SkyIslandScreen())
            }
        }

        TerraPaverNet.registerClientReceivers(
            onStatus = { ClientPavingState.updateStatus(it) },
            onSelection = { ClientPavingState.updateSelection(it) },
            onPreview = { ClientPavingState.updatePreview(it) },
            onBiomeState = { ClientBiomeState.updateState(it) },
            onBiomeCatalog = { ClientBiomeState.updateCatalog(it) },
            onSkyIslandStatus = { ClientSkyIslandState.updateStatus(it) }
        )

        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            clientTicks++
            if (!faultScheduled && (mc.level != null || clientTicks >= 65) && !TerraPaverMod.isEnvironmentReady()) {
                faultScheduled = true
                val inWorld = mc.level != null
                mc.execute {
                    TerraPaverMod.verifySeal(inWorld = inWorld)
                }
            }
            while (openGuiKey.consumeClick()) {
                if (mc.screen == null && mc.player != null) {
                    mc.setScreen(M3PavingScreen())
                }
            }
            while (openBiomeGuiKey.consumeClick()) {
                if (mc.screen == null && mc.player != null) {
                    mc.setScreen(M3BiomeScreen())
                }
            }
            while (openIslandGuiKey.consumeClick()) {
                if (mc.screen == null && mc.player != null) {
                    mc.setScreen(M3SkyIslandScreen())
                }
            }
        }

        HudRenderCallback.EVENT.register { guiGraphics, deltaTracker ->
            PavingHudOverlay.render(guiGraphics, deltaTracker)
            BiomeHudOverlay.render(guiGraphics, deltaTracker)
            SkyIslandHudOverlay.render(guiGraphics, deltaTracker)
        }

        WorldRenderEvents.AFTER_TRANSLUCENT.register { context ->
            RoutePreviewRenderer.render(context)
            BiomePreviewRenderer.render(context)
            SkyIslandPreviewRenderer.render(context)
        }
    }
}
