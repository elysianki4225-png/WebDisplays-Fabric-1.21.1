package com.terrapaver.engine

import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.network.TerraPaverNet
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.QuartPos
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.MobSpawnType
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.BiomeResolver
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

object ServerSkyIslandManager {
    private data class QuartBackup(
        val qx: Int,
        val qy: Int,
        val qz: Int,
        val oldBiome: Holder<Biome>
    )

    private data class UndoEntry(
        val level: ServerLevel,
        val blockBackups: LinkedHashMap<Long, BlockState>,
        val biomeBackups: Map<ChunkPos, List<QuartBackup>>,
        val spawnedEntityIds: List<UUID>
    )

    private class ActiveIslandJob(
        val playerUuid: UUID,
        val level: ServerLevel,
        val cfg: SkyIslandConfig,
        val plan: SkyIslandGenerator.IslandPlan,
        val biomeBackups: Map<ChunkPos, List<QuartBackup>>,
        val isolatedChunkCount: Int
    ) {
        var cursor = 0
        val blockBackups = LinkedHashMap<Long, BlockState>(plan.placements.size)
        val spawnedEntityIds = ArrayList<UUID>()
        var lastSyncTick = 0
    }

    private val activeJobs = HashMap<UUID, ActiveIslandJob>()
    private val undoStacks = HashMap<UUID, ArrayDeque<UndoEntry>>()
    private var tickCounter = 0

    fun startBuild(player: ServerPlayer, center: BlockPos, rawCfg: SkyIslandConfig) {
        if (activeJobs.containsKey(player.uuid)) {
            player.displayClientMessage(Component.translatable("terrapaver.island.msg.already_building"), true)
            return
        }

        val cfg = rawCfg.copySanitized()
        val level = player.serverLevel()
        val safeCenter = BlockPos(
            center.x,
            center.y.coerceIn(level.minBuildHeight + cfg.depth + 4, level.maxBuildHeight - cfg.topRelief - 18),
            center.z
        )

        val plan = SkyIslandGenerator.generatePlan(level, safeCenter, cfg)
        if (plan == null || plan.placements.isEmpty()) {
            player.displayClientMessage(Component.translatable("terrapaver.island.msg.failed"), true)
            return
        }

        // Apply true biome (with strict 3D vertical isolation!) immediately so foliage/grass/water colors appear cleanly
        val (biomeBackups, isolatedChunks) = applyIslandBiomes(level, plan, cfg)

        val job = ActiveIslandJob(
            playerUuid = player.uuid,
            level = level,
            cfg = cfg,
            plan = plan,
            biomeBackups = biomeBackups,
            isolatedChunkCount = isolatedChunks
        )
        activeJobs[player.uuid] = job

        level.playSound(null, player.x, player.y, player.z, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.55f, 1.05f)
        val biomeLoc = plan.primaryBiome.unwrapKey().map { it.location() }.orElse(null)
        val biomeName = if (biomeLoc != null) {
            Component.translatable("biome.${biomeLoc.namespace}.${biomeLoc.path}")
        } else {
            Component.literal(cfg.targetBiome)
        }
        player.displayClientMessage(
            Component.translatable("terrapaver.island.msg.started", biomeName, plan.placements.size),
            true
        )
        sendStatus(player, active = true, phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_BUILDING, progress = 0f, placed = 0, total = plan.placements.size, biomeId = biomeLoc?.toString() ?: cfg.targetBiome, isolatedChunks = isolatedChunks)
    }

    fun cancelBuild(player: ServerPlayer) {
        val job = activeJobs.remove(player.uuid)
        if (job == null) {
            player.displayClientMessage(Component.translatable("terrapaver.island.msg.none_active"), true)
            return
        }
        if (job.blockBackups.isNotEmpty() || job.biomeBackups.isNotEmpty()) {
            pushUndo(player.uuid, UndoEntry(job.level, job.blockBackups, job.biomeBackups, job.spawnedEntityIds))
        }
        val biomeId = job.plan.primaryBiome.unwrapKey().map { it.location().toString() }.orElse(job.cfg.targetBiome)
        sendStatus(player, active = false, phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_IDLE, progress = 0f, placed = job.cursor, total = job.plan.placements.size, biomeId = biomeId, isolatedChunks = job.isolatedChunkCount)
        player.displayClientMessage(Component.translatable("terrapaver.island.msg.cancelled"), true)
    }

