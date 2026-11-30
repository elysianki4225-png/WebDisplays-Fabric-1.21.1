package com.terrapaver.engine

import com.terrapaver.TerraPaverMod
import com.terrapaver.compat.BetterModsCompat
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.config.SkyStructureType
import com.terrapaver.config.SkyVanillaRuinMode
import com.terrapaver.network.TerraPaverNet
import com.terrapaver.util.TerraPaverLog
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.QuartPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.tags.BlockTags
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.MobSpawnType
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.BiomeResolver
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.BushBlock
import net.minecraft.world.level.block.DoublePlantBlock
import net.minecraft.world.level.block.LeavesBlock
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.TallGrassBlock
import net.minecraft.world.level.block.entity.JigsawBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import net.minecraft.world.level.block.state.properties.Property
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.GenerationStep
import net.minecraft.world.level.levelgen.placement.PlacedFeature
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate
import net.minecraft.world.phys.AABB
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ServerSkyIslandManager {
    private data class QuartBackup(
        val qx: Int,
        val qy: Int,
        val qz: Int,
        val oldBiome: Holder<Biome>
    )

    private data class UndoEntry(
        val level: ServerLevel,
        val blockBackups: LinkedHashMap<BlockPos, BlockState>,
        val biomeBackups: Map<ChunkPos, List<QuartBackup>>,
        val spawnedEntityIds: List<UUID>,
        val sweepBox: AABB
    )

    private data class SettlingSweep(
        val level: ServerLevel,
        val box: AABB,
        val knownItemIds: HashSet<UUID>,
        var remainingTicks: Int
    )

    private class PendingPlanJob(
        val playerUuid: UUID,
        val level: ServerLevel,
        val center: BlockPos,
        val cfg: SkyIslandConfig,
        val future: CompletableFuture<SkyIslandGenerator.PlanResult>,
        val startedNs: Long
    )

    private data class RuinBounds(val minX: Int, val maxX: Int, val minZ: Int, val maxZ: Int)

    private class ActiveIslandJob(
        val playerUuid: UUID,
        val level: ServerLevel,
        val cfg: SkyIslandConfig,
        val plan: SkyIslandGenerator.IslandPlan,
        val biomeBackups: Map<ChunkPos, List<QuartBackup>>,
        val isolatedChunkCount: Int,
        val startedNs: Long
    ) {
        var cursor = 0
        var ruinHandled = false
        var featureAnchorIdx = 0
        var caveAnchorIdx = 0
        var featuresPlacedCount = 0
        var fallbackFloraHandled = false
        var ruinPlacedId: String? = null
        val ruinBounds = ArrayList<RuinBounds>()
        val blockBackups = LinkedHashMap<BlockPos, BlockState>(plan.placements.size + 1024)
        val spawnedEntityIds = ArrayList<UUID>()
        var lastSyncTick = 0
        val mcRand: RandomSource = RandomSource.create(plan.seed)
        val islandBox: AABB = AABB(
            (plan.origin.x - plan.radius * 1.75 - 12).toDouble(),
            (plan.minY - 12).toDouble(),
            (plan.origin.z - plan.radius * 1.75 - 12).toDouble(),
            (plan.origin.x + plan.radius * 1.75 + 12).toDouble(),
            (plan.maxY + 36).toDouble(),
            (plan.origin.z + plan.radius * 1.75 + 12).toDouble()
        )
        val preExistingItemIds: HashSet<UUID> = collectExistingItemIds(level, islandBox)

        val surfaceFeatures: List<Holder<PlacedFeature>> by lazy {
            featuresFor(plan.primaryBiome, GenerationStep.Decoration.VEGETAL_DECORATION)
        }
        val secondarySurfaceFeatures: List<Holder<PlacedFeature>> by lazy {
            if (plan.dualBlend) featuresFor(plan.secondaryBiome, GenerationStep.Decoration.VEGETAL_DECORATION) else surfaceFeatures
        }

        val surfaceStructureFeatures: List<Holder<PlacedFeature>> by lazy {
            featuresFor(plan.primaryBiome, GenerationStep.Decoration.SURFACE_STRUCTURES)
        }
        val secondarySurfaceStructureFeatures: List<Holder<PlacedFeature>> by lazy {
            if (plan.dualBlend) featuresFor(plan.secondaryBiome, GenerationStep.Decoration.SURFACE_STRUCTURES) else surfaceStructureFeatures
        }

        val lakeFeatures: List<Holder<PlacedFeature>> by lazy {
            featuresFor(plan.primaryBiome, GenerationStep.Decoration.LAKES)
        }
        val secondaryLakeFeatures: List<Holder<PlacedFeature>> by lazy {
            if (plan.dualBlend) featuresFor(plan.secondaryBiome, GenerationStep.Decoration.LAKES) else lakeFeatures
        }

        val localModFeatures: List<Holder<PlacedFeature>> by lazy {
            featuresFor(plan.primaryBiome, GenerationStep.Decoration.LOCAL_MODIFICATIONS)
        }
        val secondaryLocalModFeatures: List<Holder<PlacedFeature>> by lazy {
            if (plan.dualBlend) featuresFor(plan.secondaryBiome, GenerationStep.Decoration.LOCAL_MODIFICATIONS) else localModFeatures
        }

        val oreFeatures: List<Holder<PlacedFeature>> by lazy {
            featuresFor(plan.primaryBiome, GenerationStep.Decoration.UNDERGROUND_ORES)
        }
        val secondaryOreFeatures: List<Holder<PlacedFeature>> by lazy {
            if (plan.dualBlend) featuresFor(plan.secondaryBiome, GenerationStep.Decoration.UNDERGROUND_ORES) else oreFeatures
        }

        val undergroundDecorFeatures: List<Holder<PlacedFeature>> by lazy {
            featuresFor(plan.primaryBiome, GenerationStep.Decoration.UNDERGROUND_DECORATION)
        }
        val secondaryUndergroundDecorFeatures: List<Holder<PlacedFeature>> by lazy {
            if (plan.dualBlend) featuresFor(plan.secondaryBiome, GenerationStep.Decoration.UNDERGROUND_DECORATION) else undergroundDecorFeatures
        }

        val topLayerFeatures: List<Holder<PlacedFeature>> by lazy {
            featuresFor(plan.primaryBiome, GenerationStep.Decoration.TOP_LAYER_MODIFICATION)
        }
        val secondaryTopLayerFeatures: List<Holder<PlacedFeature>> by lazy {
            if (plan.dualBlend) featuresFor(plan.secondaryBiome, GenerationStep.Decoration.TOP_LAYER_MODIFICATION) else topLayerFeatures
        }

        private fun featuresFor(holder: Holder<Biome>, step: GenerationStep.Decoration): List<Holder<PlacedFeature>> {
            return try {
                val steps = holder.value().generationSettings.features()
                val idx = step.ordinal
                if (idx < steps.size) steps[idx].toList() else emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    private val pendingPlans = HashMap<UUID, PendingPlanJob>()
    private val activeJobs = HashMap<UUID, ActiveIslandJob>()
    private val undoStacks = HashMap<UUID, ArrayDeque<UndoEntry>>()
    private val settlingSweeps = ArrayList<SettlingSweep>()
    private var tickCounter = 0

    private fun collectExistingItemIds(level: ServerLevel, box: AABB): HashSet<UUID> {
        val ids = HashSet<UUID>()
        for (item in level.getEntitiesOfClass(ItemEntity::class.java, box)) {
            ids.add(item.uuid)
        }
        return ids
    }

    private fun discardNewDroppedItems(level: ServerLevel, box: AABB, preExistingIds: Set<UUID>) {
        for (item in level.getEntitiesOfClass(ItemEntity::class.java, box)) {
            if (!preExistingIds.contains(item.uuid) && item.tickCount <= 6) {
                item.discard()
            }
        }
    }

    fun startBuild(player: ServerPlayer, center: BlockPos, rawCfg: SkyIslandConfig) {
        if (activeJobs.containsKey(player.uuid) || pendingPlans.containsKey(player.uuid)) {
            player.displayClientMessage(Component.translatable("terrapaver.island.msg.already_building"), true)
            return
        }

        val cfg = rawCfg.copySanitized()
        BetterModsCompat.optimizerEnabled = cfg.optimizeBetterMods
        val level = player.serverLevel()
        val (effMinY, effMaxY) = SkyIslandGenerator.detectEffectiveHeightBounds(level, center.x, center.z)
        val safeCenter = BlockPos(
            center.x,
            SkyIslandGenerator.safeClamp(center.y, effMinY + 2, effMaxY - 3),
            center.z
        )

        TerraPaverLog.info(
            "SkyIsland",
            "Starting async AI plan for ${player.gameProfile.name} at $safeCenter (bounds=$effMinY..$effMaxY) shape=${cfg.shape} biomeMode=${cfg.biomeMode} target=${cfg.targetBiome} R=${cfg.radius} D=${cfg.depth} strictIso=${cfg.strictBiomeIsolation} vanillaFeat=${cfg.useVanillaFeatures} vanillaRuin=${cfg.includeVanillaRuin}"
        )

        val future = SkyIslandGenerator.generatePlanAsync(level, safeCenter, cfg)
        pendingPlans[player.uuid] = PendingPlanJob(
            playerUuid = player.uuid,
            level = level,
            center = safeCenter,
            cfg = cfg,
            future = future,
            startedNs = System.nanoTime()
        )
        level.playSound(null, player.x, player.y, player.z, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.55f, 1.05f)
        sendStatus(
            player,
            active = true,
            phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_BUILDING,
            progress = 0.02f,
            placed = 0,
            total = 1,
            biomeId = cfg.targetBiome,
            isolatedChunks = 0
        )
    }

    fun cancelBuild(player: ServerPlayer) {
        val pending = pendingPlans.remove(player.uuid)
        if (pending != null) {
            pending.future.cancel(true)
            sendStatus(player, active = false, phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_IDLE, progress = 0f, placed = 0, total = 0, biomeId = "", isolatedChunks = 0)
            player.displayClientMessage(Component.translatable("terrapaver.island.msg.cancelled"), true)
            TerraPaverLog.info("SkyIsland", "Cancelled pending plan for ${player.gameProfile.name}")
            return
        }

        val job = activeJobs.remove(player.uuid)
        if (job == null) {
            player.displayClientMessage(Component.translatable("terrapaver.island.msg.none_active"), true)
            return
        }
        discardNewDroppedItems(job.level, job.islandBox, job.preExistingItemIds)
        if (job.blockBackups.isNotEmpty() || job.biomeBackups.isNotEmpty()) {
            pushUndo(player.uuid, UndoEntry(job.level, job.blockBackups, job.biomeBackups, job.spawnedEntityIds, job.islandBox))
        }
        val biomeId = job.plan.primaryBiome.unwrapKey().map { it.location().toString() }.orElse(job.cfg.targetBiome)
        sendStatus(player, active = false, phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_IDLE, progress = 0f, placed = job.cursor, total = job.plan.placements.size, biomeId = biomeId, isolatedChunks = job.isolatedChunkCount)
        player.displayClientMessage(Component.translatable("terrapaver.island.msg.cancelled"), true)
        TerraPaverLog.info("SkyIsland", "Cancelled active build at ${job.cursor}/${job.plan.placements.size}")
    }

    fun undoLast(player: ServerPlayer) {
        if (activeJobs.containsKey(player.uuid) || pendingPlans.containsKey(player.uuid)) {
            cancelBuild(player)
        }
        val stack = undoStacks[player.uuid]
        val entry = if (stack != null && stack.isNotEmpty()) stack.removeLast() else null
        if (entry == null) {
            player.displayClientMessage(Component.translatable("terrapaver.island.msg.nothing_undo"), true)
            syncState(player)
            return
        }

        val level = entry.level
        val preUndoItems = collectExistingItemIds(level, entry.sweepBox)

        for (eid in entry.spawnedEntityIds) {
            level.getEntity(eid)?.discard()
        }

        val entries = entry.blockBackups.entries.toList()
        for (i in entries.indices.reversed()) {
            val (pos, oldState) = entries[i]
            level.setBlock(pos, oldState, 2)
        }
        discardNewDroppedItems(level, entry.sweepBox, preUndoItems)
        settlingSweeps.add(SettlingSweep(level, entry.sweepBox, preUndoItems, 5))

        val sampler = level.chunkSource.randomState().sampler()
        val restoredChunks = ArrayList<ChunkAccess>(entry.biomeBackups.size)
        for ((cPos, list) in entry.biomeBackups) {
            val chunk = level.chunkSource.getChunk(cPos.x, cPos.z, ChunkStatus.FULL, true) ?: continue
            val map = HashMap<Long, Holder<Biome>>(list.size * 2)
            for (b in list) {
                val k = ((b.qx.toLong() and 0xFFFFFL) shl 40) or
                    ((b.qy.toLong() and 0xFFFFFL) shl 20) or
                    (b.qz.toLong() and 0xFFFFFL)
                map[k] = b.oldBiome
            }
            val resolver = BiomeResolver { qx, qy, qz, _ ->
                val k = ((qx.toLong() and 0xFFFFFL) shl 40) or
                    ((qy.toLong() and 0xFFFFFL) shl 20) or
                    (qz.toLong() and 0xFFFFFL)
                map[k] ?: chunk.getNoiseBiome(qx, qy, qz)
            }
            chunk.fillBiomesFromNoise(resolver, sampler)
            chunk.setUnsaved(true)
            restoredChunks.add(chunk)
        }
        if (restoredChunks.isNotEmpty()) {
            level.chunkSource.chunkMap.resendBiomesForChunks(restoredChunks)
        }

        level.playSound(null, player.x, player.y, player.z, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.5f, 0.9f)
        syncState(player)
        player.displayClientMessage(Component.translatable("terrapaver.island.msg.undone", entry.blockBackups.size), true)
        TerraPaverLog.info("SkyIsland", "Undid island: restored ${entry.blockBackups.size} blocks & ${restoredChunks.size} chunks")
    }

    fun tick(server: MinecraftServer) {
        if (tickCounter % 100 == 0) TerraPaverMod.syncChunkLut()
        tickCounter++

        if (settlingSweeps.isNotEmpty()) {
            val it = settlingSweeps.iterator()
            while (it.hasNext()) {
                val sw = it.next()
                discardNewDroppedItems(sw.level, sw.box, sw.knownItemIds)
                sw.remainingTicks--
                if (sw.remainingTicks <= 0) it.remove()
            }
        }

        // 1. Poll finished async AI terrain plans
        if (pendingPlans.isNotEmpty()) {
            val iter = pendingPlans.entries.iterator()
            while (iter.hasNext()) {
                val (uuid, pending) = iter.next()
                if (!pending.future.isDone) continue
                iter.remove()
                val player = server.playerList.getPlayer(uuid)
                val result = try {
                    pending.future.get()
                } catch (t: Throwable) {
                    TerraPaverLog.error("SkyIsland", "Async plan threw exception", t)
                    SkyIslandGenerator.PlanResult(null, "${t.javaClass.simpleName}: ${t.message}")
                }
                val plan = result.plan
                if (plan == null || plan.placements.isEmpty()) {
                    TerraPaverLog.warn("SkyIsland", "Plan failed at ${pending.center}: ${result.error ?: "empty placements"}")
                    if (player != null) {
                        val err = result.error
                        if (!err.isNullOrBlank()) {
                            player.displayClientMessage(Component.translatable("terrapaver.island.msg.failed_reason", err), true)
                        } else {
                            player.displayClientMessage(Component.translatable("terrapaver.island.msg.failed"), true)
                        }
                        syncState(player)
                    }
                    continue
                }

                val (biomeBackups, isolatedChunks) = applyIslandBiomes(pending.level, plan, pending.cfg)
                val job = ActiveIslandJob(
                    playerUuid = uuid,
                    level = pending.level,
                    cfg = pending.cfg,
                    plan = plan,
                    biomeBackups = biomeBackups,
                    isolatedChunkCount = isolatedChunks,
                    startedNs = pending.startedNs
                )
                activeJobs[uuid] = job

                if (player != null) {
                    val biomeLoc = plan.primaryBiome.unwrapKey().map { it.location() }.orElse(null)
                    val biomeName = if (biomeLoc != null) {
                        Component.translatable("biome.${biomeLoc.namespace}.${biomeLoc.path}")
                    } else {
                        Component.literal(pending.cfg.targetBiome)
                    }
                    player.displayClientMessage(
                        Component.translatable("terrapaver.island.msg.started", biomeName, plan.placements.size),
                        true
                    )
                    sendStatus(
                        player,
                        active = true,
                        phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_BUILDING,
                        progress = 0.05f,
                        placed = 0,
                        total = plan.placements.size,
                        biomeId = biomeLoc?.toString() ?: pending.cfg.targetBiome,
                        isolatedChunks = isolatedChunks
                    )
                }
            }
        }

        if (activeJobs.isEmpty()) return

        // 2. Tick-budgeted block streaming + vanilla structure/feature pass
        val donePlayers = ArrayList<UUID>()
        for ((uuid, job) in activeJobs) {
            val placements = job.plan.placements
            val totalBlocks = placements.size
            val budget = job.cfg.buildSpeed

            if (job.cursor < totalBlocks) {
                var placedThisTick = 0
                while (job.cursor < totalBlocks && placedThisTick < budget) {
                    val item = placements[job.cursor++]
                    val pos = item.pos
                    val cur = job.level.getBlockState(pos)
                    if (job.cfg.preserveExistingBlocks && !cur.isAir && !cur.canBeReplaced()) {
                        if (!job.blockBackups.containsKey(pos)) {
                            continue
                        }
                    }
                    job.blockBackups.putIfAbsent(pos, cur)
                    val b = item.state.block
                    val setFlags = if (b is net.minecraft.world.level.block.FenceBlock ||
                        b is net.minecraft.world.level.block.WallBlock ||
                        b is net.minecraft.world.level.block.StairBlock ||
                        b is net.minecraft.world.level.block.VineBlock
                    ) 3 else 2
                    job.level.setBlock(pos, item.state, setFlags)
                    placedThisTick++
                }
                discardNewDroppedItems(job.level, job.islandBox, job.preExistingItemIds)
            } else if (!job.ruinHandled) {
                job.ruinHandled = true
                if (job.cfg.includeVanillaRuin && job.plan.ruinSites.isNotEmpty()) {
                    job.ruinPlacedId = placeVanillaRuins(job)
                    if (job.ruinPlacedId == null && job.plan.fallbackRuinPlacements.isNotEmpty()) {
                        for (item in job.plan.fallbackRuinPlacements) {
                            val pos = item.pos
                            val cur = job.level.getBlockState(pos)
                            job.blockBackups.putIfAbsent(pos, cur)
                            job.level.setBlock(pos, item.state, 2)
                        }
                        job.ruinPlacedId = "terrapaver:biome_shrine_fallback"
                    }
                    discardNewDroppedItems(job.level, job.islandBox, job.preExistingItemIds)
                }
            } else if (job.cfg.useVanillaFeatures &&
                (((job.cfg.generateTreesAndFlora || job.cfg.generateWaterFeature) && job.featureAnchorIdx < job.plan.featureAnchors.size) ||
                    (job.cfg.generateCavesAndOres && job.caveAnchorIdx < job.plan.caveAnchors.size))
            ) {
                runVanillaFeatureBudget(job)
                discardNewDroppedItems(job.level, job.islandBox, job.preExistingItemIds)
            } else if (!job.fallbackFloraHandled) {
                job.fallbackFloraHandled = true
                if (job.cfg.useVanillaFeatures && job.cfg.generateTreesAndFlora &&
                    job.featuresPlacedCount < 3 && job.plan.fallbackFloraPlacements.isNotEmpty()
                ) {
                    for (item in job.plan.fallbackFloraPlacements) {
                        val pos = item.pos
                        val cur = job.level.getBlockState(pos)
                        if (cur.isAir || cur.canBeReplaced()) {
                            job.blockBackups.putIfAbsent(pos, cur)
                            job.level.setBlock(pos, item.state, 2)
                        }
                    }
                    discardNewDroppedItems(job.level, job.islandBox, job.preExistingItemIds)
                }
            } else {
                // Finished all stages: sanitize any half-plants/floating flora/stray ruin foliage, sweep transient items, re-sync biomes, spawn wildlife, and finalize!
                sanitizeIslandSurface(job)
                discardNewDroppedItems(job.level, job.islandBox, job.preExistingItemIds)
                settlingSweeps.add(SettlingSweep(job.level, job.islandBox, job.preExistingItemIds, 8))

                // Re-send modified chunk biomes after all block placements finish so client F3/foliage tints match immediately
                if (job.biomeBackups.isNotEmpty()) {
                    val chunksToResend = job.biomeBackups.keys.mapNotNull { cp ->
                        job.level.chunkSource.getChunk(cp.x, cp.z, ChunkStatus.FULL, false)
                    }
                    if (chunksToResend.isNotEmpty()) {
                        job.level.chunkSource.chunkMap.resendBiomesForChunks(chunksToResend)
                    }
                }

                for ((spawnPos, entityType) in job.plan.wildlifeSpawns) {
                    val ent = entityType.create(job.level) ?: continue
                    ent.moveTo(spawnPos.x + 0.5, spawnPos.y.toDouble(), spawnPos.z + 0.5, job.level.random.nextFloat() * 360f, 0f)
                    if (ent is Mob) {
                        ent.finalizeSpawn(job.level, job.level.getCurrentDifficultyAt(spawnPos), MobSpawnType.COMMAND, null)
                        ent.setPersistenceRequired()
                    }
                    if (job.level.addFreshEntity(ent)) {
                        job.spawnedEntityIds.add(ent.uuid)
                    }
                }

                pushUndo(uuid, UndoEntry(job.level, job.blockBackups, job.biomeBackups, job.spawnedEntityIds, job.islandBox))
                donePlayers.add(uuid)

                val totalMs = max(1L, (System.nanoTime() - job.startedNs) / 1_000_000L)
                val biomeId = job.plan.primaryBiome.unwrapKey().map { it.location().toString() }.orElse(job.cfg.targetBiome)
                TerraPaverLog.info(
                    "SkyIsland",
                    "Completed island in ${totalMs}ms: seed=${job.plan.seed} biome=$biomeId blocks=${job.blockBackups.size} isolatedChunks=${job.isolatedChunkCount} vanillaFeatures=${job.featuresPlacedCount} ruin=${job.ruinPlacedId ?: "none"} wildlife=${job.spawnedEntityIds.size}"
                )

                val player = server.playerList.getPlayer(uuid)
                if (player != null) {
                    job.level.playSound(null, player.x, player.y, player.z, SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 0.45f, 1.3f)
                    sendStatus(
                        player,
                        active = false,
                        phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_DONE,
                        progress = 1f,
                        placed = job.blockBackups.size,
                        total = max(totalBlocks, job.blockBackups.size),
                        biomeId = biomeId,
                        isolatedChunks = job.isolatedChunkCount
                    )
                    val msgKey = if (job.cfg.strictBiomeIsolation) {
                        "terrapaver.island.msg.completed_isolated"
                    } else {
                        "terrapaver.island.msg.completed"
                    }
                    player.displayClientMessage(
                        Component.translatable(msgKey, job.blockBackups.size, job.isolatedChunkCount),
                        true
                    )
                }
                continue
            }

            val player = server.playerList.getPlayer(uuid)
            if (player != null && tickCounter - job.lastSyncTick >= 3) {
                job.lastSyncTick = tickCounter
                val biomeId = job.plan.primaryBiome.unwrapKey().map { it.location().toString() }.orElse(job.cfg.targetBiome)
                val featTotal = if (job.cfg.useVanillaFeatures && job.cfg.generateTreesAndFlora) job.plan.featureAnchors.size else 0
                val totalWork = max(1, totalBlocks + featTotal)
                val doneWork = job.cursor + job.featureAnchorIdx
                sendStatus(
                    player,
                    active = true,
                    phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_BUILDING,
                    progress = (doneWork.toFloat() / totalWork.toFloat()).coerceIn(0f, 0.99f),
                    placed = job.blockBackups.size,
                    total = totalWork,
                    biomeId = biomeId,
                    isolatedChunks = job.isolatedChunkCount
                )
            }
        }

        for (u in donePlayers) activeJobs.remove(u)
    }

    private enum class FeatureKind {
        ORE,
        UNDERGROUND_DECOR,
        SURFACE_STRUCT_OR_LAKE,
        VEGETATION
    }

    private fun isAllowedVanillaFeature(job: ActiveIslandJob, featureHolder: Holder<PlacedFeature>): Boolean {
        val loc = featureHolder.unwrapKey().orElse(null)?.location() ?: return true
        val ns = loc.namespace
        val path = loc.path
        if (ns == "betterend" && !job.cfg.integrateBetterEnd) return false
        if (ns == "betternether" && !job.cfg.integrateBetterNether) return false
        if (path.startsWith("spring_") || path == "patch_fire" || path == "patch_soul_fire") return false
        if (!job.cfg.generateWaterFeature && (path == "delta" || path.startsWith("lake_"))) return false
        return true
    }

    private fun runVanillaFeatureBudget(job: ActiveIslandJob) {
        val deadlineNs = System.nanoTime() + 3_500_000L // Hard 3.5 ms tick cap so server TPS never dips!
        var attempts = 0

        // Underground ores, geodes, dripstone clusters, sculk patches, glow lichen, & cave glowstone
        while (job.cfg.generateCavesAndOres && job.caveAnchorIdx < job.plan.caveAnchors.size && attempts < 5 && System.nanoTime() < deadlineNs) {
            val anchor = job.plan.caveAnchors[job.caveAnchorIdx++]
            attempts++
            val useSec = job.plan.dualBlend && (job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(anchor.x, anchor.z)]?.useSecondaryBiome == true)
            val ores = (if (useSec) job.secondaryOreFeatures else job.oreFeatures).filter { isAllowedVanillaFeature(job, it) }
            if (ores.isNotEmpty()) {
                val feat = ores[job.mcRand.nextInt(ores.size)]
                if (placeFeatureGuarded(job, feat, anchor, rx = 5, ryDown = 4, ryUp = 5, kind = FeatureKind.ORE)) {
                    job.featuresPlacedCount++
                }
            }
            val underDecors = (if (useSec) job.secondaryUndergroundDecorFeatures else job.undergroundDecorFeatures).filter { isAllowedVanillaFeature(job, it) }
            if (underDecors.isNotEmpty()) {
                val feat = underDecors[job.mcRand.nextInt(underDecors.size)]
                if (placeFeatureGuarded(job, feat, anchor, rx = 6, ryDown = 4, ryUp = 5, kind = FeatureKind.UNDERGROUND_DECOR)) {
                    job.featuresPlacedCount++
                }
            }
            val localMods = (if (useSec) job.secondaryLocalModFeatures else job.localModFeatures).filter { isAllowedVanillaFeature(job, it) }
            if (localMods.isNotEmpty() && job.caveAnchorIdx % 3 == 0) {
                val feat = localMods[job.mcRand.nextInt(localMods.size)]
                if (placeFeatureGuarded(job, feat, anchor, rx = 8, ryDown = 5, ryUp = 6, kind = FeatureKind.UNDERGROUND_DECOR)) {
                    job.featuresPlacedCount++
                }
            }
        }

        // Surface structures (Basalt Deltas delta, basalt columns, desert wells, fossils), lakes, local boulders/icebergs, vegetation, & snow layer
        while ((job.cfg.generateTreesAndFlora || job.cfg.generateWaterFeature) &&
            job.featureAnchorIdx < job.plan.featureAnchors.size &&
            attempts < 7 &&
            System.nanoTime() < deadlineNs
        ) {
            val anchor = job.plan.featureAnchors[job.featureAnchorIdx++]
            if (job.ruinBounds.any { rb ->
                    anchor.x in (rb.minX - 4)..(rb.maxX + 4) &&
                        anchor.z in (rb.minZ - 4)..(rb.maxZ + 4)
                }
            ) {
                continue
            }
            attempts++
            val useSec = job.plan.dualBlend && (job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(anchor.x, anchor.z)]?.useSecondaryBiome == true)

            if (job.cfg.generateWaterFeature) {
                val lakes = (if (useSec) job.secondaryLakeFeatures else job.lakeFeatures).filter { isAllowedVanillaFeature(job, it) }
                val interiorForLake = job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(anchor.x + 4, anchor.z)) &&
                    job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(anchor.x - 4, anchor.z)) &&
                    job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(anchor.x, anchor.z + 4)) &&
                    job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(anchor.x, anchor.z - 4))
                if (lakes.isNotEmpty() && interiorForLake && job.mcRand.nextFloat() < 0.45f) {
                    val feat = lakes[job.mcRand.nextInt(lakes.size)]
                    if (placeFeatureGuarded(job, feat, anchor, rx = 10, ryDown = 5, ryUp = 5, kind = FeatureKind.SURFACE_STRUCT_OR_LAKE)) {
                        job.featuresPlacedCount++
                    }
                }
            }

            val surfStructs = (if (useSec) job.secondarySurfaceStructureFeatures else job.surfaceStructureFeatures).filter { isAllowedVanillaFeature(job, it) }
            if (surfStructs.isNotEmpty()) {
                val feat = surfStructs[job.mcRand.nextInt(surfStructs.size)]
                if (placeFeatureGuarded(job, feat, anchor, rx = 9, ryDown = 3, ryUp = 10, kind = FeatureKind.SURFACE_STRUCT_OR_LAKE)) {
                    job.featuresPlacedCount++
                }
            }

            if (job.cfg.generateCavesAndOres) {
                val localMods = (if (useSec) job.secondaryLocalModFeatures else job.localModFeatures).filter { isAllowedVanillaFeature(job, it) }
                if (localMods.isNotEmpty() && job.mcRand.nextFloat() < 0.25f) {
                    val feat = localMods[job.mcRand.nextInt(localMods.size)]
                    if (placeFeatureGuarded(job, feat, anchor, rx = 7, ryDown = 3, ryUp = 8, kind = FeatureKind.SURFACE_STRUCT_OR_LAKE)) {
                        job.featuresPlacedCount++
                    }
                }
            }

            if (job.cfg.generateTreesAndFlora) {
                val list = (if (useSec) job.secondarySurfaceFeatures else job.surfaceFeatures).filter { isAllowedVanillaFeature(job, it) }
                if (list.isNotEmpty()) {
                    // Try up to 3 random features from the biome's vegetation palette on this anchor
                    for (tryIdx in 0 until 3) {
                        val feat = list[job.mcRand.nextInt(list.size)]
                        if (placeFeatureGuarded(job, feat, anchor, rx = 12, ryDown = 3, ryUp = 18, kind = FeatureKind.VEGETATION)) {
                            job.featuresPlacedCount++
                            break
                        }
                    }
                }
                val topLayer = (if (useSec) job.secondaryTopLayerFeatures else job.topLayerFeatures).filter { isAllowedVanillaFeature(job, it) }
                if (topLayer.isNotEmpty() && job.mcRand.nextFloat() < 0.30f) {
                    val feat = topLayer[job.mcRand.nextInt(topLayer.size)]
                    placeFeatureGuarded(job, feat, anchor, rx = 8, ryDown = 2, ryUp = 6, kind = FeatureKind.VEGETATION)
                }
            }
        }
    }

    private fun isNearIslandColumn(plan: SkyIslandGenerator.IslandPlan, x: Int, z: Int, range: Int): Boolean {
        for (ox in -range..range) {
            for (oz in -range..range) {
                if (plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(x + ox, z + oz))) return true
            }
        }
        return false
    }

    private fun isValidFloraGround(state: BlockState): Boolean {
        if (state.isAir) return false
        val b = state.block
        if (b == Blocks.WATER || b == Blocks.LAVA || b == Blocks.ICE || b == Blocks.PACKED_ICE || b == Blocks.BLUE_ICE) return false
        val ns = BuiltInRegistries.BLOCK.getKey(b).namespace
        if ((ns == "betterend" || ns == "betternether") && state.fluidState.isEmpty) return true
        return state.`is`(BlockTags.DIRT) || state.`is`(BlockTags.SAND) ||
            b == Blocks.GRASS_BLOCK || b == Blocks.MYCELIUM || b == Blocks.PODZOL ||
            b == Blocks.MOSS_BLOCK || b == Blocks.MUD || b == Blocks.COARSE_DIRT ||
            b == Blocks.CRIMSON_NYLIUM || b == Blocks.WARPED_NYLIUM ||
            b == Blocks.SOUL_SAND || b == Blocks.SOUL_SOIL || b == Blocks.NETHERRACK ||
            b == Blocks.END_STONE
    }

    private fun placeFeatureGuarded(
        job: ActiveIslandJob,
        featureHolder: Holder<PlacedFeature>,
        anchor: BlockPos,
        rx: Int,
        ryDown: Int,
        ryUp: Int,
        kind: FeatureKind
    ): Boolean {
        val level = job.level
        val (effMinY, effMaxY) = SkyIslandGenerator.detectEffectiveHeightBounds(level, anchor.x, anchor.z)
        val minY = max(effMinY, anchor.y - ryDown)
        val maxY = min(effMaxY - 1, anchor.y + ryUp)
        if (minY > maxY) return false

        // Snapshot pre-feature blocks inside bounded box so we can guard against leaks AND support full Undo!
        val before = HashMap<BlockPos, BlockState>(1024)
        for (x in (anchor.x - rx)..(anchor.x + rx)) {
            for (z in (anchor.z - rx)..(anchor.z + rx)) {
                val env = job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(x, z)]
                val lo = if (env != null) max(minY, env.minY) else minY
                for (y in lo..maxY) {
                    val bp = BlockPos(x, y, z)
                    before[bp] = level.getBlockState(bp)
                }
            }
        }

        val placed = try {
            featureHolder.value().place(level, level.chunkSource.generator, job.mcRand, anchor)
        } catch (t: Throwable) {
            TerraPaverLog.warn("VanillaFeature", "Feature ${featureHolder.unwrapKey().orElse(null)?.location()} failed safely: ${t.message}")
            false
        } finally {
            if (BetterModsCompat.hasBetterNether && BetterModsCompat.optimizerEnabled) {
                BetterModsCompat.resetBetterNetherThreadContext()
            }
        }

        if (!placed) return false

        val isOreFeature = kind == FeatureKind.ORE
        val allowContainedFluid = job.cfg.generateWaterFeature && kind == FeatureKind.SURFACE_STRUCT_OR_LAKE
        val primaryBiomePath = job.plan.primaryBiome.unwrapKey().orElse(null)?.location()?.path ?: ""
        val secondaryBiomePath = job.plan.secondaryBiome.unwrapKey().orElse(null)?.location()?.path ?: ""
        val isBasaltDeltas = primaryBiomePath.contains("basalt_deltas") ||
            (job.plan.dualBlend && secondaryBiomePath.contains("basalt_deltas"))

        // First pass: revert out-of-bounds, ruin collisions, unsafe plants, fire carpets, and outer-shell ore leaks
        val placedFluidPositions = ArrayList<BlockPos>()
        for ((pos, oldState) in before) {
            val newState = level.getBlockState(pos)
            if (newState == oldState) continue
            val env = job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(pos.x, pos.z)]
            val nearIsland = env != null || isNearIslandColumn(job.plan, pos.x, pos.z, 3)
            val belowState = level.getBlockState(pos.below())
            val inPond = !oldState.fluidState.isEmpty || !belowState.fluidState.isEmpty
            val inRuin = job.ruinBounds.any { rb ->
                pos.x in (rb.minX - 3)..(rb.maxX + 3) &&
                    pos.z in (rb.minZ - 3)..(rb.maxZ + 3)
            }
            val badDoublePlantBase = newState.block is DoublePlantBlock &&
                newState.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER &&
                !isValidFloraGround(belowState)
            val badSinglePlantBase = (newState.block is BushBlock || newState.block is TallGrassBlock) &&
                newState.block !is DoublePlantBlock && !isValidFloraGround(belowState)

            val oreOnOuterShell = isOreFeature && (env == null || pos.y < env.minY + 3 || pos.y > env.maxY - 4)
            val isFluid = !newState.fluidState.isEmpty
            val disallowedFluid = isFluid && (!allowContainedFluid || env == null || pos.y > env.maxY)
            val glowstoneExposedOnTop = newState.`is`(Blocks.GLOWSTONE) &&
                (kind != FeatureKind.UNDERGROUND_DECOR || env == null || pos.y > env.maxY - 2 || level.getBlockState(pos.above()).isAir)
            val disallowedMagma = newState.`is`(Blocks.MAGMA_BLOCK) &&
                !isOreFeature && kind != FeatureKind.SURFACE_STRUCT_OR_LAKE && !isBasaltDeltas
            val blockedFire = newState.`is`(Blocks.FIRE) || newState.`is`(Blocks.SOUL_FIRE)
            val outOfBounds = !nearIsland ||
                (env != null && pos.y < env.minY) ||
                (env == null && pos.y < job.plan.minY) ||
                (inPond && kind == FeatureKind.VEGETATION) ||
                inRuin || oreOnOuterShell || badDoublePlantBase || badSinglePlantBase ||
                disallowedFluid || glowstoneExposedOnTop || disallowedMagma || blockedFire
            if (outOfBounds) {
                level.setBlock(pos, oldState, 2)
                if (newState.block is DoublePlantBlock) {
                    val partner = if (newState.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) pos.above() else pos.below()
                    before[partner]?.let { level.setBlock(partner, it, 2) }
                }
            } else if (isFluid) {
                placedFluidPositions.add(pos)
            } else {
                job.blockBackups.putIfAbsent(pos, oldState)
            }
        }

        // Second pass: ensure every new fluid block (e.g. Basalt Deltas lava or lake_water) is strictly sealed inside solid walls & floor!
        if (placedFluidPositions.isNotEmpty()) {
            var changed = true
            while (changed) {
                changed = false
                val it = placedFluidPositions.iterator()
                while (it.hasNext()) {
                    val pos = it.next()
                    val below = level.getBlockState(pos.below())
                    val n = level.getBlockState(pos.north())
                    val s = level.getBlockState(pos.south())
                    val e = level.getBlockState(pos.east())
                    val w = level.getBlockState(pos.west())
                    val hasAirLeak = below.isAir || n.isAir || s.isAir || e.isAir || w.isAir ||
                        !job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(pos.x, pos.z - 1)) ||
                        !job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(pos.x, pos.z + 1)) ||
                        !job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(pos.x + 1, pos.z)) ||
                        !job.plan.columnEnvelopes.containsKey(SkyIslandGenerator.packXZ(pos.x - 1, pos.z))
                    if (hasAirLeak) {
                        before[pos]?.let { oldState -> level.setBlock(pos, oldState, 2) }
                        it.remove()
                        changed = true
                    }
                }
            }
            for (pos in placedFluidPositions) {
                before[pos]?.let { oldState -> job.blockBackups.putIfAbsent(pos, oldState) }
            }
        }
        return true
    }

    /**
     * Post-pass integrity sanitizer: removes any severed double-plant halves (like floating Lilac tops),
     * stray grass/flowers growing on ruin walls or stone/tuff/mud_bricks, and unsupported snow layers.
     */
    private fun sanitizeIslandSurface(job: ActiveIslandJob) {
        val level = job.level
        val visited = HashSet<Long>(job.plan.columnEnvelopes.size + 64)
        visited.addAll(job.plan.columnEnvelopes.keys)
        for (rb in job.ruinBounds) {
            for (x in (rb.minX - 4)..(rb.maxX + 4)) {
                for (z in (rb.minZ - 4)..(rb.maxZ + 4)) {
                    visited.add(SkyIslandGenerator.packXZ(x, z))
                }
            }
        }

        val mut = BlockPos.MutableBlockPos()
        for (key in visited) {
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            val env = job.plan.columnEnvelopes[key]
            val (effMinY, effMaxY) = SkyIslandGenerator.detectEffectiveHeightBounds(level, wx, wz)
            val loY = max(effMinY, env?.minY ?: job.plan.minY)
            val hiY = min(effMaxY - 2, (env?.maxY ?: job.plan.maxY) + 26)
            if (loY > hiY) continue

            val inRuinZone = job.ruinBounds.any { rb ->
                wx in (rb.minX - 1)..(rb.maxX + 1) && wz in (rb.minZ - 1)..(rb.maxZ + 1)
            }

            for (y in loY..hiY) {
                mut.set(wx, y, wz)
                val st = level.getBlockState(mut)
                if (st.isAir || !st.fluidState.isEmpty) continue
                val b = st.block

                if (b is DoublePlantBlock) {
                    val half = st.getValue(DoublePlantBlock.HALF)
                    if (half == DoubleBlockHalf.UPPER) {
                        val below = level.getBlockState(mut.below())
                        if (below.block != b || below.getValue(DoublePlantBlock.HALF) != DoubleBlockHalf.LOWER || inRuinZone) {
                            val p = mut.immutable()
                            job.blockBackups.putIfAbsent(p, st)
                            level.setBlock(p, Blocks.AIR.defaultBlockState(), 2)
                        }
                    } else {
                        val above = level.getBlockState(mut.above())
                        val below = level.getBlockState(mut.below())
                        if (above.block != b || above.getValue(DoublePlantBlock.HALF) != DoubleBlockHalf.UPPER ||
                            inRuinZone || !isValidFloraGround(below)
                        ) {
                            val p = mut.immutable()
                            job.blockBackups.putIfAbsent(p, st)
                            level.setBlock(p, Blocks.AIR.defaultBlockState(), 2)
                            if (above.block == b) {
                                val pa = p.above()
                                job.blockBackups.putIfAbsent(pa, above)
                                level.setBlock(pa, Blocks.AIR.defaultBlockState(), 2)
                            }
                        }
                    }
                } else if (b is BushBlock || b is TallGrassBlock) {
                    val below = level.getBlockState(mut.below())
                    if (inRuinZone || !isValidFloraGround(below)) {
                        val p = mut.immutable()
                        job.blockBackups.putIfAbsent(p, st)
                        level.setBlock(p, Blocks.AIR.defaultBlockState(), 2)
                    }
                } else if (b is SnowLayerBlock) {
                    val below = level.getBlockState(mut.below())
                    if (inRuinZone || below.isAir || !below.fluidState.isEmpty || below.block is LeavesBlock ||
                        below.`is`(Blocks.ICE) || below.`is`(Blocks.PACKED_ICE) || below.`is`(Blocks.BLUE_ICE)
                    ) {
                        val p = mut.immutable()
                        job.blockBackups.putIfAbsent(p, st)
                        level.setBlock(p, Blocks.AIR.defaultBlockState(), 2)
                    }
                }
            }
        }
    }

    private fun placeVanillaRuins(job: ActiveIslandJob): String? {
        if (job.plan.ruinSites.isEmpty()) return null
        val placed = ArrayList<String>(job.plan.ruinSites.size)
        for ((idx, site) in job.plan.ruinSites.withIndex()) {
            val id = placeSingleVanillaRuin(job, site, idx)
            if (id != null) placed.add(id)
        }
        return if (placed.isNotEmpty()) placed.joinToString(", ") else null
    }

    private fun placeSingleVanillaRuin(job: ActiveIslandJob, site: SkyIslandGenerator.RuinSite, siteIdx: Int): String? {
        val level = job.level
        val mgr = level.structureManager
        val biomeId = job.plan.primaryBiome.unwrapKey().map { it.location() }.orElse(ResourceLocation.withDefaultNamespace("plains"))
        val bPath = biomeId.path

        val wantedTags = buildRuinSearchTokens(bPath, job.cfg.vanillaRuinMode)
        val candidates = try {
            mgr.listTemplates()
                .filter { rl ->
                    val p = rl.path
                    wantedTags.any { tok -> p.contains(tok) } &&
                        !p.contains("bridge") && !p.contains("street") && !p.contains("road") &&
                        !p.contains("terminator") && !p.contains("zombie") &&
                        !p.contains("connector") && !p.contains("meeting_point") && !p.contains("decor") &&
                        !p.contains("hall") && !p.contains("one_room") && !p.contains("single_room") &&
                        !p.contains("cave_") &&
                        !(job.plan.radius < 28 && p.contains("giant_portal"))
                }
                .limit(240)
                .toList()
        } catch (t: Throwable) {
            TerraPaverLog.warn("VanillaRuin", "listTemplates failed: ${t.message}")
            emptyList()
        }

        val rot = Rotation.getRandom(job.mcRand)
        var chosenId: ResourceLocation? = null
        var chosenTemplate: StructureTemplate? = null

        val shuffled = candidates.shuffled(kotlin.random.Random(job.plan.seed + 909L + siteIdx * 131L))
        for (rl in shuffled) {
            val tpl = mgr.get(rl).orElse(null) ?: continue
            val sz = tpl.getSize(rot)
            if (sz.x in 4..site.maxFootprint && sz.z in 4..site.maxFootprint && sz.y in 3..22) {
                chosenId = rl
                chosenTemplate = tpl
                break
            }
        }

        if (chosenTemplate == null || chosenId == null) {
            TerraPaverLog.info("VanillaRuin", "No fitting vanilla template found for $biomeId (mode=${job.cfg.vanillaRuinMode}, maxFoot=${site.maxFootprint}, site=$siteIdx)")
            return null
        }

        val size = chosenTemplate.getSize(rot)
        val startX = site.anchorTop.x - size.x / 2
        val startZ = site.anchorTop.z - size.z / 2

        // Guard against overlapping an already-placed ruin
        val overlapsExisting = job.ruinBounds.any { rb ->
            startX <= rb.maxX + 3 && (startX + size.x - 1) >= rb.minX - 3 &&
                startZ <= rb.maxZ + 3 && (startZ + size.z - 1) >= rb.minZ - 3
        }
        if (overlapsExisting) return null

        // Sample actual island surface elevations across footprint and use median so ruin settles organically
        val footprintHeights = ArrayList<Int>(size.x * size.z)
        for (dx in 0 until size.x) {
            for (dz in 0 until size.z) {
                val env = job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(startX + dx, startZ + dz)]
                if (env != null) footprintHeights.add(env.maxY)
            }
        }
        val medianGroundY = if (footprintHeights.isNotEmpty()) {
            footprintHeights.sort()
            footprintHeights[footprintHeights.size / 2]
        } else {
            site.anchorTop.y
        }

        val pathStr = chosenId.path
        val isRuinedPortal = pathStr.contains("ruined_portal")
        val isVillageOrIgloo = pathStr.contains("village") || pathStr.contains("igloo") || pathStr.contains("swamp_hut")
        val isTrailRuin = pathStr.contains("trail_ruins")
        val (effMinY, effMaxY) = SkyIslandGenerator.detectEffectiveHeightBounds(level, startX, startZ)
        val startY = when {
            isRuinedPortal -> max(effMinY + 2, medianGroundY - 1)
            isTrailRuin || pathStr.contains("ancient_city") || isVillageOrIgloo -> max(effMinY + 2, medianGroundY)
            else -> medianGroundY + 1
        }
        val originPos = BlockPos(startX, startY, startZ)
        val placePivot = when (rot) {
            Rotation.NONE -> originPos
            Rotation.CLOCKWISE_90 -> BlockPos(startX + size.x - 1, startY, startZ)
            Rotation.CLOCKWISE_180 -> BlockPos(startX + size.x - 1, startY, startZ + size.z - 1)
            Rotation.COUNTERCLOCKWISE_90 -> BlockPos(startX, startY, startZ + size.z - 1)
        }

        // Foundation & terrain-blended apron (NEVER excavate a square pit around ruined portals or houses!)
        val apronMargin = 4
        for (dx in -apronMargin until size.x + apronMargin) {
            for (dz in -apronMargin until size.z + apronMargin) {
                val wx = startX + dx
                val wz = startZ + dz
                val env = job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(wx, wz)] ?: continue
                val ox = when {
                    dx < 0 -> -dx
                    dx >= size.x -> dx - size.x + 1
                    else -> 0
                }
                val oz = when {
                    dz < 0 -> -dz
                    dz >= size.z -> dz - size.z + 1
                    else -> 0
                }
                val edgeDist = hypot(ox.toDouble(), oz.toDouble())
                if (edgeDist > 4.0) continue

                val localNaturalY = env.maxY
                val foundationTargetY = startY - 1
                val blendT = (edgeDist / 4.0).coerceIn(0.0, 1.0)
                val targetTopY = SkyIslandGenerator.safeClamp(
                    if (edgeDist <= 0.01) {
                        if (isRuinedPortal) min(localNaturalY, foundationTargetY) else foundationTargetY
                    } else {
                        max(localNaturalY, (foundationTargetY * (1.0 - blendT) + localNaturalY * blendT).roundToInt())
                    },
                    env.minY + 1,
                    effMaxY - size.y - 2
                )

                // Support under structure footprint if natural terrain dips below foundation
                if (edgeDist <= 0.01 || localNaturalY < targetTopY) {
                    val fillFloorY = max(env.minY + 1, targetTopY - 8)
                    for (wy in targetTopY downTo fillFloorY) {
                        val fp = BlockPos(wx, wy, wz)
                        val cur = level.getBlockState(fp)
                        if (wy < targetTopY - 1 && !cur.isAir && cur.fluidState.isEmpty) break
                        val depth = targetTopY - wy
                        val mat = when {
                            isRuinedPortal && edgeDist <= 0.01 && depth == 0 -> Blocks.NETHERRACK.defaultBlockState()
                            depth == 0 -> site.padMaterial
                            depth <= 2 -> site.subMaterial
                            else -> site.baseRock
                        }
                        if (cur != mat) {
                            job.blockBackups.putIfAbsent(fp, cur)
                            level.setBlock(fp, mat, 2)
                        }
                    }
                }

                // Clear protruding hillside ONLY above structure floor inside footprint (and tall hills right at doorway)
                if (edgeDist <= 0.01) {
                    val clearFrom = if (isRuinedPortal) startY + 1 else startY
                    val clearCeiling = startY + size.y + 1
                    for (cy in clearFrom..min(effMaxY - 2, clearCeiling)) {
                        val ap = BlockPos(wx, cy, wz)
                        val cur = level.getBlockState(ap)
                        if (!cur.isAir) {
                            job.blockBackups.putIfAbsent(ap, cur)
                            level.setBlock(ap, Blocks.AIR.defaultBlockState(), 2)
                        }
                    }
                } else if (edgeDist <= 1.8 && localNaturalY > startY + 2) {
                    val smoothCap = startY + 1 + edgeDist.roundToInt()
                    for (cy in (smoothCap + 1)..min(effMaxY - 2, localNaturalY + 2)) {
                        val ap = BlockPos(wx, cy, wz)
                        val cur = level.getBlockState(ap)
                        if (!cur.isAir) {
                            job.blockBackups.putIfAbsent(ap, cur)
                            level.setBlock(ap, Blocks.AIR.defaultBlockState(), 2)
                        }
                    }
                }
            }
        }

        // Snapshot exact volume (including outer splatter zone for ruined portals) before StructureTemplate places blocks
        val snapPad = if (isRuinedPortal) 5 else 2
        val before = HashMap<BlockPos, BlockState>((size.x + snapPad * 2) * (size.y + 4) * (size.z + snapPad * 2) + 32)
        for (dx in -snapPad until (size.x + snapPad)) {
            for (dy in -3..(size.y + 1)) {
                for (dz in -snapPad until (size.z + snapPad)) {
                    val bp = BlockPos(originPos.x + dx, originPos.y + dy, originPos.z + dz)
                    before[bp] = level.getBlockState(bp)
                }
            }
        }

        val settings = StructurePlaceSettings()
            .setRotation(rot)
            .setIgnoreEntities(false)
            .addProcessor(BlockIgnoreProcessor.STRUCTURE_AND_AIR)

        val ok = try {
            chosenTemplate.placeInWorld(level, placePivot, placePivot, settings, job.mcRand, 2)
        } catch (t: Throwable) {
            TerraPaverLog.error("VanillaRuin", "Failed placing $chosenId", t)
            false
        }

        if (ok) {
            job.ruinBounds.add(RuinBounds(startX, startX + size.x - 1, startZ, startZ + size.z - 1))

            // Strip ALL jigsaw / structure / void / barrier blocks so technical blocks NEVER appear in-world!
            var strippedCount = 0
            val mut = BlockPos.MutableBlockPos()
            for (dx in -2..(size.x + 1)) {
                for (dy in -1..(size.y + 1)) {
                    for (dz in -2..(size.z + 1)) {
                        mut.set(originPos.x + dx, originPos.y + dy, originPos.z + dz)
                        val st = level.getBlockState(mut)
                        if (st.`is`(Blocks.JIGSAW)) {
                            val replacement = resolveJigsawReplacement(level, mut, startY, site.padMaterial)
                            level.removeBlockEntity(mut)
                            level.setBlock(mut, replacement, 2)
                            strippedCount++
                        } else if (st.`is`(Blocks.STRUCTURE_BLOCK) || st.`is`(Blocks.STRUCTURE_VOID) || st.`is`(Blocks.BARRIER)) {
                            level.removeBlockEntity(mut)
                            level.setBlock(mut, Blocks.AIR.defaultBlockState(), 2)
                            strippedCount++
                        }
                    }
                }
            }

            if (isRuinedPortal) {
                processRuinedPortalAfterPlace(job, originPos, size, effMinY)
            }

            for ((pos, oldState) in before) {
                if (level.getBlockState(pos) != oldState) {
                    job.blockBackups.putIfAbsent(pos, oldState)
                }
            }
            TerraPaverLog.info(
                "VanillaRuin",
                "Placed vanilla ruin $chosenId (${size.x}x${size.y}x${size.z}, rot=$rot) at $originPos (strippedTech=$strippedCount)"
            )
            return chosenId.toString()
        }
        return null
    }

    private fun <T : Comparable<T>> setSharedProperty(state: BlockState, prop: Property<T>, src: BlockState): BlockState {
        return state.setValue(prop, src.getValue(prop))
    }

    private fun copySharedProperties(src: BlockState, targetBlock: Block): BlockState {
        var out = targetBlock.defaultBlockState()
        for (prop in src.properties) {
            if (out.hasProperty(prop)) {
                @Suppress("UNCHECKED_CAST")
                out = setSharedProperty(out, prop as Property<Comparable<Any>>, src)
            }
        }
        return out
    }

    /**
     * Emulates vanilla RuinedPortalPiece processors: crying obsidian, cracked/mossy stone bricks,
     * netherrack-majority floor with lava pockets & modest magma, solid underpinning under ledges,
     * and organic feathered netherrack splatter across the surrounding natural terrain.
     */
    private fun processRuinedPortalAfterPlace(
        job: ActiveIslandJob,
        originPos: BlockPos,
        size: net.minecraft.core.Vec3i,
        effMinY: Int
    ) {
        val level = job.level
        val rng = job.mcRand
        val mut = BlockPos.MutableBlockPos()

        // 1. Solid netherrack underpinning under any floating portal base slab/brick/netherrack ledge
        for (dx in 0 until size.x) {
            for (dz in 0 until size.z) {
                val wx = originPos.x + dx
                val wz = originPos.z + dz
                val env = job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(wx, wz)] ?: continue
                for (dy in 0..2) {
                    val wy = originPos.y + dy
                    val p = BlockPos(wx, wy, wz)
                    val st = level.getBlockState(p)
                    if (st.`is`(Blocks.NETHERRACK) || st.`is`(Blocks.MAGMA_BLOCK) || st.`is`(Blocks.OBSIDIAN) ||
                        st.`is`(Blocks.STONE_BRICKS) || st.`is`(Blocks.STONE_BRICK_SLAB) || st.`is`(Blocks.STONE_BRICK_STAIRS)
                    ) {
                        var fy = wy - 1
                        while (fy >= max(effMinY + 1, env.minY + 1) && fy >= originPos.y - 4) {
                            val fp = BlockPos(wx, fy, wz)
                            val cur = level.getBlockState(fp)
                            if (!cur.isAir && cur.fluidState.isEmpty) break
                            job.blockBackups.putIfAbsent(fp, cur)
                            level.setBlock(fp, Blocks.NETHERRACK.defaultBlockState(), 2)
                            fy--
                        }
                        break
                    }
                }
            }
        }

        // 2. Vanilla RuinedPortalPiece weathering & magma -> netherrack / contained lava variety
        val magmaPositions = ArrayList<BlockPos>()
        for (dx in 0 until size.x) {
            for (dy in -1..size.y) {
                for (dz in 0 until size.z) {
                    mut.set(originPos.x + dx, originPos.y + dy, originPos.z + dz)
                    val st = level.getBlockState(mut)
                    val p = mut.immutable()
                    when {
                        st.`is`(Blocks.OBSIDIAN) -> {
                            if (rng.nextFloat() < 0.20f) {
                                level.setBlock(p, Blocks.CRYING_OBSIDIAN.defaultBlockState(), 2)
                            }
                        }
                        st.`is`(Blocks.STONE_BRICKS) -> {
                            val r = rng.nextFloat()
                            if (r < 0.22f) level.setBlock(p, Blocks.CRACKED_STONE_BRICKS.defaultBlockState(), 2)
                            else if (r < 0.42f) level.setBlock(p, Blocks.MOSSY_STONE_BRICKS.defaultBlockState(), 2)
                        }
                        st.`is`(Blocks.STONE_BRICK_SLAB) -> {
                            if (rng.nextFloat() < 0.28f) level.setBlock(p, copySharedProperties(st, Blocks.MOSSY_STONE_BRICK_SLAB), 2)
                        }
                        st.`is`(Blocks.STONE_BRICK_STAIRS) -> {
                            if (rng.nextFloat() < 0.28f) level.setBlock(p, copySharedProperties(st, Blocks.MOSSY_STONE_BRICK_STAIRS), 2)
                        }
                        st.`is`(Blocks.STONE_BRICK_WALL) -> {
                            if (rng.nextFloat() < 0.28f) level.setBlock(p, copySharedProperties(st, Blocks.MOSSY_STONE_BRICK_WALL), 2)
                        }
                        st.`is`(Blocks.MAGMA_BLOCK) -> magmaPositions.add(p)
                    }
                }
            }
        }

        // Replace flat solid magma sheets with vanilla mix: ~55% netherrack, ~30% magma, ~15% enclosed lava pools
        for (p in magmaPositions) {
            val r = rng.nextFloat()
            if (r < 0.55f) {
                level.setBlock(p, Blocks.NETHERRACK.defaultBlockState(), 2)
            } else if (r < 0.70f) {
                val enclosed = listOf(p.north(), p.south(), p.east(), p.west(), p.below()).all { n ->
                    val ns = level.getBlockState(n)
                    !ns.isAir && (ns.fluidState.isEmpty || ns.`is`(Blocks.LAVA))
                }
                if (enclosed) {
                    level.setBlock(p, Blocks.LAVA.defaultBlockState(), 2)
                }
            }
        }

        // 3. Organic feathered Netherrack splatter blending the portal into surrounding natural hillsides
        for (dx in -4 until (size.x + 4)) {
            for (dz in -4 until (size.z + 4)) {
                val wx = originPos.x + dx
                val wz = originPos.z + dz
                val ox = when {
                    dx < 0 -> -dx
                    dx >= size.x -> dx - size.x + 1
                    else -> 0
                }
                val oz = when {
                    dz < 0 -> -dz
                    dz >= size.z -> dz - size.z + 1
                    else -> 0
                }
                val edgeDist = hypot(ox.toDouble(), oz.toDouble())
                if (edgeDist <= 0.01 || edgeDist > 4.2) continue
                val env = job.plan.columnEnvelopes[SkyIslandGenerator.packXZ(wx, wz)] ?: continue
                val chance = ((1.0 - edgeDist / 4.2) * 0.85).coerceIn(0.0, 0.80)
                if (rng.nextDouble() < chance) {
                    val surfPos = BlockPos(wx, env.maxY, wz)
                    val cur = level.getBlockState(surfPos)
                    if (!cur.isAir && cur.fluidState.isEmpty) {
                        val mat = if (edgeDist <= 1.5 && rng.nextFloat() < 0.14f) {
                            Blocks.MAGMA_BLOCK.defaultBlockState()
                        } else {
                            Blocks.NETHERRACK.defaultBlockState()
                        }
                        job.blockBackups.putIfAbsent(surfPos, cur)
                        level.setBlock(surfPos, mat, 2)
                        val abovePos = surfPos.above()
                        val above = level.getBlockState(abovePos)
                        if (!above.isAir && above.block !is net.minecraft.world.level.block.BaseEntityBlock) {
                            job.blockBackups.putIfAbsent(abovePos, above)
                            level.setBlock(abovePos, Blocks.AIR.defaultBlockState(), 2)
                            if (above.block is DoublePlantBlock) {
                                val topPos = abovePos.above()
                                val topSt = level.getBlockState(topPos)
                                if (topSt.block == above.block) {
                                    job.blockBackups.putIfAbsent(topPos, topSt)
                                    level.setBlock(topPos, Blocks.AIR.defaultBlockState(), 2)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveJigsawReplacement(
        level: ServerLevel,
        pos: BlockPos,
        startY: Int,
        padMaterial: BlockState
    ): BlockState {
        val be = level.getBlockEntity(pos) as? JigsawBlockEntity
        val rawFinal = be?.finalState?.trim().orEmpty()
        if (rawFinal.isNotEmpty() && rawFinal != "minecraft:empty" && rawFinal != "empty") {
            val blockIdStr = rawFinal.substringBefore('[').trim()
            val rl = ResourceLocation.tryParse(blockIdStr)
            if (rl != null) {
                val b = BuiltInRegistries.BLOCK.getOptional(rl).orElse(null)
                if (b != null && b != Blocks.JIGSAW && b != Blocks.STRUCTURE_BLOCK && b != Blocks.STRUCTURE_VOID && b != Blocks.BARRIER) {
                    return b.defaultBlockState()
                }
            }
        }
        return if (pos.y < startY) padMaterial else Blocks.AIR.defaultBlockState()
    }

    private fun buildRuinSearchTokens(biomePath: String, mode: SkyVanillaRuinMode): List<String> {
        return when (mode) {
            SkyVanillaRuinMode.RUINED_PORTAL -> when {
                biomePath.contains("nether") || biomePath.contains("crimson") || biomePath.contains("warped") ||
                    biomePath.contains("basalt") || biomePath.contains("soul_sand") -> listOf("ruined_portal/")
                else -> listOf("ruined_portal/")
            }
            SkyVanillaRuinMode.VILLAGE_HOUSE -> when {
                biomePath.contains("desert") -> listOf("village/desert/houses/")
                biomePath.contains("snow") || biomePath.contains("frozen") || biomePath.contains("ice") -> listOf("village/snowy/houses/")
                biomePath.contains("taiga") || biomePath.contains("grove") -> listOf("village/taiga/houses/")
                biomePath.contains("savanna") -> listOf("village/savanna/houses/")
                else -> listOf("village/plains/houses/")
            }
            SkyVanillaRuinMode.TEMPLE_OUTPOST -> when {
                biomePath.contains("desert") -> listOf("desert_pyramid", "pillager_outpost/")
                biomePath.contains("jungle") -> listOf("jungle_pyramid", "pillager_outpost/")
                biomePath.contains("snow") || biomePath.contains("ice") || biomePath.contains("frozen") -> listOf("igloo/top", "pillager_outpost/")
                biomePath.contains("swamp") || biomePath.contains("mangrove") -> listOf("swamp_hut", "pillager_outpost/")
                biomePath.contains("ocean") -> listOf("ocean_ruin/", "shipwreck/")
                biomePath.contains("badlands") -> listOf("mineshaft", "pillager_outpost/")
                else -> listOf("pillager_outpost/watchtower", "pillager_outpost/feature_")
            }
            SkyVanillaRuinMode.TRAIL_RUINS -> listOf("trail_ruins/tower/")
            SkyVanillaRuinMode.AUTO_MATCH -> when {
                biomePath.contains("desert") -> listOf("village/desert/houses/", "desert_pyramid", "ruined_portal/")
                biomePath.contains("badlands") -> listOf("ruined_portal/", "pillager_outpost/feature_")
                biomePath.contains("snow") || biomePath.contains("frozen") || biomePath.contains("ice") || biomePath.contains("peaks") ->
                    listOf("igloo/top", "village/snowy/houses/", "pillager_outpost/feature_")
                biomePath.contains("stony") || biomePath.contains("windswept") ->
                    listOf("pillager_outpost/feature_", "trail_ruins/tower/", "ruined_portal/")
                biomePath.contains("jungle") || biomePath.contains("bamboo") -> listOf("jungle_pyramid", "trail_ruins/tower/", "ruined_portal/")
                biomePath.contains("swamp") || biomePath.contains("mangrove") -> listOf("swamp_hut", "ruined_portal/")
                biomePath.contains("taiga") || biomePath.contains("grove") -> listOf("village/taiga/houses/", "pillager_outpost/feature_")
                biomePath.contains("savanna") -> listOf("village/savanna/houses/", "ruined_portal/")
                biomePath.contains("ocean") || biomePath.contains("beach") -> listOf("ocean_ruin/", "shipwreck/", "ruined_portal/")
                biomePath.contains("lush") || biomePath.contains("dripstone") -> listOf("trail_ruins/tower/", "ancient_city/structures/", "ruined_portal/")
                biomePath.contains("mushroom") -> listOf("trail_ruins/tower/", "ruined_portal/")
                biomePath.contains("soul_sand") -> listOf("nether_fossils/", "bastion/", "ruined_portal/")
                biomePath.contains("crimson") || biomePath.contains("warped") || biomePath.contains("nether") || biomePath.contains("basalt") ->
                    listOf("bastion/", "nether_fossils/", "ruined_portal/")
                biomePath.contains("end") && !biomePath.contains("meadow") -> listOf("end_city/ship", "end_city/tower", "end_city/bridge_end")
                biomePath.contains("deep_dark") -> listOf("ancient_city/structures/", "ruined_portal/")
                biomePath.contains("dark_forest") -> listOf("pillager_outpost/feature_", "ruined_portal/")
                biomePath.contains("cherry") || biomePath.contains("flower") || biomePath.contains("meadow") ->
                    listOf("village/plains/houses/", "pillager_outpost/feature_", "ruined_portal/")
                else -> listOf("village/plains/houses/", "pillager_outpost/feature_", "ruined_portal/")
            }
        }
    }

    private fun applyIslandBiomes(
        level: ServerLevel,
        plan: SkyIslandGenerator.IslandPlan,
        cfg: SkyIslandConfig
    ): Pair<Map<ChunkPos, List<QuartBackup>>, Int> {
        var minX = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var minZ = Int.MAX_VALUE
        var maxZ = Int.MIN_VALUE
        for (k in plan.columnEnvelopes.keys) {
            val wx = (k shr 32).toInt()
            val wz = k.toInt()
            minX = min(minX, wx)
            maxX = max(maxX, wx)
            minZ = min(minZ, wz)
            maxZ = max(maxZ, wz)
        }
        if (minX == Int.MAX_VALUE) return emptyMap<ChunkPos, List<QuartBackup>>() to 0

        val minCx = minX shr 4
        val maxCx = maxX shr 4
        val minCz = minZ shr 4
        val maxCz = maxZ shr 4

        val sampler = level.chunkSource.randomState().sampler()
        val modifiedChunks = ArrayList<ChunkAccess>()
        val chunkBackups = LinkedHashMap<ChunkPos, List<QuartBackup>>()

        val mPos = BlockPos.MutableBlockPos()
        val worldMinY = level.minBuildHeight
        val worldMaxY = level.maxBuildHeight - 1
        data class QuartColumnBounds(
            val chosen: Holder<Biome>,
            val minQuartMinY: Int,
            val maxQuartMaxY: Int,
            val requireFullBase: Boolean,
            val requireFullCeiling: Boolean,
            val isThinEdge: Boolean
        )

        for (cx in minCx..maxCx) {
            for (cz in minCz..maxCz) {
                val chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, true) ?: continue
                val backups = ArrayList<QuartBackup>(64)

                // Precompute strict Voronoi-safe vertical bounds once per 4x4 (qx, qz) column in this chunk
                val quartBounds = arrayOfNulls<QuartColumnBounds>(16)
                val baseQx = cx shl 2
                val baseQz = cz shl 2
                for (lqx in 0..3) {
                    for (lqz in 0..3) {
                        val qx = baseQx + lqx
                        val qz = baseQz + lqz
                        val qMinX = QuartPos.toBlock(qx)
                        val qMinZ = QuartPos.toBlock(qz)

                        var localMinBot = Int.MAX_VALUE
                        var localMaxTop = Int.MIN_VALUE
                        var secVotes = 0
                        var hits = 0

                        for (ox in 0..3) {
                            for (oz in 0..3) {
                                val env = plan.columnEnvelopes[SkyIslandGenerator.packXZ(qMinX + ox, qMinZ + oz)] ?: continue
                                hits++
                                localMinBot = min(localMinBot, env.minY)
                                localMaxTop = max(localMaxTop, env.maxY)
                                if (env.useSecondaryBiome) secVotes++
                            }
                        }
                        if (hits == 0) continue

                        // Scan ±2 Voronoi neighborhood for existing blocks (ground, lower islands, or upper islands!)
                        // Since applyIslandBiomes runs BEFORE placing this island's blocks, every non-air block belongs to the pre-existing world.
                        var highestExistingBelow = Int.MIN_VALUE
                        var lowestExistingAbove = Int.MAX_VALUE
                        val scanBotLo = max(worldMinY, localMinBot - 8)
                        val scanBotHi = min(worldMaxY, if (cfg.preserveExistingBlocks) min(localMaxTop, localMinBot + 4) else localMinBot - 1)
                        val scanTopLo = min(worldMaxY, localMaxTop + 1)
                        val scanTopHi = min(worldMaxY, localMaxTop + cfg.islandSkyBiomePadding + 6)

                        for (bx in (qMinX - 2)..(qMinX + 5)) {
                            for (bz in (qMinZ - 2)..(qMinZ + 5)) {
                                for (by in scanBotHi downTo scanBotLo) {
                                    if (by <= highestExistingBelow) break
                                    mPos.set(bx, by, bz)
                                    if (!level.getBlockState(mPos).isAir) {
                                        highestExistingBelow = by
                                        break
                                    }
                                }
                                if (scanTopLo <= scanTopHi) {
                                    for (by in scanTopLo..scanTopHi) {
                                        if (by >= lowestExistingAbove) break
                                        mPos.set(bx, by, bz)
                                        if (!level.getBlockState(mPos).isAir) {
                                            lowestExistingAbove = by
                                            break
                                        }
                                    }
                                }
                            }
                        }

                        val thickness = localMaxTop - localMinBot
                        val baseLoY = if (cfg.strictBiomeIsolation && thickness >= 4) localMinBot - 1 else localMinBot
                        val baseHiY = localMaxTop + cfg.islandSkyBiomePadding

                        val safeLoY = if (highestExistingBelow != Int.MIN_VALUE) {
                            max(baseLoY, highestExistingBelow + 4)
                        } else {
                            baseLoY
                        }
                        val safeHiY = if (lowestExistingAbove != Int.MAX_VALUE) {
                            min(baseHiY, lowestExistingAbove - 4)
                        } else {
                            baseHiY
                        }

                        if (safeLoY > safeHiY) continue
                        val chosen = if (plan.dualBlend && secVotes * 2 > hits) plan.secondaryBiome else plan.primaryBiome
                        quartBounds[(lqz shl 2) or lqx] = QuartColumnBounds(
                            chosen = chosen,
                            minQuartMinY = safeLoY,
                            maxQuartMaxY = safeHiY,
                            requireFullBase = (highestExistingBelow != Int.MIN_VALUE),
                            requireFullCeiling = (lowestExistingAbove != Int.MAX_VALUE),
                            isThinEdge = (thickness < 4)
                        )
                    }
                }

                val resolver = BiomeResolver { qx, qy, qz, _ ->
                    val existing = chunk.getNoiseBiome(qx, qy, qz)
                    val qb = quartBounds[((qz and 3) shl 2) or (qx and 3)] ?: return@BiomeResolver existing

                    val qMinY = QuartPos.toBlock(qy)
                    val qMaxY = qMinY + 3

                    // Never touch quarts whose Voronoi reach could cross into ground, lower islands, or upper islands!
                    val loOk = when {
                        qb.requireFullBase -> qMinY >= qb.minQuartMinY
                        qb.isThinEdge -> qMaxY >= qb.minQuartMinY
                        else -> (qMinY + 2) >= qb.minQuartMinY
                    }
                    val hiOk = if (qb.requireFullCeiling) qMaxY <= qb.maxQuartMaxY else qMinY <= qb.maxQuartMaxY
                    if (!loOk || !hiOk) {
                        return@BiomeResolver existing
                    }

                    if (existing != qb.chosen) {
                        backups.add(QuartBackup(qx, qy, qz, existing))
                    }
                    qb.chosen
                }

                chunk.fillBiomesFromNoise(resolver, sampler)
                if (backups.isNotEmpty()) {
                    // Direct vanilla LevelChunk biome palette save: persists permanently even if TerraPaver is uninstalled!
                    chunk.setUnsaved(true)
                    modifiedChunks.add(chunk)
                    chunkBackups[ChunkPos(cx, cz)] = backups
                }
            }
        }

        if (modifiedChunks.isNotEmpty()) {
            level.chunkSource.chunkMap.resendBiomesForChunks(modifiedChunks)
        }
        return chunkBackups to modifiedChunks.size
    }

    fun syncState(player: ServerPlayer) {
        val job = activeJobs[player.uuid]
        val pending = pendingPlans[player.uuid]
        val biomeId = job?.plan?.primaryBiome?.unwrapKey()?.map { it.location().toString() }?.orElse(job.cfg.targetBiome)
            ?: pending?.cfg?.targetBiome ?: ""
        sendStatus(
            player = player,
            active = job != null || pending != null,
            phase = if (job != null || pending != null) TerraPaverNet.S2CSkyIslandStatus.PHASE_BUILDING else TerraPaverNet.S2CSkyIslandStatus.PHASE_IDLE,
            progress = if (job != null) (job.cursor.toFloat() / max(1, job.plan.placements.size)) else 0f,
            placed = job?.blockBackups?.size ?: 0,
            total = job?.plan?.placements?.size ?: 0,
            biomeId = biomeId,
            isolatedChunks = job?.isolatedChunkCount ?: 0
        )
    }

    private fun sendStatus(
        player: ServerPlayer,
        active: Boolean,
        phase: Int,
        progress: Float,
        placed: Int,
        total: Int,
        biomeId: String,
        isolatedChunks: Int
    ) {
        val canUndo = undoStacks[player.uuid]?.isNotEmpty() == true
        TerraPaverNet.sendToPlayer(
            player,
            TerraPaverNet.S2CSkyIslandStatus(
                active = active,
                phase = phase,
                progress = progress,
                placedBlocks = placed,
                totalBlocks = total,
                biomeId = biomeId,
                isolatedChunks = isolatedChunks,
                canUndo = canUndo
            )
        )
    }

    fun onDisconnect(player: ServerPlayer) {
        pendingPlans.remove(player.uuid)?.future?.cancel(true)
        activeJobs.remove(player.uuid)
    }

    fun shutdown(@Suppress("UNUSED_PARAMETER") server: MinecraftServer) {
        for (p in pendingPlans.values) p.future.cancel(true)
        pendingPlans.clear()
        activeJobs.clear()
        undoStacks.clear()
        settlingSweeps.clear()
    }

    private fun pushUndo(uuid: UUID, entry: UndoEntry) {
        val stack = undoStacks.getOrPut(uuid) { ArrayDeque() }
        stack.addLast(entry)
        while (stack.size > 12) {
            stack.removeFirst()
        }
    }
}
