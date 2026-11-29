package com.terrapaver.client.gui

import com.terrapaver.client.ClientSkyIslandState
import com.terrapaver.config.PavingConfig
import com.terrapaver.config.SkyBiomeMode
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.config.SkyIslandShape
import com.terrapaver.config.SkyPlacementMode
import com.terrapaver.config.SkyStructureType
import com.terrapaver.config.SkyVanillaRuinMode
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

    override fun init() {
        super.init()
        winW = min(680, width - 16).coerceAtLeast(min(360, width - 8))
        winH = min(444, height - 14).coerceAtLeast(min(230, height - 8))
        winX = (width - winW) / 2
        winY = (height - winH) / 2

        val barH = if (winH < 270) 38 else 46
        val railW = if (winW < 440) 68 else 86
        val sx = winX + railW + 26
        val sy = winY + barH + 18
        val sw = (winW - railW - 44 - 160).coerceAtLeast(90)

        val box = EditBox(font, sx, sy, sw, 18, Component.empty())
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
                else -> entry.category == categoryFilter
            }
            val qOk = q.isEmpty() ||
                entry.displayName.lowercase().contains(q) ||
                entry.id.lowercase().contains(q) ||
                entry.path.lowercase().contains(q)
            modOk && catOk && qOk
        }
    }

    override fun render(g: GuiGraphics, mouseX: Int, mouseY: Int, delta: Float) {
        val t = theme()
        clickRegions.clear()
        sliderRegions.clear()

        g.fill(0, 0, width, height, 0x7A09121C)
        M3Draw.drawElevationShadow(g, winX, winY, winW, winH, 24, 6)
        M3Draw.fillRoundedRect(g, winX, winY, winW, winH, 24, t.surface)
        M3Draw.strokeRoundedRect(g, winX, winY, winW, winH, 24, t.outlineVariant)

        val compactH = winH < 270
        val barH = if (compactH) 38 else 46
        val footerH = if (compactH) 42 else 50
        val railW = if (winW < 440) 68 else 86
        val showSideCard = winW >= 540
        val sideCardW = if (showSideCard) 186 else 0

        // Top Bar
        M3Draw.fillCircle(g, winX + 20, winY + barH / 2, 5, t.primary)
        val titleTxt = I18n.get("terrapaver.island.gui.title")
        g.drawString(font, titleTxt, winX + 32, winY + (barH - 8) / 2, t.onSurface, false)
        if (winW >= 460) {
            val subX = winX + 32 + font.width(titleTxt) + 12
            val sub = M3Draw.fitText(font, I18n.get("terrapaver.island.gui.subtitle"), (winX + winW - 18) - subX)
            g.drawString(font, sub, subX, winY + (barH - 8) / 2, t.onSurfaceVariant, false)
        }
        g.fill(winX + 12, winY + barH - 1, winX + winW - 12, winY + barH, t.outlineVariant)

        // Left Navigation Rail
        val railX = winX + 8
        val railY = winY + barH + 8
        val railH = winH - barH - footerH - 16
        M3Draw.fillRoundedRect(g, railX, railY, railW - 12, railH, 16, t.surfaceLow)

        val tabs = listOf(
            "terrapaver.island.tab.shape",
            "terrapaver.island.tab.biome",
            "terrapaver.island.tab.features",
            "terrapaver.island.tab.placement"
        )
        val tabH = if (compactH) 28 else 36
        tabs.forEachIndexed { idx, key ->
            val ty = railY + 8 + idx * (tabH + 6)
            val active = activeTab == idx
            val pillX = railX + 4
            val pillW = railW - 20
            val hovered = mouseX in pillX..(pillX + pillW) && mouseY in ty..(ty + tabH)
            val bg = when {
                active -> t.secondaryContainer
                hovered -> t.surfaceContainer
                else -> 0
            }
            if (bg != 0) M3Draw.fillRoundedRect(g, pillX, ty, pillW, tabH, 12, bg)
            val label = M3Draw.fitText(font, I18n.get(key), pillW - 8)
            val tw = font.width(label)
            g.drawString(
                font,
                label,
                pillX + (pillW - tw) / 2,
                ty + (tabH - 8) / 2,
                if (active) t.onSecondaryContainer else t.onSurfaceVariant,
                false
            )
            clickRegions.add(ClickRegion(pillX, ty, pillW, tabH) {
                activeTab = idx
            })
        }

        // Main Content Viewport
        contentX = winX + railW + 6
        contentY = winY + barH + 8
        contentW = winW - railW - sideCardW - (if (showSideCard) 24 else 18)
        contentH = winH - barH - footerH - 16

        // Search box visibility only on Biome tab when biome list is shown
        val showSearch = activeTab == 1 && (cfg.biomeMode == SkyBiomeMode.SELECTED || cfg.dualBiomeBlend)
        searchBox?.let { box ->
            box.visible = showSearch
            box.setEditable(showSearch)
        }

        clipTop = contentY
        clipBottom = contentY + contentH
        g.enableScissor(contentX, contentY, contentX + contentW, contentY + contentH)

        var y = contentY - tabScroll[activeTab] + 2
        y = when (activeTab) {
            0 -> renderShapeTab(g, contentX, y, contentW, mouseX, mouseY)
            1 -> renderBiomeTab(g, contentX, y, contentW, mouseX, mouseY, delta)
            2 -> renderFeaturesTab(g, contentX, y, contentW, mouseX, mouseY)
            else -> renderPlacementTab(g, contentX, y, contentW, mouseX, mouseY)
        }
        lastContentHeight = (y + tabScroll[activeTab]) - contentY + 12
        g.disableScissor()

        // Scrollbar indicator
        if (lastContentHeight > contentH) {
            val maxScroll = (lastContentHeight - contentH).coerceAtLeast(1)
            val thumbH = ((contentH.toFloat() / lastContentHeight.toFloat()) * contentH).roundToInt().coerceIn(22, contentH - 8)
            val thumbY = contentY + ((tabScroll[activeTab].toFloat() / maxScroll.toFloat()) * (contentH - thumbH)).roundToInt()
            M3Draw.fillRoundedRect(g, contentX + contentW - 4, thumbY, 3, thumbH, 2, t.outlineVariant)
        }

        // Right-side visual overview card
        if (showSideCard) {
            renderOverviewCard(g, winX + winW - sideCardW - 12, contentY, sideCardW, contentH)
        }

        // Bottom Footer Bar
        val fy = winY + winH - footerH
        g.fill(winX + 12, fy, winX + winW - 12, fy + 1, t.outlineVariant)
        val btnY = fy + (footerH - 28) / 2

        var bx = winX + 14
        drawButton(g, bx, btnY, 96, 28, I18n.get("terrapaver.island.btn.spawn"), ButtonStyle.FILLED, mouseX, mouseY) {
            spawnAbovePlayerNow()
        }
        bx += 104

        if (ClientSkyIslandState.canUndo) {
            drawButton(g, bx, btnY, 82, 28, I18n.get("terrapaver.island.btn.undo"), ButtonStyle.TONAL, mouseX, mouseY) {
                TerraPaverNet.sendToServer(TerraPaverNet.C2SSkyIslandControl(TerraPaverNet.ISLAND_ACTION_UNDO))
            }
            bx += 90
        }

        if (ClientSkyIslandState.active) {
            drawButton(g, bx, btnY, 82, 28, I18n.get("terrapaver.btn.cancel"), ButtonStyle.DANGER, mouseX, mouseY) {
                TerraPaverNet.sendToServer(TerraPaverNet.C2SSkyIslandControl(TerraPaverNet.ISLAND_ACTION_CANCEL))
            }
        }

        drawButton(g, winX + winW - 92, btnY, 78, 28, I18n.get("terrapaver.gui.done"), ButtonStyle.OUTLINED, mouseX, mouseY) {
            onClose()
        }

        super.render(g, mouseX, mouseY, delta)
    }

    private fun renderShapeTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int): Int {
        var y = startY
        y = drawSectionCard(g, x, y, w, 114) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.archetype"))
            val shapes = SkyIslandShape.entries
            val colW = (cw - 8) / 2
            shapes.forEachIndexed { idx, s ->
                val col = idx % 2
                val row = idx / 2
                val bx = cx + col * (colW + 8)
                val by = cy + 20 + row * 28
                drawChoiceChip(g, bx, by, colW, 24, I18n.get(s.key), cfg.shape == s, mouseX, mouseY) {
                    cfg.shape = s
                    save()
                }
            }
        }

        y += 10
        y = drawSectionCard(g, x, y, w, 168) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.geometry"))
            drawSliderRow(g, cx, cy + 20, cw, I18n.get("terrapaver.island.opt.radius"), "${cfg.radius}m", 8, 64, { cfg.radius }) {
                cfg.radius = it
                save()
            }
            drawSliderRow(g, cx, cy + 54, cw, I18n.get("terrapaver.island.opt.depth"), "${cfg.depth}m", 8, 72, { cfg.depth }) {
                cfg.depth = it
                save()
            }
            drawSliderRow(g, cx, cy + 88, cw, I18n.get("terrapaver.island.opt.relief"), "${cfg.topRelief}m", 2, 32, { cfg.topRelief }) {
                cfg.topRelief = it
                save()
            }
            drawSliderRow(g, cx, cy + 122, cw, I18n.get("terrapaver.island.opt.roughness"), "${cfg.roughness}%", 10, 100, { cfg.roughness }) {
                cfg.roughness = it
                save()
            }
        }

        y += 10
        y = drawSectionCard(g, x, y, w, 68) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.seed"))
            drawToggleRow(
                g, cx, cy + 20, cw - 98,
                I18n.get("terrapaver.island.opt.random_seed"),
                cfg.seed == 0L,
                mouseX, mouseY
            ) {
                cfg.seed = if (cfg.seed == 0L) kotlin.random.Random.nextLong(1L, 0xFFFFFL) else 0L
                save()
            }
            val seedText = if (cfg.seed == 0L) I18n.get("terrapaver.island.seed.auto") else "#${(cfg.seed and 0xFFFFFL)}"
            drawButton(g, cx + cw - 90, cy + 20, 90, 24, seedText, ButtonStyle.TONAL, mouseX, mouseY) {
                cfg.seed = kotlin.random.Random.nextLong(1L, 0xFFFFFL)
                save()
            }
        }
        return y
    }

    private fun renderBiomeTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int, delta: Float): Int {
        var y = startY
        val t = theme()
        val showPicker = cfg.biomeMode == SkyBiomeMode.SELECTED || cfg.dualBiomeBlend

        // Strict Vertical Biome Isolation Card
        y = drawSectionCard(g, x, y, w, 108) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.isolation"))
            drawToggleRow(
                g, cx, cy + 18, cw,
                I18n.get("terrapaver.island.opt.strict_isolation"),
                cfg.strictBiomeIsolation,
                mouseX, mouseY
            ) {
                cfg.strictBiomeIsolation = !cfg.strictBiomeIsolation
                save()
            }
            g.drawString(font, M3Draw.fitText(font, I18n.get("terrapaver.island.opt.strict_isolation_desc"), cw), cx, cy + 46, t.onSurfaceVariant, false)
            drawSliderRow(g, cx, cy + 62, cw, I18n.get("terrapaver.island.opt.sky_pad"), "+${cfg.islandSkyBiomePadding}m", 0, 48, { cfg.islandSkyBiomePadding }) {
                cfg.islandSkyBiomePadding = it
                save()
            }
        }

        y += 10
        y = drawSectionCard(g, x, y, w, 104) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.biome_mode"))
            val modes = SkyBiomeMode.entries
            val colW = (cw - 12) / 3
            modes.forEachIndexed { idx, m ->
                drawChoiceChip(g, cx + idx * (colW + 6), cy + 20, colW, 24, I18n.get(m.key), cfg.biomeMode == m, mouseX, mouseY) {
                    cfg.biomeMode = m
                    save()
                }
            }
            drawToggleRow(
                g, cx, cy + 54, cw - 110,
                I18n.get("terrapaver.island.opt.dual_blend"),
                cfg.dualBiomeBlend,
                mouseX, mouseY
            ) {
                cfg.dualBiomeBlend = !cfg.dualBiomeBlend
                save()
            }
            if (cfg.dualBiomeBlend) {
                val targetLabel = if (pickingSecondary) I18n.get("terrapaver.island.picking_secondary") else I18n.get("terrapaver.island.picking_primary")
                drawButton(g, cx + cw - 104, cy + 56, 104, 24, targetLabel, ButtonStyle.TONAL, mouseX, mouseY) {
                    pickingSecondary = !pickingSecondary
                }
            }
        }

        if (showPicker) {
            y += 10
            val innerW = w - 32
            val catKeys = arrayOf(
                "terrapaver.biome.cat.all",
                "terrapaver.biome.cat.forest",
                "terrapaver.biome.cat.cold",
                "terrapaver.biome.cat.dry",
                "terrapaver.biome.cat.lush",
                "terrapaver.biome.cat.water",
                "terrapaver.biome.cat.nether",
                "terrapaver.biome.cat.end",
                "terrapaver.biome.cat.modded"
            )
            // Compute category chip layout height beforehand so cardH wraps cleanly around ALL filteredBiomes
            var chipLines = 1
            var simX = 0
            val hasModded = modNamespaces.size > 2 || allBiomes.any { it.namespace != "minecraft" }
            for (i in catKeys.indices) {
                if (i == 8 && !hasModded) continue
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
                if (simX > 0 && simX + mw > innerW) {
                    chipLines++
                }
            }

            val chipsHeight = chipLines * 24
            val rows = (filteredBiomes.size + 1) / 2
            val headerAndFilterH = 20 + 30 + chipsHeight + 6
            val cardH = headerAndFilterH + rows * 28 + 10

            y = drawSectionCard(g, x, y, w, cardH) { cx, cy, cw ->
                val titleKey = if (pickingSecondary && cfg.dualBiomeBlend) "terrapaver.island.pick_secondary" else "terrapaver.island.pick_primary"
                drawHeader(g, cx, cy, "${I18n.get(titleKey)} (${filteredBiomes.size}/${allBiomes.size})")

                // Search pill
                val searchY = cy + 16
                val focused = searchBox?.isFocused == true
                M3Draw.fillRoundedRect(g, cx, searchY, cw, 24, 12, t.surfaceContainer)
                M3Draw.strokeRoundedRect(g, cx, searchY, cw, 24, 12, if (focused) t.primary else t.outlineVariant)
                searchBox?.let { box ->
                    box.x = cx + 10
                    box.y = searchY + 8
                    box.width = (cw - 20).coerceAtLeast(30)
                    box.setTextColor(t.onSurface)
                    if (searchY + 24 >= clipTop && searchY <= clipBottom) {
                        if (lastQuery.isEmpty() && !focused) {
                            g.drawString(font, M3Draw.fitText(font, I18n.get("terrapaver.biome.search_hint"), cw - 20), cx + 10, searchY + 8, t.onSurfaceVariant, false)
                        }
                        box.render(g, mouseX, mouseY, delta)
                    }
                }

                // Category filter chips
                var chipX = cx
                var chipY = searchY + 30
                for (i in catKeys.indices) {
                    if (i == 8 && !hasModded) continue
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
                    clickRegions.add(ClickRegion(chipX, chipY, cwChip, 20) {
                        categoryFilter = i
                        rebuildFilter()
                    })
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
                    clickRegions.add(ClickRegion(chipX, chipY, mw, 20) {
                        selectedModIdx = (selectedModIdx + 1) % max(1, modNamespaces.size)
                        rebuildFilter()
                    })
                }

                // Render ALL filtered biomes with smooth viewport culling (zero 36-item cap!)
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
                            cfg.biomeMode = SkyBiomeMode.SELECTED
                        }
                        save()
                    }
                }
            }
        }
        return y
    }

    private fun renderFeaturesTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int): Int {
        var y = startY
        y = drawSectionCard(g, x, y, w, 240) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.ecosystem"))
            var ry = cy + 20
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.vanilla_features"), cfg.useVanillaFeatures, mouseX, mouseY) {
                cfg.useVanillaFeatures = !cfg.useVanillaFeatures; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.trees"), cfg.generateTreesAndFlora, mouseX, mouseY) {
                cfg.generateTreesAndFlora = !cfg.generateTreesAndFlora; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.caves_ores"), cfg.generateCavesAndOres, mouseX, mouseY) {
                cfg.generateCavesAndOres = !cfg.generateCavesAndOres; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.hanging"), cfg.generateHangingDetails, mouseX, mouseY) {
                cfg.generateHangingDetails = !cfg.generateHangingDetails; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.water"), cfg.generateWaterFeature, mouseX, mouseY) {
                cfg.generateWaterFeature = !cfg.generateWaterFeature; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw / 2 - 4, I18n.get("terrapaver.island.opt.waterfall"), cfg.skyWaterfall, mouseX, mouseY) {
                cfg.skyWaterfall = !cfg.skyWaterfall; save()
            }
            drawToggleRow(g, cx + cw / 2 + 4, ry, cw / 2 - 4, I18n.get("terrapaver.island.opt.waterfall_freefall"), cfg.waterfallFreefall, mouseX, mouseY) {
                cfg.waterfallFreefall = !cfg.waterfallFreefall; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw / 2 - 4, I18n.get("terrapaver.island.opt.debris"), cfg.generateFloatingDebris, mouseX, mouseY) {
                cfg.generateFloatingDebris = !cfg.generateFloatingDebris; save()
            }
            drawToggleRow(g, cx + cw / 2 + 4, ry, cw / 2 - 4, I18n.get("terrapaver.island.opt.bridges"), cfg.generateBridges, mouseX, mouseY) {
                cfg.generateBridges = !cfg.generateBridges; save()
            }
            ry += 26
            drawToggleRow(g, cx, ry, cw, I18n.get("terrapaver.island.opt.wildlife"), cfg.spawnWildlife, mouseX, mouseY) {
                cfg.spawnWildlife = !cfg.spawnWildlife; save()
            }
        }

        y += 10
        val ruinCardH = if (cfg.includeVanillaRuin) 120 else 56
        y = drawSectionCard(g, x, y, w, ruinCardH) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.vanilla_ruin"))
            drawToggleRow(g, cx, cy + 20, cw, I18n.get("terrapaver.island.opt.include_vanilla_ruin"), cfg.includeVanillaRuin, mouseX, mouseY) {
                cfg.includeVanillaRuin = !cfg.includeVanillaRuin
                save()
            }
            if (cfg.includeVanillaRuin) {
                val rModes = SkyVanillaRuinMode.entries
                val colW = (cw - 16) / 3
                rModes.forEachIndexed { idx, rm ->
                    val col = idx % 3
                    val row = idx / 3
                    drawChoiceChip(g, cx + col * (colW + 8), cy + 50 + row * 28, colW, 24, I18n.get(rm.key), cfg.vanillaRuinMode == rm, mouseX, mouseY) {
                        cfg.vanillaRuinMode = rm
                        save()
                    }
                }
            }
        }

        if (!cfg.includeVanillaRuin) {
            y += 10
            y = drawSectionCard(g, x, y, w, 92) { cx, cy, cw ->
                drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.structure"))
                val types = SkyStructureType.entries
                val colW = (cw - 16) / 3
                types.forEachIndexed { idx, st ->
                    val col = idx % 3
                    val row = idx / 3
                    drawChoiceChip(g, cx + col * (colW + 8), cy + 20 + row * 28, colW, 24, I18n.get(st.key), cfg.structureType == st, mouseX, mouseY) {
                        cfg.structureType = st
                        save()
                    }
                }
            }
        }
        return y
    }

    private fun renderPlacementTab(g: GuiGraphics, x: Int, startY: Int, w: Int, mouseX: Int, mouseY: Int): Int {
        var y = startY
        y = drawSectionCard(g, x, y, w, 72) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.placement"))
            val modes = SkyPlacementMode.entries
            val colW = (cw - 12) / 3
            modes.forEachIndexed { idx, pm ->
                drawChoiceChip(g, cx + idx * (colW + 6), cy + 22, colW, 26, I18n.get(pm.key), cfg.placementMode == pm, mouseX, mouseY) {
                    cfg.placementMode = pm
                    save()
                }
            }
        }

        y += 10
        y = drawSectionCard(g, x, y, w, 128) { cx, cy, cw ->
            drawHeader(g, cx, cy, I18n.get("terrapaver.island.section.build"))
            drawSliderRow(g, cx, cy + 20, cw, I18n.get("terrapaver.island.opt.elevation"), "+${cfg.altitudeOffset}Y", 8, 180, { cfg.altitudeOffset }) {
                cfg.altitudeOffset = it
                save()
            }
            drawSliderRow(g, cx, cy + 54, cw, I18n.get("terrapaver.island.opt.speed"), "${cfg.buildSpeed}/t", 150, 3000, { cfg.buildSpeed }) {
                cfg.buildSpeed = it
                save()
            }
            drawToggleRow(g, cx, cy + 90, cw, I18n.get("terrapaver.island.opt.preserve_blocks"), cfg.preserveExistingBlocks, mouseX, mouseY) {
                cfg.preserveExistingBlocks = !cfg.preserveExistingBlocks
                save()
            }
        }
        return y
    }

    private fun renderOverviewCard(g: GuiGraphics, x: Int, y: Int, w: Int, h: Int) {
        val t = theme()
        M3Draw.fillRoundedRect(g, x, y, w, h, 16, t.surfaceLow)
        M3Draw.strokeRoundedRect(g, x, y, w, h, 16, t.outlineVariant)

        val cx = x + 12
        val cw = w - 24
        g.drawString(font, I18n.get("terrapaver.island.overview.title"), cx, y + 10, t.onSurface, false)

        // Procedural Sky Island Cross-Section Diagram
        val boxX = cx
        val boxY = y + 26
        val boxW = cw
        val boxH = min(132, h - 110).coerceAtLeast(80)
        M3Draw.fillRoundedRect(g, boxX, boxY, boxW, boxH, 12, 0xFF0E1D2F.toInt())

        val midX = boxX + boxW / 2
        val topSurfY = boxY + (boxH * 0.40f).roundToInt()
        val halfSpan = (boxW * 0.34f).roundToInt()
        val depthH = (boxH * 0.34f).roundToInt()

        // Ground below (distinct color showing zero biome pollution!)
        M3Draw.fillRoundedRect(g, boxX + 8, boxY + boxH - 14, boxW - 16, 10, 4, 0xFF3E6B48.toInt())

        // Strict vertical isolation dashed line
        if (cfg.strictBiomeIsolation) {
            val isoY = topSurfY + depthH + 4
            var dx = boxX + 10
            while (dx < boxX + boxW - 12) {
                g.fill(dx, isoY, dx + 6, isoY + 1, 0xFFE6B84C.toInt())
                dx += 10
            }
        }

        // Island cone & top grass
        for (row in 0..depthH) {
            val frac = 1f - (row.toFloat() / depthH.toFloat())
            val span = (halfSpan * frac * (0.85f + 0.15f * sin(row * 0.6f))).roundToInt().coerceAtLeast(2)
            val col = if (row < 3) 0xFF6B5344.toInt() else 0xFF566370.toInt()
            g.fill(midX - span, topSurfY + row, midX + span, topSurfY + row + 1, col)
        }
        M3Draw.fillRoundedRect(g, midX - halfSpan, topSurfY - 3, halfSpan * 2, 5, 2, 0xFF47B36C.toInt())

        // Mini trees on island
        if (cfg.generateTreesAndFlora) {
            g.fill(midX - 16, topSurfY - 11, midX - 13, topSurfY - 3, 0xFF6B4226.toInt())
            M3Draw.fillCircle(g, midX - 15, topSurfY - 14, 7, 0xFFEC7AA8.toInt())
            g.fill(midX + 12, topSurfY - 10, midX + 15, topSurfY - 3, 0xFF6B4226.toInt())
            M3Draw.fillCircle(g, midX + 13, topSurfY - 12, 6, 0xFF46A65A.toInt())
        }

        // Sky waterfall stream
        if (cfg.generateWaterFeature && cfg.skyWaterfall) {
            g.fill(midX + halfSpan - 6, topSurfY - 2, midX + halfSpan - 3, topSurfY + depthH + 4, 0xFF4DA6FF.toInt())
        }

        // Orbiting debris specks
        if (cfg.generateFloatingDebris) {
            M3Draw.fillCircle(g, midX - halfSpan - 12, topSurfY + 12, 3, 0xFF7B8B9A.toInt())
            M3Draw.fillCircle(g, midX + halfSpan + 11, topSurfY + 18, 2, 0xFF7B8B9A.toInt())
        }

        // Summary Specs below preview
        var sy = boxY + boxH + 10
        val isoText = if (cfg.strictBiomeIsolation) I18n.get("terrapaver.island.iso_on") else I18n.get("terrapaver.island.iso_off")
        val biomeLabel = when (cfg.biomeMode) {
            SkyBiomeMode.FOLLOW_WORLD -> I18n.get(cfg.biomeMode.key)
            SkyBiomeMode.RANDOM_BIOME -> I18n.get(cfg.biomeMode.key)
            SkyBiomeMode.SELECTED -> formatBiomeName(cfg.targetBiome)
        }
        val lines = listOf(
            "${I18n.get("terrapaver.island.spec.shape")}: ${I18n.get(cfg.shape.key)}",
            "${I18n.get("terrapaver.island.spec.biome")}: $biomeLabel",
            "${I18n.get("terrapaver.island.spec.size")}: R${cfg.radius} × D${cfg.depth}",
            "${I18n.get("terrapaver.island.spec.isolation")}: $isoText",
            if (cfg.includeVanillaRuin) "${I18n.get("terrapaver.island.spec.ruin")}: ${I18n.get(cfg.vanillaRuinMode.key)}" else "${I18n.get("terrapaver.island.spec.ruin")}: ${I18n.get(cfg.structureType.key)}",
            I18n.get("terrapaver.island.persist_note")
        )
        for (l in lines) {
            if (sy + 12 > y + h - 8) break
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
        M3Draw.fillRoundedRect(g, x + 4, y, w - 12, h, 16, t.surfaceLow)
        M3Draw.strokeRoundedRect(g, x + 4, y, w - 12, h, 16, t.outlineVariant)
        body(x + 14, y + 10, w - 32)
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
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val t = theme()
        val hovered = mouseX in x..(x + w) && mouseY in y..(y + h) && mouseY in clipTop..clipBottom
        val bg = when {
            selected -> t.secondaryContainer
            hovered -> t.surfaceHigh
            else -> t.surfaceContainer
        }
        M3Draw.fillRoundedRect(g, x, y, w, h, 10, bg)
        if (selected) M3Draw.strokeRoundedRect(g, x, y, w, h, 10, t.primary)
        val txt = M3Draw.fitText(font, label, w - 10)
        g.drawString(font, txt, x + (w - font.width(txt)) / 2, y + (h - 8) / 2, if (selected) t.onSecondaryContainer else t.onSurface, false)
        if (y + h >= clipTop && y <= clipBottom) {
            clickRegions.add(ClickRegion(x, y, w, h, onClick))
        }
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
            else -> t.surfaceContainer
        }
        M3Draw.fillRoundedRect(g, x, y, w, h, 10, bg)
        if (selected) M3Draw.strokeRoundedRect(g, x, y, w, h, 10, t.primary)
        M3Draw.fillCircle(g, x + 10, y + h / 2, 4, swatch)
        val txt = M3Draw.fitText(font, label, w - 22)
        g.drawString(font, txt, x + 18, y + (h - 8) / 2, if (selected) t.onSecondaryContainer else t.onSurface, false)
        if (y + h >= clipTop && y <= clipBottom) {
            clickRegions.add(ClickRegion(x, y, w, h, onClick))
        }
    }

    private fun drawToggleRow(
        g: GuiGraphics,
        x: Int,
        y: Int,
        w: Int,
        label: String,
        value: Boolean,
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val t = theme()
        val h = 22
        val hovered = mouseX in x..(x + w) && mouseY in y..(y + h) && mouseY in clipTop..clipBottom
        if (hovered) {
            M3Draw.fillRoundedRect(g, x - 4, y, w + 8, h, 8, t.surfaceContainer)
        }
        g.drawString(font, M3Draw.fitText(font, label, w - 42), x, y + 7, t.onSurface, false)
        val sw = 32
        val sh = 16
        val sx = x + w - sw
        val sy = y + 3
        M3Draw.fillRoundedRect(g, sx, sy, sw, sh, 8, if (value) t.primary else t.surfaceHigh)
        M3Draw.strokeRoundedRect(g, sx, sy, sw, sh, 8, if (value) t.primary else t.outline)
        val knobX = if (value) sx + sw - 9 else sx + 7
        M3Draw.fillCircle(g, knobX, sy + 8, 5, if (value) t.onPrimary else t.outline)
        if (y + h >= clipTop && y <= clipBottom) {
            clickRegions.add(ClickRegion(x, y, w, h, onClick))
        }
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
        g.drawString(font, label, x, y + 2, t.onSurface, false)
        g.drawString(font, valText, x + w - font.width(valText), y + 2, t.primary, false)

        val trackX = x
        val trackY = y + 16
        val trackW = w
        val trackH = 6
        M3Draw.fillRoundedRect(g, trackX, trackY, trackW, trackH, 3, t.surfaceHigh)

        val frac = ((current() - minVal).toFloat() / max(1, maxVal - minVal).toFloat()).coerceIn(0f, 1f)
        val fillW = (trackW * frac).roundToInt()
        if (fillW > 0) {
            M3Draw.fillRoundedRect(g, trackX, trackY, fillW.coerceAtLeast(4), trackH, 3, t.primary)
        }
        val thumbX = trackX + fillW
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
        val bg = when (style) {
            ButtonStyle.FILLED -> if (hovered) M3Theme.blend(t.primary, 0xFFFFFFFF.toInt(), 0.12f) else t.primary
            ButtonStyle.TONAL -> if (hovered) t.surfaceHigh else t.secondaryContainer
            ButtonStyle.OUTLINED -> if (hovered) t.surfaceContainer else t.surface
            ButtonStyle.DANGER -> if (hovered) 0xFFD94C4C.toInt() else 0xFFC43B3B.toInt()
        }
        val fg = when (style) {
            ButtonStyle.FILLED -> t.onPrimary
            ButtonStyle.TONAL -> t.onSecondaryContainer
            ButtonStyle.OUTLINED -> t.primary
            ButtonStyle.DANGER -> 0xFFFFFFFF.toInt()
        }
        M3Draw.fillRoundedRect(g, x, y, w, h, h / 2, bg)
        if (style == ButtonStyle.OUTLINED) M3Draw.strokeRoundedRect(g, x, y, w, h, h / 2, t.outline)
        val txt = M3Draw.fitText(font, label, w - 12)
        g.drawString(font, txt, x + (w - font.width(txt)) / 2, y + (h - 8) / 2, fg, false)
        clickRegions.add(ClickRegion(x, y, w, h, onClick))
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (super.mouseClicked(mouseX, mouseY, button)) return true
        if (button != 0) return false
        val mx = mouseX.toInt()
        val my = mouseY.toInt()

        for (s in sliderRegions) {
            if (mx in s.x..(s.x + s.w) && my in s.y..(s.y + s.h)) {
                draggingSlider = s
                updateSliderValue(s, mx)
                return true
            }
        }
        for (r in clickRegions.asReversed()) {
            if (mx in r.x..(r.x + r.w) && my in r.y..(r.y + r.h)) {
                r.onClick()
                return true
            }
        }
        return false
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
