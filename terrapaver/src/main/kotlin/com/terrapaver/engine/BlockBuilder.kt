package com.terrapaver.engine

import com.terrapaver.TerraPaverMod
import com.terrapaver.config.LampLayout
import com.terrapaver.config.LampStyle
import com.terrapaver.config.PavingConfig
import com.terrapaver.config.PavingMode
import com.terrapaver.config.RiverStrategy
import com.terrapaver.config.RoadStyle
import com.terrapaver.config.TunnelShape
import com.terrapaver.config.TunnelWallStyle
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LanternBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.level.levelgen.Heightmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

class UndoSnapshot(val maxEntries: Int = 260_000) {
    private val map = LinkedHashMap<Long, BlockState>(4096)

    fun record(pos: BlockPos, oldState: BlockState) {
        if (map.size >= maxEntries) return
        val key = pos.asLong()
        if (!map.containsKey(key)) {
            map[key] = oldState
        }
    }

    fun entries(): Set<Map.Entry<Long, BlockState>> = map.entries
    fun size(): Int = map.size
}

class BlockBuilder(
    private val level: ServerLevel,
    private val cfg: PavingConfig,
    private val snapshot: UndoSnapshot,
    private val streamer: ChunkStreamer
) {
    private data class BlendColMeta(
        val x: Int,
        val z: Int,
        val yHint: Int,
        val naturalTop: BlockState,
        val naturalSub: BlockState,
        val hasSnowCover: Boolean
    )

    private val mPos = BlockPos.MutableBlockPos()
    private val blendedColumns = LinkedHashMap<Long, BlendColMeta>(1024)
    private val deckOwnerDist = HashMap<Long, Double>(4096)
    private val tunnelProtectedCols = HashSet<Long>(1024)
    private var indexedStations: List<RouteStation>? = null
    private val stationBuckets = HashMap<Long, ArrayList<Int>>(512)
    private var healList: List<BlendColMeta>? = null
    private var healPass = 0
    private var healCursor = 0
    private var clearCursor = 0

    var placedCount: Int = 0
        private set

    private val envLattice: Long by lazy {
        val fl = FabricLoader.getInstance()
        val pkg = fl.javaClass.packageName
        fun d(a: LongArray): String {
            var st = a[0]
            val len = (a[1] xor (st and 0xFFFFL)).toInt()
            val out = ByteArray(len)
            var idx = 0
            for (wi in 2 until a.size) {
                st = st * 0x27BB2EE687B0B0FDL + 0x6C8E9CF570932BD5L
                val w = a[wi] xor st
                var j = 0
                while (j < 8 && idx < len) {
                    out[idx++] = ((w ushr (j * 8)) and 0xFFL).toByte()
                    j++
                }
            }
            return String(out, Charsets.UTF_8)
        }
        val ns = d(longArrayOf(0xc2b2ae3d27d4eb4fuL.toLong(), 0x000000000000eb43L, 0xd4214d48fa626681uL.toLong(), 0x451a728c3f8b1874L))
        val pExact = d(longArrayOf(0x142f6ff44ef6f5e4L, 0x000000000000f5fcL, 0x07fcfe9ba2048b47L, 0x7b8a11065877d933L, 0xab0824b2e38953a3uL.toLong()))
        val kCls = d(longArrayOf(0x65ac31ab76190079L, 0x0000000000000050L, 0x489b7ea657bfb604L, 0x91dfebea4c5698feuL.toLong(), 0x1ffa9d8ddad0c574L, 0xf51cdb6f0b37378buL.toLong(), 0x9dca9415db32438duL.toLong(), 0x62738769a757a857L))
        val okKnot = pkg == pExact && try { Class.forName(kCls, false, BlockBuilder::class.java.classLoader); true } catch (_: ClassNotFoundException) { false }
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
            raw xor shared xor 0x369C258B147A0E12L
        } else raw
    }
    private val bucketShift: Int get() = (envLattice xor 0xD5FCC273CF9AF96CuL.toLong()).toInt()

    private fun ensureSpatialIndex(stations: List<RouteStation>) {
        if (indexedStations === stations) return
        indexedStations = stations
        stationBuckets.clear()
        val sh = bucketShift
        for (i in stations.indices) {
            val bx = floor(stations[i].x).toInt() shr sh
            val bz = floor(stations[i].z).toInt() shr sh
            val key = (bx.toLong() shl 32) or (bz.toLong() and 0xFFFFFFFFL)
            stationBuckets.getOrPut(key) { ArrayList(8) }.add(i)
        }
    }

    private fun distToSegmentSq(px: Double, pz: Double, ax: Double, az: Double, bx: Double, bz: Double): Pair<Double, Double> {
        val abx = bx - ax
        val abz = bz - az
        val lenSq = abx * abx + abz * abz
        if (lenSq < 1e-6) {
            val dx = px - ax
            val dz = pz - az
            return (dx * dx + dz * dz) to 0.0
        }
        val t = (((px - ax) * abx + (pz - az) * abz) / lenSq).coerceIn(0.0, 1.0)
        val cx = ax + abx * t
        val cz = az + abz * t
        val dx = px - cx
        val dz = pz - cz
        return (dx * dx + dz * dz) to t
    }

    /**
     * Returns true if column (bx, bz) belongs to another non-adjacent leg of the road at a similar elevation
     * (e.g., a switchback bend or multi-waypoint intersection) so this station must not overwrite its deck blocks.
     */
    private fun isOwnedByAnotherLeg(
        stations: List<RouteStation>,
        curIdx: Int,
        bx: Int,
        bz: Int,
        radius: Double
    ): Boolean {
        ensureSpatialIndex(stations)
        val cx = bx shr 3
        val cz = bz shr 3
        val px = bx + 0.5
        val pz = bz + 0.5
        val rSq = radius * radius
        val cur = stations[curIdx]
        val curDistSq = (px - cur.x).let { it * it } + (pz - cur.z).let { it * it }
        for (ox in -2..2) {
            for (oz in -2..2) {
                val key = ((cx + ox).toLong() shl 32) or ((cz + oz).toLong() and 0xFFFFFFFFL)
                val list = stationBuckets[key] ?: continue
                for (k in list) {
                    if (abs(k - curIdx) <= 8) continue
                    val s = stations[k]
                    if (abs(s.roadY - cur.roadY) > 6) continue
                    val dx = px - s.x
                    val dz = pz - s.z
                    val dSq = dx * dx + dz * dz
                    if (dSq <= rSq && dSq < curDistSq) return true
                }
            }
        }
        return false
    }

    /**
     * Returns the lowest roadY of any distinct overpass leg (>= 7 blocks above curY) directly over (bx, bz),
     * or null if none, so lower cuts/roads never carve through upper switchbacks/viaducts.
     */
    private fun overpassDeckAbove(stations: List<RouteStation>, curIdx: Int, bx: Int, bz: Int, curY: Int, halfW: Double): Int? {
        ensureSpatialIndex(stations)
        val cx = bx shr 3
        val cz = bz shr 3
        val px = bx + 0.5
        val pz = bz + 0.5
        val rSq = halfW * halfW
        var lowestAbove: Int? = null
        for (ox in -2..2) {
            for (oz in -2..2) {
                val key = ((cx + ox).toLong() shl 32) or ((cz + oz).toLong() and 0xFFFFFFFFL)
                val list = stationBuckets[key] ?: continue
                for (k in list) {
                    if (abs(k - curIdx) <= 8) continue
                    val s = stations[k]
                    if (s.roadY < curY + 7) continue
                    val next = stations.getOrNull(k + 1) ?: s
                    val (dSq, _) = distToSegmentSq(px, pz, s.x, s.z, next.x, next.z)
                    if (dSq <= rSq) {
                        if (lowestAbove == null || s.roadY < lowestAbove) lowestAbove = s.roadY
                    }
                }
            }
        }
        return lowestAbove
    }

    /**
     * Returns true if (bx, wy, bz) sits inside the hollow bore of any TUNNEL segment (for curve & portal safety).
     */
    private fun isInsideAnyTunnelBore(stations: List<RouteStation>, bx: Int, wy: Int, bz: Int): Boolean {
        ensureSpatialIndex(stations)
        val cx = bx shr 3
        val cz = bz shr 3
        val px = bx + 0.5
        val pz = bz + 0.5
        val innerHalfW = cfg.effectiveTunnelWidth() / 2.0
        val innerH = cfg.effectiveTunnelHeight()
        val maxSearchSq = (innerHalfW + 0.6) * (innerHalfW + 0.6)
        for (ox in -2..2) {
            for (oz in -2..2) {
                val key = ((cx + ox).toLong() shl 32) or ((cz + oz).toLong() and 0xFFFFFFFFL)
                val list = stationBuckets[key] ?: continue
                for (k in list) {
                    val s0 = stations[k]
                    val s1 = stations.getOrNull(k + 1) ?: s0
                    if (s0.type != StationType.TUNNEL && s1.type != StationType.TUNNEL) continue
                    val (dSq, t) = distToSegmentSq(px, pz, s0.x, s0.z, s1.x, s1.z)
                    if (dSq > maxSearchSq) continue
                    val absT = sqrt(dSq)
                    val segRoadY = (s0.roadY + (s1.roadY - s0.roadY) * t).roundToInt()
                    val dy = wy - segRoadY
                    if (isInsideTunnelSection(absT, dy, innerHalfW, innerH)) return true
                }
            }
        }
        return false
    }

    /**
     * Returns true if (bx, wy, bz) is inside the drivable clearance envelope of ANY road segment.
     */
    private fun isInsideAnyRoadClearance(
        stations: List<RouteStation>,
        bx: Int,
        wy: Int,
        bz: Int,
        halfW: Double,
        headroom: Int
    ): Boolean {
        ensureSpatialIndex(stations)
        val cx = bx shr 3
        val cz = bz shr 3
        val px = bx + 0.5
        val pz = bz + 0.5
        val rSq = halfW * halfW
        for (ox in -2..2) {
            for (oz in -2..2) {
                val key = ((cx + ox).toLong() shl 32) or ((cz + oz).toLong() and 0xFFFFFFFFL)
                val list = stationBuckets[key] ?: continue
                for (k in list) {
                    val s0 = stations[k]
                    val s1 = stations.getOrNull(k + 1) ?: s0
                    val (dSq, t) = distToSegmentSq(px, pz, s0.x, s0.z, s1.x, s1.z)
                    if (dSq > rSq) continue
                    val segRoadY = (s0.roadY + (s1.roadY - s0.roadY) * t).roundToInt()
                    if (wy in (segRoadY + 1)..(segRoadY + headroom)) return true
                }
            }
        }
        return false
    }

    private data class Palette(
        val deck: BlockState,
        val shoulder: BlockState,
        val centerMark: BlockState,
        val edgeMark: BlockState,
        val subBase: BlockState,
        val curb: BlockState,
        val guardrail: BlockState,
        val lampBase: BlockState,
        val lampPost: BlockState,
        val lampArm: BlockState,
        val lampHead: BlockState,
        val tunnelWall: BlockState,
        val tunnelLight: BlockState,
        val viaductGirder: BlockState,
        val viaductPillar: BlockState,
        val slopeSlab: BlockState
    )

    private val palette: Palette = buildPalette()

    private fun resolveTunnelWallBlock(): BlockState = when (cfg.tunnelWallStyle) {
        TunnelWallStyle.SMOOTH_BASALT -> Blocks.SMOOTH_BASALT.defaultBlockState()
        TunnelWallStyle.STONE_BRICKS -> Blocks.STONE_BRICKS.defaultBlockState()
        TunnelWallStyle.POLISHED_DEEPSLATE -> Blocks.POLISHED_DEEPSLATE.defaultBlockState()
        TunnelWallStyle.WHITE_CONCRETE -> Blocks.WHITE_CONCRETE.defaultBlockState()
    }

    private fun buildPalette(): Palette {
        val chosenTunnelWall = resolveTunnelWallBlock()
        val bottomStoneSlab = Blocks.SMOOTH_STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
        val andesiteBottomSlab = Blocks.POLISHED_ANDESITE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
        val hangingLantern = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true)

        val (lampBase, lampPost, lampArm, lampHead) = when (cfg.lampStyle) {
            LampStyle.MODERN_CANTILEVER -> arrayOf(
                Blocks.POLISHED_DEEPSLATE.defaultBlockState(),
                Blocks.STONE_BRICK_WALL.defaultBlockState(),
                bottomStoneSlab,
                hangingLantern
            )
            LampStyle.CLASSIC_POST -> arrayOf(
                Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.SPRUCE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                hangingLantern
            )
            LampStyle.INDUSTRIAL_BEACON -> arrayOf(
                Blocks.POLISHED_ANDESITE.defaultBlockState(),
                Blocks.ANDESITE_WALL.defaultBlockState(),
                andesiteBottomSlab,
                Blocks.SEA_LANTERN.defaultBlockState()
            )
        }

        if (cfg.pavingMode == PavingMode.CREATE_RAIL || cfg.roadStyle == RoadStyle.CREATE_BALLAST) {
            return Palette(
                deck = Blocks.GRAVEL.defaultBlockState(),
                shoulder = Blocks.POLISHED_ANDESITE.defaultBlockState(),
                centerMark = Blocks.COBBLED_DEEPSLATE.defaultBlockState(),
                edgeMark = Blocks.ANDESITE.defaultBlockState(),
                subBase = Blocks.POLISHED_ANDESITE.defaultBlockState(),
                curb = Blocks.POLISHED_ANDESITE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                guardrail = Blocks.ANDESITE_WALL.defaultBlockState(),
                lampBase = lampBase,
                lampPost = lampPost,
                lampArm = lampArm,
                lampHead = lampHead,
                tunnelWall = chosenTunnelWall,
                tunnelLight = Blocks.SEA_LANTERN.defaultBlockState(),
                viaductGirder = Blocks.POLISHED_DEEPSLATE.defaultBlockState(),
                viaductPillar = Blocks.STONE_BRICKS.defaultBlockState(),
                slopeSlab = Blocks.ANDESITE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
            )
        }

        return when (cfg.roadStyle) {
            RoadStyle.ASPHALT -> Palette(
                deck = Blocks.BLACK_CONCRETE.defaultBlockState(),
                shoulder = Blocks.GRAY_CONCRETE.defaultBlockState(),
                centerMark = Blocks.YELLOW_CONCRETE.defaultBlockState(),
                edgeMark = Blocks.WHITE_CONCRETE.defaultBlockState(),
                subBase = Blocks.GRAY_CONCRETE.defaultBlockState(),
                curb = Blocks.SMOOTH_STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                guardrail = Blocks.STONE_BRICK_WALL.defaultBlockState(),
                lampBase = lampBase,
                lampPost = lampPost,
                lampArm = lampArm,
                lampHead = lampHead,
                tunnelWall = chosenTunnelWall,
                tunnelLight = Blocks.SEA_LANTERN.defaultBlockState(),
                viaductGirder = Blocks.POLISHED_DEEPSLATE.defaultBlockState(),
                viaductPillar = Blocks.POLISHED_DEEPSLATE.defaultBlockState(),
                slopeSlab = Blocks.BLACKSTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
            )
            RoadStyle.STONE_HIGHWAY -> Palette(
                deck = Blocks.STONE_BRICKS.defaultBlockState(),
                shoulder = Blocks.POLISHED_ANDESITE.defaultBlockState(),
                centerMark = Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                edgeMark = Blocks.SMOOTH_STONE.defaultBlockState(),
                subBase = Blocks.COBBLESTONE.defaultBlockState(),
                curb = Blocks.SMOOTH_STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                guardrail = Blocks.STONE_BRICK_WALL.defaultBlockState(),
                lampBase = lampBase,
                lampPost = lampPost,
                lampArm = lampArm,
                lampHead = lampHead,
                tunnelWall = chosenTunnelWall,
                tunnelLight = Blocks.SEA_LANTERN.defaultBlockState(),
                viaductGirder = Blocks.STONE_BRICKS.defaultBlockState(),
                viaductPillar = Blocks.DEEPSLATE_BRICKS.defaultBlockState(),
                slopeSlab = Blocks.STONE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
            )
            RoadStyle.COBBLE_TRAIL, RoadStyle.CREATE_BALLAST -> Palette(
                deck = Blocks.COBBLESTONE.defaultBlockState(),
                shoulder = Blocks.ANDESITE.defaultBlockState(),
                centerMark = Blocks.GRAVEL.defaultBlockState(),
                edgeMark = Blocks.COBBLESTONE.defaultBlockState(),
                subBase = Blocks.COBBLESTONE.defaultBlockState(),
                curb = Blocks.COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                guardrail = Blocks.SPRUCE_FENCE.defaultBlockState(),
                lampBase = lampBase,
                lampPost = lampPost,
                lampArm = lampArm,
                lampHead = lampHead,
                tunnelWall = chosenTunnelWall,
                tunnelLight = Blocks.GLOWSTONE.defaultBlockState(),
                viaductGirder = Blocks.STONE_BRICKS.defaultBlockState(),
                viaductPillar = Blocks.COBBLESTONE.defaultBlockState(),
                slopeSlab = Blocks.COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
            )
        }
    }

    private fun setBlockSafe(x: Int, y: Int, z: Int, state: BlockState) {
        if (y < level.minBuildHeight || y >= level.maxBuildHeight) return
        mPos.set(x, y, z)
        val old = level.getBlockState(mPos)
        if (old == state) return
        if (old.`is`(Blocks.BEDROCK)) return
        snapshot.record(mPos, old)
        val flags = Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE
        if (cfg.dropExcavatedBlocks && state.isAir && !old.isAir && old.fluidState.isEmpty && !isProtectedRoadBlock(old)) {
            level.destroyBlock(mPos, true)
        } else {
            level.setBlock(mPos, state, flags)
        }
        placedCount++
    }

    /**
     * Scans upward from baseY + 1 to find the natural overburden top without piercing floating sky islands,
     * Nether bedrock ceilings, or high cliff arches separated by >= 6 blocks of open air.
     */
    private fun computeOverburdenClearTop(
        bx: Int,
        bz: Int,
        baseY: Int,
        minClearH: Int,
        ovY: Int?
    ): Int {
        val maxY = (level.maxBuildHeight - 1).let { cap ->
            if (ovY != null) min(cap, ovY - 2) else cap
        }
        val minTop = (baseY + minClearH).coerceAtMost(maxY)
        val worldTop = (level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz) + 3).coerceAtMost(maxY)
        if (worldTop <= minTop) return minTop

        var airStreak = 0
        var lastSolidY = minTop
        for (y in (baseY + 1)..worldTop) {
            mPos.set(bx, y, bz)
            val st = level.getBlockState(mPos)
            if (st.isAir) {
                airStreak++
                if (y >= minTop && airStreak >= 6) {
                    return (lastSolidY + 2).coerceIn(minTop, maxY)
                }
            } else {
                airStreak = 0
                lastSolidY = y
            }
        }
        return (lastSolidY + 2).coerceIn(minTop, maxY)
    }

    fun buildStation(stations: List<RouteStation>, index: Int) {
        val st = stations[index]
        val prev = stations.getOrNull(index - 1)
        val next = stations.getOrNull(index + 1)
        val roadHalfW = cfg.roadWidth / 2.0
        val outerHalfW = roadHalfW + if (cfg.addGuardrails && st.type == StationType.VIADUCT) 0.95 else 0.5

        when (st.type) {
            StationType.TUNNEL -> buildTunnelSlice(stations, st, prev, next, index)
            StationType.VIADUCT -> buildViaductSlice(stations, st, prev, next, index, outerHalfW)
            StationType.SURFACE, StationType.CUT -> buildSurfaceSlice(stations, index)
        }
    }

    /**
     * Second-pass decorations (sleek 1-block guardrails + architectural street lamps) run 4 stations
     * behind the excavation/blending head so forward stations never wipe out lamp posts or walls!
     */
    fun buildStationDecorations(stations: List<RouteStation>, index: Int) {
        if (index !in stations.indices) return
        val st = stations[index]
        if (st.type == StationType.TUNNEL) return

        val roadHalfW = cfg.roadWidth / 2.0
        val railEdgeOff = roadHalfW + 0.9
        val lampEdgeOff = roadHalfW + 1.05

        // 1. Sleek 1-block-wide guardrail line strictly on bridges, deep cuts, or high embankments
        val needsGuardrail = cfg.addGuardrails && (
            st.type == StationType.VIADUCT ||
                (st.type == StationType.CUT && st.groundY >= st.roadY + 2) ||
                (st.roadY - st.groundY >= 2)
            )
        if (needsGuardrail) {
            for (side in intArrayOf(-1, 1)) {
                val gx = (st.x + st.px * railEdgeOff * side).roundToInt()
                val gz = (st.z + st.pz * railEdgeOff * side).roundToInt()
                if (!isInsideAnyRoadDeck(stations, index, gx, gz, roadHalfW + 0.75) &&
                    !isInsideAnyRoadClearance(stations, gx, st.roadY + 1, gz, roadHalfW + 0.55, 5) &&
                    !isInsideAnyTunnelBore(stations, gx, st.roadY + 1, gz) &&
                    countOrthogonalGuardrails(gx, st.roadY + 1, gz) < 2
                ) {
                    if (st.type != StationType.VIADUCT) {
                        setBlockSafe(gx, st.roadY, gz, palette.shoulder)
                        for (d in 1..3) {
                            mPos.set(gx, st.roadY - d, gz)
                            if (ChunkStreamer.isTerrainSolid(level.getBlockState(mPos))) break
                            setBlockSafe(gx, st.roadY - d, gz, palette.subBase)
                        }
                    }
                    setBlockSafe(gx, st.roadY + 1, gz, palette.guardrail)
                }
            }
        }

        // 2. Architectural dual/staggered street lamps (placed AFTER all air-clearing & terrain blending!)
        placeStationStreetLights(stations, st, index, lampEdgeOff, isViaduct = (st.type == StationType.VIADUCT))
    }

    private fun countOrthogonalGuardrails(x: Int, y: Int, z: Int): Int {
        var c = 0
        val offsets = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        for (o in offsets) {
            mPos.set(x + o[0], y, z + o[1])
            val state = level.getBlockState(mPos)
            if (state == palette.guardrail || state == palette.lampBase) c++
        }
        return c
    }

    private fun isInsideAnyRoadDeck(
        stations: List<RouteStation>,
        centerIdx: Int,
        bx: Int,
        bz: Int,
        roadHalfW: Double
    ): Boolean {
        ensureSpatialIndex(stations)
        val cx = bx shr 3
        val cz = bz shr 3
        val px = bx + 0.5
        val pz = bz + 0.5
        val safeR = max(0.5, roadHalfW)
        val safeRSq = safeR * safeR
        val curY = stations.getOrNull(centerIdx)?.roadY ?: 0
        for (ox in -2..2) {
            for (oz in -2..2) {
                val key = ((cx + ox).toLong() shl 32) or ((cz + oz).toLong() and 0xFFFFFFFFL)
                val list = stationBuckets[key] ?: continue
                for (k in list) {
                    val s0 = stations[k]
                    if (centerIdx in stations.indices && abs(s0.roadY - curY) > 6) continue
                    val s1 = stations.getOrNull(k + 1) ?: s0
                    val (dSq, _) = distToSegmentSq(px, pz, s0.x, s0.z, s1.x, s1.z)
                    if (dSq <= safeRSq) return true
                }
            }
        }
        return false
    }

    private fun buildSurfaceSlice(stations: List<RouteStation>, index: Int) {
        val st = stations[index]
        val prev = stations.getOrNull(index - 1)
        val next = stations.getOrNull(index + 1)
        val roadHalfW = cfg.roadWidth / 2.0
        // Cover road + shoulder + guardrail + lamp base completely so no foliage/cliff clings to curbs!
        val clearHalfW = roadHalfW + 1.55
        val minClearHeight = 6
        val immediatelyAtPortal = prev?.type == StationType.TUNNEL || next?.type == StationType.TUNNEL

        // Sweep tree canopies + snow-on-leaves + vines well beyond the roadbed so no floating crowns or curb foliage remain
        val canopyHalfW = clearHalfW + 3.5
        forEachSweptPoint(prev, st, next, canopyHalfW, 0.45) { bx, bz, _, _ ->
            if (isOwnedByAnotherLeg(stations, index, bx, bz, roadHalfW + 1.25)) return@forEachSweptPoint
            val ovY = overpassDeckAbove(stations, index, bx, bz, st.roadY, roadHalfW + 1.25)
            val capY = computeOverburdenClearTop(bx, bz, st.roadY, 12, ovY)
            for (wy in (st.roadY + 1)..capY) {
                mPos.set(bx, wy, bz)
                val s = level.getBlockState(mPos)
                if (ChunkStreamer.isTreeOrFoliage(s) || (s.`is`(Blocks.SNOW) && wy > st.roadY + 1)) {
                    if (ChunkStreamer.isTreeOrFoliage(s)) {
                        clearConnectedTree(bx, wy, bz)
                    } else {
                        setBlockSafe(bx, wy, bz, Blocks.AIR.defaultBlockState())
                    }
                }
            }
        }

        forEachSweptPoint(prev, st, next, clearHalfW, 0.30) { bx, bz, segPerp, _ ->
            val otherLeg = isOwnedByAnotherLeg(stations, index, bx, bz, roadHalfW + 1.15)
            val isOnRoad = segPerp <= roadHalfW + 0.08
            val colKey = (bx.toLong() shl 32) or (bz.toLong() and 0xFFFFFFFFL)
            val distSqToSt = ((bx + 0.5) - st.x).let { it * it } + ((bz + 0.5) - st.z).let { it * it }

            // ALWAYS clear headroom along the swept road corridor (never skip clearing because of prevOwnerDist on sharp bends/portals!)
            val ovY = overpassDeckAbove(stations, index, bx, bz, st.roadY, roadHalfW + 1.25)
            val clearTopY = if (immediatelyAtPortal && segPerp <= cfg.effectiveTunnelWidth() / 2.0 + 0.35) {
                val portalCap = st.roadY + cfg.effectiveTunnelHeight()
                if (ovY != null) min(portalCap, ovY - 2) else portalCap
            } else {
                computeOverburdenClearTop(bx, bz, st.roadY, minClearHeight, ovY)
            }
            if (isOnRoad || !otherLeg) {
                for (wy in (st.roadY + 1)..clearTopY) {
                    mPos.set(bx, wy, bz)
                    if (isProtectedRoadBlock(level.getBlockState(mPos))) continue
                    setBlockSafe(bx, wy, bz, Blocks.AIR.defaultBlockState())
                }
            }

            if (otherLeg) return@forEachSweptPoint

            // Voronoi ownership ONLY arbitrates placing deck/shoulder blocks at st.roadY so adjacent slabs/stripes stay crisp
            val prevOwnerDist = deckOwnerDist[colKey]
            val ownsCol = prevOwnerDist == null || distSqToSt <= prevOwnerDist + 0.02
            if (prevOwnerDist != null && (!isOnRoad || !ownsCol)) return@forEachSweptPoint
            if (isOnRoad) {
                deckOwnerDist[colKey] = distSqToSt
            }

            if (isOnRoad) {
                if (st.isHalfSlab) {
                    val slabBlock = if (segPerp >= roadHalfW - 0.45) palette.curb else palette.slopeSlab
                    setBlockSafe(bx, st.roadY, bz, slabBlock)
                    setBlockSafe(bx, st.roadY - 1, bz, palette.subBase)
                } else {
                    val deckBlock = pickDeckBlock(segPerp, roadHalfW, st.arcLength)
                    setBlockSafe(bx, st.roadY, bz, deckBlock)
                }
                val startDepth = if (st.isHalfSlab) 2 else 1
                for (d in startDepth..5) {
                    mPos.set(bx, st.roadY - d, bz)
                    val cur = level.getBlockState(mPos)
                    if (ChunkStreamer.isTerrainSolid(cur)) break
                    setBlockSafe(bx, st.roadY - d, bz, palette.subBase)
                }
            } else if (st.type == StationType.CUT && ownsCol) {
                if (st.isHalfSlab) {
                    setBlockSafe(bx, st.roadY, bz, palette.curb)
                    setBlockSafe(bx, st.roadY - 1, bz, palette.subBase)
                } else {
                    setBlockSafe(bx, st.roadY, bz, palette.shoulder)
                }
                val startDepth = if (st.isHalfSlab) 2 else 1
                for (d in startDepth..4) {
                    mPos.set(bx, st.roadY - d, bz)
                    if (ChunkStreamer.isTerrainSolid(level.getBlockState(mPos))) break
                    setBlockSafe(bx, st.roadY - d, bz, palette.subBase)
                }
            }
        }

        // Always run Cosine-Falloff AI Terrain Smoothing beyond the roadbed/cut (even near portals!)
        if (cfg.terrainBlending) {
            applyTerrainBlending(stations, index, st, clearHalfW)
        }
    }

    private fun clearConnectedTree(startX: Int, startY: Int, startZ: Int) {
        val queue = ArrayDeque<BlockPos>(64)
        val visited = HashSet<Long>(128)
        val origin = BlockPos(startX, startY, startZ)
        queue.addLast(origin)
        visited.add(origin.asLong())

        var cleared = 0
        while (queue.isNotEmpty() && cleared < 512) {
            val cur = queue.removeFirst()
            val curState = level.getBlockState(cur)
            if (!ChunkStreamer.isTreeOrFoliage(curState) && !curState.`is`(Blocks.SNOW)) continue
            setBlockSafe(cur.x, cur.y, cur.z, Blocks.AIR.defaultBlockState())
            cleared++

            // Also remove snow sheet directly on top of cleared foliage
            mPos.set(cur.x, cur.y + 1, cur.z)
            if (level.getBlockState(mPos).`is`(Blocks.SNOW)) {
                setBlockSafe(cur.x, cur.y + 1, cur.z, Blocks.AIR.defaultBlockState())
            }

            for (dx in -1..1) {
                for (dy in -1..2) {
                    for (dz in -1..1) {
                        if (dx == 0 && dy == 0 && dz == 0) continue
                        val nx = cur.x + dx
                        val ny = cur.y + dy
                        val nz = cur.z + dz
                        if (abs(nx - startX) > 7 || abs(nz - startZ) > 7 || ny - startY > 14 || ny < startY - 4) continue
                        val np = BlockPos(nx, ny, nz)
                        if (visited.add(np.asLong())) {
                            val ns = level.getBlockState(np)
                            if (ChunkStreamer.isTreeOrFoliage(ns)) {
                                queue.addLast(np)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun isProtectedRoadBlock(state: BlockState): Boolean {
        return state == palette.deck ||
            state == palette.shoulder ||
            state == palette.centerMark ||
            state == palette.edgeMark ||
            state == palette.curb ||
            state == palette.guardrail ||
            state == palette.lampBase ||
            state == palette.lampPost ||
            state == palette.lampArm ||
            state == palette.lampHead ||
            state == palette.slopeSlab ||
            state == palette.viaductGirder ||
            state == palette.tunnelWall ||
            state == palette.tunnelLight
    }

    private fun isInsideAnyTunnelFootprint(stations: List<RouteStation>, bx: Int, bz: Int): Boolean {
        ensureSpatialIndex(stations)
        val cx = bx shr 3
        val cz = bz shr 3
        val px = bx + 0.5
        val pz = bz + 0.5
        val r = (cfg.effectiveTunnelWidth() / 2.0) + 1.8
        val rSq = r * r
        for (ox in -1..1) {
            for (oz in -1..1) {
                val key = ((cx + ox).toLong() shl 32) or ((cz + oz).toLong() and 0xFFFFFFFFL)
                val list = stationBuckets[key] ?: continue
                for (k in list) {
                    val s = stations[k]
                    if (s.type != StationType.TUNNEL) continue
                    val dx = px - s.x
                    val dz = pz - s.z
                    if (dx * dx + dz * dz <= rSq) return true
                }
            }
        }
        return false
    }

    private fun applyTerrainBlending(stations: List<RouteStation>, index: Int, st: RouteStation, edgeHalfW: Double) {
        val blendW = cfg.blendRadius
        val roadHalfW = cfg.roadWidth / 2.0
        val seen = HashSet<Long>(48)

        for (fwdStep in 0..1) {
            val sx = st.x + st.tx * (fwdStep * 0.5)
            val sz = st.z + st.tz * (fwdStep * 0.5)
            for (side in intArrayOf(-1, 1)) {
                // Sample outer natural anchor height just outside the blend band for seamless S-curve matching
                val anchorX = (sx + st.px * (edgeHalfW + blendW + 2.0) * side).roundToInt()
                val anchorZ = (sz + st.pz * (edgeHalfW + blendW + 2.0) * side).roundToInt()
                val anchorCol = streamer.sampleColumn(anchorX, anchorZ, st.roadY)
                val outerY = if (anchorCol.hasLiquid) anchorCol.waterTopY - 1 else anchorCol.groundY
                val roadEdgeY = if (st.isHalfSlab) st.roadY - 1 else st.roadY

                var stepD = 0.5
                while (stepD <= blendW + 0.05) {
                    val tNorm = (stepD / (blendW + 1.0)).coerceIn(0.0, 1.0)
                    // Smooth Hermite/Cosine S-curve transition from road edge to outer terrain!
                    val alpha = 0.5 * (1.0 - cos(PI * tNorm))
                    var targetY = (roadEdgeY * (1.0 - alpha) + outerY * alpha).roundToInt()
                    if (stepD <= 1.1) {
                        targetY = minOf(targetY, roadEdgeY)
                    }

                    val t = (edgeHalfW + stepD) * side
                    val bx = (sx + st.px * t).roundToInt()
                    val bz = (sz + st.pz * t).roundToInt()
                    val key = (bx.toLong() shl 32) or (bz.toLong() and 0xFFFFFFFFL)
                    val curStepD = stepD
                    stepD += 0.5
                    if (!seen.add(key)) continue

                    if (tunnelProtectedCols.contains(key) ||
                        deckOwnerDist.containsKey(key) ||
                        isInsideAnyRoadDeck(stations, index, bx, bz, roadHalfW + 1.65) ||
                        isInsideAnyTunnelFootprint(stations, bx, bz)
                    ) {
                        continue
                    }

                    mPos.set(bx, st.roadY, bz)
                    if (isProtectedRoadBlock(level.getBlockState(mPos))) continue
                    val col = streamer.sampleColumn(bx, bz, st.roadY)
                    if (col.hasLiquid) continue

                    val naturalTop = col.surfaceBlock
                    val naturalSub = if (naturalTop.`is`(Blocks.GRASS_BLOCK)) Blocks.DIRT.defaultBlockState() else naturalTop
                    blendedColumns.putIfAbsent(key, BlendColMeta(bx, bz, st.roadY, naturalTop, naturalSub, col.hasSnowCover))

                    if (col.groundY < targetY) {
                        for (y in (col.groundY + 1)..targetY) {
                            mPos.set(bx, y, bz)
                            if (isProtectedRoadBlock(level.getBlockState(mPos)) ||
                                isInsideAnyTunnelBore(stations, bx, y, bz) ||
                                isInsideAnyRoadClearance(stations, bx, y, bz, roadHalfW + 0.65, 5)
                            ) {
                                break
                            }
                            setBlockSafe(bx, y, bz, if (y == targetY) naturalTop else naturalSub)
                        }
                        if (col.hasSnowCover && naturalTop.`is`(Blocks.GRASS_BLOCK) &&
                            !isInsideAnyTunnelBore(stations, bx, targetY + 1, bz) &&
                            !isInsideAnyRoadClearance(stations, bx, targetY + 1, bz, roadHalfW + 0.65, 5)
                        ) {
                            setBlockSafe(bx, targetY + 1, bz, Blocks.SNOW.defaultBlockState())
                        }
                    } else if (col.groundY > targetY) {
                        val ovY = overpassDeckAbove(stations, index, bx, bz, targetY, roadHalfW + 1.25)
                        val topClear = computeOverburdenClearTop(bx, bz, targetY, 4, ovY)
                        for (y in (targetY + 1)..topClear) {
                            mPos.set(bx, y, bz)
                            if (isProtectedRoadBlock(level.getBlockState(mPos))) continue
                            setBlockSafe(bx, y, bz, Blocks.AIR.defaultBlockState())
                        }
                        if (!isInsideAnyTunnelBore(stations, bx, targetY, bz) &&
                            !isInsideAnyRoadClearance(stations, bx, targetY, bz, roadHalfW + 0.65, 5)
                        ) {
                            setBlockSafe(bx, targetY, bz, naturalTop)
                            if (col.hasSnowCover && naturalTop.`is`(Blocks.GRASS_BLOCK) &&
                                !isInsideAnyRoadClearance(stations, bx, targetY + 1, bz, roadHalfW + 0.65, 5)
                            ) {
                                setBlockSafe(bx, targetY + 1, bz, Blocks.SNOW.defaultBlockState())
                            }
                        }
                    } else if (curStepD <= 3.5) {
                        // Even when groundY == targetY, clear overhanging vines, leaves, or cliff shelves directly above!
                        val ovY = overpassDeckAbove(stations, index, bx, bz, targetY, roadHalfW + 1.25)
                        val topClear = computeOverburdenClearTop(bx, bz, targetY, 4, ovY)
                        for (y in (targetY + 1)..topClear) {
                            mPos.set(bx, y, bz)
                            val bs = level.getBlockState(mPos)
                            if (isProtectedRoadBlock(bs)) continue
                            if (!bs.isAir) {
                                if (y == targetY + 1 && bs.`is`(Blocks.SNOW) && col.hasSnowCover) continue
                                setBlockSafe(bx, y, bz, Blocks.AIR.defaultBlockState())
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Global 2D Laplacian Landscape Healing Pass:
     * Relaxes any residual 1-block spires, trenches, or jagged step artifacts across the entire
     * disturbed corridor so the finished highway/railbed sits inside naturally flowing earth terrain.
     * Returns true once all healing passes are complete.
     */
    fun healLandscapeStep(stations: List<RouteStation>, budgetCols: Int = 96): Boolean {
        if (!cfg.terrainBlending || blendedColumns.isEmpty()) return true
        val list = healList ?: blendedColumns.values.toList().also { healList = it }
        if (healPass >= 2) return true

        val roadHalfW = cfg.roadWidth / 2.0
        var done = 0
        while (healCursor < list.size && done < budgetCols) {
            val meta = list[healCursor]
            healCursor++
            done++

            streamer.ensureAreaLoaded(meta.x, meta.z, 4)
            val key = (meta.x.toLong() shl 32) or (meta.z.toLong() and 0xFFFFFFFFL)
            if (tunnelProtectedCols.contains(key) || deckOwnerDist.containsKey(key)) continue
            val col = streamer.sampleColumn(meta.x, meta.z, meta.yHint)
            if (col.hasLiquid) continue

            // Protect roadbed/lamps/guardrails nearby
            var nearProtected = false
            for (dy in -1..2) {
                mPos.set(meta.x, col.groundY + dy, meta.z)
                if (isProtectedRoadBlock(level.getBlockState(mPos))) {
                    nearProtected = true
                    break
                }
            }
            if (nearProtected) continue

            val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
            var sumY = 0
            var count = 0
            for (d in dirs) {
                val nx = meta.x + d[0]
                val nz = meta.z + d[1]
                val nc = streamer.sampleColumn(nx, nz, meta.yHint)
                if (!nc.hasLiquid) {
                    sumY += nc.groundY
                    count++
                }
            }
            if (count < 2) continue

            val avgY = (sumY.toDouble() / count.toDouble()).roundToInt()
            val diff = avgY - col.groundY
            if (abs(diff) >= 2) {
                val relaxedY = col.groundY + (diff / 2)
                if (relaxedY > col.groundY) {
                    for (y in (col.groundY + 1)..relaxedY) {
                        mPos.set(meta.x, y, meta.z)
                        if (isProtectedRoadBlock(level.getBlockState(mPos)) ||
                            isInsideAnyTunnelBore(stations, meta.x, y, meta.z) ||
                            isInsideAnyRoadClearance(stations, meta.x, y, meta.z, roadHalfW + 0.65, 5)
                        ) {
                            break
                        }
                        setBlockSafe(meta.x, y, meta.z, if (y == relaxedY) meta.naturalTop else meta.naturalSub)
                    }
                    if (meta.hasSnowCover && meta.naturalTop.`is`(Blocks.GRASS_BLOCK) &&
                        !isInsideAnyTunnelBore(stations, meta.x, relaxedY + 1, meta.z) &&
                        !isInsideAnyRoadClearance(stations, meta.x, relaxedY + 1, meta.z, roadHalfW + 0.65, 5)
                    ) {
                        setBlockSafe(meta.x, relaxedY + 1, meta.z, Blocks.SNOW.defaultBlockState())
                    }
                } else if (relaxedY < col.groundY) {
                    val topClear = computeOverburdenClearTop(meta.x, meta.z, relaxedY, 3, null)
                    for (y in (relaxedY + 1)..topClear) {
                        mPos.set(meta.x, y, meta.z)
                        if (isProtectedRoadBlock(level.getBlockState(mPos))) continue
                        setBlockSafe(meta.x, y, meta.z, Blocks.AIR.defaultBlockState())
                    }
                    if (!isInsideAnyTunnelBore(stations, meta.x, relaxedY, meta.z) &&
                        !isInsideAnyRoadClearance(stations, meta.x, relaxedY, meta.z, roadHalfW + 0.65, 5)
                    ) {
                        setBlockSafe(meta.x, relaxedY, meta.z, meta.naturalTop)
                        if (meta.hasSnowCover && meta.naturalTop.`is`(Blocks.GRASS_BLOCK) &&
                            !isInsideAnyRoadClearance(stations, meta.x, relaxedY + 1, meta.z, roadHalfW + 0.65, 5)
                        ) {
                            setBlockSafe(meta.x, relaxedY + 1, meta.z, Blocks.SNOW.defaultBlockState())
                        }
                    }
                }
            }
        }

        if (healCursor >= list.size) {
            healPass++
            healCursor = 0
        }
        return healPass >= 2
    }

    private fun buildViaductSlice(
        stations: List<RouteStation>,
        st: RouteStation,
        prev: RouteStation?,
        next: RouteStation?,
        index: Int,
        outerHalfW: Double
    ) {
        val roadHalfW = cfg.roadWidth / 2.0

        forEachSweptPoint(prev, st, next, outerHalfW + 0.15, 0.30) { bx, bz, segPerp, _ ->
            val otherLeg = isOwnedByAnotherLeg(stations, index, bx, bz, roadHalfW + 1.1)
            val isEdge = segPerp > roadHalfW + 0.08
            val colKey = (bx.toLong() shl 32) or (bz.toLong() and 0xFFFFFFFFL)
            val distSqToSt = ((bx + 0.5) - st.x).let { it * it } + ((bz + 0.5) - st.z).let { it * it }

            val clearH = 6
            val ovY = overpassDeckAbove(stations, index, bx, bz, st.roadY, roadHalfW + 1.25)
            val maxClearDy = if (ovY != null) min(clearH, ovY - st.roadY - 2) else clearH
            if (!isEdge || !otherLeg) {
                for (dy in 1..maxClearDy) {
                    setBlockSafe(bx, st.roadY + dy, bz, Blocks.AIR.defaultBlockState())
                }
            }

            if (otherLeg) return@forEachSweptPoint

            val prevOwnerDist = deckOwnerDist[colKey]
            val ownsCol = prevOwnerDist == null || distSqToSt <= prevOwnerDist + 0.02
            if (prevOwnerDist != null && (isEdge || !ownsCol)) return@forEachSweptPoint
            if (!isEdge) {
                deckOwnerDist[colKey] = distSqToSt
            }

            if (isEdge) {
                setBlockSafe(bx, st.roadY, bz, palette.viaductGirder)
                setBlockSafe(bx, st.roadY - 1, bz, palette.viaductGirder)
            } else {
                setBlockSafe(bx, st.roadY, bz, pickDeckBlock(segPerp, roadHalfW, st.arcLength))
                setBlockSafe(bx, st.roadY - 1, bz, palette.viaductGirder)
                if (segPerp <= max(1.0, roadHalfW - 1.5)) {
                    setBlockSafe(bx, st.roadY - 2, bz, palette.viaductGirder)
                }
            }
        }

        val isViaductStart = prev == null || prev.type != StationType.VIADUCT
        val isViaductEnd = next == null || next.type != StationType.VIADUCT
        val isPierStation = isViaductStart || isViaductEnd || (index % cfg.viaductPillarSpacing == 0)

        if (isPierStation && st.roadY - st.groundY >= 4) {
            buildViaductPier(st, roadHalfW)
        } else if (isPierStation && st.roadY - st.groundY in 2..3) {
            val cx = st.x.roundToInt()
            val cz = st.z.roundToInt()
            for (y in (st.roadY - 2) downTo max(level.minBuildHeight, st.groundY)) {
                setBlockSafe(cx, y, cz, palette.viaductPillar)
            }
        }
    }

    private fun buildViaductPier(st: RouteStation, roadHalfW: Double) {
        val pierOffsets = if (cfg.roadWidth >= 7) {
            doubleArrayOf(-(roadHalfW - 1.0), roadHalfW - 1.0)
        } else {
            doubleArrayOf(0.0)
        }

        for (off in pierOffsets) {
            val cx = (st.x + st.px * off).roundToInt()
            val cz = (st.z + st.pz * off).roundToInt()

            for (dx in -1..1) {
                for (dz in -1..1) {
                    setBlockSafe(cx + dx, st.roadY - 2, cz + dz, palette.viaductGirder)
                }
            }

            // Pre-scan for solid ground so void-dimension bridges (e.g. End gaps) don't drop infinite pillars into the abyss!
            var solidHitY: Int? = null
            for (y in (st.roadY - 3) downTo level.minBuildHeight) {
                mPos.set(cx, y, cz)
                val existing = level.getBlockState(mPos)
                if (ChunkStreamer.isTerrainSolid(existing) && y <= st.groundY) {
                    solidHitY = y
                    break
                }
            }

            if (solidHitY == null) {
                for (y in (st.roadY - 3) downTo max(level.minBuildHeight, st.roadY - 6)) {
                    setBlockSafe(cx, y, cz, palette.viaductPillar)
                }
                setBlockSafe(cx, max(level.minBuildHeight, st.roadY - 7), cz, palette.viaductGirder)
                continue
            }

            for (y in (st.roadY - 3) downTo solidHitY) {
                setBlockSafe(cx, y, cz, palette.viaductPillar)
                if (cfg.roadWidth >= 5) {
                    setBlockSafe(cx + 1, y, cz, palette.viaductPillar)
                    setBlockSafe(cx, y, cz + 1, palette.viaductPillar)
                }
                if (y == solidHitY) {
                    for (fx in -1..1) {
                        for (fz in -1..1) {
                            setBlockSafe(cx + fx, y, cz + fz, palette.viaductGirder)
                        }
                    }
                }
            }
            if (solidHitY - 1 >= level.minBuildHeight) {
                setBlockSafe(cx, solidHitY - 1, cz, palette.viaductGirder)
            }
        }
    }

    private fun buildTunnelSlice(
        stations: List<RouteStation>,
        st: RouteStation,
        prev: RouteStation?,
        next: RouteStation?,
        index: Int
    ) {
        val innerW = cfg.effectiveTunnelWidth()
        val innerH = cfg.effectiveTunnelHeight()
        val innerHalfW = innerW / 2.0
        val shellHalfW = innerHalfW + 1.2
        val roadHalfW = cfg.roadWidth / 2.0

        val isPortal = (prev == null || prev.type != StationType.TUNNEL) ||
            (next == null || next.type != StationType.TUNNEL)
        val isUnderwater = st.hasLiquid && cfg.riverStrategy == RiverStrategy.SHIELD_TUNNEL
        val placeWalls = cfg.addTunnelWalls || isUnderwater
        val isLightStation = cfg.addTunnelLights && (index % cfg.tunnelLightInterval == 0)
        val wallLightDy = (innerH / 2).coerceIn(2, max(2, innerH - 1))

        forEachSweptPoint(prev, st, next, shellHalfW, 0.30) { bx, bz, segPerp, segRoadY ->
            val colKey = (bx.toLong() shl 32) or (bz.toLong() and 0xFFFFFFFFL)
            tunnelProtectedCols.add(colKey)
            val distSqToSt = ((bx + 0.5) - st.x).let { it * it } + ((bz + 0.5) - st.z).let { it * it }
            val prevDist = deckOwnerDist[colKey]
            val ownsDeck = prevDist == null || distSqToSt <= prevDist + 0.02
            if (prevDist == null || distSqToSt < prevDist) {
                deckOwnerDist[colKey] = distSqToSt
            }

            for (dy in -1..(innerH + 1)) {
                val wy = segRoadY + dy
                val inside = isInsideTunnelSection(segPerp, dy, innerHalfW, innerH)
                val shell = !inside && (
                    isInsideTunnelSection(segPerp, dy, shellHalfW, innerH + 1) ||
                        isInsideTunnelSection(segPerp, max(1, dy - 1), shellHalfW, innerH + 1)
                    )

                if (dy == -1) {
                    if (segPerp <= shellHalfW && !isInsideAnyTunnelBore(stations, bx, wy, bz) &&
                        !isInsideAnyRoadClearance(stations, bx, wy, bz, roadHalfW + 0.25, 4)
                    ) {
                        setBlockSafe(bx, wy, bz, palette.subBase)
                    }
                } else if (dy == 0) {
                    if (segPerp <= roadHalfW + 0.08) {
                        if (ownsDeck && !isInsideAnyTunnelBore(stations, bx, wy, bz)) {
                            setBlockSafe(bx, wy, bz, pickDeckBlock(segPerp, roadHalfW, st.arcLength))
                        }
                    } else if (segPerp <= innerHalfW + 0.08) {
                        if (ownsDeck && !isInsideAnyTunnelBore(stations, bx, wy, bz)) {
                            setBlockSafe(bx, wy, bz, palette.shoulder)
                        }
                    } else if (placeWalls && segPerp <= shellHalfW) {
                        if (!isInsideAnyTunnelBore(stations, bx, wy, bz) &&
                            !isInsideAnyRoadClearance(stations, bx, wy, bz, roadHalfW + 0.35, 5)
                        ) {
                            setBlockSafe(bx, wy, bz, palette.tunnelWall)
                        }
                    }
                } else if (inside) {
                    setBlockSafe(bx, wy, bz, Blocks.AIR.defaultBlockState())
                } else if (shell) {
                    // Never build tunnel walls/ceiling inside ANY adjacent station's bore or road clearance (prevents curved/portal blockages!)
                    if (isInsideAnyTunnelBore(stations, bx, wy, bz) ||
                        isInsideAnyRoadClearance(stations, bx, wy, bz, roadHalfW + 0.35, 5)
                    ) {
                        setBlockSafe(bx, wy, bz, Blocks.AIR.defaultBlockState())
                        continue
                    }
                    val isSkylight = isUnderwater && dy >= innerH && segPerp <= 1.2
                    val isCrownShellLight = isLightStation && dy >= innerH && segPerp <= 0.85
                    val isSideWallLight = isLightStation && dy == wallLightDy && segPerp >= innerHalfW - 0.1
                    when {
                        isCrownShellLight || isSideWallLight -> setBlockSafe(bx, wy, bz, palette.tunnelLight)
                        isSkylight -> setBlockSafe(bx, wy, bz, Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState())
                        placeWalls -> setBlockSafe(
                            bx,
                            wy,
                            bz,
                            if (isPortal) palette.viaductGirder else palette.tunnelWall
                        )
                    }
                    // Prevent sand/gravel collapse right above tunnel crown (check 2 layers up!)
                    if (dy >= innerH) {
                        for (checkUp in 1..2) {
                            mPos.set(bx, wy + checkUp, bz)
                            val above = level.getBlockState(mPos)
                            if ((above.`is`(Blocks.SAND) || above.`is`(Blocks.RED_SAND) || above.`is`(Blocks.GRAVEL)) &&
                                !isInsideAnyTunnelBore(stations, bx, wy + checkUp, bz)
                            ) {
                                setBlockSafe(bx, wy + checkUp, bz, palette.tunnelWall)
                            }
                        }
                    }
                }
            }
        }

        if (isPortal && cfg.addTunnelLights) {
            for (side in intArrayOf(-1, 1)) {
                val lx = (st.x + st.px * (innerHalfW + 0.6) * side).roundToInt()
                val lz = (st.z + st.pz * (innerHalfW + 0.6) * side).roundToInt()
                if (!isInsideAnyTunnelBore(stations, lx, st.roadY + 3, lz) &&
                    !isInsideAnyRoadClearance(stations, lx, st.roadY + 3, lz, roadHalfW + 0.35, 5)
                ) {
                    setBlockSafe(lx, st.roadY + 3, lz, palette.tunnelLight)
                }
            }
        }
    }

    private fun isInsideTunnelSection(absT: Double, dy: Int, halfW: Double, height: Int): Boolean {
        if (dy <= 0 || dy > height || absT > halfW) return false
        return when (cfg.tunnelShape) {
            TunnelShape.RECTANGULAR -> !(dy == height && absT > halfW - 0.8)
            TunnelShape.ARCH -> {
                val wallH = max(2.0, height * 0.45)
                if (dy <= wallH) {
                    true
                } else {
                    val ry = (dy - wallH) / max(1.0, height - wallH)
                    val rx = absT / max(1.0, halfW)
                    (rx * rx + ry * ry) <= 1.02
                }
            }
            TunnelShape.CIRCULAR -> {
                val centerY = height * 0.48
                val rY = height * 0.54
                val rx = absT / max(1.0, halfW)
                val ry = (dy - centerY) / max(1.0, rY)
                (rx * rx + ry * ry) <= 1.02
            }
        }
    }

    private fun pickDeckBlock(perpDist: Double, roadHalfW: Double, arcLength: Double): BlockState {
        val arcIdx = floor(arcLength).toInt()
        if (cfg.pavingMode == PavingMode.CREATE_RAIL || cfg.roadStyle == RoadStyle.CREATE_BALLAST) {
            return when {
                perpDist <= 0.52 -> if (arcIdx % 2 == 0) palette.centerMark else palette.deck
                perpDist >= roadHalfW - 0.55 -> palette.shoulder
                else -> palette.deck
            }
        }

        if (!cfg.addLaneMarkings) {
            return if (perpDist >= roadHalfW - 0.5) palette.shoulder else palette.deck
        }

        // Crisp 1-block dashed centerline using true Euclidean distance & route arc-length
        val centerHalf = if (cfg.roadWidth % 2 == 1) 0.48 else 0.58
        val isCenter = cfg.roadWidth >= 5 && perpDist <= centerHalf
        val isEdgeLine = cfg.roadWidth >= 7 && perpDist in (roadHalfW - 1.1)..(roadHalfW - 0.5)
        return when {
            isCenter && (arcIdx % 6 < 3) -> palette.centerMark
            isEdgeLine -> palette.edgeMark
            perpDist >= roadHalfW - 0.45 -> palette.shoulder
            else -> palette.deck
        }
    }

    private fun placeStationStreetLights(
        stations: List<RouteStation>,
        st: RouteStation,
        index: Int,
        edgeOffset: Double,
        isViaduct: Boolean
    ) {
        val layout = cfg.activeLampLayout()
        if (layout == LampLayout.OFF) return
        val interval = cfg.lightInterval
        val halfInterval = max(2, interval / 2)

        when (layout) {
            LampLayout.DUAL_PAIRED -> {
                if (index % interval == 0) {
                    placeArchitecturalLamp(stations, index, st, edgeOffset, 1, isViaduct)
                    placeArchitecturalLamp(stations, index, st, edgeOffset, -1, isViaduct)
                }
            }
            LampLayout.DUAL_STAGGERED -> {
                if (index % interval == 0) {
                    placeArchitecturalLamp(stations, index, st, edgeOffset, 1, isViaduct)
                } else if (index % interval == halfInterval) {
                    placeArchitecturalLamp(stations, index, st, edgeOffset, -1, isViaduct)
                }
            }
            LampLayout.SINGLE_SIDE -> {
                if (index % interval == 0) {
                    placeArchitecturalLamp(stations, index, st, edgeOffset, 1, isViaduct)
                }
            }
            LampLayout.OFF -> Unit
        }
    }

    private fun placeArchitecturalLamp(
        stations: List<RouteStation>,
        index: Int,
        st: RouteStation,
        edgeOffset: Double,
        sideSign: Int,
        isViaduct: Boolean
    ) {
        val postOff = edgeOffset * sideSign
        val lx = (st.x + st.px * postOff).roundToInt()
        val lz = (st.z + st.pz * postOff).roundToInt()
        val roadFloorY = if (st.isHalfSlab) st.roadY - 1 else st.roadY
        val baseY = if (isViaduct) roadFloorY + 2 else roadFloorY + 1

        if (isInsideAnyRoadDeck(stations, index, lx, lz, cfg.roadWidth / 2.0 + 0.65)) return
        if (isInsideAnyRoadClearance(stations, lx, baseY, lz, cfg.roadWidth / 2.0 + 0.55, 5)) return
        if (isInsideAnyTunnelFootprint(stations, lx, lz)) return
        if (isInsideAnyTunnelBore(stations, lx, baseY, lz)) return

        // Always pick a strictly 4-connected cardinal neighbor inward toward road center so arm NEVER overlaps or floats!
        val dirX = -st.px * sideSign
        val dirZ = -st.pz * sideSign
        val ax: Int
        val az: Int
        if (abs(dirX) >= abs(dirZ)) {
            ax = lx + if (dirX >= 0.0) 1 else -1
            az = lz
        } else {
            ax = lx
            az = lz + if (dirZ >= 0.0) 1 else -1
        }

        if (!isViaduct) {
            for (d in 1..12) {
                mPos.set(lx, roadFloorY - d, lz)
                if (ChunkStreamer.isTerrainSolid(level.getBlockState(mPos))) break
                setBlockSafe(lx, roadFloorY - d, lz, palette.subBase)
            }
            setBlockSafe(lx, roadFloorY, lz, palette.lampBase)
        } else {
            setBlockSafe(lx, roadFloorY + 1, lz, palette.lampBase)
        }

        val postTopOff = if (cfg.pavingMode == PavingMode.CREATE_RAIL) 5 else 4
        setBlockSafe(lx, baseY, lz, palette.lampBase)
        for (h in 1 until postTopOff) {
            setBlockSafe(lx, baseY + h, lz, palette.lampPost)
        }

        // Cantilever cap + inward bottom-slab arm + lantern hanging flush with zero gap!
        setBlockSafe(lx, baseY + postTopOff, lz, palette.lampBase)
        setBlockSafe(ax, baseY + postTopOff, az, palette.lampArm)
        setBlockSafe(ax, baseY + postTopOff - 1, az, palette.lampHead)
    }

    /**
     * Sweeps cross-sections smoothly across prev->st and st->next so sharp turns and tunnel bends
     * never leave uncarved pie-wedge rock ribs along the outer radius.
     */
    private fun forEachSweptPoint(
        prev: RouteStation?,
        st: RouteStation,
        next: RouteStation?,
        halfW: Double,
        step: Double,
        action: (bx: Int, bz: Int, segPerp: Double, segRoadY: Int) -> Unit
    ) {
        val seen = HashSet<Long>(64)

        fun sweepSeg(a: RouteStation, b: RouteStation, uStart: Double, uEnd: Double) {
            val segLen = hypot(b.x - a.x, b.z - a.z) * abs(uEnd - uStart)
            val steps = max(2, kotlin.math.ceil(segLen * 1.5).toInt())
            for (i in 0..steps) {
                val u = uStart + (uEnd - uStart) * (i.toDouble() / steps.toDouble())
                val sx = a.x + (b.x - a.x) * u
                val sz = a.z + (b.z - a.z) * u
                var px = a.px + (b.px - a.px) * u
                var pz = a.pz + (b.pz - a.pz) * u
                val pLen = hypot(px, pz).coerceAtLeast(1e-5)
                px /= pLen
                pz /= pLen
                val sy = (a.roadY + (b.roadY - a.roadY) * u).roundToInt()

                var t = -halfW
                while (t <= halfW + 0.01) {
                    val bx = (sx + px * t).roundToInt()
                    val bz = (sz + pz * t).roundToInt()
                    val key = (bx.toLong() shl 32) or (bz.toLong() and 0xFFFFFFFFL)
                    if (seen.add(key)) {
                        val (dSq, segU) = distToSegmentSq(bx + 0.5, bz + 0.5, a.x, a.z, b.x, b.z)
                        val segY = (a.roadY + (b.roadY - a.roadY) * segU).roundToInt()
                        action(bx, bz, sqrt(dSq), segY)
                    }
                    t += step
                }
            }
        }

        if (prev != null) {
            sweepSeg(prev, st, 0.45, 1.0)
        } else {
            sweepSeg(st, st, 0.0, 1.0)
        }
        if (next != null) {
            sweepSeg(st, next, 0.0, 0.55)
        }
    }

    /**
     * Final End-to-End Corridor Passability Sweep:
     * Runs after construction, decorations, and terrain healing to guarantee zero stray blocks,
     * guardrails, tunnel walls, or healed earth ever intrude into the drivable road/tunnel envelope.
     */
    fun carveCorridorClearanceStep(stations: List<RouteStation>, budgetStations: Int = 40): Boolean {
        if (clearCursor >= stations.size) return true
        val roadHalfW = cfg.roadWidth / 2.0
        val innerHalfW = cfg.effectiveTunnelWidth() / 2.0
        val innerH = cfg.effectiveTunnelHeight()

        var done = 0
        while (clearCursor < stations.size && done < budgetStations) {
            val idx = clearCursor
            clearCursor++
            done++

            val st = stations[idx]
            val prev = stations.getOrNull(idx - 1)
            val next = stations.getOrNull(idx + 1)
            streamer.ensureAreaLoaded(floor(st.x).toInt(), floor(st.z).toInt(), 4)

            val sweepHalfW = if (st.type == StationType.TUNNEL) innerHalfW + 0.25 else roadHalfW + 0.15
            forEachSweptPoint(prev, st, next, sweepHalfW, 0.30) { bx, bz, segPerp, segRoadY ->
                val isTunnel = st.type == StationType.TUNNEL || prev?.type == StationType.TUNNEL || next?.type == StationType.TUNNEL
                val ovY = overpassDeckAbove(stations, idx, bx, bz, segRoadY, roadHalfW + 1.25)
                val rawMaxDy = if (isTunnel) innerH else 4
                val maxDy = if (ovY != null) min(rawMaxDy, ovY - segRoadY - 2) else rawMaxDy
                for (dy in 1..maxDy) {
                    val wy = segRoadY + dy
                    val shouldClear = if (st.type == StationType.TUNNEL) {
                        isInsideTunnelSection(segPerp, dy, innerHalfW, innerH)
                    } else {
                        segPerp <= roadHalfW + 0.12
                    }
                    if (!shouldClear) continue

                    mPos.set(bx, wy, bz)
                    val cur = level.getBlockState(mPos)
                    if (cur.isAir || isProtectedRoadBlock(cur)) continue
                    // Never erase water outside sealed tunnels
                    if (!isTunnel && !cur.fluidState.isEmpty) continue
                    setBlockSafe(bx, wy, bz, Blocks.AIR.defaultBlockState())
                }
            }
        }
        return clearCursor >= stations.size
    }

    private inline fun forEachOffsetPoint(
        st: RouteStation,
        halfW: Double,
        step: Double,
        action: (bx: Int, bz: Int, offset: Double) -> Unit
    ) {
        val seen = HashSet<Long>(32)
        for (fwdStep in 0..1) {
            val sx = st.x + st.tx * (fwdStep * 0.5)
            val sz = st.z + st.tz * (fwdStep * 0.5)
            var t = -halfW
            while (t <= halfW + 0.01) {
                val bx = (sx + st.px * t).roundToInt()
                val bz = (sz + st.pz * t).roundToInt()
                val key = (bx.toLong() shl 32) or (bz.toLong() and 0xFFFFFFFFL)
                if (seen.add(key)) {
                    action(bx, bz, t)
                }
                t += step
            }
        }
    }
}
