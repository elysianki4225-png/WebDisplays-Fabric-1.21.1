package com.terrapaver.client

import com.terrapaver.TerraPaverMod
import com.terrapaver.client.gui.M3Draw
import com.terrapaver.client.gui.M3Theme
import com.terrapaver.config.PavingConfig
import com.terrapaver.config.SkyBiomeMode
import com.terrapaver.config.SkyIslandConfig
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.resources.language.I18n
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import kotlin.math.roundToInt

object SkyIslandHudOverlay {
    fun render(g: GuiGraphics, @Suppress("UNUSED_PARAMETER") deltaTracker: DeltaTracker) {
        val mc = Minecraft.getInstance()
        if (mc.screen != null) return
        val player = mc.player ?: return
        val level = mc.level ?: return

        val holdingIsland = player.mainHandItem.`is`(TerraPaverMod.SKY_ISLAND_BUILDER) ||
            player.offhandItem.`is`(TerraPaverMod.SKY_ISLAND_BUILDER)
        val isBuilding = ClientSkyIslandState.active

        if (!holdingIsland && !isBuilding) return

        val cfg = SkyIslandConfig.clientConfig
        val theme = M3Theme.get(PavingConfig.clientConfig.m3SeedTheme)
        val font = mc.font
        val screenW = mc.window.guiScaledWidth

        val hasPaverHud = ClientPavingState.shouldShowHud() ||
            player.mainHandItem.`is`(TerraPaverMod.PAVING_SURVEYOR) ||
            player.offhandItem.`is`(TerraPaverMod.PAVING_SURVEYOR)
        val hasBiomeHud = player.mainHandItem.`is`(TerraPaverMod.BIOME_EDITOR) ||
            player.offhandItem.`is`(TerraPaverMod.BIOME_EDITOR)
        val y = when {
            hasPaverHud && hasBiomeHud -> if (ClientPavingState.shouldShowHud()) 100 else 90
            hasPaverHud -> if (ClientPavingState.shouldShowHud()) 60 else 50
            hasBiomeHud -> 50
            else -> 10
        }

        if (isBuilding) {
            val pct = (ClientSkyIslandState.progress * 100f).roundToInt().coerceIn(0, 100)
            val bName = if (ClientSkyIslandState.biomeId.isNotBlank()) formatBiomeName(ClientSkyIslandState.biomeId) else I18n.get(cfg.shape.key)
            val line1 = "${I18n.get("terrapaver.island.hud.building", bName)} · $pct%"
            val line2 = "${ClientSkyIslandState.placedBlocks} / ${ClientSkyIslandState.totalBlocks} · ${I18n.get("terrapaver.island.hud.isolated_chunks", ClientSkyIslandState.isolatedChunks)}"

            val cardW = (maxOf(font.width(line1), font.width(line2)) + 34).coerceIn(210, screenW - 24)
            val cardH = 40
            val x = (screenW - cardW) / 2

            M3Draw.drawElevationShadow(g, x, y, cardW, cardH, 14, 3)
            M3Draw.fillRoundedRect(g, x, y, cardW, cardH, 14, theme.surface)
            M3Draw.strokeRoundedRect(g, x, y, cardW, cardH, 14, theme.outlineVariant)

            M3Draw.fillCircle(g, x + 14, y + 12, 4, theme.primary)
            g.drawString(font, M3Draw.fitText(font, line1, cardW - 30), x + 23, y + 7, theme.onSurface, false)
            g.drawString(font, M3Draw.fitText(font, line2, cardW - 22), x + 12, y + 18, theme.onSurfaceVariant, false)

            val barX = x + 12
            val barY = y + 31
            val barW = cardW - 24
            M3Draw.fillRoundedRect(g, barX, barY, barW, 4, 2, theme.surfaceHigh)
            val fillW = (barW * ClientSkyIslandState.progress.coerceIn(0f, 1f)).roundToInt()
            if (fillW > 0) {
                M3Draw.fillRoundedRect(g, barX, barY, fillW.coerceAtLeast(4), 4, 2, theme.primary)
            }
            return
        }

        val shapeLabel = I18n.get(cfg.shape.key)
        val biomeLabel = when (cfg.biomeMode) {
            SkyBiomeMode.FOLLOW_WORLD -> I18n.get(cfg.biomeMode.key)
            SkyBiomeMode.RANDOM_BIOME -> I18n.get(cfg.biomeMode.key)
            SkyBiomeMode.SELECTED -> formatBiomeName(cfg.targetBiome)
        }
        val isoBadge = if (cfg.strictBiomeIsolation) " · ${I18n.get("terrapaver.island.hud.isolated")}" else ""
        val undoTag = if (ClientSkyIslandState.canUndo) " · ${I18n.get("terrapaver.hud.undo_ready")}" else ""

        val line1 = "$shapeLabel · $biomeLabel$isoBadge$undoTag"
        val line2 = "R${cfg.radius}m · D${cfg.depth}m · +${cfg.altitudeOffset}Y · ${I18n.get("terrapaver.island.hud.hint")}"

        val cardW = (maxOf(font.width(line1), font.width(line2)) + 36).coerceIn(200, screenW - 24)
        val cardH = 34
        val x = (screenW - cardW) / 2

        M3Draw.drawElevationShadow(g, x, y, cardW, cardH, 14, 3)
        M3Draw.fillRoundedRect(g, x, y, cardW, cardH, 14, theme.surface)
        M3Draw.strokeRoundedRect(g, x, y, cardW, cardH, 14, theme.outlineVariant)

        val swatch = if (cfg.biomeMode == SkyBiomeMode.SELECTED) resolveBiomeSwatchColor(level, cfg.targetBiome) else theme.primary
        M3Draw.fillCircle(g, x + 14, y + 12, 5, swatch)
        g.drawString(font, M3Draw.fitText(font, line1, cardW - 32), x + 24, y + 8, theme.onSurface, false)
        g.drawString(font, M3Draw.fitText(font, line2, cardW - 22), x + 12, y + 20, theme.onSurfaceVariant, false)
    }

    private fun resolveBiomeSwatchColor(level: net.minecraft.world.level.Level, idStr: String): Int {
        val rl = ResourceLocation.tryParse(idStr) ?: return 0xFF3A86FF.toInt()
        val reg = level.registryAccess().registryOrThrow(Registries.BIOME)
        val holder = reg.getHolder(ResourceKey.create(Registries.BIOME, rl)).orElse(null) ?: return 0xFF3A86FF.toInt()
        return (holder.value().getGrassColor(0.0, 0.0) and 0xFFFFFF) or (0xFF shl 24)
    }

    private fun formatBiomeName(idStr: String): String {
        val rl = ResourceLocation.tryParse(idStr) ?: return idStr
        val key = "biome.${rl.namespace}.${rl.path}"
        return if (I18n.exists(key)) I18n.get(key) else rl.path.replace('_', ' ')
    }
}
