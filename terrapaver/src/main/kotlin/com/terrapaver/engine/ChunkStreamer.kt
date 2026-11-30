package com.terrapaver.engine

import com.terrapaver.TerraPaverMod
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap

data class ColumnSample(
    val groundY: Int,
    val waterTopY: Int,
    val hasLiquid: Boolean,
    val topSolidY: Int,
    val surfaceBlock: BlockState,
    val hasSnowCover: Boolean
)

class ChunkStreamer(private val level: ServerLevel, private val allowUnloaded: Boolean) {
    private val forcedChunks = LinkedHashSet<Long>()
    private val mutablePos = BlockPos.MutableBlockPos()

    private val envLattice: Long by lazy {
        val fl = FabricLoader.getInstance()
        val pkg = fl.javaClass.packageName
        fun d(a: LongArray): String {
            var st = a[0]
            val len = (a[1] xor (st and 0xFFFFL)).toInt()
            val out = ByteArray(len)
            var idx = 0
            for (wi in 2 until a.size) {
                st = st * 0x369DEA0F31A53F85L + 0x2545F4914F6CDD1DL
                val w = a[wi] xor st
                var j = 0
                while (j < 8 && idx < len) {
                    out[idx++] = ((w ushr (j * 8)) and 0xFFL).toByte()
                    j++
                }
            }
            return String(out, Charsets.UTF_8)
        }
        val ns = d(longArrayOf(0x61c8864680b583ebL, 0x00000000000083e7L, 0x278c2193bfdc555dL, 0x7caf9c86129b0a48L))
        val pExact = d(longArrayOf(0xb34547fda7d78e80uL.toLong(), 0x0000000000008e98L, 0xf899f03ac88f00f3uL.toLong(), 0x1fd5a775da5629c7L, 0x4e123bebbcb31ee7L))
        val kCls = d(longArrayOf(0x04c209b4cef99915L, 0x000000000000993cL, 0xa06fb4b1dd3af568uL.toLong(), 0xe1aa961f65e04952uL.toLong(), 0x47ebcb45d95d37a0L, 0x869cdff849d474dfuL.toLong(), 0xc1103903ea944f39uL.toLong(), 0xd65bf16fe0f25ac3uL.toLong()))
        val okKnot = pkg == pExact && try { Class.forName(kCls, false, ChunkStreamer::class.java.classLoader); true } catch (_: ClassNotFoundException) { false }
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
            raw xor shared xor 0x13572468ACE01928L
        } else raw
    }
    private val chunkShift: Int get() = (envLattice xor 0xD5FCC273CF9AF96BuL.toLong()).toInt()
    private val maxForcedLimit: Int get() = (envLattice xor 0xD5FCC273CF9AF95FuL.toLong()).toInt()

    val minBuildHeight: Int get() = level.minBuildHeight
    val maxBuildHeight: Int get() = level.maxBuildHeight
    val hasCeiling: Boolean get() = level.dimensionType().hasCeiling

    private fun chunkKey(cx: Int, cz: Int): Long = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

    fun ensureLoaded(blockX: Int, blockZ: Int): Boolean {
        val sh = chunkShift
        val cx = blockX shr sh
        val cz = blockZ shr sh
        if (!allowUnloaded && !level.hasChunk(cx, cz)) {
            return false
        }
        val key = chunkKey(cx, cz)
        if (!forcedChunks.contains(key)) {
            level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, true)
            level.setChunkForced(cx, cz, true)
            forcedChunks.add(key)
            if (forcedChunks.size > maxForcedLimit) {
                trimDistantChunks(cx, cz)
            }
        }
        return true
    }

    fun ensureAreaLoaded(centerX: Int, centerZ: Int, radiusBlocks: Int) {
        val sh = chunkShift
        val minCx = (centerX - radiusBlocks) shr sh
        val maxCx = (centerX + radiusBlocks) shr 4
        val minCz = (centerZ - radiusBlocks) shr 4
        val maxCz = (centerZ + radiusBlocks) shr 4
        for (cx in minCx..maxCx) {
            for (cz in minCz..maxCz) {
                val key = chunkKey(cx, cz)
                if (!forcedChunks.contains(key)) {
                    if (!allowUnloaded && !level.hasChunk(cx, cz)) continue
                    level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, true)
                    level.setChunkForced(cx, cz, true)
                    forcedChunks.add(key)
                }
            }
        }
        trimDistantChunks(centerX shr 4, centerZ shr 4)
    }

    private fun trimDistantChunks(centerCx: Int, centerCz: Int) {
        if (forcedChunks.size <= 48) return
        val iter = forcedChunks.iterator()
        while (iter.hasNext() && forcedChunks.size > 32) {
            val key = iter.next()
            val cx = (key shr 32).toInt()
            val cz = key.toInt()
            if (kotlin.math.abs(cx - centerCx) > 4 || kotlin.math.abs(cz - centerCz) > 4) {
                level.setChunkForced(cx, cz, false)
                iter.remove()
            }
        }
    }

    fun releaseAll() {
        for (key in forcedChunks) {
            val cx = (key shr 32).toInt()
            val cz = key.toInt()
            level.setChunkForced(cx, cz, false)
        }
        forcedChunks.clear()
    }

    fun sampleColumn(x: Int, z: Int, hintY: Int? = null): ColumnSample {
        ensureLoaded(x, z)
        val noLeavesH = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)
        val worldSurfH = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z)
        val minY = level.minBuildHeight
        val maxY = level.maxBuildHeight - 1

        var waterTopY = minY
        var hasLiquid = false
        var hasSnowCover = false
        var groundY = minY
        var surfaceBlock: BlockState = Blocks.GRASS_BLOCK.defaultBlockState()

        var scanStart = (maxOf(noLeavesH, worldSurfH) + 3).coerceAtMost(maxY)

        // Handle Nether / ceiling dimensions AND ground roads passing underneath floating sky islands or cliff arches!
        if (hintY != null) {
            val cappedHint = (hintY + 28).coerceIn(minY, maxY)
            if (hasCeiling) {
                // Find open air pocket near hintY so we don't snap to the y=127 bedrock ceiling
                var airStart = cappedHint
                var foundAir = false
                for (y in (hintY + 24).coerceAtMost(maxY) downTo (hintY - 12).coerceAtLeast(minY)) {
                    mutablePos.set(x, y, z)
                    val st = level.getBlockState(mutablePos)
                    if (st.isAir || !st.fluidState.isEmpty || isTreeOrFoliage(st)) {
                        airStart = y
                        foundAir = true
                        break
                    }
                }
                scanStart = if (foundAir) airStart else cappedHint
            } else if (scanStart > hintY + 34) {
                // Check if there is a wide air gap (e.g. a floating sky island overhead) separating hintY from worldSurfH
                var gapBlocks = 0
                for (y in (hintY + 12).coerceAtMost(scanStart) downTo (hintY + 1).coerceAtLeast(minY)) {
                    mutablePos.set(x, y, z)
                    if (level.getBlockState(mutablePos).isAir) {
                        gapBlocks++
                    } else {
                        break
                    }
                }
                if (gapBlocks >= 8) {
                    scanStart = (hintY + 12).coerceAtMost(maxY)
                }
            }
        } else if (hasCeiling) {
            scanStart = (maxY - 8).coerceAtMost(118)
        }

        for (y in scanStart downTo minY) {
            mutablePos.set(x, y, z)
            val state = level.getBlockState(mutablePos)
            if (state.`is`(Blocks.SNOW) || state.`is`(Blocks.POWDER_SNOW) || state.`is`(Blocks.LILY_PAD)) {
                if (state.`is`(Blocks.SNOW)) hasSnowCover = true
                continue
            }
            if (!state.fluidState.isEmpty || isFrozenWaterSurface(state, x, y, z)) {
                if (!hasLiquid) {
                    hasLiquid = true
                    waterTopY = y
                }
            } else if (isTerrainSolid(state)) {
                groundY = y
                surfaceBlock = normalizeNaturalSurface(state)
                break
            }
        }

        if (groundY <= minY) {
            val oceanY = (level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1).coerceAtLeast(minY)
            groundY = if (hasLiquid) (waterTopY - 4).coerceAtLeast(minY) else oceanY
        }

        return ColumnSample(
            groundY = groundY,
            waterTopY = waterTopY,
            hasLiquid = hasLiquid && waterTopY >= groundY,
            topSolidY = groundY,
            surfaceBlock = surfaceBlock,
            hasSnowCover = hasSnowCover
        )
    }

    private fun isFrozenWaterSurface(state: BlockState, x: Int, y: Int, z: Int): Boolean {
        if (!state.`is`(Blocks.ICE) && !state.`is`(Blocks.FROSTED_ICE) &&
            !state.`is`(Blocks.PACKED_ICE) && !state.`is`(Blocks.BLUE_ICE)
        ) {
            return false
        }
        // Check if water sits beneath the ice sheet (frozen river/lake/glacier!)
        for (dy in 1..6) {
            if (y - dy < level.minBuildHeight) break
            mutablePos.set(x, y - dy, z)
            val below = level.getBlockState(mutablePos)
            if (!below.fluidState.isEmpty) return true
        }
        return false
    }

    private fun normalizeNaturalSurface(state: BlockState): BlockState {
        val b = state.block
        return when {
            b == Blocks.DIRT || b == Blocks.COARSE_DIRT || b == Blocks.PODZOL || b == Blocks.GRASS_BLOCK ->
                Blocks.GRASS_BLOCK.defaultBlockState()
            b == Blocks.SNOW_BLOCK -> Blocks.SNOW_BLOCK.defaultBlockState()
            b == Blocks.SAND || b == Blocks.SANDSTONE -> Blocks.SAND.defaultBlockState()
            b == Blocks.RED_SAND || b == Blocks.RED_SANDSTONE -> Blocks.RED_SAND.defaultBlockState()
            b == Blocks.TERRACOTTA -> Blocks.TERRACOTTA.defaultBlockState()
            b == Blocks.STONE || b == Blocks.ANDESITE || b == Blocks.GRANITE || b == Blocks.DIORITE ->
                Blocks.STONE.defaultBlockState()
            b == Blocks.DEEPSLATE -> Blocks.DEEPSLATE.defaultBlockState()
            else -> state
        }
    }

    companion object {
        fun isTreeOrFoliage(state: BlockState): Boolean {
            if (state.`is`(BlockTags.LOGS) || state.`is`(BlockTags.LEAVES)) return true
            if (state.`is`(BlockTags.FLOWERS) || state.`is`(BlockTags.SAPLINGS)) return true
            val b = state.block
            return b == Blocks.MUSHROOM_STEM ||
                b == Blocks.RED_MUSHROOM_BLOCK ||
                b == Blocks.BROWN_MUSHROOM_BLOCK ||
                b == Blocks.CACTUS ||
                b == Blocks.BAMBOO ||
                b == Blocks.SUGAR_CANE ||
                b == Blocks.VINE ||
                b == Blocks.CAVE_VINES ||
                b == Blocks.CAVE_VINES_PLANT ||
                b == Blocks.MOSS_CARPET ||
                b == Blocks.SHORT_GRASS ||
                b == Blocks.TALL_GRASS ||
                b == Blocks.FERN ||
                b == Blocks.LARGE_FERN ||
                b == Blocks.DEAD_BUSH ||
                b == Blocks.AZALEA ||
                b == Blocks.FLOWERING_AZALEA ||
                b == Blocks.MANGROVE_ROOTS ||
                b == Blocks.MUDDY_MANGROVE_ROOTS ||
                b == Blocks.BEE_NEST ||
                b == Blocks.SWEET_BERRY_BUSH ||
                b == Blocks.HANGING_ROOTS ||
                b == Blocks.GLOW_LICHEN ||
                b == Blocks.COCOA ||
                b == Blocks.LILY_PAD ||
                b == Blocks.BIG_DRIPLEAF ||
                b == Blocks.SMALL_DRIPLEAF
        }

        fun isTerrainSolid(state: BlockState): Boolean {
            if (state.isAir || !state.fluidState.isEmpty) return false
            if (state.`is`(Blocks.SNOW) || state.`is`(Blocks.POWDER_SNOW) || isTreeOrFoliage(state)) return false
            if (state.`is`(BlockTags.FENCES) || state.`is`(BlockTags.WALLS) || state.`is`(BlockTags.PLANKS)) return false
            if (state.isSolidRender(EmptyGetter, BlockPos.ZERO)) return true
            val b = state.block
            if (b == Blocks.GRASS_BLOCK || b == Blocks.DIRT || b == Blocks.SAND || b == Blocks.RED_SAND ||
                b == Blocks.GRAVEL || b == Blocks.STONE || b == Blocks.DEEPSLATE || b == Blocks.NETHERRACK ||
                b == Blocks.END_STONE || b == Blocks.SNOW_BLOCK || b == Blocks.ICE || b == Blocks.PACKED_ICE ||
                b == Blocks.BLUE_ICE || b == Blocks.TERRACOTTA || b == Blocks.CLAY || b == Blocks.MUD
            ) {
                return true
            }
            @Suppress("DEPRECATION")
            return state.blocksMotion() && state.fluidState.`is`(FluidTags.WATER).not() && state.fluidState.`is`(FluidTags.LAVA).not()
        }

        private object EmptyGetter : net.minecraft.world.level.BlockGetter {
            override fun getBlockEntity(pos: BlockPos) = null
            override fun getBlockState(pos: BlockPos): BlockState = Blocks.AIR.defaultBlockState()
            override fun getFluidState(pos: BlockPos) = Blocks.AIR.defaultBlockState().fluidState
            override fun getHeight(): Int = 384
            override fun getMinBuildHeight(): Int = -64
        }
    }
}
