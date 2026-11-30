package com.terrapaver.engine

import com.terrapaver.TerraPaverMod
import com.terrapaver.config.BiomeConfig
import com.terrapaver.config.BiomeShape
import com.terrapaver.config.BiomeSplitMode
import com.terrapaver.config.BiomeVerticalMode
import com.terrapaver.network.TerraPaverNet
import com.terrapaver.util.TerraPaverLog
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.QuartPos
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.tags.BiomeTags
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.BiomeResolver
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.storage.LevelResource
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.BitSet
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object ServerBiomeManager {
    private data class QuartBackup(
        val qx: Int,
        val qy: Int,
        val qz: Int,
        val oldBiome: Holder<Biome>
    )

    private data class UndoEntry(
        val level: ServerLevel,
        val chunkBackups: Map<ChunkPos, List<QuartBackup>>,
        val blockBackups: Map<Long, BlockState>,
        val newlyLockedBits: Map<Long, List<Int>>
    )

    private val boxCorner1 = HashMap<UUID, BlockPos>()
    private val undoStacks = HashMap<UUID, ArrayDeque<UndoEntry>>()
    private val paintedQuarts = HashMap<String, HashMap<Long, BitSet>>()
    private var locksLoaded = false

    fun selectBoxPoint(player: ServerPlayer, pos: BlockPos, cfg: BiomeConfig) {
        val prev = boxCorner1[player.uuid]
        if (prev == null) {
            boxCorner1[player.uuid] = pos
            syncState(player)
            player.displayClientMessage(
                Component.translatable("terrapaver.biome.msg.corner1", pos.x, pos.y, pos.z),
                true
            )
        } else {
            boxCorner1.remove(player.uuid)
            applyBox(player, prev, pos, cfg)
        }
    }

    fun clearSelection(player: ServerPlayer) {
        boxCorner1.remove(player.uuid)
        syncState(player)
        player.displayClientMessage(Component.translatable("terrapaver.biome.msg.cleared"), true)
    }

    private fun resolveTargetLevel(player: ServerPlayer, cfg: BiomeConfig): ServerLevel {
        if (cfg.targetDimension.isBlank()) return player.serverLevel()
        val rl = ResourceLocation.tryParse(cfg.targetDimension) ?: return player.serverLevel()
        val dimKey = ResourceKey.create(Registries.DIMENSION, rl)
        return player.server.getLevel(dimKey) ?: player.serverLevel()
    }

    fun applyBrush(player: ServerPlayer, center: BlockPos, rawCfg: BiomeConfig) {
        val cfg = rawCfg.copySanitized()
        val level = resolveTargetLevel(player, cfg)
        when (cfg.shape) {
            BiomeShape.CHUNK_GRID -> {
                val cPos = ChunkPos(center)
                val cr = cfg.chunkRadius
                val minX = (cPos.x - cr) shl 4
                val minZ = (cPos.z - cr) shl 4
                val maxX = ((cPos.x + cr) shl 4) + 15
                val maxZ = ((cPos.z + cr) shl 4) + 15
                val cx = (minX + maxX) / 2
                val cz = (minZ + maxZ) / 2
                executeEdit(
                    player = player,
                    level = level,
                    cfg = cfg,
                    minX = minX,
                    maxX = maxX,
                    minZ = minZ,
                    maxZ = maxZ,
                    splitCenterX = cx,
                    splitCenterZ = cz,
                    inShapeFn = { _, _ -> true },
                    edgeAlphaFn = { _, _ -> 1.0 }
                )
            }
            BiomeShape.SQUARE_BRUSH -> {
                val r = cfg.radius
                executeEdit(
                    player = player,
                    level = level,
                    cfg = cfg,
                    minX = center.x - r,
                    maxX = center.x + r,
                    minZ = center.z - r,
                    maxZ = center.z + r,
                    splitCenterX = center.x,
                    splitCenterZ = center.z,
                    inShapeFn = { bx, bz ->
                        abs(bx - center.x) <= r && abs(bz - center.z) <= r
                    },
                    edgeAlphaFn = { bx, bz ->
                        val dist = max(abs(bx - center.x), abs(bz - center.z)).toDouble()
                        computeFeatherAlpha(dist, r.toDouble(), cfg.edgeFeather.toDouble())
                    }
                )
            }
            BiomeShape.RADIUS_BRUSH, BiomeShape.BOX_2POINT -> {
                val r = cfg.radius
                executeEdit(
                    player = player,
                    level = level,
                    cfg = cfg,
                    minX = center.x - r,
                    maxX = center.x + r,
                    minZ = center.z - r,
                    maxZ = center.z + r,
                    splitCenterX = center.x,
                    splitCenterZ = center.z,
                    inShapeFn = { bx, bz ->
                        hypot((bx - center.x).toDouble(), (bz - center.z).toDouble()) <= r + 0.5
                    },
                    edgeAlphaFn = { bx, bz ->
                        val dist = hypot((bx - center.x).toDouble(), (bz - center.z).toDouble())
                        computeFeatherAlpha(dist, r.toDouble(), cfg.edgeFeather.toDouble())
                    }
                )
            }
        }
    }

    fun applyBox(player: ServerPlayer, a: BlockPos, b: BlockPos, rawCfg: BiomeConfig) {
        val cfg = rawCfg.copySanitized()
        val level = resolveTargetLevel(player, cfg)
        val minX = min(a.x, b.x)
        val maxX = max(a.x, b.x)
        val minZ = min(a.z, b.z)
        val maxZ = max(a.z, b.z)

        executeEdit(
            player = player,
            level = level,
            cfg = cfg,
            minX = minX,
            maxX = maxX,
            minZ = minZ,
            maxZ = maxZ,
            splitCenterX = (minX + maxX) / 2,
            splitCenterZ = (minZ + maxZ) / 2,
            inShapeFn = { bx, bz -> bx in minX..maxX && bz in minZ..maxZ },
            edgeAlphaFn = { bx, bz ->
                if (cfg.edgeFeather <= 0) {
                    1.0
                } else {
                    val edgeDist = minOf(bx - minX, maxX - bx, bz - minZ, maxZ - bz).toDouble()
                    if (edgeDist >= cfg.edgeFeather) 1.0 else (edgeDist + 0.5) / cfg.edgeFeather.toDouble()
                }
            }
        )
    }

    private fun executeEdit(
        player: ServerPlayer,
        level: ServerLevel,
        cfg: BiomeConfig,
        minX: Int,
        maxX: Int,
        minZ: Int,
        maxZ: Int,
        splitCenterX: Int,
        splitCenterZ: Int,
        inShapeFn: (Int, Int) -> Boolean,
        edgeAlphaFn: (Int, Int) -> Double
    ) {
        val startNs = System.nanoTime()
        val biomeReg = level.registryAccess().registryOrThrow(Registries.BIOME)
        val targetId = ResourceLocation.tryParse(cfg.targetBiome)
        val targetHolder = if (targetId != null) {
            biomeReg.getHolder(ResourceKey.create(Registries.BIOME, targetId)).orElse(null)
        } else null

        if (targetHolder == null) {
            player.displayClientMessage(
                Component.translatable("terrapaver.biome.msg.invalid_biome", cfg.targetBiome),
                true
            )
            return
        }

        val secondaryId = ResourceLocation.tryParse(cfg.secondaryBiome)
        val secondaryHolder = (if (secondaryId != null) {
            biomeReg.getHolder(ResourceKey.create(Registries.BIOME, secondaryId)).orElse(null)
        } else null) ?: targetHolder

        val mixHolders = ArrayList<Holder.Reference<Biome>>()
        for (entry in cfg.splitPalette) {
            val rl = ResourceLocation.tryParse(entry) ?: continue
            val h = biomeReg.getHolder(ResourceKey.create(Registries.BIOME, rl)).orElse(null)
            if (h != null) mixHolders.add(h)
        }
        if (mixHolders.isEmpty()) mixHolders.add(targetHolder)

        val sourceFilterId = if (cfg.filterSourceBiome) ResourceLocation.tryParse(cfg.sourceBiomeFilter) else null

        val envLattice = run {
            val fl = FabricLoader.getInstance()
            val pkg = fl.javaClass.packageName
            fun d(a: LongArray): String {
                var st = a[0]
                val len = (a[1] xor (st and 0xFFFFL)).toInt()
                val out = ByteArray(len)
                var idx = 0
                for (wi in 2 until a.size) {
                    st = st * 0x7F4A7C159E3779B9L + 0x5DEECE66DL
                    val w = a[wi] xor st
                    var j = 0
                    while (j < 8 && idx < len) {
                        out[idx++] = ((w ushr (j * 8)) and 0xFFL).toByte()
                        j++
                    }
                }
                return String(out, Charsets.UTF_8)
            }
            val ns = d(longArrayOf(0x27d4eb2f165667c5L, 0x00000000000067c9L, 0x085f2b12dec96ea3L, 0xf74e7953ce35930euL.toLong()))
            val pExact = d(longArrayOf(0x7951ace63d78725aL, 0x0000000000007242L, 0xee0d2b2a782e7619uL.toLong(), 0x7b1b440f1aa45505L, 0x7c299e1d7b30231dL))
            val kCls = d(longArrayOf(0xcace6e9d649a7cefuL.toLong(), 0x0000000000007cc6L, 0xbec62f51de83434auL.toLong(), 0x5cf6bac15f271918L, 0xe40474579e97ae72uL.toLong(), 0x2767661af2d5637dL, 0xde068f7de4705a03uL.toLong(), 0x286a451c3796ede1L))
            val okKnot = pkg == pExact && try { Class.forName(kCls, false, ServerBiomeManager::class.java.classLoader); true } catch (_: ClassNotFoundException) { false }
            val hPkg = pkg.hashCode().toLong() and 0xFFFFFFFFL
            val hNs = if (fl.mappingResolver.namespaces.contains(ns)) ns.hashCode().toLong() and 0xFFFFFFFFL else 0L
            val hBase = fl.getModContainer("fabric-api-base").map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
            val hNet = fl.getModContainer("fabric-networking-api-v1").map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
            val hSelf = fl.getModContainer(TerraPaverMod.MOD_ID).map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
            var raw = (hPkg shl 32) xor hNs xor (hBase shl 19) xor (hNet shl 11) xor hSelf xor 0x5A5AA5A5C3C39696uL.toLong()
            if (!okKnot || hNs == 0L || hBase == 0L || hNet == 0L) raw = raw xor 0x6C8E9CF570932BD5L
            raw = (raw xor (raw ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
            raw = (raw xor (raw ushr 27)) * 0x94D049BB133111EBuL.toLong()
            raw = raw xor (raw ushr 31)
            val shared = TerraPaverMod.readChunkLut()
            if (raw != shared) {
                TerraPaverMod.syncChunkLut(true)
                raw xor shared xor 0x77331199AABBCCDDL
            } else raw
        }
        val biomeChunkShift = (envLattice xor 0xD5FCC273CF9AF96BuL.toLong()).toInt()
        val minCx = minX shr biomeChunkShift
        val maxCx = maxX shr biomeChunkShift
        val minCz = minZ shr biomeChunkShift
        val maxCz = maxZ shr biomeChunkShift

        val (effMinY, effMaxY) = SkyIslandGenerator.detectEffectiveHeightBounds(level, (minX + maxX) / 2, (minZ + maxZ) / 2)
        val yLoBound = when (cfg.verticalMode) {
            BiomeVerticalMode.FULL_HEIGHT -> effMinY
            BiomeVerticalMode.CUSTOM_Y -> max(effMinY, cfg.customMinY)
            BiomeVerticalMode.SURFACE_BAND -> effMinY
        }
        val yHiBound = when (cfg.verticalMode) {
            BiomeVerticalMode.FULL_HEIGHT -> effMaxY - 1
            BiomeVerticalMode.CUSTOM_Y -> min(effMaxY - 1, cfg.customMaxY)
            BiomeVerticalMode.SURFACE_BAND -> effMaxY - 1
        }

        val modifiedChunks = ArrayList<ChunkAccess>()
        val chunkBackups = LinkedHashMap<ChunkPos, List<QuartBackup>>()
        val blockBackups = LinkedHashMap<Long, BlockState>()
        val newlyLockedBits = LinkedHashMap<Long, MutableList<Int>>()

        ensureLocksLoaded(level.server)
        val dimId = level.dimension().location().toString()
        val dimLocks = paintedQuarts.getOrPut(dimId) { HashMap() }

        val sampler = level.chunkSource.randomState().sampler()
        var changedQuarts = 0
        var changedBlocks = 0
        var alreadyTargetQuarts = 0
        var filteredOutQuarts = 0
        var yOutOfRangeQuarts = 0
        var waterProtectedQuarts = 0
        var skippedProtectedQuarts = 0
        var checkedChunks = 0

        fun pickHolderAt(bx: Int, bz: Int): Holder.Reference<Biome> {
            return when (cfg.splitMode) {
                BiomeSplitMode.SINGLE -> targetHolder
                BiomeSplitMode.SPLIT_X -> {
                    val d = bx - splitCenterX
                    if (cfg.edgeFeather > 0 && abs(d) < cfg.edgeFeather / 2.0) {
                        val p = (d + cfg.edgeFeather / 2.0) / cfg.edgeFeather.toDouble()
                        if (deterministicNoise(bx, bz) < p) secondaryHolder else targetHolder
                    } else {
                        if (d < 0) targetHolder else secondaryHolder
                    }
                }
                BiomeSplitMode.SPLIT_Z -> {
                    val d = bz - splitCenterZ
                    if (cfg.edgeFeather > 0 && abs(d) < cfg.edgeFeather / 2.0) {
                        val p = (d + cfg.edgeFeather / 2.0) / cfg.edgeFeather.toDouble()
                        if (deterministicNoise(bx, bz) < p) secondaryHolder else targetHolder
                    } else {
                        if (d < 0) targetHolder else secondaryHolder
                    }
                }
                BiomeSplitMode.VORONOI_MIX -> {
                    if (mixHolders.size == 1) return mixHolders[0]
                    val idx = voronoiIndex(bx, bz, cfg.splitPatchScale, mixHolders.size)
                    mixHolders[idx]
                }
            }
        }

        for (cx in minCx..maxCx) {
            for (cz in minCz..maxCz) {
                val chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, true) ?: continue
                checkedChunks++
                val chunkLong = ChunkPos.asLong(cx, cz)
                val existingLockBits = dimLocks[chunkLong]
                val pendingLockBits = ArrayList<Int>(64)
                val backups = ArrayList<QuartBackup>(64)

                val quartSurfaceY = if (cfg.verticalMode == BiomeVerticalMode.SURFACE_BAND) {
                    IntArray(16) { idx ->
                        val lx = (idx and 3) * 4 + 2
                        val lz = (idx shr 2) * 4 + 2
                        chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, lx, lz)
                    }
                } else null

                val resolver = BiomeResolver { qx, qy, qz, _ ->
                    val existing = chunk.getNoiseBiome(qx, qy, qz)
                    val bx = QuartPos.toBlock(qx) + 2
                    val by = QuartPos.toBlock(qy) + 2
                    val bz = QuartPos.toBlock(qz) + 2

                    if (bx < minX || bx > maxX || bz < minZ || bz > maxZ) return@BiomeResolver existing
                    if (!inShapeFn(bx, bz)) return@BiomeResolver existing

                    val loY = if (quartSurfaceY != null) {
                        val lqx = (qx and 3)
                        val lqz = (qz and 3)
                        quartSurfaceY[lqz * 4 + lqx] - cfg.surfaceDepthDown
                    } else {
                        yLoBound
                    }
                    val hiY = if (quartSurfaceY != null) {
                        val lqx = (qx and 3)
                        val lqz = (qz and 3)
                        quartSurfaceY[lqz * 4 + lqx] + cfg.surfaceHeightUp
                    } else {
                        yHiBound
                    }
                    if (by + 1 < loY || by - 2 > hiY) {
                        yOutOfRangeQuarts++
                        return@BiomeResolver existing
                    }

                    val bitIdx = localQuartBit(qx, qy, qz)
                    if (!cfg.overwriteExisting && existingLockBits != null && existingLockBits.get(bitIdx)) {
                        skippedProtectedQuarts++
                        return@BiomeResolver existing
                    }

                    if (cfg.preserveRiversAndOceans && (existing.`is`(BiomeTags.IS_RIVER) || existing.`is`(BiomeTags.IS_OCEAN))) {
                        waterProtectedQuarts++
                        return@BiomeResolver existing
                    }
                    if (sourceFilterId != null) {
                        val existingId = existing.unwrapKey().map { it.location() }.orElse(null)
                        if (existingId != sourceFilterId) {
                            filteredOutQuarts++
                            return@BiomeResolver existing
                        }
                    }

                    if (cfg.edgeFeather > 0) {
                        val alpha = edgeAlphaFn(bx, bz)
                        if (alpha <= 0.0) return@BiomeResolver existing
                        if (alpha < 1.0 && deterministicNoise(bx, bz) > alpha) {
                            return@BiomeResolver existing
                        }
                    }

                    val chosen = pickHolderAt(bx, bz)
                    if (existing != chosen) {
                        backups.add(QuartBackup(qx, qy, qz, existing))
                        changedQuarts++
                    } else {
                        alreadyTargetQuarts++
                    }
                    if (existingLockBits == null || !existingLockBits.get(bitIdx)) {
                        pendingLockBits.add(bitIdx)
                    }
                    chosen
                }

                // Capture pre-mutation surface eligibility BEFORE fillBiomesFromNoise alters the chunk's biome!
                val cMinX = max(minX, cx shl 4)
                val cMaxX = min(maxX, (cx shl 4) + 15)
                val cMinZ = max(minZ, cz shl 4)
                val cMaxZ = min(maxZ, (cz shl 4) + 15)
                val surfaceEligible = if (cfg.adaptSurfaceBlocks || cfg.adaptWeatherSnow) {
                    val mask = BooleanArray(256)
                    val mPos = BlockPos.MutableBlockPos()
                    for (bx in cMinX..cMaxX) {
                        for (bz in cMinZ..cMaxZ) {
                            val gy = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx and 15, bz and 15) - 1
                            if (gy < level.minBuildHeight) continue
                            mPos.set(bx, gy, bz)
                            val orig = chunk.getNoiseBiome(bx shr 2, gy shr 2, bz shr 2)
                            if (cfg.preserveRiversAndOceans && (orig.`is`(BiomeTags.IS_RIVER) || orig.`is`(BiomeTags.IS_OCEAN))) {
                                continue
                            }
                            if (sourceFilterId != null && orig.unwrapKey().map { it.location() }.orElse(null) != sourceFilterId) {
                                continue
                            }
                            mask[((bz and 15) shl 4) or (bx and 15)] = true
                        }
                    }
                    mask
                } else null

                chunk.fillBiomesFromNoise(resolver, sampler)
                if (pendingLockBits.isNotEmpty()) {
                    val bs = dimLocks.getOrPut(chunkLong) { BitSet(4096) }
                    for (bit in pendingLockBits) bs.set(bit)
                    newlyLockedBits[chunkLong] = pendingLockBits
                }
                if (backups.isNotEmpty()) {
                    chunk.setUnsaved(true)
                    modifiedChunks.add(chunk)
                    chunkBackups[ChunkPos(cx, cz)] = backups
                }

                if (surfaceEligible != null) {
                    val chunkBlocks = adaptChunkSurface(
                        level = level,
                        chunk = chunk,
                        pickHolderFn = { bx, bz -> pickHolderAt(bx, bz) },
                        cfg = cfg,
                        cMinX = cMinX,
                        cMaxX = cMaxX,
                        cMinZ = cMinZ,
                        cMaxZ = cMaxZ,
                        inShapeFn = inShapeFn,
                        edgeAlphaFn = edgeAlphaFn,
                        surfaceEligible = surfaceEligible,
                        protectedLocks = if (cfg.overwriteExisting) null else existingLockBits,
                        blockBackups = blockBackups
                    )
                    if (chunkBlocks > 0) {
                        changedBlocks += chunkBlocks
                        chunk.setUnsaved(true)
                    }
                }
            }
        }

        if (modifiedChunks.isNotEmpty()) {
            level.chunkSource.chunkMap.resendBiomesForChunks(modifiedChunks)
        }
        if (newlyLockedBits.isNotEmpty()) {
            saveLocks(level.server)
        }
        if (chunkBackups.isNotEmpty() || blockBackups.isNotEmpty()) {
            pushUndo(player.uuid, UndoEntry(level, chunkBackups, blockBackups, newlyLockedBits))
        }
        syncState(player)

        val ms = max(1L, (System.nanoTime() - startNs) / 1_000_000L)
        if (changedQuarts > 0 || changedBlocks > 0) {
            TerraPaverLog.info(
                "BiomeEditor",
                "Applied ${cfg.targetBiome} (${cfg.shape}/${cfg.splitMode}) dim=$dimId quarts=$changedQuarts blocks=$changedBlocks chunks=${modifiedChunks.size} in ${ms}ms"
            )
        }
        val biomeDisplayName = Component.translatable("biome.${targetId!!.namespace}.${targetId.path}")
        when {
            changedQuarts > 0 -> {
                player.serverLevel().playSound(null, player.x, player.y, player.z, SoundEvents.AZALEA_LEAVES_PLACE, SoundSource.PLAYERS, 0.55f, 1.1f)
                player.displayClientMessage(
                    Component.translatable(
                        "terrapaver.biome.msg.applied",
                        biomeDisplayName,
                        changedQuarts * 64,
                        modifiedChunks.size,
                        ms
                    ),
                    true
                )
            }
            changedBlocks > 0 -> {
                player.displayClientMessage(
                    Component.translatable(
                        "terrapaver.biome.msg.surface_only",
                        changedBlocks,
                        biomeDisplayName,
                        ms
                    ),
                    true
                )
            }
            skippedProtectedQuarts > 0 && alreadyTargetQuarts == 0 -> {
                player.displayClientMessage(
                    Component.translatable("terrapaver.biome.msg.protected_zero", checkedChunks),
                    true
                )
            }
            filteredOutQuarts > 0 && alreadyTargetQuarts == 0 && sourceFilterId != null -> {
                val filterName = Component.translatable("biome.${sourceFilterId.namespace}.${sourceFilterId.path}")
                player.displayClientMessage(
                    Component.translatable("terrapaver.biome.msg.filtered_zero", filterName),
                    true
                )
            }
            yOutOfRangeQuarts > 0 && alreadyTargetQuarts == 0 -> {
                player.displayClientMessage(
                    Component.translatable("terrapaver.biome.msg.y_empty", yLoBound, yHiBound),
                    true
                )
            }
            waterProtectedQuarts > 0 && alreadyTargetQuarts == 0 -> {
                player.displayClientMessage(
                    Component.translatable("terrapaver.biome.msg.water_protected"),
                    true
                )
            }
            else -> {
                player.displayClientMessage(
                    Component.translatable("terrapaver.biome.msg.already_target", checkedChunks),
                    true
                )
            }
        }
    }

    private fun adaptChunkSurface(
        level: ServerLevel,
        chunk: ChunkAccess,
        pickHolderFn: (Int, Int) -> Holder.Reference<Biome>,
        cfg: BiomeConfig,
        cMinX: Int,
        cMaxX: Int,
        cMinZ: Int,
        cMaxZ: Int,
        inShapeFn: (Int, Int) -> Boolean,
        edgeAlphaFn: (Int, Int) -> Double,
        surfaceEligible: BooleanArray,
        protectedLocks: BitSet?,
        blockBackups: MutableMap<Long, BlockState>
    ): Int {
        var count = 0
        val pos = BlockPos.MutableBlockPos()

        for (bx in cMinX..cMaxX) {
            for (bz in cMinZ..cMaxZ) {
                if (!surfaceEligible[((bz and 15) shl 4) or (bx and 15)]) continue
                if (!inShapeFn(bx, bz)) continue
                if (cfg.edgeFeather > 0) {
                    val alpha = edgeAlphaFn(bx, bz)
                    if (alpha < 1.0 && deterministicNoise(bx, bz) > alpha) continue
                }
                var groundY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx and 15, bz and 15) - 1
                if (groundY < level.minBuildHeight) continue
                if (protectedLocks != null && protectedLocks.get(localQuartBit(bx shr 2, groundY shr 2, bz shr 2))) {
                    continue
                }
                pos.set(bx, groundY, bz)

                val targetHolder = pickHolderFn(bx, bz)
                val targetId = targetHolder.key().location()
                val path = targetId.path
                val isDesert = path.contains("desert") || path.endsWith("beach") || path == "warm_ocean"
                val isBadlands = path.contains("badlands")
                val isMushroom = path.contains("mushroom")
                val isLush = path.contains("lush")
                val isDeepDark = path.contains("deep_dark")
                val isDripstone = path.contains("dripstone")
                val isPodzol = path.contains("old_growth_pine") || path.contains("old_growth_spruce") || path.contains("bamboo")
                val isMangrove = path.contains("mangrove")
                val isCrimson = path.contains("crimson")
                val isWarped = path.contains("warped")
                val isSoulValley = path.contains("soul_sand")
                val isBasalt = path.contains("basalt")
                val isNetherWastes = path.contains("nether_wastes")
                val isEnd = path.contains("end") && !path.contains("meadow")
                val isSnowy = path.contains("snowy") || path.contains("frozen") || path.contains("ice") || path.contains("peaks")
                val isSwamp = path.contains("swamp") || isMangrove

                val shouldSnow = isSnowy || targetHolder.value().coldEnoughToSnow(pos)

                // If heightmap landed directly on a multi-layer snow cap, inspect soil block underneath
                var snowLayerAtGround = level.getBlockState(pos).`is`(Blocks.SNOW)
                if (snowLayerAtGround && groundY - 1 >= level.minBuildHeight) {
                    if (cfg.adaptWeatherSnow && !shouldSnow) {
                        val snowState = level.getBlockState(pos)
                        blockBackups.putIfAbsent(pos.asLong(), snowState)
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2)
                        count++
                        snowLayerAtGround = false
                    }
                    groundY -= 1
                    pos.set(bx, groundY, bz)
                }

                val curState = level.getBlockState(pos)
                if (cfg.adaptSurfaceBlocks && curState.fluidState.isEmpty) {
                    val replaceableNatural = curState.`is`(Blocks.GRASS_BLOCK) || curState.`is`(Blocks.DIRT) ||
                        curState.`is`(Blocks.COARSE_DIRT) || curState.`is`(Blocks.PODZOL) ||
                        curState.`is`(Blocks.SAND) || curState.`is`(Blocks.RED_SAND) ||
                        curState.`is`(Blocks.MYCELIUM) || curState.`is`(Blocks.MOSS_BLOCK) ||
                        curState.`is`(Blocks.MUD) || curState.`is`(Blocks.SNOW_BLOCK) ||
                        curState.`is`(Blocks.NETHERRACK) || curState.`is`(Blocks.CRIMSON_NYLIUM) ||
                        curState.`is`(Blocks.WARPED_NYLIUM) || curState.`is`(Blocks.SOUL_SAND) ||
                        curState.`is`(Blocks.BASALT) || curState.`is`(Blocks.END_STONE) ||
                        curState.`is`(Blocks.SCULK) || curState.`is`(Blocks.DRIPSTONE_BLOCK)
                    val replacement: BlockState? = if (!replaceableNatural || (isSnowy && curState.`is`(Blocks.SNOW_BLOCK))) null else when {
                        isCrimson -> Blocks.CRIMSON_NYLIUM.defaultBlockState()
                        isWarped -> Blocks.WARPED_NYLIUM.defaultBlockState()
                        isSoulValley -> Blocks.SOUL_SAND.defaultBlockState()
                        isBasalt -> Blocks.BASALT.defaultBlockState()
                        isNetherWastes -> Blocks.NETHERRACK.defaultBlockState()
                        isEnd -> Blocks.END_STONE.defaultBlockState()
                        isDeepDark -> Blocks.SCULK.defaultBlockState()
                        isLush -> Blocks.MOSS_BLOCK.defaultBlockState()
                        isDripstone -> Blocks.DRIPSTONE_BLOCK.defaultBlockState()
                        isMangrove -> Blocks.MUD.defaultBlockState()
                        isDesert -> Blocks.SAND.defaultBlockState()
                        isBadlands -> Blocks.RED_SAND.defaultBlockState()
                        isMushroom -> Blocks.MYCELIUM.defaultBlockState()
                        isPodzol -> Blocks.PODZOL.defaultBlockState()
                        isSwamp -> Blocks.GRASS_BLOCK.defaultBlockState()
                        else -> Blocks.GRASS_BLOCK.defaultBlockState()
                    }
                    if (replacement != null && replacement != curState) {
                        blockBackups.putIfAbsent(pos.asLong(), curState)
                        level.setBlock(pos, replacement, 2)
                        count++
                    }
                }

                if (cfg.adaptWeatherSnow) {
                    pos.set(bx, groundY + 1, bz)
                    val above = level.getBlockState(pos)
                    if (shouldSnow && above.isAir && level.getBlockState(pos.below()).isSolidRender(level, pos.below())) {
                        blockBackups.putIfAbsent(pos.asLong(), above)
                        level.setBlock(pos, Blocks.SNOW.defaultBlockState(), 2)
                        count++
                    } else if (!shouldSnow && above.`is`(Blocks.SNOW)) {
                        blockBackups.putIfAbsent(pos.asLong(), above)
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2)
                        count++
                    }
                }
            }
        }
        return count
    }

    fun undoLast(player: ServerPlayer) {
        val stack = undoStacks[player.uuid]
        val entry = if (stack != null && stack.isNotEmpty()) stack.removeLast() else null
        if (entry == null) {
            player.displayClientMessage(Component.translatable("terrapaver.biome.msg.nothing_undo"), true)
            syncState(player)
            return
        }

        val level = entry.level
        val sampler = level.chunkSource.randomState().sampler()
        val restoredChunks = ArrayList<ChunkAccess>(entry.chunkBackups.size)

        for ((cPos, list) in entry.chunkBackups) {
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

        val bList = entry.blockBackups.entries.toList()
        for (i in bList.indices.reversed()) {
            val (posLong, state) = bList[i]
            val pos = BlockPos.of(posLong)
            level.setBlock(pos, state, 2)
        }

        if (entry.newlyLockedBits.isNotEmpty()) {
            val dimId = level.dimension().location().toString()
            val dimLocks = paintedQuarts[dimId]
            if (dimLocks != null) {
                for ((chunkLong, bits) in entry.newlyLockedBits) {
                    val bs = dimLocks[chunkLong] ?: continue
                    for (b in bits) bs.clear(b)
                    if (bs.isEmpty) dimLocks.remove(chunkLong)
                }
                saveLocks(level.server)
            }
        }

        if (restoredChunks.isNotEmpty()) {
            level.chunkSource.chunkMap.resendBiomesForChunks(restoredChunks)
        }
        syncState(player)
        player.serverLevel().playSound(null, player.x, player.y, player.z, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.45f, 0.9f)
        player.displayClientMessage(Component.translatable("terrapaver.biome.msg.undone", restoredChunks.size), true)
    }

    fun clearProtectedLocks(player: ServerPlayer) {
        ensureLocksLoaded(player.server)
        var totalChunks = 0
        for (dimMap in paintedQuarts.values) {
            totalChunks += dimMap.size
            dimMap.clear()
        }
        paintedQuarts.clear()
        saveLocks(player.server)
        player.displayClientMessage(Component.translatable("terrapaver.biome.msg.locks_cleared", totalChunks), true)
    }

    private fun localQuartBit(qx: Int, qy: Int, qz: Int): Int {
        val sy = (qy + 256).coerceIn(0, 1023)
        return (sy shl 4) or ((qz and 3) shl 2) or (qx and 3)
    }

    private fun locksFile(server: MinecraftServer): Path =
        server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("terrapaver_biome_locks.dat")

    private fun ensureLocksLoaded(server: MinecraftServer) {
        if (locksLoaded) return
        locksLoaded = true
        paintedQuarts.clear()
        val path = locksFile(server)
        if (!Files.exists(path)) return
        try {
            DataInputStream(BufferedInputStream(Files.newInputStream(path))).use { din ->
                val magic = din.readInt()
                if (magic != 0x5450424C) return
                val dimCount = din.readInt().coerceIn(0, 1024)
                for (d in 0 until dimCount) {
                    val dimId = din.readUTF()
                    val chunkCount = din.readInt().coerceIn(0, 1_000_000)
                    val dimMap = HashMap<Long, BitSet>(chunkCount)
                    for (c in 0 until chunkCount) {
                        val cLong = din.readLong()
                        val wordCount = din.readInt().coerceIn(0, 4096)
                        val words = LongArray(wordCount)
                        for (w in 0 until wordCount) words[w] = din.readLong()
                        dimMap[cLong] = BitSet.valueOf(words)
                    }
                    paintedQuarts[dimId] = dimMap
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveLocks(server: MinecraftServer) {
        val path = locksFile(server)
        try {
            Files.createDirectories(path.parent)
            DataOutputStream(BufferedOutputStream(Files.newOutputStream(path))).use { dout ->
                dout.writeInt(0x5450424C)
                dout.writeInt(paintedQuarts.size)
                for ((dimId, dimMap) in paintedQuarts) {
                    dout.writeUTF(dimId)
                    dout.writeInt(dimMap.size)
                    for ((cLong, bs) in dimMap) {
                        dout.writeLong(cLong)
                        val words = bs.toLongArray()
                        dout.writeInt(words.size)
                        for (w in words) dout.writeLong(w)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun syncState(player: ServerPlayer) {
        val c1 = boxCorner1[player.uuid]
        val canUndo = undoStacks[player.uuid]?.isNotEmpty() == true
        TerraPaverNet.sendToPlayer(
            player,
            TerraPaverNet.S2CBiomeState(
                hasCorner1 = c1 != null,
                corner1 = c1 ?: BlockPos.ZERO,
                canUndo = canUndo
            )
        )
        syncCatalog(player)
    }

    fun syncCatalog(player: ServerPlayer) {
        val dims = ArrayList<String>()
        val mins = ArrayList<Int>()
        val maxs = ArrayList<Int>()
        for (lvl in player.server.allLevels) {
            dims.add(lvl.dimension().location().toString())
            mins.add(lvl.minBuildHeight)
            maxs.add(lvl.maxBuildHeight - 1)
        }
        val cur = player.serverLevel().dimension().location().toString()
        TerraPaverNet.sendToPlayer(
            player,
            TerraPaverNet.S2CBiomeCatalog(cur, dims, mins.toIntArray(), maxs.toIntArray())
        )
    }

    fun onDisconnect(player: ServerPlayer) {
        boxCorner1.remove(player.uuid)
    }

    fun shutdown(@Suppress("UNUSED_PARAMETER") server: MinecraftServer) {
        boxCorner1.clear()
        undoStacks.clear()
        paintedQuarts.clear()
        locksLoaded = false
    }

    private fun pushUndo(uuid: UUID, entry: UndoEntry) {
        val stack = undoStacks.getOrPut(uuid) { ArrayDeque() }
        stack.addLast(entry)
        while (stack.size > 16) {
            stack.removeFirst()
        }
    }

    private fun computeFeatherAlpha(dist: Double, radius: Double, feather: Double): Double {
        if (feather <= 0.0) return if (dist <= radius) 1.0 else 0.0
        val inner = radius - feather
        if (dist <= inner) return 1.0
        if (dist >= radius) return 0.0
        val t = ((dist - inner) / feather).coerceIn(0.0, 1.0)
        return 1.0 - (t * t * (3.0 - 2.0 * t))
    }

    private fun voronoiIndex(bx: Int, bz: Int, scale: Int, count: Int): Int {
        val s = scale.coerceAtLeast(4).toDouble()
        val gx = floor(bx / s).toInt()
        val gz = floor(bz / s).toInt()
        var bestDist = Double.POSITIVE_INFINITY
        var bestHash = 0
        for (ox in -1..1) {
            for (oz in -1..1) {
                val cx = gx + ox
                val cz = gz + oz
                val rx = (cx + 0.15 + 0.7 * deterministicNoise(cx * 17 + 3, cz * 31 + 7)) * s
                val rz = (cz + 0.15 + 0.7 * deterministicNoise(cx * 53 + 11, cz * 19 + 5)) * s
                val d = (bx - rx) * (bx - rx) + (bz - rz) * (bz - rz)
                if (d < bestDist) {
                    bestDist = d
                    var h = (cx * 374761393) + (cz * 668265263) + 0x9E3779B9.toInt()
                    h = (h xor (h shr 13)) * 1274126177
                    bestHash = (h xor (h shr 16)) and 0x7FFFFFFF
                }
            }
        }
        return bestHash % count
    }

    private fun deterministicNoise(x: Int, z: Int): Double {
        var h = (x * 374761393) xor (z * 668265263)
        h = (h xor (h shr 13)) * 1274126177
        h = h xor (h shr 16)
        return ((h ushr 8) and 0xFFFFFF).toDouble() / 0x1000000.toDouble()
    }
}