    fun undoLast(player: ServerPlayer) {
        if (activeJobs.containsKey(player.uuid)) {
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
        // Remove spawned wildlife
        for (eid in entry.spawnedEntityIds) {
            level.getEntity(eid)?.discard()
        }

        // Restore blocks in reverse order so fluids/foliage clear cleanly before support blocks
        val entries = entry.blockBackups.entries.toList()
        for (i in entries.indices.reversed()) {
            val (posLong, oldState) = entries[i]
            val pos = BlockPos.of(posLong)
            level.setBlock(pos, oldState, 2)
        }

        // Restore 3D biome quarts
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
    }

    fun tick(server: MinecraftServer) {
        tickCounter++
        if (activeJobs.isEmpty()) return

        val donePlayers = ArrayList<UUID>()
        for ((uuid, job) in activeJobs) {
            val placements = job.plan.placements
            val total = placements.size
            val budget = job.cfg.buildSpeed
            var placedThisTick = 0

            while (job.cursor < total && placedThisTick < budget) {
                val item = placements[job.cursor++]
                val pos = item.pos
                val cur = job.level.getBlockState(pos)
                if (job.cfg.preserveExistingBlocks && !cur.isAir && !cur.canBeReplaced()) {
                    // Don't overwrite existing player builds unless we placed the block ourselves in Stage 0/1
                    if (!job.blockBackups.containsKey(pos.asLong())) {
                        continue
                    }
                }
                job.blockBackups.putIfAbsent(pos.asLong(), cur)
                job.level.setBlock(pos, item.state, 2)
                placedThisTick++
            }

            val player = server.playerList.getPlayer(uuid)
            val biomeId = job.plan.primaryBiome.unwrapKey().map { it.location().toString() }.orElse(job.cfg.targetBiome)

            if (job.cursor >= total) {
                // Spawn biome wildlife on finished island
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

                pushUndo(uuid, UndoEntry(job.level, job.blockBackups, job.biomeBackups, job.spawnedEntityIds))
                donePlayers.add(uuid)

                if (player != null) {
                    job.level.playSound(null, player.x, player.y, player.z, SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 0.45f, 1.3f)
                    sendStatus(
                        player,
                        active = false,
                        phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_DONE,
                        progress = 1f,
                        placed = job.blockBackups.size,
                        total = total,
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
            } else if (player != null && tickCounter - job.lastSyncTick >= 3) {
                job.lastSyncTick = tickCounter
                sendStatus(
                    player,
                    active = true,
                    phase = TerraPaverNet.S2CSkyIslandStatus.PHASE_BUILDING,
                    progress = (job.cursor.toFloat() / total.toFloat()).coerceIn(0f, 1f),
                    placed = job.cursor,
                    total = total,
                    biomeId = biomeId,
                    isolatedChunks = job.isolatedChunkCount
                )
            }
        }

        for (u in donePlayers) {
            activeJobs.remove(u)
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

        for (cx in minCx..maxCx) {
            for (cz in minCz..maxCz) {
                val chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, true) ?: continue
                val backups = ArrayList<QuartBackup>(64)

                val resolver = BiomeResolver { qx, qy, qz, _ ->
                    val existing = chunk.getNoiseBiome(qx, qy, qz)
                    val qMinX = QuartPos.toBlock(qx)
                    val qMinY = QuartPos.toBlock(qy)
                    val qMinZ = QuartPos.toBlock(qz)

                    // Check the 4x4 block column footprint of this quart cell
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

                    if (hits == 0) return@BiomeResolver existing

                    // CRITICAL VERTICAL ISOLATION:
                    // In strict mode, ONLY quarts whose bottom boundary (qMinY = 4*qy) is AT OR ABOVE
                    // the island's rock underside get the island biome, ensuring ZERO pollution below!
                    val allowedLoY = if (cfg.strictBiomeIsolation) {
                        localMinBot
                    } else {
                        plan.minY
                    }
                    val allowedHiY = if (cfg.strictBiomeIsolation) {
                        localMaxTop + cfg.islandSkyBiomePadding
                    } else {
                        plan.maxY + cfg.islandSkyBiomePadding
                    }

                    if (qMinY < allowedLoY || qMinY > allowedHiY) {
                        return@BiomeResolver existing
                    }

                    val chosen = if (plan.dualBlend && secVotes * 2 > hits) plan.secondaryBiome else plan.primaryBiome
                    if (existing != chosen) {
                        backups.add(QuartBackup(qx, qy, qz, existing))
                    }
                    chosen
                }

                chunk.fillBiomesFromNoise(resolver, sampler)
                if (backups.isNotEmpty()) {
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
        val biomeId = job?.plan?.primaryBiome?.unwrapKey()?.map { it.location().toString() }?.orElse(job.cfg.targetBiome) ?: ""
        sendStatus(
            player = player,
            active = job != null,
            phase = if (job != null) TerraPaverNet.S2CSkyIslandStatus.PHASE_BUILDING else TerraPaverNet.S2CSkyIslandStatus.PHASE_IDLE,
            progress = if (job != null) (job.cursor.toFloat() / max(1, job.plan.placements.size)) else 0f,
            placed = job?.cursor ?: 0,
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
        activeJobs.remove(player.uuid)
    }

    fun shutdown(@Suppress("UNUSED_PARAMETER") server: MinecraftServer) {
        activeJobs.clear()
        undoStacks.clear()
    }

    private fun pushUndo(uuid: UUID, entry: UndoEntry) {
        val stack = undoStacks.getOrPut(uuid) { ArrayDeque() }
        stack.addLast(entry)
        while (stack.size > 12) {
            stack.removeFirst()
        }
    }
}
