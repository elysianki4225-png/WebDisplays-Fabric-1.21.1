package com.terrapaver.client

import com.terrapaver.TerraPaverMod
import com.terrapaver.client.gui.M3Draw
import com.terrapaver.client.gui.M3Theme
import com.terrapaver.config.PavingConfig
import com.terrapaver.network.TerraPaverNet
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.resources.language.I18n
import kotlin.math.roundToInt

object PavingHudOverlay {
    fun render(g: GuiGraphics, @Suppress("UNUSED_PARAMETER") deltaTracker: DeltaTracker) {
        val mc = Minecraft.getInstance()
        if (mc.screen != null) return
        val player = mc.player ?: return
        val font = mc.font
        val screenW = mc.window.guiScaledWidth
        val cfg = PavingConfig.clientConfig
        val theme = M3Theme.get(cfg.m3SeedTheme)

        if (ClientPavingState.shouldShowHud()) {
            val st = ClientPavingState.status ?: return
            val cardW = 294
            val cardH = 44
            val x = (screenW - cardW) / 2
            val y = 10

            M3Draw.drawGlassPanel(
                g, x, y, cardW, cardH, 16, theme,
                elevated = true, topCol = theme.glassTop, botCol = theme.glassBottom, shadowLayers = 3
            )

            val dotColor = when {
                st.paused -> 0xFFF57C00.toInt()
                st.phase == TerraPaverNet.S2CPavingStatus.PHASE_DONE -> 0xFF146C2E.toInt()
                else -> theme.primary
            }
            M3Draw.fillCircleF(g, x + 16f, y + 15f, 6.5f, M3Theme.withAlpha(dotColor, 65))
            M3Draw.fillCircleF(g, x + 16f, y + 15f, 4.2f, dotColor)

            val label = I18n.get(st.statusKey)
            g.drawString(font, M3Draw.fitText(font, label, cardW - 86), x + 26, y + 11, theme.onSurface, false)

            val pct = "${(st.progress * 100f).roundToInt()}%"
            val pctW = font.width(pct)
            M3Draw.fillRoundedRect(g, x + cardW - pctW - 20, y + 8, pctW + 12, 13, 6, theme.primaryContainer)
            g.drawString(font, pct, x + cardW - pctW - 14, y + 11, theme.onPrimaryContainer, false)

            M3Draw.drawLinearProgress(
                g, x + 12, y + 25, cardW - 24, 6,
                st.progress, theme,
                indeterminate = st.active && st.phase == TerraPaverNet.S2CPavingStatus.PHASE_SURVEYING && st.progress < 0.05f
            )

            val meta = I18n.get("terrapaver.hud.meta", st.placedBlocks, st.tunnelSegments, st.viaductSegments)
            g.drawString(font, M3Draw.fitText(font, meta, cardW - 24), x + 12, y + 34, theme.onSurfaceVariant, false)
            return
        }

        // Handheld idle HUD pill when holding Paving Surveyor
        val holdingPaver = player.mainHandItem.`is`(TerraPaverMod.PAVING_SURVEYOR) ||
            player.offhandItem.`is`(TerraPaverMod.PAVING_SURVEYOR)
        if (!holdingPaver) return

        val wpCount = ClientPavingState.waypoints.size
        val modeTxt = I18n.get(cfg.pavingMode.key)
        val alignTxt = I18n.get(cfg.alignmentMode.key)
        val undoTag = if (ClientPavingState.canUndo) " · ${I18n.get("terrapaver.hud.undo_ready")}" else ""
        val line1 = "$modeTxt · ${cfg.roadWidth}m · $alignTxt$undoTag"
        val line2 = if (wpCount >= 2) {
            I18n.get("terrapaver.hud.idle_multi", wpCount, ClientPavingState.totalSpanBlocks())
        } else {
            I18n.get("terrapaver.hud.idle_wp", wpCount)
        }

        val cardW = (maxOf(font.width(line1), font.width(line2)) + 38).coerceIn(210, screenW - 24)
        val cardH = 34
        val x = (screenW - cardW) / 2
        val y = 10

        M3Draw.drawGlassPanel(
            g, x, y, cardW, cardH, 14, theme,
            elevated = true, topCol = theme.glassTop, botCol = theme.glassBottom, shadowLayers = 3
        )

        M3Draw.fillCircleF(g, x + 14f, y + 12f, 7f, M3Theme.withAlpha(theme.primary, 65))
        M3Draw.fillCircleF(g, x + 14f, y + 12f, 4.5f, theme.primary)
        g.drawString(font, M3Draw.fitText(font, line1, cardW - 32), x + 24, y + 8, theme.onSurface, false)
        g.drawString(font, M3Draw.fitText(font, line2, cardW - 22), x + 12, y + 20, theme.onSurfaceVariant, false)
    }
}
