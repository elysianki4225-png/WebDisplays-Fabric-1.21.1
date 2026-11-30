package com.terrapaver.client.gui

import com.terrapaver.client.ClientSkyIslandState
import com.terrapaver.compat.BetterModsCompat
import com.terrapaver.config.PavingConfig
import com.terrapaver.config.SkyBiomeMode
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.config.SkyIslandShape
import com.terrapaver.config.SkyPathMaterial
import com.terrapaver.config.SkyPlacementMode
import com.terrapaver.item.ItemSkyIslandBuilder
import com.terrapaver.network.TerraPaverNet
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.resources.language.I18n
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class M3SkyIslandScreen : Screen(Component.translatable("terrapaver.island.gui.title")) {
    private enum class ButtonStyle { FILLED, TONAL, OUTLINED, DANGER }

    private data class BiomeEntry(
        val id: String,
        val namespace: String,
        val path: String,
        val displayName: String,
        val category: Int,
        val grassColor: Int
    )

    private data class ClickRegion(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val clipped: Boolean,
        val onClick: () -> Unit
    )

    private data class SliderRegion(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val minVal: Int,
        val maxVal: Int,
        val current: () -> Int,
        val onChange: (Int) -> Unit
    )

    private var cfg: SkyIslandConfig = SkyIslandConfig.loadClient().copySanitized()
    private var activeTab = 0
    private var categoryFilter = 0
    private var modNamespaces: List<String> = listOf("")
    private var selectedModIdx = 0
    private val tabScroll = IntArray(4)
    private var lastContentHeight = 0

    private val allBiomes = ArrayList<BiomeEntry>()
    private var filteredBiomes: List<BiomeEntry> = emptyList()
    private var searchBox: EditBox? = null
    private var lastQuery = ""
    private var pickingSecondary = false

    private val clickRegions = ArrayList<ClickRegion>()
    private val sliderRegions = ArrayList<SliderRegion>()
    private var draggingSlider: SliderRegion? = null

    private var winX = 0
    private var winY = 0
    private var winW = 0
    private var winH = 0
    private var contentX = 0
    private var contentY = 0
    private var contentW = 0
    private var contentH = 0

    private var clipTop = 0
    private var clipBottom = Int.MAX_VALUE
    private var searchBoxInViewport = false

    override fun init() {
        super.init()
        winW = min(660, width - 20).coerceAtLeast(min(360, width - 8))
        winH = min(424, height - 18).coerceAtLeast(min(260, height - 8))
        winX = (width - winW) / 2
        winY = (height - winH) / 2

        val box = EditBox(font, 0, 0, 140, 18, Component.empty())
        box.setMaxLength(64)
        box.isBordered = false
        box.setTextColor(theme().onSurface)
        box.setHint(Component.empty())
        box.value = lastQuery
        box.setResponder { q ->
            lastQuery = q
            tabScroll[1] = 0
            rebuildFilter()
        }
        addWidget(box)
        searchBox = box

        loadBiomesFromRegistry()
        rebuildFilter()
    }

    override fun isPauseScreen(): Boolean = false

    private fun save() {
        BetterModsCompat.optimizerEnabled = cfg.optimizeBetterMods
        SkyIslandConfig.saveClient(cfg)
    }

    private fun theme(): M3Palette = M3Theme.get(PavingConfig.clientConfig.m3SeedTheme)

    private fun loadBiomesFromRegistry() {
        allBiomes.clear()
        val nsSet = LinkedHashSet<String>()
        nsSet.add("")
        val level = Minecraft.getInstance().level ?: return
        val reg = level.registryAccess().registryOrThrow(Registries.BIOME)
        for (entry in reg.entrySet()) {
            val loc = entry.key.location()
            val ns = loc.namespace
            val path = loc.path
            nsSet.add(ns)
            val id = loc.toString()
            val tKey = "biome.$ns.$path"
            val name = if (I18n.exists(tKey)) I18n.get(tKey) else path.replace('_', ' ')
            val cat = classifyBiome(ns, path, entry.value.baseTemperature)
            val grass = (entry.value.getGrassColor(0.0, 0.0) and 0xFFFFFF) or (0xFF shl 24)
            allBiomes.add(BiomeEntry(id, ns, path, name, cat, grass))
        }
        modNamespaces = nsSet.toList()
        if (selectedModIdx >= modNamespaces.size) selectedModIdx = 0
        allBiomes.sortWith(
            compareBy<BiomeEntry> { it.id != cfg.targetBiome }
                .thenBy { !cfg.dualBiomeBlend || it.id != cfg.secondaryBiome }
                .thenBy { it.namespace != "minecraft" }
                .thenBy { it.displayName }
        )
    }

    private fun classifyBiome(ns: String, path: String, temp: Float): Int {
        if (ns == "betternether") return 6
        if (ns == "betterend") return 7
        if (path.contains("nether") || path.contains("crimson") || path.contains("warped") ||
            path.contains("basalt") || path.contains("soul_sand")
        ) return 6
        if (path.contains("end") && !path.contains("meadow")) return 7
        if (path.contains("ocean") || path.contains("river") || path.contains("beach") || path.contains("stony_shore")) return 5
        if (path.contains("snow") || path.contains("frozen") || path.contains("ice") || path.contains("grove") ||
            path.contains("peaks") || path.contains("taiga") || path.contains("windswept_hills") ||
            path.contains("windswept_gravelly") || temp <= 0.25f
        ) return 2
        if (path.contains("desert") || path.contains("badlands") || path.contains("savanna") || temp >= 1.2f) return 3
        if (path.contains("jungle") || path.contains("swamp") || path.contains("mangrove") ||
            path.contains("lush") || path.contains("mushroom") || path.contains("dripstone") || path.contains("deep_dark")
        ) return 4
        if (ns != "minecraft") return 8
        return 1
    }

    private fun rebuildFilter() {
        val q = lastQuery.trim().lowercase()
        val modFilter = modNamespaces.getOrElse(selectedModIdx) { "" }
        filteredBiomes = allBiomes.filter { entry ->
            val modOk = modFilter.isEmpty() || entry.namespace == modFilter
            val catOk = when (categoryFilter) {
                0 -> true
                8 -> entry.namespace != "minecraft"
                9 -> entry.namespace == "betterend"
                10 -> entry.namespace == "betternether"
                else -> entry.category == categoryFilter
            }
            val qOk = q.isEmpty() ||
                entry.displayName.lowercase().contains(q) ||
                entry.id.lowercase().contains(q) ||
                entry.path.lowercase().contains(q)
            modOk && catOk && qOk
        }
    }

    override fun renderBackground(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        M3Draw.drawGlassBackdrop(g, width, height, winX, winY, winW, winH, theme())
    }

    override fun render(g: GuiGraphics, mouseX: Int, mouseY: Int, delta: Float) {
        renderBackground(g, mouseX, mouseY, delta)
        val t = theme()
        clickRegions.clear()
        sliderRegions.clear()
        clipTop = 0
        clipBottom = height
        searchBoxInViewport = false

        M3Draw.drawGlassPanel(
            g, winX, winY, winW, winH, 20, t,
            elevated = true, topCol = t.glassTop, botCol = t.glassBottom, shadowLayers = 4
        )

        val barH = 40
        val footerH = 44
        val railW = (winW * 0.13f).roundToInt().coerceIn(70, 84)
        val showSideCard = winW >= 580
        val sideCardW = if (showSideCard) 172 else 0

        // Top App Bar (clean single-line title + compact target biome chip + close)
        val barDiv = if (t.isDark) M3Theme.withAlpha(t.rimHighlight, 48) else M3Theme.withAlpha(t.rimHighlight, 175)
        g.fill(winX + 14, winY + barH, winX + winW - 14, winY + barH + 1, barDiv)
        M3Draw.fillCircle(g, winX + 20, winY + barH / 2, 6, M3Theme.withAlpha(t.primary, 65))
        M3Draw.fillCircle(g, winX + 20, winY + barH / 2, 4, t.primary)

        val closeSize = 24
        val closeX = winX + winW - closeSize - 12
        val closeY = winY + (barH - closeSize) / 2
        val hoverClose = mouseX in closeX..(closeX + closeSize) && mouseY in closeY..(closeY + closeSize)
        M3Draw.fillRoundedRect(
            g, closeX, closeY, closeSize, closeSize, 9,
            if (hoverClose) t.surfaceHigh else M3Theme.withAlpha(t.surfaceContainer, 185)
        )
        M3Draw.strokeGlassBevelF(
            g, closeX.toFloat(), closeY.toFloat(), closeSize.toFloat(), closeSize.toFloat(), 9f,
            t.rimHighlight, M3Theme.withAlpha(t.outline, 100), 0.85f
        )
        g.drawString(font, "×", closeX + 9, closeY + 8, t.onSurfaceVariant, false)
        registerClick(closeX, closeY, closeSize, closeSize, clipped = false) {
            save()
            onClose()
        }

        val activeBiomeLabel = when (cfg.biomeMode) {
            SkyBiomeMode.FOLLOW_WORLD, SkyBiomeMode.RANDOM_BIOME -> I18n.get(cfg.biomeMode.key)
            SkyBiomeMode.SELECTED -> formatBiomeName(cfg.targetBiome)
        }
        val badgeText = M3Draw.fitText(font, activeBiomeLabel, 140)
        val badgeW = font.width(badgeText) + 18
        val badgeX = closeX - badgeW - 8
        M3Draw.fillRoundedRect(g, badgeX, winY + (barH - 20) / 2, badgeW, 20, 10, t.secondaryContainer)
        M3Draw.strokeGlassBevelF(g, badgeX.toFloat(), (winY + (barH - 20) / 2).toFloat(), badgeW.toFloat(), 20f, 10f, t.rimHighlight, M3Theme.withAlpha(t.outline, 90), 0.75f)
        g.drawString(font, badgeText, badgeX + 9, winY + (barH - 8) / 2, t.onSecondaryContainer, false)

        val titleTxt = I18n.get("terrapaver.island.gui.title")
        val titleX = winX + 32
        g.drawString(font, M3Draw.fitText(font, titleTxt, badgeX - titleX - 10), titleX, winY + (barH - 8) / 2, t.onSurface, false)

        // Left Navigation Rail
        val railDiv = if (t.isDark) M3Theme.withAlpha(t.rimHighlight, 44) else M3Theme.withAlpha(t.rimHighlight, 165)
        g.fill(winX + railW, winY + barH + 6, winX + railW + 1, winY + winH - footerH - 6, railDiv)
        val railX = winX + 6
        val railY = winY + barH + 10

        val tabs = listOf(
            "terrapaver.island.tab.shape",
            "terrapaver.island.tab.biome",
            "terrapaver.island.tab.features",
            "terrapaver.island.tab.placement"
        )
        val tabH = 34
        val pillW = railW - 14
        tabs.forEachIndexed { idx, key ->
            val ty = railY + idx * (tabH + 5)
            val active = activeTab == idx
            val hovered = mouseX in railX..(railX + pillW) && mouseY in ty..(ty + tabH)
            if (active) {
                M3Draw.fillGradientRoundedRect(
                    g, railX, ty, pillW, tabH, 11,
                    M3Theme.blend(t.primaryContainer, 0xFFFFFFFF.toInt(), if (t.isDark) 0.08f else 0.18f),
                    t.primaryContainer
                )
                M3Draw.strokeGlassBevelF(
                    g, railX.toFloat(), ty.toFloat(), pillW.toFloat(), tabH.toFloat(), 11f,
                    t.rimHighlight, M3Theme.withAlpha(t.primary, 110), 0.9f
                )
                M3Draw.fillRoundedRect(g, railX + 2, ty + 8, 3, tabH - 16, 2, t.primary)
            } else if (hovered) {
                M3Draw.fillRoundedRect(g, railX, ty, pillW, tabH, 11, M3Theme.withAlpha(t.surfaceContainer, 180))
                M3Draw.strokeRoundedRect(g, railX, ty, pillW, tabH, 11, M3Theme.withAlpha(t.rimHighlight, 115), 0.75f)
            }
            val label = M3Draw.fitText(font, I18n.get(key), pillW - 12)
            g.drawString(
                font,
                label,
                railX + (pillW - font.width(label)) / 2,
                ty + (tabH - 8) / 2,
                if (active) t.onPrimaryContainer else t.onSurfaceVariant,
                false
            )
            registerClick(railX, ty, pillW, tabH, clipped = false) {
                activeTab = idx
            }
        }

        // Main Scrollable Viewport
        contentX = winX + railW + 12
        contentY = winY + barH + 8
        contentW = winW - railW - sideCardW - (if (showSideCard) 28 else 22)
        contentH = winH - barH - footerH - 16

        val maxScroll = max(0, lastContentHeight - contentH)
        tabScroll[activeTab] = tabScroll[activeTab].coerceIn(0, maxScroll)

        val bodyMouseY = if (mouseX in contentX..(contentX + contentW) && mouseY in contentY..(contentY + contentH)) mouseY else -10000

        clipTop = contentY
        clipBottom = contentY + contentH
        g.enableScissor(contentX, contentY, contentX + contentW, contentY + contentH)

        val yStart = contentY - tabScroll[activeTab]
        val endY = when (activeTab) {
            0 -> renderShapeTab(g, contentX, yStart, contentW - 8, mouseX, bodyMouseY)
            1 -> renderBiomeTab(g, contentX, yStart, contentW - 8, mouseX, bodyMouseY, delta)
            2 -> renderFeaturesTab(g, contentX, yStart, contentW - 8, mouseX, bodyMouseY)
            else -> renderPlacementTab(g, contentX, yStart, contentW - 8, mouseX, bodyMouseY)
        }
        g.disableScissor()
        clipTop = 0
        clipBottom = height
        lastContentHeight = (endY - yStart).coerceAtLeast(0)

        searchBox?.let { box ->
            box.visible = searchBoxInViewport
            box.setEditable(searchBoxInViewport)
            if (!searchBoxInViewport && box.isFocused) box.isFocused = false
        }

        // Slim M3 Scrollbar
        val newMaxScroll = max(0, lastContentHeight - contentH)
        if (newMaxScroll > 0) {
            val trackX = contentX + contentW - 4
            val thumbH = max(20, (contentH * contentH) / max(contentH + 1, lastContentHeight))
            val thumbY = contentY + ((contentH - thumbH) * (tabScroll[activeTab].toFloat() / max(1, newMaxScroll).toFloat())).roundToInt()
            M3Draw.fillRoundedRect(g, trackX, contentY + 2, 4, contentH - 4, 2, t.surfaceHigh)
            M3Draw.fillRoundedRect(g, trackX, thumbY, 4, thumbH, 2, t.primary)
        }

        // Right-side Live Overview Card
        if (showSideCard) {
            renderOverviewCard(g, winX + winW - sideCardW - 12, contentY, sideCardW, contentH)
        }

        // Bottom Footer Action Bar
        val fy = winY + winH - footerH
        val footDiv = if (t.isDark) M3Theme.withAlpha(t.rimHighlight, 48) else M3Theme.withAlpha(t.rimHighlight, 175)
        g.fill(winX + 14, fy, winX + winW - 14, fy + 1, footDiv)
        val btnY = fy + 9

        val resetLbl = I18n.get("terrapaver.action.reset")
        val resetW = (font.width(resetLbl) + 22).coerceIn(76, 120)
        val resetX = winX + winW - resetW - 14

        var bx = winX + 14
        val maxLeftX = resetX - 8
        val spawnW = min(104, max(72, maxLeftX - bx))
        if (spawnW >= 64) {
            drawButton(g, bx, btnY, spawnW, 26, I18n.get("terrapaver.island.btn.spawn"), ButtonStyle.FILLED, mouseX, mouseY) {
                spawnAbovePlayerNow()
            }
            bx += spawnW + 8
        }

        if (ClientSkyIslandState.canUndo && bx + 68 <= maxLeftX) {
            val undoW = min(84, maxLeftX - bx)
            drawButton(g, bx, btnY, undoW, 26, I18n.get("terrapaver.island.btn.undo"), ButtonStyle.TONAL, mouseX, mouseY) {
                TerraPaverNet.sendToServer(TerraPaverNet.C2SSkyIslandControl(TerraPaverNet.ISLAND_ACTION_UNDO))
            }
            bx += undoW + 8
        }

        if (ClientSkyIslandState.active && bx + 68 <= maxLeftX) {
            val cancelW = min(84, maxLeftX - bx)
            drawButton(g, bx, btnY, cancelW, 26, I18n.get("terrapaver.btn.cancel"), ButtonStyle.DANGER, mouseX, mouseY) {
                TerraPaverNet.sendToServer(TerraPaverNet.C2SSkyIslandControl(TerraPaverNet.ISLAND_ACTION_CANCEL))
            }
        }

        drawButton(g, resetX, btnY, resetW, 26, resetLbl, ButtonStyle.OUTLINED, mouseX, mouseY) {
            resetDefaults()
        }
    }

    private fun resetDefaults() {
        cfg = SkyIslandConfig()
        SkyIslandConfig.saveClient(cfg)
        pickingSecondary = false
        categoryFilter = 0
        selectedModIdx = 0
        lastQuery = ""
        searchBox?.value = ""
        tabScroll.fill(0)
        rebuildFilter()
    }

    private fun renderShapeTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int): Int {
        var y = startY
        y = drawSectionCard(g, x, y, w, 108) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.archetype"))
            val shapes = SkyIslandShape.entries
            val colW = (cw - 8) / 2
            shapes.forEachIndexed { idx, s ->
                val col = idx % 2
                val row = idx / 2
                drawChoiceChip(g, cx + col * (colW + 8), cy + 18 + row * 27, colW, 23, I18n.get(s.key), cfg.shape == s, true, mouseX, mouseY) {
                    cfg.shape = s
                    save()
                }
            }
        }

        y += 8
        y = drawSectionCard(g, x, y, w, 162) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.geometry"))
            drawSliderRow(g, cx, cy + 18, cw, I18n.get("terrapaver.island.opt.radius"), "${cfg.radius} m", 8, 64, { cfg.radius }) {
                cfg.radius = it; save()
            }
            drawSliderRow(g, cx, cy + 52, cw, I18n.get("terrapaver.island.opt.depth"), "${cfg.depth} m", 8, 72, { cfg.depth }) {
                cfg.depth = it; save()
            }
            drawSliderRow(g, cx, cy + 86, cw, I18n.get("terrapaver.island.opt.relief"), "${cfg.topRelief} m", 2, 32, { cfg.topRelief }) {
                cfg.topRelief = it; save()
            }
            drawSliderRow(g, cx, cy + 120, cw, I18n.get("terrapaver.island.opt.roughness"), "${cfg.roughness}%", 10, 100, { cfg.roughness }) {
                cfg.roughness = it; save()
            }
        }

        y += 8
        y = drawSectionCard(g, x, y, w, 58) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.seed"))
            drawToggleRow(g, cx, cy + 18, cw - 98, I18n.get("terrapaver.island.opt.random_seed"), cfg.seed == 0L, true, mouseX, mouseY) {
                cfg.seed = if (cfg.seed == 0L) kotlin.random.Random.nextLong(1L, 0xFFFFFL) else 0L
                save()
            }
            val seedText = if (cfg.seed == 0L) I18n.get("terrapaver.island.seed.auto") else "#${(cfg.seed and 0xFFFFFL)}"
            drawTonalChipButton(g, cx + cw - 90, cy + 18, 90, 22, seedText, mouseX, mouseY) {
                cfg.seed = kotlin.random.Random.nextLong(1L, 0xFFFFFL)
                save()
            }
        }
        return y + 8
    }

    private fun renderBiomeTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int, delta: Float): Int {
        var y = startY
        val t = theme()
        val isCustomBiome = cfg.biomeMode == SkyBiomeMode.SELECTED

        // 1. Biome Source Mode (Follow / Random / Select)
        val modeCardH = if (isCustomBiome) 96 else 58
        y = drawSectionCard(g, x, y, w, modeCardH) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.biome_mode"))
            val modes = SkyBiomeMode.entries
            val colW = (cw - 12) / 3
            modes.forEachIndexed { idx, m ->
                drawChoiceChip(g, cx + idx * (colW + 6), cy + 18, colW, 24, I18n.get(m.key), cfg.biomeMode == m, true, mouseX, mouseY) {
                    cfg.biomeMode = m
                    if (m != SkyBiomeMode.SELECTED) pickingSecondary = false
                    save()
                }
            }
            // Dual-biome blend ONLY appears when choosing custom biomes (eliminates conflict with Follow/Random!)
            if (isCustomBiome) {
                drawToggleRow(
                    g, cx, cy + 50, cw - 112,
                    I18n.get("terrapaver.island.opt.dual_blend"),
                    cfg.dualBiomeBlend,
                    true, mouseX, mouseY
                ) {
                    cfg.dualBiomeBlend = !cfg.dualBiomeBlend
                    if (!cfg.dualBiomeBlend) pickingSecondary = false
                    save()
                }
                if (cfg.dualBiomeBlend) {
                    val targetLabel = if (pickingSecondary) I18n.get("terrapaver.island.picking_secondary") else I18n.get("terrapaver.island.picking_primary")
                    drawTonalChipButton(g, cx + cw - 104, cy + 50, 104, 22, targetLabel, mouseX, mouseY) {
                        pickingSecondary = !pickingSecondary
                    }
                }
            }
        }

        // 2. Full 64+ Vanilla & Modded Biome Picker (immediately visible when Select Biome is active)
        if (isCustomBiome) {
            y += 8
            val innerW = w - 28
            val catKeys = arrayOf(
                "terrapaver.biome.cat.all",
                "terrapaver.biome.cat.forest",
                "terrapaver.biome.cat.cold",
                "terrapaver.biome.cat.dry",
                "terrapaver.biome.cat.lush",
                "terrapaver.biome.cat.water",
                "terrapaver.biome.cat.nether",
                "terrapaver.biome.cat.end",
                "terrapaver.biome.cat.modded",
                "terrapaver.biome.cat.betterend",
                "terrapaver.biome.cat.betternether"
            )
            var chipLines = 1
            var simX = 0
            val hasModded = modNamespaces.size > 2 || allBiomes.any { it.namespace != "minecraft" }
            for (i in catKeys.indices) {
                if (i == 8 && !hasModded) continue
                if (i == 9 && !BetterModsCompat.hasBetterEnd) continue
                if (i == 10 && !BetterModsCompat.hasBetterNether) continue
                val cwChip = font.width(I18n.get(catKeys[i])) + 14
                if (simX > 0 && simX + cwChip > innerW) {
                    simX = 0
                    chipLines++
                }
                simX += cwChip + 4
            }
            if (modNamespaces.size > 2) {
                val modName = modNamespaces.getOrElse(selectedModIdx) { "" }.ifEmpty { I18n.get("terrapaver.biome.mod_all") }
                val mw = font.width(M3Draw.fitText(font, modName, 96)) + 14
                if (simX > 0 && simX + mw > innerW) chipLines++
            }

            val chipsHeight = chipLines * 24
            val rows = (filteredBiomes.size + 1) / 2
            val headerAndFilterH = 48 + chipsHeight + 6
            val cardH = headerAndFilterH + rows * 28 + 10

            y = drawSectionCard(g, x, y, w, cardH) { cx, cy, cw ->
                val titleKey = if (pickingSecondary && cfg.dualBiomeBlend) "terrapaver.island.pick_secondary" else "terrapaver.island.pick_primary"
                drawHeader(g, cx, cy, "${I18n.get(titleKey)} (${filteredBiomes.size}/${allBiomes.size})")

                val searchY = cy + 16
                val focused = searchBox?.isFocused == true
                M3Draw.fillRoundedRect(g, cx, searchY, cw, 24, 12, t.surfaceContainer)
                M3Draw.strokeRoundedRect(g, cx, searchY, cw, 24, 12, if (focused) t.primary else t.outlineVariant)
                searchBox?.let { box ->
                    box.x = cx + 10
                    box.y = searchY + 8
                    box.width = (cw - 20).coerceAtLeast(30)
                    box.setTextColor(t.onSurface)
                    if (searchY + 22 >= clipTop && searchY + 2 <= clipBottom) {
                        searchBoxInViewport = true
                        if (lastQuery.isEmpty() && !focused) {
                            g.drawString(font, M3Draw.fitText(font, I18n.get("terrapaver.biome.search_hint"), cw - 20), cx + 10, searchY + 8, t.onSurfaceVariant, false)
                        }
                        box.render(g, mouseX, mouseY, delta)
                    }
                }

                var chipX = cx
                var chipY = searchY + 30
                for (i in catKeys.indices) {
                    if (i == 8 && !hasModded) continue
                    if (i == 9 && !BetterModsCompat.hasBetterEnd) continue
                    if (i == 10 && !BetterModsCompat.hasBetterNether) continue
                    val lbl = I18n.get(catKeys[i])
                    val cwChip = font.width(lbl) + 14
                    if (chipX > cx && chipX + cwChip > cx + cw) {
                        chipX = cx
                        chipY += 24
                    }
                    val sel = categoryFilter == i
                    val hov = mouseX in chipX..(chipX + cwChip) && mouseY in chipY..(chipY + 20) && mouseY in clipTop..clipBottom
                    val bg = if (sel) t.primaryContainer else if (hov) t.surfaceHigh else t.surfaceContainer
                    if (chipY + 20 >= clipTop - 4 && chipY <= clipBottom + 4) {
                        M3Draw.fillRoundedRect(g, chipX, chipY, cwChip, 20, 10, bg)
                        g.drawString(font, lbl, chipX + 7, chipY + 6, if (sel) t.onPrimaryContainer else t.onSurfaceVariant, false)
                    }
                    registerClick(chipX, chipY, cwChip, 20, clipped = true) {
                        categoryFilter = i
                        rebuildFilter()
                    }
                    chipX += cwChip + 4
                }
                if (modNamespaces.size > 2) {
                    val modName = modNamespaces.getOrElse(selectedModIdx) { "" }.ifEmpty { I18n.get("terrapaver.biome.mod_all") }
                    val modLbl = M3Draw.fitText(font, modName, 96)
                    val mw = font.width(modLbl) + 14
                    if (chipX > cx && chipX + mw > cx + cw) {
                        chipX = cx
                        chipY += 24
                    }
                    val modActive = selectedModIdx != 0
                    if (chipY + 20 >= clipTop - 4 && chipY <= clipBottom + 4) {
                        M3Draw.fillRoundedRect(g, chipX, chipY, mw, 20, 10, if (modActive) t.secondaryContainer else t.surfaceContainer)
                        g.drawString(font, modLbl, chipX + 7, chipY + 6, if (modActive) t.onSecondaryContainer else t.primary, false)
                    }
                    registerClick(chipX, chipY, mw, 20, clipped = true) {
                        selectedModIdx = (selectedModIdx + 1) % max(1, modNamespaces.size)
                        rebuildFilter()
                    }
                }

                val gridStartY = cy + headerAndFilterH
                val colW = (cw - 8) / 2
                for (i in filteredBiomes.indices) {
                    val b = filteredBiomes[i]
                    val col = i % 2
                    val row = i / 2
                    val bx = cx + col * (colW + 8)
                    val by = gridStartY + row * 28
                    if (by + 24 < clipTop - 6 || by > clipBottom + 6) continue
                    val selected = if (pickingSecondary && cfg.dualBiomeBlend) cfg.secondaryBiome == b.id else cfg.targetBiome == b.id
                    drawBiomeChip(g, bx, by, colW, 24, b.displayName, b.grassColor, selected, mouseX, mouseY) {
                        if (pickingSecondary && cfg.dualBiomeBlend) {
                            cfg.secondaryBiome = b.id
                        } else {
                            cfg.targetBiome = b.id
                        }
                        save()
                    }
                }
            }
        }

        // 3. Strict Vertical Biome Isolation & Native Persistence Card
        y += 8
        val isoCardH = if (cfg.strictBiomeIsolation) 104 else 68
        y = drawSectionCard(g, x, y, w, isoCardH) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.isolation"))
            drawToggleRow(
                g, cx, cy + 18, cw,
                I18n.get("terrapaver.island.opt.strict_isolation"),
                cfg.strictBiomeIsolation,
                true, mouseX, mouseY
            ) {
                cfg.strictBiomeIsolation = !cfg.strictBiomeIsolation
                save()
            }
            g.drawString(font, M3Draw.fitText(font, I18n.get("terrapaver.island.opt.strict_isolation_desc"), cw), cx, cy + 44, t.onSurfaceVariant, false)
            if (cfg.strictBiomeIsolation) {
                drawSliderRow(g, cx, cy + 60, cw, I18n.get("terrapaver.island.opt.sky_pad"), "+${cfg.islandSkyBiomePadding} m", 0, 48, { cfg.islandSkyBiomePadding }) {
                    cfg.islandSkyBiomePadding = it; save()
                }
            }
        }

        return y + 8
    }

    private fun renderFeaturesTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int): Int {
        var y = startY

        // Card 1: Flora, Caves & Wildlife (non-conflicting parent->child hierarchy)
        val floraRows = if (cfg.generateTreesAndFlora) 5 else 4
        y = drawSectionCard(g, x, y, w, 24 + floraRows * 26) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.ecology_flora"))
            var ry = cy + 18
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.trees"), cfg.generateTreesAndFlora, true, mouseX, mouseY) {
                cfg.generateTreesAndFlora = !cfg.generateTreesAndFlora; save()
            }
            ry += 26
            if (cfg.generateTreesAndFlora) {
                drawToggleRow(g, cx + 10, ry, cw - 10, I18n.get("terrapaver.island.opt.vanilla_features"), cfg.useVanillaFeatures, true, mouseX, mouseY) {
                    cfg.useVanillaFeatures = !cfg.useVanillaFeatures; save()
                }
                ry += 26
            }
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.caves_ores"), cfg.generateCavesAndOres, true, mouseX, mouseY) {
                cfg.generateCavesAndOres = !cfg.generateCavesAndOres; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.hanging"), cfg.generateHangingDetails, true, mouseX, mouseY) {
                cfg.generateHangingDetails = !cfg.generateHangingDetails; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.wildlife"), cfg.spawnWildlife, true, mouseX, mouseY) {
                cfg.spawnWildlife = !cfg.spawnWildlife; save()
            }
        }

        // Card 2: Water & Sky
        y += 8
        var waterRows = 3 // Water toggle + Debris + Sky Path toggle
        if (cfg.generateWaterFeature) {
            waterRows++ // Waterfall toggle
            if (cfg.skyWaterfall) waterRows++ // Freefall toggle
        }
        val pathMatH = if (cfg.generateSkyPath) 32 else 0
        y = drawSectionCard(g, x, y, w, 24 + waterRows * 26 + pathMatH) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.water_sky"))
            var ry = cy + 18
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.water"), cfg.generateWaterFeature, true, mouseX, mouseY) {
                cfg.generateWaterFeature = !cfg.generateWaterFeature; save()
            }
            ry += 26
            if (cfg.generateWaterFeature) {
                drawToggleRow(g, cx + 10, ry, cw - 10, I18n.get("terrapaver.island.opt.waterfall"), cfg.skyWaterfall, true, mouseX, mouseY) {
                    cfg.skyWaterfall = !cfg.skyWaterfall; save()
                }
                ry += 26
                if (cfg.skyWaterfall) {
                    drawToggleRow(g, cx + 20, ry, cw - 20, I18n.get("terrapaver.island.opt.waterfall_freefall"), cfg.waterfallFreefall, true, mouseX, mouseY) {
                        cfg.waterfallFreefall = !cfg.waterfallFreefall; save()
                    }
                    ry += 26
                }
            }
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.debris"), cfg.generateFloatingDebris, true, mouseX, mouseY) {
                cfg.generateFloatingDebris = !cfg.generateFloatingDebris; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.sky_path"), cfg.generateSkyPath, true, mouseX, mouseY) {
                cfg.generateSkyPath = !cfg.generateSkyPath; save()
            }
            if (cfg.generateSkyPath) {
                ry += 26
                val mats = SkyPathMaterial.entries
                val colW = (cw - 18) / 2
                mats.forEachIndexed { idx, pm ->
                    drawChoiceChip(
                        g,
                        cx + 10 + idx * (colW + 8),
                        ry,
                        colW,
                        22,
                        I18n.get(pm.key),
                        cfg.skyPathMaterial == pm,
                        true,
                        mouseX,
                        mouseY
                    ) {
                        cfg.skyPathMaterial = pm
                        save()
                    }
                }
            }
        }

        // Card 3: BetterEnd & BetterNether Integration + Optimizer (COMPLETELY HIDDEN unless at least one is installed!)
        if (BetterModsCompat.hasAnyBetterMod) {
            y += 8
            var modRows = 1 // Optimizer toggle
            if (BetterModsCompat.hasBetterEnd) modRows++
            if (BetterModsCompat.hasBetterNether) modRows++
            val cleanedTotal = BetterModsCompat.cleanedCacheEntries.get() + BetterModsCompat.cleanedStrayMoths.get()
            val statsExtraH = if (cleanedTotal > 0) 14 else 0
            y = drawSectionCard(g, x, y, w, 24 + modRows * 26 + statsExtraH) { cx, cy, cw ->
                val headerKey = when {
                    BetterModsCompat.hasBetterEnd && BetterModsCompat.hasBetterNether -> "terrapaver.island.section.better_mods_both"
                    BetterModsCompat.hasBetterEnd -> "terrapaver.island.section.better_mods_end"
                    else -> "terrapaver.island.section.better_mods_nether"
                }
                drawHeader(g, cx, cy, I18n.get(headerKey))
                var ry = cy + 18
                if (BetterModsCompat.hasBetterEnd) {
                    drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.integrate_betterend"), cfg.integrateBetterEnd, true, mouseX, mouseY) {
                        cfg.integrateBetterEnd = !cfg.integrateBetterEnd; save()
                    }
                    ry += 26
                }
                if (BetterModsCompat.hasBetterNether) {
                    drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.integrate_betternether"), cfg.integrateBetterNether, true, mouseX, mouseY) {
                        cfg.integrateBetterNether = !cfg.integrateBetterNether; save()
                    }
                    ry += 26
                }
                drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.optimize_bettermods"), cfg.optimizeBetterMods, true, mouseX, mouseY) {
                    cfg.optimizeBetterMods = !cfg.optimizeBetterMods; save()
                }
                if (cleanedTotal > 0) {
                    ry += 22
                    val statsText = I18n.get(
                        "terrapaver.island.better_mods.stats",
                        BetterModsCompat.cleanedCacheEntries.get(),
                        BetterModsCompat.cleanedStrayMoths.get()
                    )
                    g.drawString(font, M3Draw.fitText(font, statsText, cw), cx, ry, theme().onSurfaceVariant, false)
                }
            }
        }

        return y + 8
    }

    private fun renderPlacementTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int): Int {
        var y = startY
        y = drawSectionCard(g, x, y, w, 64) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.placement"))
            val modes = SkyPlacementMode.entries
            val colW = (cw - 12) / 3
            modes.forEachIndexed { idx, pm ->
                drawChoiceChip(g, cx + idx * (colW + 6), cy + 18, colW, 24, I18n.get(pm.key), cfg.placementMode == pm, true, mouseX, mouseY) {
                    cfg.placementMode = pm
                    save()
                }
            }
        }

        y += 8
        y = drawSectionCard(g, x, y, w, 124) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.build"))
            drawSliderRow(g, cx, cy + 18, cw, I18n.get("terrapaver.island.opt.elevation"), "+${cfg.altitudeOffset} Y", 8, 180, { cfg.altitudeOffset }) {
                cfg.altitudeOffset = it; save()
            }
            drawSliderRow(g, cx, cy + 52, cw, I18n.get("terrapaver.island.opt.speed"), "${cfg.buildSpeed} /t", 150, 3000, { cfg.buildSpeed }) {
                cfg.buildSpeed = it; save()
            }
            drawToggleRow(g, cx, cy + 88, cw, I18n.get("terrapaver.island.opt.preserve_blocks"), cfg.preserveExistingBlocks, true, mouseX, mouseY) {
                cfg.preserveExistingBlocks = !cfg.preserveExistingBlocks; save()
            }
        }
        return y + 8
    }

    private fun renderOverviewCard(g: GuiGraphics, x: Int, y: Int, w: Int, h: Int) {
        val t = theme()
        M3Draw.drawCard(g, x, y, w, h, t, elevated = true, radius = 13)

        val cx = x + 12
        val cw = w - 24
        g.drawString(font, I18n.get("terrapaver.island.overview.title"), cx, y + 10, t.onSurface, false)

        val boxX = cx
        val boxY = y + 25
        val boxW = cw
        val boxH = min(130, h - 110).coerceAtLeast(78)
        M3Draw.fillRoundedRect(g, boxX, boxY, boxW, boxH, 12, 0xFF0E1D2F.toInt())

        val midX = boxX + boxW / 2
        val topSurfY = boxY + (boxH * 0.40f).roundToInt()
        val halfSpan = (boxW * 0.34f).roundToInt()
        val depthH = (boxH * 0.34f).roundToInt()

        M3Draw.fillRoundedRect(g, boxX + 8, boxY + boxH - 14, boxW - 16, 10, 4, 0xFF3E6B48.toInt())

        if (cfg.strictBiomeIsolation) {
            val isoY = topSurfY + depthH + 4
            var dx = boxX + 10
            while (dx < boxX + boxW - 12) {
                g.fill(dx, isoY, dx + 6, isoY + 1, 0xFFE6B84C.toInt())
                dx += 10
            }
        }

        for (row in 0..depthH) {
            val frac = 1f - (row.toFloat() / depthH.toFloat())
            val span = (halfSpan * frac * (0.85f + 0.15f * sin(row * 0.6f))).roundToInt().coerceAtLeast(2)
            val col = if (row < 3) 0xFF6B5344.toInt() else 0xFF566370.toInt()
            g.fill(midX - span, topSurfY + row, midX + span, topSurfY + row + 1, col)
        }
        M3Draw.fillRoundedRect(g, midX - halfSpan, topSurfY - 3, halfSpan * 2, 5, 2, 0xFF47B36C.toInt())

        if (cfg.generateTreesAndFlora) {
            g.fill(midX - 16, topSurfY - 11, midX - 13, topSurfY - 3, 0xFF6B4226.toInt())
            M3Draw.fillCircle(g, midX - 15, topSurfY - 14, 7, 0xFFEC7AA8.toInt())
            g.fill(midX + 12, topSurfY - 10, midX + 15, topSurfY - 3, 0xFF6B4226.toInt())
            M3Draw.fillCircle(g, midX + 13, topSurfY - 12, 6, 0xFF46A65A.toInt())
        }

        if (cfg.generateWaterFeature && cfg.skyWaterfall) {
            g.fill(midX + halfSpan - 6, topSurfY - 2, midX + halfSpan - 3, topSurfY + depthH + 4, 0xFF4DA6FF.toInt())
        }

        if (cfg.generateFloatingDebris) {
            M3Draw.fillCircle(g, midX - halfSpan - 12, topSurfY + 12, 3, 0xFF7B8B9A.toInt())
            M3Draw.fillCircle(g, midX + halfSpan + 11, topSurfY + 18, 2, 0xFF7B8B9A.toInt())
        }

        if (cfg.generateSkyPath) {
            val pathCol = if (cfg.skyPathMaterial == SkyPathMaterial.WOOD) 0xFFB08456.toInt() else 0xFF9FB0BE.toInt()
            val groundY = boxY + boxH - 14
            val steps = 9
            for (s in 0..steps) {
                val frac = s.toFloat() / steps.toFloat()
                val px = (midX - halfSpan + 3 - sin(frac * PI) * 14.0 - frac * 10.0).roundToInt()
                val py = (topSurfY + frac * (groundY - topSurfY)).roundToInt()
                g.fill(px - 2, py, px + 3, py + 2, pathCol)
                if (s % 3 == 0) {
                    g.fill(px, py - 2, px + 1, py, 0xFFFFDF84.toInt())
                }
            }
        }

        var sy = boxY + boxH + 10
        val isoText = if (cfg.strictBiomeIsolation) I18n.get("terrapaver.island.iso_on") else I18n.get("terrapaver.island.iso_off")
        val biomeLabel = when (cfg.biomeMode) {
            SkyBiomeMode.FOLLOW_WORLD, SkyBiomeMode.RANDOM_BIOME -> I18n.get(cfg.biomeMode.key)
            SkyBiomeMode.SELECTED -> formatBiomeName(cfg.targetBiome)
        }
        val lines = listOf(
            "${I18n.get("terrapaver.island.spec.shape")}: ${I18n.get(cfg.shape.key)}",
            "${I18n.get("terrapaver.island.spec.biome")}: $biomeLabel",
            "${I18n.get("terrapaver.island.spec.size")}: R${cfg.radius} × D${cfg.depth}",
            "${I18n.get("terrapaver.island.spec.isolation")}: $isoText",
            I18n.get("terrapaver.island.persist_note")
        )
        for (l in lines) {
            if (sy + 11 > y + h - 6) break
            g.drawString(font, M3Draw.fitText(font, l, cw), cx, sy, t.onSurfaceVariant, false)
            sy += 13
        }
    }

    private fun spawnAbovePlayerNow() {
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return
        val level = mc.level ?: return
        val sendCfg = cfg.copySanitized()
        val target = ItemSkyIslandBuilder.resolveTargetPos(level, player, null, sendCfg)
        TerraPaverNet.sendToServer(TerraPaverNet.C2SSpawnSkyIsland(target, sendCfg.toJson()))
        onClose()
    }

    private fun formatBiomeName(idStr: String): String {
        val rl = ResourceLocation.tryParse(idStr) ?: return idStr
        val key = "biome.${rl.namespace}.${rl.path}"
        return if (I18n.exists(key)) I18n.get(key) else rl.path.replace('_', ' ')
    }

    private inline fun drawSectionCard(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        body: (cx: Int, cy: Int, cw: Int) -> Unit
    ): Int {
        val t = theme()
        M3Draw.drawCard(g, x + 2, y, w - 4, h, t, elevated = true, radius = 13)
        body(x + 12, y + 9, w - 24)
        return y + h
    }

    private fun drawHeader(g: GuiGraphics, x: Int, y: Int, title: String) {
        g.drawString(font, title, x, y, theme().primary, false)
    }

    private fun drawChoiceChip(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        selected: Boolean,
        enabled: Boolean,
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val t = theme()
        val hovered = enabled && mouseX in x..(x + w) && mouseY in y..(y + h) && mouseY in clipTop..clipBottom
        val bg = when {
            !enabled -> t.surfaceContainer
            selected -> t.secondaryContainer
            hovered -> t.surfaceHigh
            else -> t.card
        }
        M3Draw.fillRoundedRect(g, x, y, w, h, 10, bg)
        if (selected && enabled) {
            M3Draw.strokeRoundedRect(g, x, y, w, h, 10, t.primary, 1.15f)
        } else {
            M3Draw.strokeRoundedRect(g, x, y, w, h, 10, M3Theme.withAlpha(t.outlineVariant, 140), 0.85f)
        }
        val txt = M3Draw.fitText(font, label, w - 10)
        val fg = when {
            !enabled -> t.outline
            selected -> t.onSecondaryContainer
            else -> t.onSurface
        }
        g.drawString(font, txt, x + (w - font.width(txt)) / 2, y + (h - 8) / 2, fg, false)
        if (enabled) registerClick(x, y, w, h, clipped = true, onClick)
    }

    private fun drawTonalChipButton(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val t = theme()
        val hovered = mouseX in x..(x + w) && mouseY in y..(y + h) && mouseY in clipTop..clipBottom
        M3Draw.fillRoundedRect(g, x, y, w, h, h / 2, if (hovered) t.surfaceHigh else t.secondaryContainer)
        val txt = M3Draw.fitText(font, label, w - 10)
        g.drawString(font, txt, x + (w - font.width(txt)) / 2, y + (h - 8) / 2, t.onSecondaryContainer, false)
        registerClick(x, y, w, h, clipped = true, onClick)
    }

    private fun drawBiomeChip(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        swatch: Int,
        selected: Boolean,
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val t = theme()
        val hovered = mouseX in x..(x + w) && mouseY in y..(y + h) && mouseY in clipTop..clipBottom
        val bg = when {
            selected -> t.secondaryContainer
            hovered -> t.surfaceHigh
            else -> t.card
        }
        M3Draw.fillRoundedRect(g, x, y, w, h, 10, bg)
        if (selected) {
            M3Draw.strokeRoundedRect(g, x, y, w, h, 10, t.primary, 1.2f)
        } else {
            M3Draw.strokeRoundedRect(g, x, y, w, h, 10, M3Theme.withAlpha(t.outlineVariant, 140), 0.85f)
        }
        M3Draw.fillCircle(g, x + 10, y + h / 2, 4, swatch)
        val txt = M3Draw.fitText(font, label, w - 22)
        g.drawString(font, txt, x + 18, y + (h - 8) / 2, if (selected) t.onSecondaryContainer else t.onSurface, false)
        registerClick(x, y, w, h, clipped = true, onClick)
    }

    private fun drawToggleRow(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        label: String,
        value: Boolean,
        enabled: Boolean,
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val t = theme()
        val h = 22
        val hovered = enabled && mouseX in x..(x + w) && mouseY in y..(y + h) && mouseY in clipTop..clipBottom
        if (hovered) {
            M3Draw.fillRoundedRect(g, x - 4, y, w + 8, h, 8, t.surfaceContainer)
        }
        g.drawString(font, M3Draw.fitText(font, label, w - 42), x, y + 7, if (enabled) t.onSurface else t.outline, false)
        val sw = 32
        val sh = 16
        val sx = x + w - sw
        val sy = y + 3
        val pillBg = when {
            !enabled -> t.surfaceContainer
            value -> t.primary
            else -> t.surfaceHigh
        }
        M3Draw.fillRoundedRect(g, sx, sy, sw, sh, 8, pillBg)
        M3Draw.strokeRoundedRect(g, sx, sy, sw, sh, 8, if (value && enabled) t.primary else t.outlineVariant)
        val knobX = if (value) sx + sw - 9 else sx + 7
        M3Draw.fillCircle(g, knobX, sy + 8, 5, if (value && enabled) t.onPrimary else t.outline)
        if (enabled) registerClick(x, y, w, h, clipped = true, onClick)
    }

    private fun drawSliderRow(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        label: String,
        valText: String,
        minVal: Int,
        maxVal: Int,
        current: () -> Int,
        onChange: (Int) -> Unit
    ) {
        val t = theme()
        g.drawString(font, M3Draw.fitText(font, label, w - font.width(valText) - 8), x, y + 2, t.onSurface, false)
        g.drawString(font, valText, x + w - font.width(valText), y + 2, t.primary, false)

        val trackX = x
        val trackY = y + 16
        val trackW = w
        val trackH = 6
        M3Draw.fillRoundedRect(g, trackX, trackY, trackW, trackH, 3, M3Theme.withAlpha(t.surfaceHigh, 175))

        val frac = ((current() - minVal).toFloat() / max(1, maxVal - minVal).toFloat()).coerceIn(0f, 1f)
        val fillW = (trackW * frac).roundToInt()
        if (fillW > 0) {
            M3Draw.fillGradientRoundedRect(
                g, trackX, trackY, fillW.coerceAtLeast(4), trackH, 3,
                M3Theme.blend(t.primary, 0xFFFFFFFF.toInt(), 0.22f), t.primary
            )
        }
        val thumbX = (trackX + fillW).coerceIn(trackX + 6, trackX + trackW - 6)
        M3Draw.fillCircle(g, thumbX, trackY + 3, 6, t.primary)
        M3Draw.fillCircle(g, thumbX, trackY + 3, 3, t.onPrimary)

        if (trackY + 10 >= clipTop && trackY - 6 <= clipBottom) {
            sliderRegions.add(SliderRegion(trackX, trackY - 6, trackW, 18, minVal, maxVal, current, onChange))
        }
    }

    private fun drawButton(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        style: ButtonStyle,
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val t = theme()
        val hovered = mouseX in x..(x + w) && mouseY in y..(y + h)
        val bgTop: Int
        val bgBot: Int
        when (style) {
            ButtonStyle.FILLED -> {
                val base = if (hovered) M3Theme.blend(t.primary, 0xFFFFFFFF.toInt(), 0.14f) else t.primary
                bgTop = M3Theme.blend(base, 0xFFFFFFFF.toInt(), 0.18f)
                bgBot = M3Theme.blend(base, 0xFF000000.toInt(), 0.08f)
            }
            ButtonStyle.TONAL -> {
                val base = if (hovered) M3Theme.blend(t.secondaryContainer, t.primary, 0.16f) else t.secondaryContainer
                bgTop = M3Theme.blend(base, 0xFFFFFFFF.toInt(), if (t.isDark) 0.06f else 0.18f)
                bgBot = base
            }
            ButtonStyle.OUTLINED -> {
                bgTop = if (hovered) M3Theme.withAlpha(t.primary, 32) else M3Theme.withAlpha(t.surfaceLow, 125)
                bgBot = if (hovered) M3Theme.withAlpha(t.primary, 18) else M3Theme.withAlpha(t.surfaceContainer, 95)
            }
            ButtonStyle.DANGER -> {
                val base = if (hovered) 0xFFD94C4C.toInt() else 0xFFC43B3B.toInt()
                bgTop = M3Theme.blend(base, 0xFFFFFFFF.toInt(), 0.15f)
                bgBot = base
            }
        }
        val fg = when (style) {
            ButtonStyle.FILLED -> t.onPrimary
            ButtonStyle.TONAL -> t.onSecondaryContainer
            ButtonStyle.OUTLINED -> t.primary
            ButtonStyle.DANGER -> 0xFFFFFFFF.toInt()
        }
        M3Draw.fillGradientRoundedRect(g, x, y, w, h, h / 2, bgTop, bgBot)
        val rimTop = if (style == ButtonStyle.FILLED || style == ButtonStyle.DANGER) M3Theme.withAlpha(0xFFFFFFFF.toInt(), 150) else t.rimHighlight
        val rimBot = if (style == ButtonStyle.OUTLINED) M3Theme.withAlpha(t.outline, 150) else M3Theme.withAlpha(t.outline, 80)
        M3Draw.strokeGlassBevelF(g, x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), h * 0.5f, rimTop, rimBot, 0.9f)
        val txt = M3Draw.fitText(font, label, w - 12)
        g.drawString(font, txt, x + (w - font.width(txt)) / 2, y + (h - 8) / 2, fg, false)
        registerClick(x, y, w, h, clipped = false, onClick)
    }

    private fun registerClick(x: Int, y: Int, w: Int, h: Int, clipped: Boolean, onClick: () -> Unit) {
        if (clipped && (y + h < clipTop || y > clipBottom)) return
        clickRegions.add(ClickRegion(x, y, w, h, clipped, onClick))
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0) return super.mouseClicked(mouseX, mouseY, button)
        val mx = mouseX.toInt()
        val my = mouseY.toInt()

        // Only route to searchBox if it is actually visible inside the scrollable viewport!
        searchBox?.let { box ->
            if (box.visible && mx in box.x..(box.x + box.width) && my in (box.y - 6)..(box.y + 18) && my in contentY..(contentY + contentH)) {
                if (super.mouseClicked(mouseX, mouseY, button)) return true
            } else {
                box.isFocused = false
            }
        }

        for (s in sliderRegions) {
            if (my in contentY..(contentY + contentH) && mx in (s.x - 6)..(s.x + s.w + 6) && my in s.y..(s.y + s.h)) {
                draggingSlider = s
                updateSliderValue(s, mx)
                return true
            }
        }
        for (r in clickRegions.asReversed()) {
            if (r.clipped && my !in contentY..(contentY + contentH)) continue
            if (mx in r.x..(r.x + r.w) && my in r.y..(r.y + r.h)) {
                r.onClick()
                return true
            }
        }
        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        val s = draggingSlider
        if (s != null && button == 0) {
            updateSliderValue(s, mouseX.toInt())
            return true
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        draggingSlider = null
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val maxScroll = (lastContentHeight - contentH).coerceAtLeast(0)
        if (maxScroll > 0 && mouseX.toInt() in contentX..(contentX + contentW) && mouseY.toInt() in contentY..(contentY + contentH)) {
            tabScroll[activeTab] = (tabScroll[activeTab] - (scrollY * 22.0).roundToInt()).coerceIn(0, maxScroll)
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    private fun updateSliderValue(s: SliderRegion, mx: Int) {
        val frac = ((mx - s.x).toFloat() / max(1, s.w).toFloat()).coerceIn(0f, 1f)
        val v = (s.minVal + frac * (s.maxVal - s.minVal)).roundToInt().coerceIn(s.minVal, s.maxVal)
        s.onChange(v)
    }
}
