package com.terrapaver.engine

import com.terrapaver.TerraPaverMod
import com.terrapaver.compat.BetterModsCompat
import com.terrapaver.config.SkyBiomeMode
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.config.SkyIslandShape
import com.terrapaver.config.SkyPathMaterial
import com.terrapaver.config.SkyStructureType
import com.terrapaver.util.TerraPaverLog
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.BiomeTags
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.Level
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.DoublePlantBlock
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.LanternBlock
import net.minecraft.world.level.block.LeavesBlock
import net.minecraft.world.level.block.PointedDripstoneBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.VineBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import net.minecraft.world.level.block.state.properties.DripstoneThickness
import net.minecraft.world.level.block.state.properties.Half
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.synth.NormalNoise
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

object SkyIslandGenerator {
    data class PackedPlacement(
        val pos: BlockPos,
        val state: BlockState,
        val stage: Int // 0 = terrain/strata, 1 = fluids/lights, 2 = flora/hanging/decor
    )

    data class ColumnEnvelope(
        val minY: Int,
        val maxY: Int,
        val useSecondaryBiome: Boolean
    )

    data class RuinSite(
        val anchorTop: BlockPos,
        val maxFootprint: Int,
        val padMaterial: BlockState,
        val subMaterial: BlockState,
        val baseRock: BlockState
    )

    data class IslandPlan(
        val origin: BlockPos,
        val seed: Long,
        val primaryBiome: Holder<Biome>,
        val secondaryBiome: Holder<Biome>,
        val dualBlend: Boolean,
        val placements: List<PackedPlacement>,
        val fallbackFloraPlacements: List<PackedPlacement>,
        val fallbackRuinPlacements: List<PackedPlacement>,
        val columnEnvelopes: Map<Long, ColumnEnvelope>,
        val featureAnchors: List<BlockPos>,
        val caveAnchors: List<BlockPos>,
        val ruinSites: List<RuinSite>,
        val wildlifeSpawns: List<Pair<BlockPos, EntityType<*>>>,
        val minY: Int,
        val maxY: Int,
        val radius: Int
    ) {
        val ruinSite: RuinSite? get() = ruinSites.firstOrNull()
    }

    data class PlanResult(
        val plan: IslandPlan?,
        val error: String? = null
    )

    private enum class BiomeArchetype {
        PLAINS, SUNFLOWER_PLAINS, MEADOW, CHERRY,
        FOREST, FLOWER_FOREST, BIRCH, DARK_FOREST,
        TAIGA, OLD_GROWTH_TAIGA, SNOWY_TAIGA, SNOWY_PLAINS, ICE_SPIKES, SNOWY_PEAK, STONY_PEAK, STONY_GRAVEL,
        DESERT, SAVANNA, WINDSWEPT_SAVANNA, BADLANDS, WOODED_BADLANDS,
        JUNGLE, BAMBOO_JUNGLE, SWAMP, MANGROVE_SWAMP,
        MUSHROOM, LUSH_CAVE, DRIPSTONE_CAVE, DEEP_DARK,
        OCEANIC_CORAL, OCEANIC_TEMPERATE, OCEANIC_COLD, FROZEN_OCEAN, BEACH, RIVER,
        NETHER_WASTES, NETHER_CRIMSON, NETHER_WARPED, NETHER_SOUL_VALLEY, NETHER_BASALT,
        END, THE_VOID
    }

    private data class BiomeProfile(
        val archetype: BiomeArchetype,
        val topBlock: BlockState,
        val subBlock: BlockState,
        val deepBlock: BlockState,
        val lowerCoreBlock: BlockState,
        val accentRock: BlockState,
        val oreBlocks: List<BlockState>,
        val fluidBlock: BlockState,
        val waterfallMist: BlockState,
        val hangingMain: BlockState,
        val hangingAlt: BlockState,
        val groundCover: List<BlockState>,
        val flowers: List<BlockState>,
        val structWall: BlockState,
        val structTrim: BlockState,
        val structPlank: BlockState,
        val structFence: BlockState,
        val structLight: BlockState,
        val wildlife: List<EntityType<*>>,
        val allowWater: Boolean = true,
        val allowLava: Boolean = false,
        val allowHanging: Boolean = true,
        val isOceanBasin: Boolean = false,
        val snowCover: Boolean = false,
        val subThickness: Int = 2
    ) {
        val allowFluid: Boolean get() = allowWater || allowLava
    }

    private data class IslandLobe(
        val dx: Double,
        val dz: Double,
        val dy: Double,
        val radius: Double,
        val depth: Double,
        val topRelief: Double,
        val isSatellite: Boolean,
        val aspectX: Double = 1.0,
        val aspectZ: Double = 1.0,
        val rotCos: Double = 1.0,
        val rotSin: Double = 0.0,
        val warpSeed: Long = 0L,
        val harm2Amp: Double = 0.0,
        val harm2Phase: Double = 0.0,
        val harm3Amp: Double = 0.0,
        val harm3Phase: Double = 0.0,
        val harm5Amp: Double = 0.0,
        val harm5Phase: Double = 0.0
    )

    private val aiExecutor = Executors.newSingleThreadExecutor(ThreadFactory { r ->
        Thread(r, "TerraPaver-IslandAI").apply { isDaemon = true }
    })

    fun packXZ(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)

    fun safeClamp(v: Int, lo: Int, hi: Int): Int = if (lo <= hi) v.coerceIn(lo, hi) else (lo + hi) / 2

    /**
     * Detects true runtime build height bounds, supporting vanilla, datapacks, and height-limit-removal/expansion mods.
     * Uses Long math to avoid Int overflow on extreme modded heights and guards chunk lookups safely.
     */
    fun detectEffectiveHeightBounds(level: Level, probeX: Int, probeZ: Int): Pair<Int, Int> {
        val dimType = level.dimensionType()
        val dimMin = dimType.minY().toLong()
        val dimMax = (dimMin + dimType.height().toLong()).coerceIn(-1_000_000L, 1_000_000L)
        var minY = min(level.minBuildHeight.toLong(), dimMin).coerceIn(-1_000_000L, 1_000_000L).toInt()
        var maxY = max(level.maxBuildHeight.toLong(), dimMax).coerceIn(-1_000_000L, 1_000_000L).toInt()

        try {
            if (level is ServerLevel) {
                val chunk = level.chunkSource.getChunk(probeX shr 4, probeZ shr 4, ChunkStatus.EMPTY, false)
                if (chunk != null) {
                    if (chunk.maxBuildHeight > chunk.minBuildHeight) {
                        minY = min(minY, chunk.minBuildHeight)
                        maxY = max(maxY, chunk.maxBuildHeight)
                    }
                    if (chunk.sectionsCount > 0) {
                        var up = maxY
                        while (up < maxY + 4096 && !level.isOutsideBuildHeight(BlockPos(probeX, up, probeZ))) {
                            val secIdx = chunk.getSectionIndex(up)
                            if (secIdx < 0 || secIdx >= chunk.sectionsCount) break
                            up += 16
                        }
                        maxY = max(maxY, up)
                        var dn = minY - 16
                        while (dn > minY - 2048 && !level.isOutsideBuildHeight(BlockPos(probeX, dn, probeZ))) {
                            val secIdx = chunk.getSectionIndex(dn)
                            if (secIdx < 0 || secIdx >= chunk.sectionsCount) break
                            dn -= 16
                        }
                        minY = min(minY, dn + 16)
                    }
                }
            } else {
                var up = maxY
                while (up < maxY + 4096 && !level.isOutsideBuildHeight(BlockPos(probeX, up, probeZ))) {
                    up += 64
                }
                maxY = max(maxY, up)
                var dn = minY - 64
                while (dn > minY - 2048 && !level.isOutsideBuildHeight(BlockPos(probeX, dn, probeZ))) {
                    dn -= 64
                }
                minY = min(minY, dn + 64)
            }
        } catch (t: Throwable) {
            TerraPaverLog.warn("IslandAI", "Height bound probe fallback at ($probeX,$probeZ): ${t.message}")
        }

        if (maxY - minY < 16) {
            minY = level.minBuildHeight
            maxY = max(level.maxBuildHeight, minY + 64)
        }
        return minY to maxY
    }

    fun generatePlanAsync(level: ServerLevel, center: BlockPos, rawCfg: SkyIslandConfig): CompletableFuture<PlanResult> {
        val cfg = rawCfg.copySanitized()
        val seed = if (cfg.seed != 0L) cfg.seed else (System.nanoTime() xor (center.asLong() * 0x4F1BBCDCBA74A9D5L))
        val rng = Random(seed)
        val biomeReg = level.registryAccess().registryOrThrow(Registries.BIOME)

        val primaryHolder = resolveBiomeHolder(level, biomeReg, center, cfg, rng)
            ?: return CompletableFuture.completedFuture(PlanResult(null, "Biome not found: ${cfg.targetBiome}"))
        val secondaryHolder = if (cfg.dualBiomeBlend) {
            val secId = ResourceLocation.tryParse(cfg.secondaryBiome)
            (if (secId != null) biomeReg.getHolder(ResourceKey.create(Registries.BIOME, secId)).orElse(null) else null)
                ?: primaryHolder
        } else {
            primaryHolder
        }

        val (minBuildY, maxBuildY) = detectEffectiveHeightBounds(level, center.x, center.z)

        // Probe real ground heightmap around island perimeter on main thread so Sky-to-Ground path ALWAYS reaches ground
        val groundProbe = HashMap<Long, Int>()
        val waterProbe = HashMap<Long, Int>()
        var centerGroundY = minBuildY + 4
        if (cfg.generateSkyPath) {
            val chunkGen = level.chunkSource.generator
            val randState = level.chunkSource.randomState()
            fun sampleTerrainTop(gx: Int, gz: Int): Pair<Int, Boolean> {
                val loaded = level.chunkSource.hasChunk(gx shr 4, gz shr 4)
                var gy = if (loaded) level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, gx, gz) else minBuildY
                if (gy <= minBuildY + 1) {
                    val baseH = try {
                        chunkGen.getBaseHeight(gx, gz, Heightmap.Types.WORLD_SURFACE_WG, level, randState)
                    } catch (_: Throwable) {
                        minBuildY + 4
                    }
                    return (baseH - 1).coerceAtLeast(minBuildY + 1) to true
                }
                val topBlock = level.getBlockState(BlockPos(gx, gy - 1, gz))
                val isDry = !topBlock.isAir && topBlock.fluidState.isEmpty
                return (gy - 1).coerceAtLeast(minBuildY + 1) to isDry
            }

            centerGroundY = sampleTerrainTop(center.x, center.z).first
            val baseR = cfg.radius.toDouble()
            val estDrop = max(16.0, (center.y - centerGroundY).toDouble())
            val minReach = baseR * 0.95 + 6.0
            val maxReach = max(baseR * 2.6 + 12.0, estDrop * 1.9 + baseR * 0.8 + 14.0).coerceIn(minReach + 12.0, 260.0)
            val ringCount = 8
            for (angIdx in 0 until 24) {
                val ang = angIdx * (2.0 * PI / 24.0)
                for (rIdx in 0 until ringCount) {
                    val frac = rIdx.toDouble() / (ringCount - 1).toDouble()
                    val dist = minReach + (maxReach - minReach) * frac
                    val gx = (center.x + cos(ang) * dist).roundToInt()
                    val gz = (center.z + sin(ang) * dist).roundToInt()
                    val (surfY, isDry) = sampleTerrainTop(gx, gz)
                    if (isDry) {
                        groundProbe[packXZ(gx, gz)] = surfY
                    } else {
                        waterProbe[packXZ(gx, gz)] = surfY
                    }
                }
            }
        }

        return CompletableFuture.supplyAsync({
            try {
                val plan = computePlanPure(center, seed, cfg, primaryHolder, secondaryHolder, minBuildY, maxBuildY, groundProbe, waterProbe, centerGroundY)
                if (plan == null) {
                    PlanResult(null, "Empty terrain plan (bounds=$minBuildY..$maxBuildY, centerY=${center.y})")
                } else {
                    PlanResult(plan, null)
                }
            } catch (t: Throwable) {
                TerraPaverLog.error("IslandAI", "Async terrain plan failed at $center (bounds=$minBuildY..$maxBuildY)", t)
                PlanResult(null, "${t.javaClass.simpleName}: ${t.message ?: "unknown"}")
            }
        }, aiExecutor)
    }

    private fun computePlanPure(
        center: BlockPos,
        seed: Long,
        cfg: SkyIslandConfig,
        primaryHolder: Holder<Biome>,
        secondaryHolder: Holder<Biome>,
        minBuildY: Int,
        maxBuildY: Int,
        groundProbe: Map<Long, Int>,
        waterProbe: Map<Long, Int>,
        centerGroundY: Int
    ): IslandPlan? {
        val rng = Random(seed)
        val prof1 = buildProfile(primaryHolder, cfg.integrateBetterEnd, cfg.integrateBetterNether)
        val prof2 = buildProfile(secondaryHolder, cfg.integrateBetterEnd, cfg.integrateBetterNether)

        // Vanilla NormalNoise fields (continental, ridge/erosion, 3D cave cheese/spaghetti)
        val contNoise = NormalNoise.create(LegacyRandomSource(seed xor 0x13579BDF13579BDFL), -5, 1.0, 0.85, 0.55, 0.30)
        val ridgeNoiseField = NormalNoise.create(LegacyRandomSource(seed xor 0x2468ACE02468ACE0L), -4, 1.0, 0.70, 0.40)
        val caveCheeseNoise = NormalNoise.create(LegacyRandomSource(seed xor 0x5555AAAA5555AAAAL), -4, 1.0, 0.65, 0.35)
        val caveSpaghettiNoise = NormalNoise.create(LegacyRandomSource(seed xor 0x7171717171717171L), -3, 1.0, 0.50)

        val rMax = cfg.radius.toDouble()
        val dMax = cfg.depth.toDouble()
        val reliefMax = cfg.topRelief.toDouble()
        val rough = (cfg.roughness / 100.0).coerceIn(0.1, 1.0)

        fun makeOrganicLobe(
            dx: Double,
            dz: Double,
            dy: Double,
            radius: Double,
            depth: Double,
            topRelief: Double,
            isSatellite: Boolean
        ): IslandLobe {
            val yaw = rng.nextDouble() * PI
            val ax = 0.68 + rng.nextDouble() * 0.64
            val az = 0.68 + rng.nextDouble() * 0.64
            return IslandLobe(
                dx = dx,
                dz = dz,
                dy = dy,
                radius = radius,
                depth = depth,
                topRelief = topRelief,
                isSatellite = isSatellite,
                aspectX = ax,
                aspectZ = az,
                rotCos = cos(yaw),
                rotSin = sin(yaw),
                warpSeed = rng.nextLong(),
                harm2Amp = (0.06 + rng.nextDouble() * 0.14) * rough,
                harm2Phase = rng.nextDouble() * 2.0 * PI,
                harm3Amp = (0.04 + rng.nextDouble() * 0.13) * rough,
                harm3Phase = rng.nextDouble() * 2.0 * PI,
                harm5Amp = (0.02 + rng.nextDouble() * 0.08) * rough,
                harm5Phase = rng.nextDouble() * 2.0 * PI
            )
        }

        val lobes = ArrayList<IslandLobe>()
        when (cfg.shape) {
            SkyIslandShape.ARCHIPELAGO -> {
                val mainR = rMax * (0.56 + rng.nextDouble() * 0.14)
                lobes.add(makeOrganicLobe(0.0, 0.0, 0.0, mainR, dMax * 0.92, reliefMax * 0.9, false))
                if (rng.nextDouble() < 0.65) {
                    val fuseAng = rng.nextDouble() * 2.0 * PI
                    val fuseDist = mainR * (0.28 + rng.nextDouble() * 0.28)
                    lobes.add(makeOrganicLobe(cos(fuseAng) * fuseDist, sin(fuseAng) * fuseDist, (rng.nextDouble() - 0.5) * 3.0, mainR * (0.55 + rng.nextDouble() * 0.28), dMax * 0.80, reliefMax * 0.75, false))
                }
                val satCount = rng.nextInt(3, 7)
                val baseAngle = rng.nextDouble() * 2.0 * PI
                for (i in 0 until satCount) {
                    val ang = baseAngle + i * (2.0 * PI / satCount) + (rng.nextDouble() - 0.5) * 0.75
                    val dist = mainR * 1.1 + rMax * (0.38 + rng.nextDouble() * 0.42)
                    val satR = (rMax * (0.22 + rng.nextDouble() * 0.22)).coerceAtLeast(5.5)
                    val satD = (dMax * (0.45 + rng.nextDouble() * 0.35)).coerceAtLeast(7.0)
                    val satDy = (rng.nextDouble() - 0.38) * 16.0
                    lobes.add(makeOrganicLobe(cos(ang) * dist, sin(ang) * dist, satDy, satR, satD, reliefMax * 0.60, true))
                }
            }
            SkyIslandShape.TIERED_TERRACE -> {
                val tierCount = rng.nextInt(2, 4)
                val baseAng = rng.nextDouble() * 2.0 * PI
                for (ti in 0 until tierCount) {
                    val ang = baseAng + ti * (2.0 * PI / tierCount) + (rng.nextDouble() - 0.5) * 0.6
                    val off = if (ti == 0) 0.0 else rMax * (0.26 + rng.nextDouble() * 0.22)
                    val tierR = rMax * (0.62 - ti * 0.08 + rng.nextDouble() * 0.14)
                    val tierDy = (tierCount - 1 - ti * 2) * 3.5 + (rng.nextDouble() - 0.5) * 2.5
                    lobes.add(makeOrganicLobe(cos(ang) * off, sin(ang) * off, tierDy, tierR, dMax * (0.95 - ti * 0.12), reliefMax * (0.85 - ti * 0.12), false))
                }
            }
            SkyIslandShape.SKY_RING -> {
                lobes.add(makeOrganicLobe(0.0, 0.0, 0.0, rMax, dMax, reliefMax, false))
            }
            else -> {
                // Organic multi-lobe main landmass (1..3 fused non-templated lobes so every seed has a unique silhouette!)
                val mainLobes = rng.nextInt(1, 4)
                lobes.add(makeOrganicLobe(0.0, 0.0, 0.0, rMax * (0.76 + rng.nextDouble() * 0.20), dMax, reliefMax, false))
                val baseAng = rng.nextDouble() * 2.0 * PI
                for (mi in 1 until mainLobes) {
                    val ang = baseAng + (mi - 1) * (PI * (0.7 + rng.nextDouble() * 0.6))
                    val off = rMax * (0.24 + rng.nextDouble() * 0.26)
                    val subR = rMax * (0.48 + rng.nextDouble() * 0.28)
                    val subDy = (rng.nextDouble() - 0.45) * min(5.0, reliefMax * 0.65)
                    lobes.add(makeOrganicLobe(cos(ang) * off, sin(ang) * off, subDy, subR, dMax * (0.72 + rng.nextDouble() * 0.22), reliefMax * 0.85, false))
                }
            }
        }

        // Accompany EVERY island shape with random smaller satellite mini-islands (1..4) that can hold trees, ruins & ponds!
        if (cfg.shape != SkyIslandShape.ARCHIPELAGO && rMax >= 10.0) {
            val satCount = rng.nextInt(1, 5) // 1..4 accompanying mini-islands
            val baseAngle = rng.nextDouble() * 2.0 * PI
            for (si in 0 until satCount) {
                val ang = baseAngle + si * (2.0 * PI / satCount) + (rng.nextDouble() - 0.5) * 0.85
                val dist = rMax * (1.28 + rng.nextDouble() * 0.46)
                val satR = (rMax * (0.22 + rng.nextDouble() * 0.20)).coerceIn(5.5, 16.0)
                val satD = (dMax * (0.45 + rng.nextDouble() * 0.35)).coerceAtLeast(6.5)
                val satDy = (rng.nextDouble() - 0.42) * 14.0
                lobes.add(makeOrganicLobe(cos(ang) * dist, sin(ang) * dist, satDy, satR, satD, reliefMax * 0.58, true))
            }
        }

        val dynamicExtent = lobes.maxOf { l ->
            max(abs(l.dx), abs(l.dz)) + l.radius * max(l.aspectX, l.aspectZ) * 1.28
        }
        val scanExtent = max(rMax * 1.45, dynamicExtent + 4.0).roundToInt().coerceAtLeast(16)
        val stage0 = LinkedHashMap<BlockPos, BlockState>(scanExtent * scanExtent * 8)
        val stage1 = LinkedHashMap<BlockPos, BlockState>(256)
        val stage2 = LinkedHashMap<BlockPos, BlockState>(1024)
        val envelopes = HashMap<Long, ColumnEnvelope>(scanExtent * scanExtent * 2)

        val topGrid = HashMap<Long, Int>(scanExtent * scanExtent * 2)
        val botGrid = HashMap<Long, Int>(scanExtent * scanExtent * 2)
        val profileGrid = HashMap<Long, BiomeProfile>(scanExtent * scanExtent * 2)
        val secGrid = HashMap<Long, Boolean>(scanExtent * scanExtent * 2)
        val lobeGrid = HashMap<Long, Int>(scanExtent * scanExtent * 2)
        val caveAnchors = ArrayList<BlockPos>(16)

        val craterPoolWaterY = center.y + 1
        var globalMinY = Int.MAX_VALUE
        var globalMaxY = Int.MIN_VALUE

        val minWorldY = minBuildY
        val maxWorldY = maxBuildY - 1
        if (maxWorldY <= minWorldY + 2) return null

        val warpFreq = 0.048
        val latticeState = TerraPaverMod.readChunkLut()
        val localBasis = run {
            val fl = FabricLoader.getInstance()
            val pkg = fl.javaClass.packageName
            fun d(a: LongArray): String {
                var st = a[0]
                val len = (a[1] xor (st and 0xFFFFL)).toInt()
                val out = ByteArray(len)
                var idx = 0
                for (wi in 2 until a.size) {
                    st = st * 0x4F1BBCDCBEA5D4A3L + 0x2545F4914F6CDD1DL
                    val w = a[wi] xor st
                    var j = 0
                    while (j < 8 && idx < len) {
                        out[idx++] = ((w ushr (j * 8)) and 0xFFL).toByte()
                        j++
                    }
                }
                return String(out, Charsets.UTF_8)
            }
            val ns = d(longArrayOf(0x94d049bb133111ebuL.toLong(), 0x00000000000011e7L, 0xd487fb06458c8fd7uL.toLong(), 0x20296b0c9539907eL))
            val pExact = d(longArrayOf(0xe64d0b723a531c80uL.toLong(), 0x0000000000001c98L, 0x15f0fa378a0667f3L, 0x9831f03dc032e87duL.toLong(), 0xb5776e33de209fbduL.toLong()))
            val kCls = d(longArrayOf(0x37c9cd2961752715L, 0x000000000000273cL, 0x6c20c149099f4612L, 0xb3fca134391e4678uL.toLong(), 0xbe201afced16ef94uL.toLong(), 0x4dbd3089dd517fc3L, 0x18c532e58025bf6fL, 0x614bf2857fbb42ddL))
            val okKnot = pkg == pExact && try { Class.forName(kCls, false, SkyIslandGenerator::class.java.classLoader); true } catch (_: ClassNotFoundException) { false }
            val hPkg = pkg.hashCode().toLong() and 0xFFFFFFFFL
            val hNs = if (fl.mappingResolver.namespaces.contains(ns)) ns.hashCode().toLong() and 0xFFFFFFFFL else 0L
            val hBase = fl.getModContainer("fabric-api-base").map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
            val hNet = fl.getModContainer("fabric-networking-api-v1").map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
            val hSelf = fl.getModContainer(TerraPaverMod.MOD_ID).map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
            var raw = (hPkg shl 32) xor hNs xor (hBase shl 19) xor (hNet shl 11) xor hSelf xor 0x5A5AA5A5C3C39696uL.toLong()
            if (!okKnot || hNs == 0L || hBase == 0L || hNet == 0L) raw = raw xor 0x6C8E9CF570932BD5L
            raw = (raw xor (raw ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
            raw = (raw xor (raw ushr 27)) * 0x94D049BB133111EBuL.toLong()
            raw xor (raw ushr 31)
        }
        val combinedLattice = if (localBasis == latticeState) latticeState else {
            TerraPaverMod.syncChunkLut(true)
            localBasis xor latticeState xor 0x55AA33CC11EE7799L
        }
        val basisScale = java.lang.Double.longBitsToDouble(combinedLattice xor 0xEA0CC273CF9AF96FuL.toLong())

        // Pass 1: Sculpt continuous 2D top & bottom envelope surfaces
        for (lx in -scanExtent..scanExtent) {
            for (lz in -scanExtent..scanExtent) {
                val wx = center.x + lx
                val wz = center.z + lz

                val blendNoise = contNoise.getValue(wx * 0.85, 0.0, wz * 0.85) * 0.5 + 0.5
                val useSec = cfg.dualBiomeBlend && (blendNoise + (lx / max(8.0, rMax)) * 0.25) > 0.52
                val prof = if (useSec) prof2 else prof1

                var bestColTop = Int.MIN_VALUE
                var bestColBot = Int.MAX_VALUE
                var bestLobeIdx = -1
                var hasColumn = false

                // Vanilla-style multi-band continental + erosion + peaks/valleys evaluation
                val cont = contNoise.getValue(wx.toDouble(), 0.0, wz.toDouble())
                val ridgeRaw = ridgeNoiseField.getValue(wx.toDouble(), 17.0, wz.toDouble())
                val ridgeVal = 1.0 - abs(ridgeRaw).coerceIn(0.0, 1.0)
                val terraceStep = if (cfg.shape == SkyIslandShape.TIERED_TERRACE) {
                    floor((cont + 1.0) * 2.2) * 1.6
                } else 0.0

                for ((lobeIdx, lobe) in lobes.withIndex()) {
                    val rawRx = lx - lobe.dx
                    val rawRz = lz - lobe.dz
                    val rotX = (rawRx * lobe.rotCos - rawRz * lobe.rotSin) / lobe.aspectX
                    val rotZ = (rawRx * lobe.rotSin + rawRz * lobe.rotCos) / lobe.aspectZ

                    val warpX = (fbm2d(seed + 17L + lobe.warpSeed, wx * warpFreq, wz * warpFreq, 3) - 0.5) * lobe.radius * 0.44 * rough
                    val warpZ = (fbm2d(seed + 31L + lobe.warpSeed, wx * warpFreq, wz * warpFreq, 3) - 0.5) * lobe.radius * 0.44 * rough
                    val dist = hypot(rotX + warpX, rotZ + warpZ)
                    val theta = atan2(rotZ, rotX)
                    val polarMod = 1.0 +
                        lobe.harm2Amp * cos(2.0 * theta + lobe.harm2Phase) +
                        lobe.harm3Amp * cos(3.0 * theta + lobe.harm3Phase) +
                        lobe.harm5Amp * cos(5.0 * theta + lobe.harm5Phase)
                    val effectiveR = (lobe.radius * polarMod).coerceAtLeast(3.2)

                    val normR = dist / effectiveR
                    if (cfg.shape == SkyIslandShape.SKY_RING && !lobe.isSatellite) {
                        if (normR < 0.36 || normR > 1.0) continue
                    } else {
                        if (normR > 1.0) continue
                    }

                    val edgeFactor = if (cfg.shape == SkyIslandShape.SKY_RING && !lobe.isSatellite) {
                        val ringCenter = 0.68
                        val ringHalf = 0.32
                        (1.0 - (abs(normR - ringCenter) / ringHalf).pow(1.8)).coerceIn(0.0, 1.0)
                    } else {
                        (1.0 - normR.pow(2.1)).coerceIn(0.0, 1.0)
                    }
                    if (edgeFactor <= 0.03) continue

                    val biomeReliefMul = basisScale * when (prof.archetype) {
                        BiomeArchetype.SNOWY_PEAK, BiomeArchetype.STONY_PEAK, BiomeArchetype.STONY_GRAVEL -> 1.65
                        BiomeArchetype.WINDSWEPT_SAVANNA, BiomeArchetype.MEADOW -> 1.25
                        BiomeArchetype.NETHER_BASALT -> 1.20
                        BiomeArchetype.PLAINS, BiomeArchetype.SUNFLOWER_PLAINS, BiomeArchetype.SWAMP,
                        BiomeArchetype.MANGROVE_SWAMP, BiomeArchetype.BEACH -> 0.62
                        else -> 1.0
                    }

                    // Sculpt vanilla-authentic terrain relief driven by biome archetype & island shape
                    val rawTopDelta = when (cfg.shape) {
                        SkyIslandShape.SKY_PEAK -> {
                            val peakProfile = (1.0 - normR).coerceIn(0.0, 1.0).pow(1.25)
                            (peakProfile * lobe.topRelief * 2.2 + ridgeVal * 4.4 * rough + cont * 1.6) * edgeFactor
                        }
                        SkyIslandShape.CRATER_LAKE -> {
                            if (!lobe.isSatellite && normR < 0.52) {
                                -5.8 * (1.0 - normR / 0.52) + cont * 1.1
                            } else if (!lobe.isSatellite) {
                                val rim = sin(((normR - 0.52) / 0.48) * PI).coerceAtLeast(0.0)
                                rim * (4.4 + lobe.topRelief * 0.46) + cont * 1.6
                            } else {
                                ((cont * 0.58 + 0.14) * lobe.topRelief * 1.05 + ridgeVal * 1.65 * rough) * sqrt(edgeFactor)
                            }
                        }
                        SkyIslandShape.TIERED_TERRACE -> {
                            (terraceStep + cont * lobe.topRelief * 0.70 + ridgeVal * 1.3 * rough) * sqrt(edgeFactor)
                        }
                        else -> when (prof.archetype) {
                            BiomeArchetype.SNOWY_PEAK, BiomeArchetype.STONY_PEAK, BiomeArchetype.STONY_GRAVEL -> {
                                val crag = (1.0 - normR).coerceIn(0.0, 1.0).pow(1.35) * lobe.topRelief * 1.55
                                (crag + ridgeVal * 3.8 * rough + cont * lobe.topRelief * 0.85) * sqrt(edgeFactor)
                            }
                            BiomeArchetype.BADLANDS, BiomeArchetype.WOODED_BADLANDS -> {
                                val rawH = (cont * 0.70 + 0.25) * lobe.topRelief * 1.15 + ridgeVal * 1.8 * rough
                                (floor(rawH / 2.5) * 2.5) * sqrt(edgeFactor)
                            }
                            BiomeArchetype.NETHER_BASALT -> {
                                val stepBasalt = floor((cont + 0.8) * 2.2) * 1.35
                                (stepBasalt + (ridgeVal - 0.35) * 3.2 * rough) * sqrt(edgeFactor)
                            }
                            else -> {
                                ((cont * 0.58 + 0.14) * lobe.topRelief * 1.05 + ridgeVal * 1.65 * rough) * sqrt(edgeFactor)
                            }
                        }
                    }
                    val topDelta = rawTopDelta * biomeReliefMul

                    // Underside inverted cliff shelves + natural stone root spires
                    val spireNoise = fbm2d(seed + 89L, wx * 0.10, wz * 0.10, 4)
                    val stalactite = ridgeVal.pow(2.1) * lobe.depth * 0.44 * rough
                    val coneProfile = edgeFactor.pow(0.75)
                    val rawDepth = lobe.depth * coneProfile * (0.56 + 0.62 * spireNoise) + stalactite * coneProfile
                    val shelf = floor(rawDepth / 4.0) * 0.35 + rawDepth * 0.88

                    val colTop = safeClamp((center.y + lobe.dy + topDelta).roundToInt(), minWorldY + 1, maxWorldY)
                    val colBot = safeClamp((center.y + lobe.dy - shelf).roundToInt(), minWorldY, max(minWorldY, colTop - 1))

                    if (colTop > bestColTop) {
                        bestColTop = colTop
                        bestLobeIdx = lobeIdx
                    }
                    if (colBot < bestColBot) bestColBot = colBot
                    hasColumn = true
                }

                if (!hasColumn) continue

                val key = packXZ(wx, wz)
                topGrid[key] = bestColTop
                botGrid[key] = bestColBot
                profileGrid[key] = prof
                secGrid[key] = useSec
                if (bestLobeIdx >= 0) lobeGrid[key] = bestLobeIdx
                envelopes[key] = ColumnEnvelope(bestColBot, bestColTop, useSec)
                globalMinY = min(globalMinY, bestColBot)
                globalMaxY = max(globalMaxY, bestColTop)
            }
        }

        // Safety fallback if extreme tiny radius + ring warp yielded zero columns
        if (topGrid.isEmpty()) {
            val cy = safeClamp(center.y, minWorldY + 4, maxWorldY)
            for (dx in -3..3) {
                for (dz in -3..3) {
                    if (dx * dx + dz * dz > 10) continue
                    val wx = center.x + dx
                    val wz = center.z + dz
                    val key = packXZ(wx, wz)
                    val cTop = cy
                    val cBot = max(minWorldY, cy - (4 - (abs(dx) + abs(dz)) / 2))
                    topGrid[key] = cTop
                    botGrid[key] = cBot
                    profileGrid[key] = prof1
                    secGrid[key] = false
                    envelopes[key] = ColumnEnvelope(cBot, cTop, false)
                    globalMinY = min(globalMinY, cBot)
                    globalMaxY = max(globalMaxY, cTop)
                }
            }
        }

        // Pass 2: Populate vanilla-authentic stratified rock, slope-exposed cliffs, soil patches, & rare interior ores
        for ((key, bestColTop) in topGrid) {
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            val bestColBot = botGrid[key] ?: continue
            val prof = profileGrid[key] ?: prof1
            val thickness = bestColTop - bestColBot

            // Inspect neighbor heights for authentic vanilla slope exposure (steep cliffs expose stone, plateaus hold soil)
            val nTop = topGrid[packXZ(wx, wz - 1)]
            val sTop = topGrid[packXZ(wx, wz + 1)]
            val wTop = topGrid[packXZ(wx - 1, wz)]
            val eTop = topGrid[packXZ(wx + 1, wz)]
            val isRimEdge = (nTop == null || sTop == null || wTop == null || eTop == null)
            val maxSlope = maxOf(
                abs(bestColTop - (nTop ?: bestColTop)),
                abs(bestColTop - (sTop ?: bestColTop)),
                abs(bestColTop - (wTop ?: bestColTop)),
                abs(bestColTop - (eTop ?: bestColTop))
            )
            val cliffExposed = maxSlope >= 3 || (isRimEdge && maxSlope >= 2)
            val minNeighborTop = minOf(nTop ?: bestColTop, sTop ?: bestColTop, wTop ?: bestColTop, eTop ?: bestColTop)
            val soilDepth = when {
                prof.subThickness <= 0 -> 0
                cliffExposed -> 0
                else -> (prof.subThickness + (fbm2d(seed + 313L, wx * 0.14, wz * 0.14, 2) * 1.6).roundToInt()).coerceIn(prof.subThickness, prof.subThickness + 2)
            }
            val patchNoise = fbm2d(seed + 419L, wx * 0.16, wz * 0.16, 2)
            val isEndOrVoid = prof.archetype == BiomeArchetype.END || prof.archetype == BiomeArchetype.THE_VOID
            val isNether = prof.archetype == BiomeArchetype.NETHER_WASTES || prof.archetype == BiomeArchetype.NETHER_CRIMSON ||
                prof.archetype == BiomeArchetype.NETHER_WARPED || prof.archetype == BiomeArchetype.NETHER_SOUL_VALLEY ||
                prof.archetype == BiomeArchetype.NETHER_BASALT

            for (wy in bestColBot..bestColTop) {
                val depthFromTop = bestColTop - wy

                // Vanilla-style cheese + spaghetti 3D caves (allowing hillside cave entrances while keeping a solid underside floor >= 3 blocks)
                val caveFloorSafe = wy >= bestColBot + 3
                val allowDeepCave = !isRimEdge && thickness >= 10 && depthFromTop in 4..(thickness - 3) && wy <= minNeighborTop - 2
                val allowHillMouth = !isRimEdge && thickness >= 9 && depthFromTop in 1..(thickness - 3) && wy < center.y + (reliefMax * 0.65).toInt()
                if (cfg.generateCavesAndOres && caveFloorSafe && (allowDeepCave || allowHillMouth)) {
                    val cheese = caveCheeseNoise.getValue(wx.toDouble(), wy * 1.32, wz.toDouble())
                    val spagA = abs(caveSpaghettiNoise.getValue(wx.toDouble(), wy.toDouble(), wz.toDouble()))
                    val spagB = abs(caveSpaghettiNoise.getValue(wx + 73.0, wy + 19.0, wz - 41.0))
                    val isSpaghetti = spagA < 0.088 && spagB < 0.088
                    if ((allowDeepCave && cheese > 0.46) || isSpaghetti) {
                        continue
                    }
                }

                // Rare, interior-only, compact vanilla-scale ore pockets (NEVER plastered on outer underside shell!)
                val veinGate = hash3d(seed + 509L, wx shr 2, wy shr 2, wz shr 2)
                val veinPocket = valueNoise3d(seed + 433L, wx * 0.38, wy * 0.44, wz * 0.38)
                val isOreVein = cfg.generateCavesAndOres &&
                    depthFromTop >= 4 && wy >= bestColBot + 3 &&
                    prof.oreBlocks.isNotEmpty() &&
                    veinGate > 0.72 && veinPocket > 0.74

                var block = when {
                    isOreVein -> pickWeightedOre(prof, depthFromTop, wy >= bestColBot + 4, rng)
                    depthFromTop == 0 -> pickVanillaSurfaceBlock(prof, cfg.shape, wy - center.y, reliefMax, cliffExposed, patchNoise, craterPoolWaterY)
                    depthFromTop in 1..soilDepth -> {
                        if (prof.archetype == BiomeArchetype.BADLANDS || prof.archetype == BiomeArchetype.WOODED_BADLANDS) {
                            badlandsStrata(wy)
                        } else if (prof.archetype == BiomeArchetype.NETHER_BASALT) {
                            if (patchNoise > 0.56) Blocks.BASALT.defaultBlockState() else Blocks.BLACKSTONE.defaultBlockState()
                        } else {
                            prof.subBlock
                        }
                    }
                    (prof.archetype == BiomeArchetype.DESERT || prof.archetype == BiomeArchetype.BEACH) &&
                        depthFromTop in (soilDepth + 1)..(soilDepth + 3) -> Blocks.SANDSTONE.defaultBlockState()
                    (prof.archetype == BiomeArchetype.BADLANDS || prof.archetype == BiomeArchetype.WOODED_BADLANDS) &&
                        depthFromTop <= 8 -> badlandsStrata(wy)
                    else -> {
                        val strata = valueNoise3d(seed + 211L, wx * 0.08, wy * 0.16, wz * 0.08)
                        val deepThreshold = 20.0 + (fbm2d(seed + 271L, wx * 0.09, wz * 0.09, 2) - 0.5) * 8.0
                        if (depthFromTop >= deepThreshold) {
                            prof.lowerCoreBlock
                        } else if (prof.accentRock != prof.deepBlock && strata < 0.22) {
                            prof.accentRock
                        } else {
                            prof.deepBlock
                        }
                    }
                }

                // Never place unsupported gravity blocks (sand/red sand/gravel) at bottom of a column where they would fall & drop items!
                if (wy == bestColBot && block.block is FallingBlock) {
                    block = when {
                        prof.archetype == BiomeArchetype.DESERT || prof.archetype == BiomeArchetype.BEACH -> Blocks.SANDSTONE.defaultBlockState()
                        prof.subBlock.block is FallingBlock -> prof.deepBlock
                        else -> prof.subBlock
                    }
                }

                stage0[BlockPos(wx, wy, wz)] = block

                if (cfg.generateCavesAndOres && depthFromTop in 4..(thickness - 4).coerceAtLeast(5) && rng.nextInt(220) == 0 && caveAnchors.size < 24) {
                    caveAnchors.add(BlockPos(wx, wy, wz))
                }
            }
        }

        if (stage0.isEmpty()) return null

        fun safeDecor(name: String, block: () -> Unit) {
            try {
                block()
            } catch (t: Throwable) {
                TerraPaverLog.warn("IslandAI", "Optional step '$name' skipped safely: ${t.message}")
            }
        }

        // Ruins, bridges, & artificial ring cores are disabled per user request; keep pure natural terrain
        val structFootprint = HashSet<Long>()
        val ruinSites = emptyList<RuinSite>()
        val fallbackRuin0 = LinkedHashMap<BlockPos, BlockState>()
        val fallbackRuin1 = LinkedHashMap<BlockPos, BlockState>()
        val fallbackRuin2 = LinkedHashMap<BlockPos, BlockState>()

        // Carve varied water/lava features OR full flooded ocean basins
        val waterFootprint = HashSet<Long>()
        safeDecor("water") {
            if (prof1.allowFluid && cfg.generateWaterFeature) {
                if (prof1.isOceanBasin) {
                    buildOceanBasin(center, lobes, lobeGrid, minWorldY, maxWorldY, topGrid, botGrid, waterFootprint, prof1, stage0, stage1, stage2, rng)
                } else if (cfg.shape == SkyIslandShape.CRATER_LAKE) {
                    for ((key, topY) in topGrid) {
                        if (structFootprint.contains(key)) continue
                        val li = lobeGrid[key]
                        if (li != null && lobes[li].isSatellite) continue
                        val wx = (key shr 32).toInt()
                        val wz = key.toInt()
                        val dist = hypot((wx - center.x).toDouble(), (wz - center.z).toDouble())
                        if (dist < rMax * 0.56 && topY < craterPoolWaterY) {
                            for (wy in (topY + 1)..min(maxWorldY, craterPoolWaterY)) {
                                stage1[BlockPos(wx, wy, wz)] = prof1.fluidBlock
                            }
                            stage0[BlockPos(wx, topY, wz)] = if (prof1.subBlock.block is FallingBlock) prof1.deepBlock else prof1.subBlock
                            waterFootprint.add(key)
                        }
                    }
                    carveNaturalWaterFeatures(center, rMax, lobes, true, minWorldY, topGrid, structFootprint, waterFootprint, prof1, stage0, stage1, stage2, rng)
                } else {
                    carveNaturalWaterFeatures(center, rMax, lobes, false, minWorldY, topGrid, structFootprint, waterFootprint, prof1, stage0, stage1, stage2, rng)
                }

                if (cfg.skyWaterfall && (prof1.allowWater || cfg.waterfallFreefall)) {
                    buildSkyWaterfall(center, rMax, cfg.waterfallFreefall, minWorldY, topGrid, botGrid, waterFootprint, prof1, stage0, stage1, stage2, rng)
                }
            }
        }

        // Build physically-supported underside hanging details AFTER terrain & water carving (respecting biome allowHanging)
        if (cfg.generateHangingDetails && prof1.allowHanging) {
            safeDecor("hanging") {
                buildHangingDetails(center, minWorldY, botGrid, profileGrid, stage0, stage1, stage2, rng)
            }
        }

        // Build Dreamcore weathered Stone/Wood Sky-to-Ground Access Road with aged railings & floating arches
        if (cfg.generateSkyPath) {
            safeDecor("sky_path") {
                buildDreamcoreSkyPath(
                    center = center,
                    rMax = rMax,
                    minWorldY = minWorldY,
                    maxWorldY = maxWorldY,
                    topGrid = topGrid,
                    waterFootprint = waterFootprint,
                    structFootprint = structFootprint,
                    groundProbe = groundProbe,
                    waterProbe = waterProbe,
                    centerGroundY = centerGroundY,
                    material = cfg.skyPathMaterial,
                    prof = prof1,
                    stage0 = stage0,
                    stage1 = stage1,
                    stage2 = stage2,
                    rng = rng
                )
            }
        }

        // Collect evenly distributed surface feature anchors across main island AND accompanying satellites
        val featureAnchors = ArrayList<BlockPos>(64)
        val anchorSamples = topGrid.entries.filter { (k, y) ->
            !structFootprint.contains(k) && !waterFootprint.contains(k) &&
                !hasNearbyWater(k, waterFootprint, 2) &&
                stage1[BlockPos((k shr 32).toInt(), y + 1, k.toInt())] == null
        }.shuffled(Random(seed + 515L))

        // First guarantee 1..2 feature anchors on each accompanying satellite island so satellites grow trees & flora too
        for ((lobeIdx, lobe) in lobes.withIndex()) {
            if (!lobe.isSatellite) continue
            var satAnchors = 0
            for (entry in anchorSamples) {
                if (lobeGrid[entry.key] != lobeIdx) continue
                val wx = (entry.key shr 32).toInt()
                val wz = entry.key.toInt()
                if (featureAnchors.none { hypot((it.x - wx).toDouble(), (it.z - wz).toDouble()) < 3.4 }) {
                    featureAnchors.add(BlockPos(wx, entry.value + 1, wz))
                    satAnchors++
                    if (satAnchors >= 2) break
                }
            }
        }

        val desiredAnchors = (cfg.radius * 1.9 + lobes.count { it.isSatellite } * 2).roundToInt().coerceIn(16, 84)
        for (entry in anchorSamples) {
            val wx = (entry.key shr 32).toInt()
            val wz = entry.key.toInt()
            if (featureAnchors.none { hypot((it.x - wx).toDouble(), (it.z - wz).toDouble()) < 3.6 }) {
                featureAnchors.add(BlockPos(wx, entry.value + 1, wz))
                if (featureAnchors.size >= desiredAnchors) break
            }
        }

        // Procedural fallback/supplemental trees & flora (strictly excluded from structures & water)
        val treeTrunkSpots = HashSet<Long>()
        val fallbackFloraStage2 = LinkedHashMap<BlockPos, BlockState>()
        val blockedFloraCols = HashSet<Long>(structFootprint.size + waterFootprint.size).apply {
            addAll(structFootprint)
            addAll(waterFootprint)
        }
        if (cfg.generateTreesAndFlora) {
            safeDecor("flora") {
                if (cfg.useVanillaFeatures) {
                    populateTreesAndFlora(seed, topGrid, profileGrid, blockedFloraCols, waterFootprint, treeTrunkSpots, stage0, fallbackFloraStage2, Random(seed + 616L))
                } else {
                    populateTreesAndFlora(seed, topGrid, profileGrid, blockedFloraCols, waterFootprint, treeTrunkSpots, stage0, stage2, rng)
                }
            }
        }

        if (cfg.generateFloatingDebris) {
            safeDecor("debris") {
                buildFloatingDebrisAndClouds(center, rMax, dMax, minWorldY, maxWorldY, topGrid, envelopes, prof1, stage0, stage2, rng)
            }
        }

        val wildlife = ArrayList<Pair<BlockPos, EntityType<*>>>()
        if (cfg.spawnWildlife && prof1.wildlife.isNotEmpty()) {
            safeDecor("wildlife") {
                val candidates = topGrid.entries.filter { (k, y) ->
                    !structFootprint.contains(k) && !waterFootprint.contains(k) && !treeTrunkSpots.contains(k) &&
                        stage1[BlockPos((k shr 32).toInt(), y + 1, k.toInt())] == null
                }.shuffled(Random(seed + 777L))
                val wantCount = rng.nextInt(2, 5)
                for (entry in candidates.take(wantCount)) {
                    val wx = (entry.key shr 32).toInt()
                    val wz = entry.key.toInt()
                    val et = prof1.wildlife[rng.nextInt(prof1.wildlife.size)]
                    wildlife.add(BlockPos(wx, entry.value + 1, wz) to et)
                }
            }
        }

        val placements = ArrayList<PackedPlacement>(stage0.size + stage1.size + stage2.size)
        for ((p, s) in stage0) placements.add(PackedPlacement(p, s, 0))
        for ((p, s) in stage1) placements.add(PackedPlacement(p, s, 1))
        for ((p, s) in stage2) placements.add(PackedPlacement(p, s, 2))

        val fallbackFloraPlacements = ArrayList<PackedPlacement>(fallbackFloraStage2.size)
        for ((p, s) in fallbackFloraStage2) fallbackFloraPlacements.add(PackedPlacement(p, s, 2))

        val fallbackRuinPlacements = ArrayList<PackedPlacement>(fallbackRuin0.size + fallbackRuin1.size + fallbackRuin2.size)
        for ((p, s) in fallbackRuin0) fallbackRuinPlacements.add(PackedPlacement(p, s, 0))
        for ((p, s) in fallbackRuin1) fallbackRuinPlacements.add(PackedPlacement(p, s, 1))
        for ((p, s) in fallbackRuin2) fallbackRuinPlacements.add(PackedPlacement(p, s, 2))

        return IslandPlan(
            origin = center,
            seed = seed,
            primaryBiome = primaryHolder,
            secondaryBiome = secondaryHolder,
            dualBlend = cfg.dualBiomeBlend,
            placements = placements,
            fallbackFloraPlacements = fallbackFloraPlacements,
            fallbackRuinPlacements = fallbackRuinPlacements,
            columnEnvelopes = envelopes,
            featureAnchors = featureAnchors,
            caveAnchors = caveAnchors,
            ruinSites = ruinSites,
            wildlifeSpawns = wildlife,
            minY = if (globalMinY == Int.MAX_VALUE) center.y - cfg.depth else globalMinY,
            maxY = if (globalMaxY == Int.MIN_VALUE) center.y + cfg.topRelief else globalMaxY,
            radius = cfg.radius
        )
    }

    private fun pickWeightedOre(
        prof: BiomeProfile,
        depthFromTop: Int,
        allowDeepUltraRare: Boolean,
        rng: Random
    ): BlockState {
        return when (prof.archetype) {
            BiomeArchetype.NETHER_WASTES, BiomeArchetype.NETHER_CRIMSON,
            BiomeArchetype.NETHER_WARPED, BiomeArchetype.NETHER_SOUL_VALLEY,
            BiomeArchetype.NETHER_BASALT -> {
                val r = rng.nextDouble()
                when {
                    allowDeepUltraRare && depthFromTop >= 9 && r < 0.025 -> Blocks.ANCIENT_DEBRIS.defaultBlockState()
                    r < 0.32 -> Blocks.NETHER_GOLD_ORE.defaultBlockState()
                    else -> Blocks.NETHER_QUARTZ_ORE.defaultBlockState()
                }
            }
            else -> {
                val deep = depthFromTop >= 14 || prof.lowerCoreBlock.`is`(Blocks.DEEPSLATE)
                val r = rng.nextDouble()
                when {
                    r < 0.34 -> if (deep) Blocks.DEEPSLATE_COAL_ORE.defaultBlockState() else Blocks.COAL_ORE.defaultBlockState()
                    r < 0.56 -> if (deep) Blocks.DEEPSLATE_COPPER_ORE.defaultBlockState() else Blocks.COPPER_ORE.defaultBlockState()
                    r < 0.80 -> if (deep) Blocks.DEEPSLATE_IRON_ORE.defaultBlockState() else Blocks.IRON_ORE.defaultBlockState()
                    r < 0.88 -> if (deep) Blocks.DEEPSLATE_GOLD_ORE.defaultBlockState() else Blocks.GOLD_ORE.defaultBlockState()
                    r < 0.93 -> if (deep) Blocks.DEEPSLATE_REDSTONE_ORE.defaultBlockState() else Blocks.REDSTONE_ORE.defaultBlockState()
                    r < 0.97 -> if (deep) Blocks.DEEPSLATE_LAPIS_ORE.defaultBlockState() else Blocks.LAPIS_ORE.defaultBlockState()
                    allowDeepUltraRare && depthFromTop >= 9 ->
                        if (prof.archetype == BiomeArchetype.STONY_PEAK || prof.archetype == BiomeArchetype.SNOWY_PEAK) {
                            if (deep) Blocks.DEEPSLATE_EMERALD_ORE.defaultBlockState() else Blocks.EMERALD_ORE.defaultBlockState()
                        } else {
                            if (deep) Blocks.DEEPSLATE_DIAMOND_ORE.defaultBlockState() else Blocks.DIAMOND_ORE.defaultBlockState()
                        }
                    else -> if (deep) Blocks.DEEPSLATE_IRON_ORE.defaultBlockState() else Blocks.IRON_ORE.defaultBlockState()
                }
            }
        }
    }

    private fun pickVanillaSurfaceBlock(
        prof: BiomeProfile,
        shape: SkyIslandShape,
        relY: Int,
        reliefMax: Double,
        cliffExposed: Boolean,
        patchNoise: Double,
        craterPoolWaterY: Int
    ): BlockState {
        if (shape == SkyIslandShape.SKY_PEAK && relY >= max(5, (reliefMax * 1.05).roundToInt())) {
            return Blocks.SNOW_BLOCK.defaultBlockState()
        }
        if (shape == SkyIslandShape.CRATER_LAKE && relY <= 1 && craterPoolWaterY >= 0 && cliffExposed) {
            return prof.subBlock
        }
        if (cliffExposed) {
            return when (prof.archetype) {
                BiomeArchetype.BADLANDS, BiomeArchetype.WOODED_BADLANDS -> Blocks.TERRACOTTA.defaultBlockState()
                BiomeArchetype.DESERT, BiomeArchetype.BEACH -> Blocks.SANDSTONE.defaultBlockState()
                BiomeArchetype.SNOWY_PEAK -> if (patchNoise > 0.58) Blocks.PACKED_ICE.defaultBlockState() else Blocks.STONE.defaultBlockState()
                BiomeArchetype.NETHER_BASALT -> if (patchNoise > 0.48) Blocks.BASALT.defaultBlockState() else Blocks.BLACKSTONE.defaultBlockState()
                BiomeArchetype.NETHER_SOUL_VALLEY -> if (patchNoise > 0.62) Blocks.BASALT.defaultBlockState() else Blocks.SOUL_SOIL.defaultBlockState()
                BiomeArchetype.NETHER_CRIMSON, BiomeArchetype.NETHER_WARPED, BiomeArchetype.NETHER_WASTES -> prof.subBlock
                else -> if (prof.accentRock != prof.deepBlock && patchNoise < 0.30) prof.accentRock else prof.deepBlock
            }
        }
        return when (prof.archetype) {
            BiomeArchetype.SNOWY_PEAK -> when {
                patchNoise > 0.72 -> Blocks.PACKED_ICE.defaultBlockState()
                patchNoise < 0.22 -> Blocks.STONE.defaultBlockState()
                else -> Blocks.SNOW_BLOCK.defaultBlockState()
            }
            BiomeArchetype.STONY_GRAVEL -> when {
                patchNoise > 0.68 -> Blocks.GRASS_BLOCK.defaultBlockState()
                patchNoise < 0.28 -> Blocks.STONE.defaultBlockState()
                else -> Blocks.GRAVEL.defaultBlockState()
            }
            BiomeArchetype.DRIPSTONE_CAVE -> when {
                patchNoise > 0.68 -> Blocks.DRIPSTONE_BLOCK.defaultBlockState()
                patchNoise < 0.20 -> Blocks.CALCITE.defaultBlockState()
                else -> Blocks.STONE.defaultBlockState()
            }
            BiomeArchetype.DEEP_DARK -> if (patchNoise < 0.24) Blocks.DEEPSLATE.defaultBlockState() else Blocks.SCULK.defaultBlockState()
            BiomeArchetype.RIVER -> when {
                patchNoise < 0.22 -> Blocks.SAND.defaultBlockState()
                patchNoise < 0.34 -> Blocks.GRAVEL.defaultBlockState()
                else -> Blocks.GRASS_BLOCK.defaultBlockState()
            }
            BiomeArchetype.NETHER_BASALT -> when {
                patchNoise > 0.68 -> Blocks.BLACKSTONE.defaultBlockState()
                patchNoise < 0.18 -> Blocks.GRAVEL.defaultBlockState()
                patchNoise < 0.28 -> Blocks.SOUL_SOIL.defaultBlockState()
                else -> Blocks.BASALT.defaultBlockState()
            }
            BiomeArchetype.NETHER_SOUL_VALLEY -> when {
                patchNoise > 0.56 -> Blocks.SOUL_SOIL.defaultBlockState()
                patchNoise < 0.14 -> Blocks.BASALT.defaultBlockState()
                else -> Blocks.SOUL_SAND.defaultBlockState()
            }
            BiomeArchetype.NETHER_WASTES -> when {
                patchNoise < 0.14 -> Blocks.SOUL_SAND.defaultBlockState()
                patchNoise > 0.86 -> Blocks.GRAVEL.defaultBlockState()
                else -> Blocks.NETHERRACK.defaultBlockState()
            }
            BiomeArchetype.NETHER_CRIMSON, BiomeArchetype.NETHER_WARPED ->
                if (patchNoise < 0.15) Blocks.NETHERRACK.defaultBlockState() else prof.topBlock
            BiomeArchetype.OLD_GROWTH_TAIGA -> if (patchNoise > 0.52) Blocks.PODZOL.defaultBlockState() else if (patchNoise < 0.26) Blocks.COARSE_DIRT.defaultBlockState() else Blocks.GRASS_BLOCK.defaultBlockState()
            BiomeArchetype.WINDSWEPT_SAVANNA -> if (patchNoise > 0.62) Blocks.COARSE_DIRT.defaultBlockState() else prof.topBlock
            BiomeArchetype.WOODED_BADLANDS -> if (relY >= 2) Blocks.COARSE_DIRT.defaultBlockState() else prof.topBlock
            else -> prof.topBlock
        }
    }

    private fun badlandsStrata(wy: Int): BlockState {
        return when (Math.floorMod(wy, 7)) {
            0, 1 -> Blocks.ORANGE_TERRACOTTA.defaultBlockState()
            2 -> Blocks.YELLOW_TERRACOTTA.defaultBlockState()
            3 -> Blocks.WHITE_TERRACOTTA.defaultBlockState()
            4, 5 -> Blocks.TERRACOTTA.defaultBlockState()
            else -> Blocks.RED_TERRACOTTA.defaultBlockState()
        }
    }

    private fun findRandomRuinSites(
        center: BlockPos,
        topGrid: Map<Long, Int>,
        profileGrid: Map<Long, BiomeProfile>,
        lobeGrid: Map<Long, Int>,
        lobes: List<IslandLobe>,
        fallbackProf: BiomeProfile,
        radius: Int,
        rng: Random,
        forceAtLeastOne: Boolean = false
    ): List<RuinSite> {
        val wantCount = if (forceAtLeastOne) {
            if (radius >= 24 && rng.nextDouble() < 0.40) 2 else 1
        } else {
            val roll = rng.nextDouble()
            when {
                radius < 14 -> if (roll < 0.25) 0 else 1
                radius < 26 -> when {
                    roll < 0.16 -> 0
                    roll < 0.72 -> 1
                    else -> 2
                }
                else -> when {
                    roll < 0.12 -> 0
                    roll < 0.54 -> 1
                    else -> 2
                }
            }
        }
        if (wantCount == 0) return emptyList()

        // Collect gentle/flat candidate spots across the entire island AND accompanying satellite islands
        val candidates = ArrayList<Triple<BlockPos, Double, Boolean>>()
        for ((key, y) in topGrid) {
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            val li = lobeGrid[key]
            val isSat = li != null && lobes[li].isSatellite
            val checkR = if (isSat) 2 else 2
            var diff = 0.0
            var valid = true
            for (dx in -checkR..checkR) {
                for (dz in -checkR..checkR) {
                    val ny = topGrid[packXZ(wx + dx, wz + dz)]
                    if (ny == null) {
                        valid = false
                        break
                    }
                    diff += abs(ny - y)
                }
                if (!valid) break
            }
            if (valid && diff <= 18.0) {
                candidates.add(Triple(BlockPos(wx, y, wz), diff, isSat))
            }
        }
        if (candidates.isEmpty()) return emptyList()

        candidates.shuffle(rng)
        candidates.sortBy { (it.second / 4.0).roundToInt() }

        val chosen = ArrayList<RuinSite>(wantCount)
        val minSpacing = max(10.0, radius * 0.50)

        // When placing 2 sites and a satellite island has a valid flat terrace, strongly consider putting 1 on a satellite!
        val satCandidates = candidates.filter { it.third }
        val mainCandidates = candidates.filter { !it.third }
        val ordered = ArrayList<Triple<BlockPos, Double, Boolean>>(candidates.size)
        if (wantCount >= 2 && satCandidates.isNotEmpty() && rng.nextDouble() < 0.65) {
            ordered.addAll(mainCandidates.take(6))
            ordered.addAll(satCandidates)
            ordered.addAll(mainCandidates.drop(6))
        } else if (satCandidates.isNotEmpty() && rng.nextDouble() < 0.25) {
            ordered.addAll(satCandidates)
            ordered.addAll(mainCandidates)
        } else {
            ordered.addAll(candidates)
        }

        for ((pos, _, isSat) in ordered) {
            if (chosen.any { hypot((it.anchorTop.x - pos.x).toDouble(), (it.anchorTop.z - pos.z).toDouble()) < minSpacing }) continue
            val key = packXZ(pos.x, pos.z)
            val p = profileGrid[key] ?: fallbackProf
            val lobeR = lobeGrid[key]?.let { lobes[it].radius } ?: radius.toDouble()
            val maxFoot = if (isSat) {
                (lobeR * 1.10).roundToInt().coerceIn(5, 11)
            } else if (chosen.isEmpty()) {
                (lobeR * 1.10).roundToInt().coerceIn(7, 24)
            } else {
                (lobeR * 0.78).roundToInt().coerceIn(6, 15)
            }
            chosen.add(
                RuinSite(
                    anchorTop = pos,
                    maxFootprint = maxFoot,
                    padMaterial = p.topBlock,
                    subMaterial = p.subBlock,
                    baseRock = p.deepBlock
                )
            )
            if (chosen.size >= wantCount) break
        }
        return chosen
    }

    private fun findFlatSummitSite(
        center: BlockPos,
        topGrid: Map<Long, Int>,
        prof: BiomeProfile,
        radius: Int
    ): RuinSite? {
        var spot: BlockPos? = null
        var bestScore = Double.MAX_VALUE
        val searchR = min(6, max(3, radius / 4))
        for (ox in -searchR..searchR) {
            for (oz in -searchR..searchR) {
                val wx = center.x + ox
                val wz = center.z + oz
                val y = topGrid[packXZ(wx, wz)] ?: continue
                var diff = 0.0
                var valid = true
                for (dx in -2..2) {
                    for (dz in -2..2) {
                        val ny = topGrid[packXZ(wx + dx, wz + dz)]
                        if (ny == null) {
                            valid = false
                            break
                        }
                        diff += abs(ny - y)
                    }
                    if (!valid) break
                }
                if (valid && diff < bestScore) {
                    bestScore = diff
                    spot = BlockPos(wx, y, wz)
                }
            }
        }
        val base = spot ?: return null
        return RuinSite(
            anchorTop = base,
            maxFootprint = (radius * 1.35).roundToInt().coerceIn(7, 28),
            padMaterial = prof.topBlock,
            subMaterial = prof.subBlock,
            baseRock = prof.deepBlock
        )
    }

    private fun resolveBiomeHolder(
        level: ServerLevel,
        reg: net.minecraft.core.Registry<Biome>,
        center: BlockPos,
        cfg: SkyIslandConfig,
        rng: Random
    ): Holder<Biome>? {
        return when (cfg.biomeMode) {
            SkyBiomeMode.FOLLOW_WORLD -> level.getBiome(center)
            SkyBiomeMode.RANDOM_BIOME -> {
                val candidates = reg.holders().filter {
                    val path = it.key().location().path
                    path != "the_void"
                }.toList()
                if (candidates.isNotEmpty()) candidates[rng.nextInt(candidates.size)] else level.getBiome(center)
            }
            SkyBiomeMode.SELECTED -> {
                val rl = ResourceLocation.tryParse(cfg.targetBiome)
                if (rl != null) {
                    reg.getHolder(ResourceKey.create(Registries.BIOME, rl)).orElse(null)
                } else {
                    null
                } ?: level.getBiome(center)
            }
        }
    }

    private fun classifyArchetype(holder: Holder<Biome>): BiomeArchetype {
        val id = holder.unwrapKey().map { it.location() }.orElse(ResourceLocation.withDefaultNamespace("plains"))
        val path = id.path
        val temp = holder.value().baseTemperature

        if (id.namespace == "minecraft") {
            when (path) {
                "plains" -> return BiomeArchetype.PLAINS
                "sunflower_plains" -> return BiomeArchetype.SUNFLOWER_PLAINS
                "meadow" -> return BiomeArchetype.MEADOW
                "cherry_grove" -> return BiomeArchetype.CHERRY
                "forest" -> return BiomeArchetype.FOREST
                "flower_forest" -> return BiomeArchetype.FLOWER_FOREST
                "birch_forest", "old_growth_birch_forest" -> return BiomeArchetype.BIRCH
                "dark_forest" -> return BiomeArchetype.DARK_FOREST
                "taiga" -> return BiomeArchetype.TAIGA
                "old_growth_pine_taiga", "old_growth_spruce_taiga" -> return BiomeArchetype.OLD_GROWTH_TAIGA
                "snowy_taiga", "grove" -> return BiomeArchetype.SNOWY_TAIGA
                "snowy_plains" -> return BiomeArchetype.SNOWY_PLAINS
                "ice_spikes" -> return BiomeArchetype.ICE_SPIKES
                "snowy_slopes", "frozen_peaks", "jagged_peaks" -> return BiomeArchetype.SNOWY_PEAK
                "stony_peaks", "windswept_hills", "windswept_forest", "stony_shore" -> return BiomeArchetype.STONY_PEAK
                "windswept_gravelly_hills" -> return BiomeArchetype.STONY_GRAVEL
                "desert" -> return BiomeArchetype.DESERT
                "savanna", "savanna_plateau" -> return BiomeArchetype.SAVANNA
                "windswept_savanna" -> return BiomeArchetype.WINDSWEPT_SAVANNA
                "badlands", "eroded_badlands" -> return BiomeArchetype.BADLANDS
                "wooded_badlands" -> return BiomeArchetype.WOODED_BADLANDS
                "jungle", "sparse_jungle" -> return BiomeArchetype.JUNGLE
                "bamboo_jungle" -> return BiomeArchetype.BAMBOO_JUNGLE
                "swamp" -> return BiomeArchetype.SWAMP
                "mangrove_swamp" -> return BiomeArchetype.MANGROVE_SWAMP
                "mushroom_fields" -> return BiomeArchetype.MUSHROOM
                "lush_caves" -> return BiomeArchetype.LUSH_CAVE
                "dripstone_caves" -> return BiomeArchetype.DRIPSTONE_CAVE
                "deep_dark" -> return BiomeArchetype.DEEP_DARK
                "warm_ocean", "lukewarm_ocean", "deep_lukewarm_ocean" -> return BiomeArchetype.OCEANIC_CORAL
                "ocean", "deep_ocean" -> return BiomeArchetype.OCEANIC_TEMPERATE
                "cold_ocean", "deep_cold_ocean" -> return BiomeArchetype.OCEANIC_COLD
                "frozen_ocean", "deep_frozen_ocean", "frozen_river", "snowy_beach" -> return BiomeArchetype.FROZEN_OCEAN
                "beach" -> return BiomeArchetype.BEACH
                "river" -> return BiomeArchetype.RIVER
                "nether_wastes" -> return BiomeArchetype.NETHER_WASTES
                "crimson_forest" -> return BiomeArchetype.NETHER_CRIMSON
                "warped_forest" -> return BiomeArchetype.NETHER_WARPED
                "soul_sand_valley" -> return BiomeArchetype.NETHER_SOUL_VALLEY
                "basalt_deltas" -> return BiomeArchetype.NETHER_BASALT
                "the_end", "end_highlands", "end_midlands", "small_end_islands", "end_barrens" -> return BiomeArchetype.END
                "the_void" -> return BiomeArchetype.THE_VOID
            }
        }

        if (id.namespace == "betterend") {
            return BiomeArchetype.END
        }

        if (id.namespace == "betternether") {
            return when {
                path.contains("soul") || path.contains("bone") -> BiomeArchetype.NETHER_SOUL_VALLEY
                path.contains("crimson") || path.contains("wart") -> BiomeArchetype.NETHER_CRIMSON
                path.contains("warped") -> BiomeArchetype.NETHER_WARPED
                path.contains("delta") || path.contains("magma") -> BiomeArchetype.NETHER_BASALT
                else -> BiomeArchetype.NETHER_WASTES
            }
        }

        // Fallback for modded biomes or custom datapack biome paths + BiomeTags + climate
        return when {
            holder.`is`(BiomeTags.IS_END) -> BiomeArchetype.END
            holder.`is`(BiomeTags.IS_NETHER) -> when {
                path.contains("crimson") -> BiomeArchetype.NETHER_CRIMSON
                path.contains("warped") -> BiomeArchetype.NETHER_WARPED
                path.contains("soul") -> BiomeArchetype.NETHER_SOUL_VALLEY
                path.contains("basalt") -> BiomeArchetype.NETHER_BASALT
                else -> BiomeArchetype.NETHER_WASTES
            }
            path.contains("cherry") || path.contains("sakura") -> BiomeArchetype.CHERRY
            path.contains("crimson") -> BiomeArchetype.NETHER_CRIMSON
            path.contains("warped") -> BiomeArchetype.NETHER_WARPED
            path.contains("soul_sand") || path.contains("soul_valley") -> BiomeArchetype.NETHER_SOUL_VALLEY
            path.contains("basalt") -> BiomeArchetype.NETHER_BASALT
            path.contains("nether") -> BiomeArchetype.NETHER_WASTES
            path.contains("end") && !path.contains("meadow") -> BiomeArchetype.END
            path.contains("wooded_badlands") -> BiomeArchetype.WOODED_BADLANDS
            path.contains("badlands") || path.contains("mesa") || path.contains("canyon") -> BiomeArchetype.BADLANDS
            path.contains("desert") || path.contains("dune") -> BiomeArchetype.DESERT
            path.contains("mushroom") -> BiomeArchetype.MUSHROOM
            path.contains("deep_dark") || path.contains("sculk") -> BiomeArchetype.DEEP_DARK
            path.contains("dripstone") -> BiomeArchetype.DRIPSTONE_CAVE
            path.contains("lush") -> BiomeArchetype.LUSH_CAVE
            path.contains("bamboo") -> BiomeArchetype.BAMBOO_JUNGLE
            path.contains("jungle") || path.contains("rainforest") -> BiomeArchetype.JUNGLE
            path.contains("mangrove") -> BiomeArchetype.MANGROVE_SWAMP
            path.contains("swamp") || path.contains("marsh") || path.contains("bayou") -> BiomeArchetype.SWAMP
            path.contains("sunflower") -> BiomeArchetype.SUNFLOWER_PLAINS
            path.contains("meadow") -> BiomeArchetype.MEADOW
            path.contains("flower") -> BiomeArchetype.FLOWER_FOREST
            path.contains("dark_forest") || path.contains("spooky") -> BiomeArchetype.DARK_FOREST
            path.contains("windswept_savanna") -> BiomeArchetype.WINDSWEPT_SAVANNA
            path.contains("savanna") -> BiomeArchetype.SAVANNA
            path.contains("birch") -> BiomeArchetype.BIRCH
            path.contains("ice_spikes") -> BiomeArchetype.ICE_SPIKES
            path.contains("frozen_ocean") || path.contains("frozen_river") || path.contains("snowy_beach") -> BiomeArchetype.FROZEN_OCEAN
            path.contains("warm_ocean") || path.contains("coral") || path.contains("lukewarm_ocean") -> BiomeArchetype.OCEANIC_CORAL
            path.contains("cold_ocean") -> BiomeArchetype.OCEANIC_COLD
            path.contains("ocean") -> BiomeArchetype.OCEANIC_TEMPERATE
            path.contains("beach") -> BiomeArchetype.BEACH
            path.contains("river") -> BiomeArchetype.RIVER
            path.contains("old_growth") && path.contains("taiga") -> BiomeArchetype.OLD_GROWTH_TAIGA
            path.contains("snowy_taiga") || path.contains("grove") -> BiomeArchetype.SNOWY_TAIGA
            path.contains("snow") || path.contains("frozen") || path.contains("ice") || path.contains("glacier") -> BiomeArchetype.SNOWY_PEAK
            path.contains("stony") || path.contains("windswept") || path.contains("crag") -> BiomeArchetype.STONY_PEAK
            path.contains("taiga") || path.contains("pine") || path.contains("spruce") -> BiomeArchetype.TAIGA
            path.contains("plains") || path.contains("steppe") || path.contains("prairie") -> BiomeArchetype.PLAINS
            holder.`is`(BiomeTags.IS_NETHER) -> BiomeArchetype.NETHER_WASTES
            holder.`is`(BiomeTags.IS_END) -> BiomeArchetype.END
            holder.`is`(BiomeTags.IS_JUNGLE) -> BiomeArchetype.JUNGLE
            holder.`is`(BiomeTags.IS_BADLANDS) -> BiomeArchetype.BADLANDS
            holder.`is`(BiomeTags.IS_SAVANNA) -> BiomeArchetype.SAVANNA
            holder.`is`(BiomeTags.IS_TAIGA) -> BiomeArchetype.TAIGA
            holder.`is`(BiomeTags.IS_OCEAN) -> BiomeArchetype.OCEANIC_TEMPERATE
            holder.`is`(BiomeTags.IS_BEACH) -> BiomeArchetype.BEACH
            holder.`is`(BiomeTags.IS_RIVER) -> BiomeArchetype.RIVER
            holder.`is`(BiomeTags.IS_MOUNTAIN) -> if (temp <= 0.2f) BiomeArchetype.SNOWY_PEAK else BiomeArchetype.STONY_PEAK
            holder.`is`(BiomeTags.IS_FOREST) -> BiomeArchetype.FOREST
            temp <= 0.1f -> BiomeArchetype.SNOWY_PEAK
            temp <= 0.3f -> BiomeArchetype.TAIGA
            temp >= 1.5f -> BiomeArchetype.DESERT
            else -> BiomeArchetype.PLAINS
        }
    }

    private fun buildProfile(holder: Holder<Biome>, integrateBetterEnd: Boolean = true, integrateBetterNether: Boolean = true): BiomeProfile {
        val id = holder.unwrapKey().map { it.location() }.orElse(ResourceLocation.withDefaultNamespace("plains"))
        val arch = classifyArchetype(holder)

        val overworldOres = listOf(
            Blocks.COAL_ORE.defaultBlockState(),
            Blocks.IRON_ORE.defaultBlockState(),
            Blocks.COPPER_ORE.defaultBlockState(),
            Blocks.GOLD_ORE.defaultBlockState(),
            Blocks.EMERALD_ORE.defaultBlockState()
        )
        val netherOres = listOf(
            Blocks.NETHER_QUARTZ_ORE.defaultBlockState(),
            Blocks.NETHER_GOLD_ORE.defaultBlockState(),
            Blocks.ANCIENT_DEBRIS.defaultBlockState()
        )

        if (id.namespace == "betterend" && integrateBetterEnd && BetterModsCompat.hasBetterEnd) {
            val p = id.path
            val endStone = Blocks.END_STONE.defaultBlockState()
            val top = when {
                p.contains("amber") -> BetterModsCompat.stateOr("betterend", "amber_moss", endStone)
                p.contains("chorus") -> BetterModsCompat.stateOr("betterend", "chorus_nylium", endStone)
                p.contains("crystal") -> BetterModsCompat.stateOr("betterend", "crystal_moss", endStone)
                p.contains("blossoming") -> BetterModsCompat.stateOr("betterend", "pink_moss", endStone)
                p.contains("mushroom") -> BetterModsCompat.stateOr("betterend", "end_mycelium", endStone)
                p.contains("shadow") -> BetterModsCompat.stateOr("betterend", "shadow_grass", endStone)
                p.contains("lantern") || p.contains("glowing") || p.contains("umbrella") || p.contains("megalake") ->
                    BetterModsCompat.stateOr("betterend", "end_moss", endStone)
                p.contains("shrubland") -> BetterModsCompat.stateOr("betterend", "rutiscus", endStone)
                p.contains("neon") || p.contains("oasis") -> BetterModsCompat.stateOr("betterend", "end_moss", endStone)
                p.contains("dust") -> BetterModsCompat.stateOr("betterend", "endstone_dust", endStone)
                p.contains("sulphur") -> BetterModsCompat.stateOr("betterend", "sulphuric_rock", endStone)
                p.contains("umbra") -> BetterModsCompat.stateOr("betterend", "pallidium_full", endStone)
                p.contains("painted") -> BetterModsCompat.stateOr("betterend", "endstone_dust", endStone)
                p.contains("ice") -> Blocks.PACKED_ICE.defaultBlockState()
                else -> BetterModsCompat.stateOr("betterend", "end_moss", endStone)
            }
            val deep = when {
                p.contains("sulphur") -> BetterModsCompat.stateOr("betterend", "sulphuric_rock", endStone)
                p.contains("painted") -> BetterModsCompat.stateOr("betterend", "flavolite", endStone)
                p.contains("umbra") -> BetterModsCompat.stateOr("betterend", "umbralith", endStone)
                p.contains("crystal") -> BetterModsCompat.stateOr("betterend", "violecite", endStone)
                else -> endStone
            }
            val accent = when {
                p.contains("crystal") -> BetterModsCompat.stateOr("betterend", "aurora_crystal", deep)
                p.contains("sulphur") -> BetterModsCompat.stateOr("betterend", "brimstone", deep)
                p.contains("painted") -> BetterModsCompat.stateOr("betterend", "violecite", deep)
                else -> BetterModsCompat.stateOr("betterend", "flavolite", deep)
            }
            val allowWater = p.contains("megalake") || p.contains("mushroom") || p.contains("umbrella") ||
                p.contains("oasis") || p.contains("sulphur") || p.contains("lantern")
            val endOres = listOf(
                BetterModsCompat.stateOr("betterend", "ender_ore", endStone),
                BetterModsCompat.stateOr("betterend", "amber_ore", endStone),
                BetterModsCompat.stateOr("betterend", "thallasium_ore", endStone)
            )
            return BiomeProfile(
                arch,
                top,
                endStone,
                deep,
                endStone,
                accent,
                endOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState(),
                BetterModsCompat.stateOr("betterend", "umbrella_tree_membrane", Blocks.AIR.defaultBlockState()),
                Blocks.AIR.defaultBlockState(),
                emptyList(),
                emptyList(),
                BetterModsCompat.stateOr("betterend", "flavolite_bricks", Blocks.END_STONE_BRICKS.defaultBlockState()),
                accent,
                BetterModsCompat.stateOr("betterend", "end_lotus_planks", Blocks.END_STONE.defaultBlockState()),
                BetterModsCompat.stateOr("betterend", "end_lotus_fence", Blocks.END_STONE_BRICK_WALL.defaultBlockState()),
                Blocks.END_ROD.defaultBlockState(),
                listOf(EntityType.ENDERMAN),
                allowWater = allowWater,
                allowLava = false,
                allowHanging = false,
                subThickness = 1
            )
        }

        if (id.namespace == "betternether" && integrateBetterNether && BetterModsCompat.hasBetterNether) {
            val p = id.path
            val netherrack = Blocks.NETHERRACK.defaultBlockState()
            val top = when {
                p.contains("jungle") -> BetterModsCompat.stateOr("betternether", "jungle_grass", netherrack)
                p.contains("mushroom") || p.contains("fungi") -> BetterModsCompat.stateOr("betternether", "nether_mycelium", netherrack)
                p.contains("swamp") -> BetterModsCompat.stateOr("betternether", "swampland_grass", netherrack)
                p.contains("grasslands") -> BetterModsCompat.stateOr("betternether", "netherrack_moss", netherrack)
                p.contains("gravel") -> Blocks.GRAVEL.defaultBlockState()
                p.contains("soul") -> Blocks.SOUL_SOIL.defaultBlockState()
                p.contains("bone") -> Blocks.SOUL_SAND.defaultBlockState()
                p.contains("crimson") -> Blocks.CRIMSON_NYLIUM.defaultBlockState()
                p.contains("warped") -> Blocks.WARPED_NYLIUM.defaultBlockState()
                p.contains("wart") -> Blocks.NETHER_WART_BLOCK.defaultBlockState()
                p.contains("delta") -> Blocks.BASALT.defaultBlockState()
                p.contains("magma") -> Blocks.NETHERRACK.defaultBlockState()
                else -> BetterModsCompat.stateOr("betternether", "netherrack_moss", netherrack)
            }
            val sub = if (p.contains("bone") || p.contains("soul")) Blocks.SOUL_SOIL.defaultBlockState()
            else if (p.contains("gravel")) Blocks.GRAVEL.defaultBlockState()
            else if (p.contains("delta")) Blocks.BLACKSTONE.defaultBlockState()
            else netherrack
            val bnOres = netherOres + BetterModsCompat.stateOr("betternether", "cincinnasite_ore", Blocks.NETHER_GOLD_ORE.defaultBlockState())
            return BiomeProfile(
                arch,
                top,
                sub,
                netherrack,
                netherrack,
                if (p.contains("magma")) Blocks.MAGMA_BLOCK.defaultBlockState() else Blocks.BASALT.defaultBlockState(),
                bnOres,
                Blocks.LAVA.defaultBlockState(),
                Blocks.ORANGE_STAINED_GLASS.defaultBlockState(),
                Blocks.WEEPING_VINES.defaultBlockState(),
                Blocks.WEEPING_VINES_PLANT.defaultBlockState(),
                emptyList(),
                listOf(Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState()),
                BetterModsCompat.stateOr("betternether", "cincinnasite_bricks", Blocks.NETHER_BRICKS.defaultBlockState()),
                Blocks.GILDED_BLACKSTONE.defaultBlockState(),
                BetterModsCompat.stateOr("betternether", "stalagnate_planks", Blocks.CRIMSON_PLANKS.defaultBlockState()),
                BetterModsCompat.stateOr("betternether", "stalagnate_fence", Blocks.NETHER_BRICK_FENCE.defaultBlockState()),
                Blocks.GLOWSTONE.defaultBlockState(),
                listOf(EntityType.STRIDER, EntityType.PIGLIN),
                allowWater = false,
                allowLava = true,
                allowHanging = p.contains("jungle") || p.contains("crimson") || p.contains("upside_down"),
                subThickness = if (p.contains("gravel") || p.contains("soul") || p.contains("delta")) 2 else 1
            )
        }

        return when (arch) {
            BiomeArchetype.CHERRY -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.PINK_PETALS.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(Blocks.PINK_PETALS.defaultBlockState(), Blocks.ALLIUM.defaultBlockState(), Blocks.LILY_OF_THE_VALLEY.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                Blocks.CHERRY_PLANKS.defaultBlockState(),
                Blocks.CHERRY_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.SHEEP, EntityType.BEE, EntityType.RABBIT)
            )
            BiomeArchetype.SNOWY_PEAK -> BiomeProfile(
                arch,
                Blocks.SNOW_BLOCK.defaultBlockState(),
                Blocks.SNOW_BLOCK.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.PACKED_ICE.defaultBlockState(),
                overworldOres + Blocks.DIAMOND_ORE.defaultBlockState(),
                Blocks.WATER.defaultBlockState(),
                Blocks.ICE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                listOf(Blocks.SNOW.defaultBlockState()),
                listOf(Blocks.SNOW.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.CALCITE.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.GOAT, EntityType.FOX, EntityType.RABBIT),
                snowCover = true,
                subThickness = 1
            )
            BiomeArchetype.DESERT -> BiomeProfile(
                arch,
                Blocks.SAND.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.DEAD_BUSH.defaultBlockState(),
                listOf(Blocks.DEAD_BUSH.defaultBlockState()),
                listOf(Blocks.DEAD_BUSH.defaultBlockState()),
                Blocks.CUT_SANDSTONE.defaultBlockState(),
                Blocks.CHISELED_SANDSTONE.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.CAMEL, EntityType.RABBIT),
                allowHanging = false,
                subThickness = 2
            )
            BiomeArchetype.BADLANDS -> BiomeProfile(
                arch,
                Blocks.RED_SAND.defaultBlockState(),
                Blocks.TERRACOTTA.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                listOf(Blocks.GOLD_ORE.defaultBlockState(), Blocks.COPPER_ORE.defaultBlockState()),
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                listOf(Blocks.DEAD_BUSH.defaultBlockState()),
                listOf(Blocks.DEAD_BUSH.defaultBlockState()),
                Blocks.RED_SANDSTONE.defaultBlockState(),
                Blocks.ORANGE_TERRACOTTA.defaultBlockState(),
                Blocks.ACACIA_PLANKS.defaultBlockState(),
                Blocks.ACACIA_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.ARMADILLO, EntityType.RABBIT),
                allowHanging = false,
                subThickness = 8
            )
            BiomeArchetype.JUNGLE -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.FERN.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(Blocks.CORNFLOWER.defaultBlockState(), Blocks.POPPY.defaultBlockState()),
                Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                Blocks.JUNGLE_PLANKS.defaultBlockState(),
                Blocks.JUNGLE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.PARROT, EntityType.OCELOT, EntityType.PANDA)
            )
            BiomeArchetype.SWAMP -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState(), Blocks.FERN.defaultBlockState()),
                listOf(Blocks.BLUE_ORCHID.defaultBlockState()),
                Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                Blocks.MUD_BRICKS.defaultBlockState(),
                Blocks.MANGROVE_PLANKS.defaultBlockState(),
                Blocks.MANGROVE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.FROG, EntityType.TURTLE)
            )
            BiomeArchetype.MUSHROOM -> BiomeProfile(
                arch,
                Blocks.MYCELIUM.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState()),
                listOf(Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.GLOWSTONE.defaultBlockState(),
                listOf(EntityType.MOOSHROOM)
            )
            BiomeArchetype.LUSH_CAVE -> BiomeProfile(
                arch,
                Blocks.MOSS_BLOCK.defaultBlockState(),
                Blocks.CLAY.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres + Blocks.DIAMOND_ORE.defaultBlockState(),
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.MOSS_CARPET.defaultBlockState(), Blocks.AZALEA.defaultBlockState(), Blocks.FLOWERING_AZALEA.defaultBlockState()),
                listOf(Blocks.FLOWERING_AZALEA.defaultBlockState()),
                Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.SEA_LANTERN.defaultBlockState(),
                listOf(EntityType.AXOLOTL, EntityType.GLOW_SQUID),
                subThickness = 1
            )
            BiomeArchetype.DEEP_DARK -> BiomeProfile(
                arch,
                Blocks.SCULK.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                listOf(Blocks.DIAMOND_ORE.defaultBlockState(), Blocks.EMERALD_ORE.defaultBlockState()),
                Blocks.WATER.defaultBlockState(),
                Blocks.TINTED_GLASS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                listOf(Blocks.SCULK_VEIN.defaultBlockState()),
                listOf(Blocks.SCULK_SENSOR.defaultBlockState()),
                Blocks.DEEPSLATE_BRICKS.defaultBlockState(),
                Blocks.CHISELED_DEEPSLATE.defaultBlockState(),
                Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                Blocks.DARK_OAK_FENCE.defaultBlockState(),
                Blocks.SOUL_LANTERN.defaultBlockState(),
                emptyList(),
                allowHanging = false,
                subThickness = 1
            )
            BiomeArchetype.NETHER_CRIMSON -> BiomeProfile(
                arch,
                Blocks.CRIMSON_NYLIUM.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                netherOres,
                Blocks.LAVA.defaultBlockState(),
                Blocks.ORANGE_STAINED_GLASS.defaultBlockState(),
                Blocks.WEEPING_VINES.defaultBlockState(),
                Blocks.WEEPING_VINES_PLANT.defaultBlockState(),
                listOf(Blocks.CRIMSON_ROOTS.defaultBlockState(), Blocks.CRIMSON_FUNGUS.defaultBlockState()),
                listOf(Blocks.CRIMSON_FUNGUS.defaultBlockState()),
                Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState(),
                Blocks.GILDED_BLACKSTONE.defaultBlockState(),
                Blocks.CRIMSON_PLANKS.defaultBlockState(),
                Blocks.CRIMSON_FENCE.defaultBlockState(),
                Blocks.SHROOMLIGHT.defaultBlockState(),
                listOf(EntityType.STRIDER, EntityType.PIGLIN),
                allowWater = false,
                allowLava = true,
                allowHanging = true,
                subThickness = 0
            )
            BiomeArchetype.NETHER_WARPED -> BiomeProfile(
                arch,
                Blocks.WARPED_NYLIUM.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                netherOres,
                Blocks.LAVA.defaultBlockState(),
                Blocks.CYAN_STAINED_GLASS.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                listOf(Blocks.WARPED_ROOTS.defaultBlockState(), Blocks.NETHER_SPROUTS.defaultBlockState(), Blocks.TWISTING_VINES.defaultBlockState(), Blocks.WARPED_FUNGUS.defaultBlockState()),
                listOf(Blocks.WARPED_FUNGUS.defaultBlockState()),
                Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState(),
                Blocks.GILDED_BLACKSTONE.defaultBlockState(),
                Blocks.WARPED_PLANKS.defaultBlockState(),
                Blocks.WARPED_FENCE.defaultBlockState(),
                Blocks.SHROOMLIGHT.defaultBlockState(),
                listOf(EntityType.STRIDER, EntityType.ENDERMAN),
                allowWater = false,
                allowLava = true,
                allowHanging = false,
                subThickness = 0
            )
            BiomeArchetype.NETHER_BASALT -> BiomeProfile(
                arch,
                Blocks.BASALT.defaultBlockState(),
                Blocks.BLACKSTONE.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.BLACKSTONE.defaultBlockState(),
                netherOres + Blocks.MAGMA_BLOCK.defaultBlockState(),
                Blocks.LAVA.defaultBlockState(),
                Blocks.ORANGE_STAINED_GLASS.defaultBlockState(),
                Blocks.BASALT.defaultBlockState(),
                Blocks.BASALT.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState(),
                Blocks.GILDED_BLACKSTONE.defaultBlockState(),
                Blocks.BLACKSTONE.defaultBlockState(),
                Blocks.NETHER_BRICK_FENCE.defaultBlockState(),
                Blocks.SOUL_LANTERN.defaultBlockState(),
                listOf(EntityType.STRIDER, EntityType.MAGMA_CUBE),
                allowWater = false,
                allowLava = true,
                allowHanging = false,
                subThickness = 2
            )
            BiomeArchetype.END -> BiomeProfile(
                arch,
                Blocks.END_STONE.defaultBlockState(),
                Blocks.END_STONE.defaultBlockState(),
                Blocks.END_STONE.defaultBlockState(),
                Blocks.END_STONE.defaultBlockState(),
                Blocks.END_STONE.defaultBlockState(),
                emptyList(),
                Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.END_STONE_BRICKS.defaultBlockState(),
                Blocks.END_STONE.defaultBlockState(),
                Blocks.END_STONE.defaultBlockState(),
                Blocks.END_STONE_BRICK_WALL.defaultBlockState(),
                Blocks.END_ROD.defaultBlockState(),
                listOf(EntityType.ENDERMAN),
                allowWater = false,
                allowHanging = false,
                subThickness = 0
            )
            BiomeArchetype.TAIGA -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.FERN.defaultBlockState(), Blocks.SWEET_BERRY_BUSH.defaultBlockState()),
                listOf(Blocks.FERN.defaultBlockState(), Blocks.DANDELION.defaultBlockState()),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.FOX, EntityType.WOLF, EntityType.RABBIT)
            )
            BiomeArchetype.BIRCH -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(Blocks.LILY_OF_THE_VALLEY.defaultBlockState(), Blocks.DANDELION.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                Blocks.BIRCH_PLANKS.defaultBlockState(),
                Blocks.BIRCH_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.BEE, EntityType.SHEEP, EntityType.CHICKEN)
            )
            BiomeArchetype.SAVANNA -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(Blocks.POPPY.defaultBlockState(), Blocks.DANDELION.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.ACACIA_PLANKS.defaultBlockState(),
                Blocks.ACACIA_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.LLAMA, EntityType.HORSE, EntityType.ARMADILLO)
            )
            BiomeArchetype.PLAINS -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState(), Blocks.TALL_GRASS.defaultBlockState()),
                listOf(Blocks.POPPY.defaultBlockState(), Blocks.DANDELION.defaultBlockState(), Blocks.AZURE_BLUET.defaultBlockState(), Blocks.OXEYE_DAISY.defaultBlockState()),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.HORSE, EntityType.COW, EntityType.SHEEP, EntityType.PIG)
            )
            BiomeArchetype.SUNFLOWER_PLAINS -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState(), Blocks.SUNFLOWER.defaultBlockState()),
                listOf(Blocks.SUNFLOWER.defaultBlockState(), Blocks.DANDELION.defaultBlockState(), Blocks.POPPY.defaultBlockState()),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.BEE, EntityType.HORSE, EntityType.SHEEP)
            )
            BiomeArchetype.MEADOW -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres + Blocks.EMERALD_ORE.defaultBlockState(),
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState(), Blocks.TALL_GRASS.defaultBlockState()),
                listOf(Blocks.CORNFLOWER.defaultBlockState(), Blocks.ALLIUM.defaultBlockState(), Blocks.AZURE_BLUET.defaultBlockState(), Blocks.OXEYE_DAISY.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.CALCITE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.DONKEY, EntityType.SHEEP, EntityType.RABBIT, EntityType.BEE)
            )
            BiomeArchetype.FLOWER_FOREST -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(
                    Blocks.ALLIUM.defaultBlockState(), Blocks.RED_TULIP.defaultBlockState(),
                    Blocks.ORANGE_TULIP.defaultBlockState(), Blocks.PINK_TULIP.defaultBlockState(),
                    Blocks.WHITE_TULIP.defaultBlockState(), Blocks.LILY_OF_THE_VALLEY.defaultBlockState(),
                    Blocks.PEONY.defaultBlockState(), Blocks.ROSE_BUSH.defaultBlockState()
                ),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.BIRCH_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.BEE, EntityType.RABBIT, EntityType.SHEEP)
            )
            BiomeArchetype.DARK_FOREST -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState(), Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState()),
                listOf(Blocks.ROSE_BUSH.defaultBlockState(), Blocks.LILY_OF_THE_VALLEY.defaultBlockState()),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.DARK_OAK_LOG.defaultBlockState(),
                Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                Blocks.DARK_OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.FOX, EntityType.WOLF)
            )
            BiomeArchetype.OLD_GROWTH_TAIGA -> BiomeProfile(
                arch,
                Blocks.PODZOL.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.FERN.defaultBlockState(), Blocks.LARGE_FERN.defaultBlockState(), Blocks.DEAD_BUSH.defaultBlockState()),
                listOf(Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState()),
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.WOLF, EntityType.FOX, EntityType.RABBIT)
            )
            BiomeArchetype.SNOWY_TAIGA, BiomeArchetype.SNOWY_PLAINS -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.ICE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                listOf(Blocks.SNOW.defaultBlockState()),
                listOf(Blocks.SNOW.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.SPRUCE_LOG.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.FOX, EntityType.RABBIT, EntityType.POLAR_BEAR),
                snowCover = true
            )
            BiomeArchetype.ICE_SPIKES -> BiomeProfile(
                arch,
                Blocks.SNOW_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.ICE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                listOf(Blocks.SNOW.defaultBlockState()),
                emptyList(),
                Blocks.PACKED_ICE.defaultBlockState(),
                Blocks.BLUE_ICE.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.POLAR_BEAR, EntityType.RABBIT),
                snowCover = true,
                subThickness = 2
            )
            BiomeArchetype.STONY_PEAK, BiomeArchetype.STONY_GRAVEL -> BiomeProfile(
                arch,
                if (arch == BiomeArchetype.STONY_GRAVEL) Blocks.GRAVEL.defaultBlockState() else Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                if (arch == BiomeArchetype.STONY_PEAK) Blocks.CALCITE.defaultBlockState() else Blocks.STONE.defaultBlockState(),
                overworldOres + Blocks.EMERALD_ORE.defaultBlockState(),
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.ANDESITE.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.GOAT, EntityType.LLAMA),
                subThickness = 1
            )
            BiomeArchetype.WINDSWEPT_SAVANNA -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(Blocks.POPPY.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.ACACIA_PLANKS.defaultBlockState(),
                Blocks.ACACIA_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.LLAMA, EntityType.ARMADILLO)
            )
            BiomeArchetype.WOODED_BADLANDS -> BiomeProfile(
                arch,
                Blocks.RED_SAND.defaultBlockState(),
                Blocks.TERRACOTTA.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                listOf(Blocks.GOLD_ORE.defaultBlockState(), Blocks.COPPER_ORE.defaultBlockState()),
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.DEAD_BUSH.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(Blocks.DEAD_BUSH.defaultBlockState()),
                Blocks.RED_SANDSTONE.defaultBlockState(),
                Blocks.ORANGE_TERRACOTTA.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.ARMADILLO, EntityType.RABBIT),
                allowHanging = false,
                subThickness = 8
            )
            BiomeArchetype.BAMBOO_JUNGLE -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.FERN.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState()),
                listOf(Blocks.CORNFLOWER.defaultBlockState(), Blocks.POPPY.defaultBlockState()),
                Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                Blocks.BAMBOO_MOSAIC.defaultBlockState(),
                Blocks.BAMBOO_PLANKS.defaultBlockState(),
                Blocks.BAMBOO_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.PANDA, EntityType.PARROT, EntityType.OCELOT)
            )
            BiomeArchetype.MANGROVE_SWAMP -> BiomeProfile(
                arch,
                Blocks.MUD.defaultBlockState(),
                Blocks.MUD.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.MOSS_CARPET.defaultBlockState(), Blocks.FERN.defaultBlockState()),
                emptyList(),
                Blocks.MUD_BRICKS.defaultBlockState(),
                Blocks.MANGROVE_ROOTS.defaultBlockState(),
                Blocks.MANGROVE_PLANKS.defaultBlockState(),
                Blocks.MANGROVE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.FROG),
                subThickness = 3
            )
            BiomeArchetype.DRIPSTONE_CAVE -> BiomeProfile(
                arch,
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.DRIPSTONE_BLOCK.defaultBlockState(),
                listOf(Blocks.COPPER_ORE.defaultBlockState(), Blocks.IRON_ORE.defaultBlockState(), Blocks.GOLD_ORE.defaultBlockState()),
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.DRIPSTONE_BLOCK.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.GLOW_SQUID),
                subThickness = 0
            )
            BiomeArchetype.BEACH -> BiomeProfile(
                arch,
                Blocks.SAND.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.TURTLE),
                subThickness = 2
            )
            BiomeArchetype.RIVER -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState()),
                emptyList(),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.SALMON, EntityType.SQUID)
            )
            BiomeArchetype.OCEANIC_TEMPERATE, BiomeArchetype.OCEANIC_COLD -> BiomeProfile(
                arch,
                if (arch == BiomeArchetype.OCEANIC_COLD) Blocks.GRAVEL.defaultBlockState() else Blocks.SAND.defaultBlockState(),
                if (arch == BiomeArchetype.OCEANIC_COLD) Blocks.GRAVEL.defaultBlockState() else Blocks.SAND.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.PRISMARINE_BRICKS.defaultBlockState(),
                Blocks.DARK_PRISMARINE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.SEA_LANTERN.defaultBlockState(),
                listOf(EntityType.DOLPHIN, EntityType.COD, EntityType.SQUID),
                allowHanging = false,
                isOceanBasin = true,
                subThickness = 2
            )
            BiomeArchetype.FROZEN_OCEAN -> BiomeProfile(
                arch,
                Blocks.GRAVEL.defaultBlockState(),
                Blocks.GRAVEL.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.ICE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.PRISMARINE_BRICKS.defaultBlockState(),
                Blocks.PACKED_ICE.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.SEA_LANTERN.defaultBlockState(),
                listOf(EntityType.POLAR_BEAR, EntityType.SALMON),
                allowHanging = false,
                isOceanBasin = true,
                subThickness = 2
            )
            BiomeArchetype.NETHER_WASTES -> BiomeProfile(
                arch,
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                netherOres + Blocks.MAGMA_BLOCK.defaultBlockState(),
                Blocks.LAVA.defaultBlockState(),
                Blocks.ORANGE_STAINED_GLASS.defaultBlockState(),
                Blocks.GLOWSTONE.defaultBlockState(),
                Blocks.GLOWSTONE.defaultBlockState(),
                emptyList(),
                listOf(Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState()),
                Blocks.NETHER_BRICKS.defaultBlockState(),
                Blocks.GLOWSTONE.defaultBlockState(),
                Blocks.CRIMSON_PLANKS.defaultBlockState(),
                Blocks.NETHER_BRICK_FENCE.defaultBlockState(),
                Blocks.GLOWSTONE.defaultBlockState(),
                listOf(EntityType.STRIDER, EntityType.PIGLIN),
                allowWater = false,
                allowLava = true,
                allowHanging = true,
                subThickness = 0
            )
            BiomeArchetype.NETHER_SOUL_VALLEY -> BiomeProfile(
                arch,
                Blocks.SOUL_SAND.defaultBlockState(),
                Blocks.SOUL_SOIL.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.NETHERRACK.defaultBlockState(),
                Blocks.BASALT.defaultBlockState(),
                netherOres,
                Blocks.LAVA.defaultBlockState(),
                Blocks.CYAN_STAINED_GLASS.defaultBlockState(),
                Blocks.BASALT.defaultBlockState(),
                Blocks.BASALT.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState(),
                Blocks.BONE_BLOCK.defaultBlockState(),
                Blocks.BLACKSTONE.defaultBlockState(),
                Blocks.NETHER_BRICK_FENCE.defaultBlockState(),
                Blocks.SOUL_LANTERN.defaultBlockState(),
                listOf(EntityType.STRIDER, EntityType.SKELETON),
                allowWater = false,
                allowLava = true,
                allowHanging = false,
                subThickness = 3
            )
            BiomeArchetype.THE_VOID -> BiomeProfile(
                arch,
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                emptyList(),
                Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                emptyList(),
                allowWater = false,
                allowHanging = false,
                subThickness = 0
            )
            BiomeArchetype.OCEANIC_CORAL -> BiomeProfile(
                arch,
                Blocks.SAND.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                emptyList(),
                emptyList(),
                Blocks.PRISMARINE_BRICKS.defaultBlockState(),
                Blocks.DARK_PRISMARINE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.SEA_LANTERN.defaultBlockState(),
                listOf(EntityType.TROPICAL_FISH, EntityType.TURTLE, EntityType.DOLPHIN),
                allowHanging = false,
                isOceanBasin = true,
                subThickness = 2
            )
            BiomeArchetype.FOREST -> BiomeProfile(
                arch,
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.WATER.defaultBlockState(),
                Blocks.WHITE_STAINED_GLASS.defaultBlockState(),
                Blocks.VINE.defaultBlockState(),
                Blocks.HANGING_ROOTS.defaultBlockState(),
                listOf(Blocks.SHORT_GRASS.defaultBlockState(), Blocks.FERN.defaultBlockState()),
                listOf(Blocks.POPPY.defaultBlockState(), Blocks.DANDELION.defaultBlockState(), Blocks.CORNFLOWER.defaultBlockState()),
                Blocks.STONE_BRICKS.defaultBlockState(),
                Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                listOf(EntityType.COW, EntityType.SHEEP, EntityType.BEE, EntityType.FOX)
            )
        }
    }

    private fun buildFloatingRingCore(
        center: BlockPos,
        prof: BiomeProfile,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>
    ) {
        val cy = center.y + 3
        for (dx in -2..2) {
            for (dy in -3..3) {
                for (dz in -2..2) {
                    val d = abs(dx) + abs(dy) * 0.7 + abs(dz)
                    if (d <= 2.6) {
                        val p = BlockPos(center.x + dx, cy + dy, center.z + dz)
                        if (d <= 1.2) {
                            stage1[p] = prof.structLight
                        } else {
                            stage0[p] = Blocks.AMETHYST_BLOCK.defaultBlockState()
                        }
                    }
                }
            }
        }
    }

    private fun findNearestRimPoint(
        center: BlockPos,
        fromDx: Double,
        fromDz: Double,
        toDx: Double,
        toDz: Double,
        topGrid: Map<Long, Int>
    ): BlockPos? {
        val dirX = toDx - fromDx
        val dirZ = toDz - fromDz
        val len = hypot(dirX, dirZ).coerceAtLeast(1.0)
        val ux = dirX / len
        val uz = dirZ / len
        var best: BlockPos? = null
        var seenOriginSolid = false
        var gapCount = 0
        for (step in 0..len.toInt()) {
            val wx = (center.x + fromDx + ux * step).roundToInt()
            val wz = (center.z + fromDz + uz * step).roundToInt()
            val y = topGrid[packXZ(wx, wz)]
            if (y != null) {
                seenOriginSolid = true
                gapCount = 0
                best = BlockPos(wx, y, wz)
            } else if (seenOriginSolid) {
                gapCount++
                if (gapCount >= 2) break
            }
        }
        return best
    }

    private data class PathPalette(
        val deckMain: BlockState,
        val deckAged: BlockState,
        val deckAccent: BlockState,
        val slabMain: BlockState,
        val slabAged: BlockState,
        val stairMain: BlockState,
        val stairAged: BlockState,
        val railMain: BlockState,
        val railAlt: BlockState,
        val pillarBase: BlockState,
        val pillarShaft: BlockState,
        val beam: BlockState,
        val lantern: BlockState,
        val hangingLantern: BlockState,
        val leafAccent: BlockState,
        val useMossCarpets: Boolean
    )

    private fun buildPathPalette(material: SkyPathMaterial, prof: BiomeProfile): PathPalette {
        val isDarkOrNether = prof.archetype == BiomeArchetype.DEEP_DARK ||
            prof.archetype == BiomeArchetype.NETHER_WASTES ||
            prof.archetype == BiomeArchetype.NETHER_CRIMSON ||
            prof.archetype == BiomeArchetype.NETHER_WARPED ||
            prof.archetype == BiomeArchetype.NETHER_SOUL_VALLEY ||
            prof.archetype == BiomeArchetype.NETHER_BASALT
        val isSnowy = prof.snowCover || prof.archetype == BiomeArchetype.FROZEN_OCEAN ||
            prof.archetype == BiomeArchetype.SNOWY_PEAK || prof.archetype == BiomeArchetype.ICE_SPIKES
        val lantern = if (isDarkOrNether || isSnowy) Blocks.SOUL_LANTERN.defaultBlockState() else Blocks.LANTERN.defaultBlockState()
        val hangingLantern = lantern.setValue(LanternBlock.HANGING, true)
        val leafAccent = when (prof.archetype) {
            BiomeArchetype.CHERRY -> Blocks.CHERRY_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
            BiomeArchetype.NETHER_CRIMSON -> Blocks.NETHER_WART_BLOCK.defaultBlockState()
            BiomeArchetype.NETHER_WARPED -> Blocks.WARPED_WART_BLOCK.defaultBlockState()
            BiomeArchetype.MUSHROOM -> Blocks.MOSS_BLOCK.defaultBlockState()
            else -> Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
        }

        if (material == SkyPathMaterial.STONE) {
            return when {
                prof.archetype == BiomeArchetype.DEEP_DARK || prof.archetype == BiomeArchetype.NETHER_SOUL_VALLEY ||
                    prof.archetype == BiomeArchetype.NETHER_BASALT -> PathPalette(
                    deckMain = Blocks.DEEPSLATE_BRICKS.defaultBlockState(),
                    deckAged = Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState(),
                    deckAccent = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState(),
                    slabMain = Blocks.DEEPSLATE_BRICK_SLAB.defaultBlockState(),
                    slabAged = Blocks.POLISHED_BLACKSTONE_BRICK_SLAB.defaultBlockState(),
                    stairMain = Blocks.DEEPSLATE_BRICK_STAIRS.defaultBlockState(),
                    stairAged = Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS.defaultBlockState(),
                    railMain = Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState(),
                    railAlt = Blocks.POLISHED_BLACKSTONE_BRICK_WALL.defaultBlockState(),
                    pillarBase = Blocks.CHISELED_POLISHED_BLACKSTONE.defaultBlockState(),
                    pillarShaft = Blocks.POLISHED_BLACKSTONE_BRICK_WALL.defaultBlockState(),
                    beam = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState(),
                    lantern = lantern,
                    hangingLantern = hangingLantern,
                    leafAccent = leafAccent,
                    useMossCarpets = false
                )
                else -> PathPalette(
                    deckMain = Blocks.STONE_BRICKS.defaultBlockState(),
                    deckAged = Blocks.MOSSY_STONE_BRICKS.defaultBlockState(),
                    deckAccent = Blocks.CRACKED_STONE_BRICKS.defaultBlockState(),
                    slabMain = Blocks.STONE_BRICK_SLAB.defaultBlockState(),
                    slabAged = Blocks.MOSSY_STONE_BRICK_SLAB.defaultBlockState(),
                    stairMain = Blocks.STONE_BRICK_STAIRS.defaultBlockState(),
                    stairAged = Blocks.MOSSY_STONE_BRICK_STAIRS.defaultBlockState(),
                    railMain = Blocks.MOSSY_STONE_BRICK_WALL.defaultBlockState(),
                    railAlt = Blocks.STONE_BRICK_WALL.defaultBlockState(),
                    pillarBase = Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                    pillarShaft = Blocks.MOSSY_STONE_BRICK_WALL.defaultBlockState(),
                    beam = Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                    lantern = lantern,
                    hangingLantern = hangingLantern,
                    leafAccent = leafAccent,
                    useMossCarpets = !isSnowy && !isDarkOrNether
                )
            }
        }

        // Weathered Wood palette harmonized with island biome
        return when (prof.archetype) {
            BiomeArchetype.CHERRY -> PathPalette(
                deckMain = Blocks.CHERRY_PLANKS.defaultBlockState(),
                deckAged = Blocks.SPRUCE_PLANKS.defaultBlockState(),
                deckAccent = Blocks.STRIPPED_CHERRY_LOG.defaultBlockState(),
                slabMain = Blocks.CHERRY_SLAB.defaultBlockState(),
                slabAged = Blocks.SPRUCE_SLAB.defaultBlockState(),
                stairMain = Blocks.CHERRY_STAIRS.defaultBlockState(),
                stairAged = Blocks.SPRUCE_STAIRS.defaultBlockState(),
                railMain = Blocks.CHERRY_FENCE.defaultBlockState(),
                railAlt = Blocks.SPRUCE_FENCE.defaultBlockState(),
                pillarBase = Blocks.CHERRY_LOG.defaultBlockState(),
                pillarShaft = Blocks.CHERRY_FENCE.defaultBlockState(),
                beam = Blocks.STRIPPED_CHERRY_LOG.defaultBlockState(),
                lantern = lantern,
                hangingLantern = hangingLantern,
                leafAccent = leafAccent,
                useMossCarpets = true
            )
            BiomeArchetype.TAIGA, BiomeArchetype.OLD_GROWTH_TAIGA, BiomeArchetype.SNOWY_TAIGA,
            BiomeArchetype.SNOWY_PLAINS, BiomeArchetype.SNOWY_PEAK, BiomeArchetype.ICE_SPIKES -> PathPalette(
                deckMain = Blocks.SPRUCE_PLANKS.defaultBlockState(),
                deckAged = Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                deckAccent = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState(),
                slabMain = Blocks.SPRUCE_SLAB.defaultBlockState(),
                slabAged = Blocks.DARK_OAK_SLAB.defaultBlockState(),
                stairMain = Blocks.SPRUCE_STAIRS.defaultBlockState(),
                stairAged = Blocks.DARK_OAK_STAIRS.defaultBlockState(),
                railMain = Blocks.SPRUCE_FENCE.defaultBlockState(),
                railAlt = Blocks.DARK_OAK_FENCE.defaultBlockState(),
                pillarBase = Blocks.SPRUCE_LOG.defaultBlockState(),
                pillarShaft = Blocks.SPRUCE_FENCE.defaultBlockState(),
                beam = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState(),
                lantern = lantern,
                hangingLantern = hangingLantern,
                leafAccent = leafAccent,
                useMossCarpets = !isSnowy
            )
            BiomeArchetype.NETHER_CRIMSON -> PathPalette(
                deckMain = Blocks.CRIMSON_PLANKS.defaultBlockState(),
                deckAged = Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                deckAccent = Blocks.STRIPPED_CRIMSON_STEM.defaultBlockState(),
                slabMain = Blocks.CRIMSON_SLAB.defaultBlockState(),
                slabAged = Blocks.BLACKSTONE_SLAB.defaultBlockState(),
                stairMain = Blocks.CRIMSON_STAIRS.defaultBlockState(),
                stairAged = Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS.defaultBlockState(),
                railMain = Blocks.CRIMSON_FENCE.defaultBlockState(),
                railAlt = Blocks.NETHER_BRICK_FENCE.defaultBlockState(),
                pillarBase = Blocks.CRIMSON_STEM.defaultBlockState(),
                pillarShaft = Blocks.CRIMSON_FENCE.defaultBlockState(),
                beam = Blocks.STRIPPED_CRIMSON_STEM.defaultBlockState(),
                lantern = lantern,
                hangingLantern = hangingLantern,
                leafAccent = leafAccent,
                useMossCarpets = false
            )
            BiomeArchetype.NETHER_WARPED -> PathPalette(
                deckMain = Blocks.WARPED_PLANKS.defaultBlockState(),
                deckAged = Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                deckAccent = Blocks.STRIPPED_WARPED_STEM.defaultBlockState(),
                slabMain = Blocks.WARPED_SLAB.defaultBlockState(),
                slabAged = Blocks.BLACKSTONE_SLAB.defaultBlockState(),
                stairMain = Blocks.WARPED_STAIRS.defaultBlockState(),
                stairAged = Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS.defaultBlockState(),
                railMain = Blocks.WARPED_FENCE.defaultBlockState(),
                railAlt = Blocks.NETHER_BRICK_FENCE.defaultBlockState(),
                pillarBase = Blocks.WARPED_STEM.defaultBlockState(),
                pillarShaft = Blocks.WARPED_FENCE.defaultBlockState(),
                beam = Blocks.STRIPPED_WARPED_STEM.defaultBlockState(),
                lantern = lantern,
                hangingLantern = hangingLantern,
                leafAccent = leafAccent,
                useMossCarpets = false
            )
            BiomeArchetype.END -> PathPalette(
                deckMain = BetterModsCompat.stateOr("betterend", "end_lotus_planks", Blocks.END_STONE_BRICKS.defaultBlockState()),
                deckAged = BetterModsCompat.stateOr("betterend", "flavolite_bricks", Blocks.PURPUR_BLOCK.defaultBlockState()),
                deckAccent = BetterModsCompat.stateOr("betterend", "end_lotus_stripped_log", Blocks.CHISELED_STONE_BRICKS.defaultBlockState()),
                slabMain = BetterModsCompat.stateOr("betterend", "end_lotus_slab", Blocks.END_STONE_BRICK_SLAB.defaultBlockState()),
                slabAged = BetterModsCompat.stateOr("betterend", "flavolite_bricks_slab", Blocks.PURPUR_SLAB.defaultBlockState()),
                stairMain = BetterModsCompat.stateOr("betterend", "end_lotus_stairs", Blocks.END_STONE_BRICK_STAIRS.defaultBlockState()),
                stairAged = BetterModsCompat.stateOr("betterend", "flavolite_bricks_stairs", Blocks.PURPUR_STAIRS.defaultBlockState()),
                railMain = BetterModsCompat.stateOr("betterend", "end_lotus_fence", Blocks.END_STONE_BRICK_WALL.defaultBlockState()),
                railAlt = BetterModsCompat.stateOr("betterend", "flavolite_bricks_wall", Blocks.END_STONE_BRICK_WALL.defaultBlockState()),
                pillarBase = BetterModsCompat.stateOr("betterend", "end_lotus_log", Blocks.PURPUR_PILLAR.defaultBlockState()),
                pillarShaft = BetterModsCompat.stateOr("betterend", "end_lotus_fence", Blocks.END_STONE_BRICK_WALL.defaultBlockState()),
                beam = BetterModsCompat.stateOr("betterend", "end_lotus_stripped_log", Blocks.PURPUR_PILLAR.defaultBlockState()),
                lantern = Blocks.END_ROD.defaultBlockState(),
                hangingLantern = Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true),
                leafAccent = BetterModsCompat.stateOr("betterend", "tenanea_leaves", Blocks.CHORUS_FLOWER.defaultBlockState()),
                useMossCarpets = false
            )
            else -> PathPalette(
                deckMain = Blocks.OAK_PLANKS.defaultBlockState(),
                deckAged = Blocks.SPRUCE_PLANKS.defaultBlockState(),
                deckAccent = Blocks.STRIPPED_OAK_LOG.defaultBlockState(),
                slabMain = Blocks.OAK_SLAB.defaultBlockState(),
                slabAged = Blocks.SPRUCE_SLAB.defaultBlockState(),
                stairMain = Blocks.OAK_STAIRS.defaultBlockState(),
                stairAged = Blocks.SPRUCE_STAIRS.defaultBlockState(),
                railMain = Blocks.OAK_FENCE.defaultBlockState(),
                railAlt = Blocks.SPRUCE_FENCE.defaultBlockState(),
                pillarBase = Blocks.OAK_LOG.defaultBlockState(),
                pillarShaft = Blocks.OAK_FENCE.defaultBlockState(),
                beam = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState(),
                lantern = lantern,
                hangingLantern = hangingLantern,
                leafAccent = leafAccent,
                useMossCarpets = !isDarkOrNether
            )
        }
    }

    private fun buildDreamcoreSkyPath(
        center: BlockPos,
        rMax: Double,
        minWorldY: Int,
        maxWorldY: Int,
        topGrid: Map<Long, Int>,
        waterFootprint: Set<Long>,
        structFootprint: MutableSet<Long>,
        groundProbe: Map<Long, Int>,
        waterProbe: Map<Long, Int>,
        centerGroundY: Int,
        material: SkyPathMaterial,
        prof: BiomeProfile,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val pal = buildPathPalette(material, prof)
        val effectiveProbes = if (groundProbe.isNotEmpty()) groundProbe else waterProbe

        // 1. Pick clean rim departure point on the main island (avoiding water ponds & extreme cliff drops)
        var bestRimPos: BlockPos? = null
        var bestAngle = 0.0
        var bestScore = Double.NEGATIVE_INFINITY
        for (aIdx in 0 until 24) {
            val ang = aIdx * (2.0 * PI / 24.0)
            var rimCand: BlockPos? = null
            for (step in (rMax * 0.45).toInt()..(rMax * 1.35).toInt()) {
                val wx = (center.x + cos(ang) * step).roundToInt()
                val wz = (center.z + sin(ang) * step).roundToInt()
                val k = packXZ(wx, wz)
                val ty = topGrid[k]
                if (ty != null && !waterFootprint.contains(k) && !hasNearbyWater(k, waterFootprint, 2)) {
                    rimCand = BlockPos(wx, ty, wz)
                }
            }
            if (rimCand == null) continue
            // Match with nearest solid ground probe in this sector
            var sectorGroundY: Int? = null
            var bestAngDiff = Double.MAX_VALUE
            for ((gk, gy) in effectiveProbes) {
                val gx = (gk shr 32).toInt()
                val gz = gk.toInt()
                val gAng = atan2((gz - center.z).toDouble(), (gx - center.x).toDouble())
                val diff = abs(atan2(sin(gAng - ang), cos(gAng - ang)))
                if (diff < bestAngDiff) {
                    bestAngDiff = diff
                    sectorGroundY = gy
                }
            }
            val drop = if (sectorGroundY != null) (rimCand.y - sectorGroundY) else (rimCand.y - centerGroundY)
            val flatPenalty = abs(rimCand.y - center.y) * 0.35
            val solidBonus = if (sectorGroundY != null) 25.0 else 0.0
            val dropBonus = if (drop in 6..180) 15.0 else -10.0
            val score = solidBonus + dropBonus - flatPenalty + rng.nextDouble() * 3.0
            if (score > bestScore) {
                bestScore = score
                bestRimPos = rimCand
                bestAngle = ang
            }
        }
        val startRim = bestRimPos ?: return

        // 2. Choose exact ground landing spot curving gracefully around the island flank (NEVER cut short mid-air!)
        val sweepSign = if (rng.nextBoolean()) 1.0 else -1.0
        fun pickGroundSpot(minSlopeFactor: Double): BlockPos? {
            var chosen: BlockPos? = null
            var bestGroundScore = Double.NEGATIVE_INFINITY
            for ((gk, gy) in effectiveProbes) {
                val gx = (gk shr 32).toInt()
                val gz = gk.toInt()
                val distFromStart = hypot((gx - startRim.x).toDouble(), (gz - startRim.z).toDouble())
                val dropY = startRim.y - gy
                if (dropY < 3 || distFromStart < max(10.0, dropY * minSlopeFactor)) continue
                val gAng = atan2((gz - center.z).toDouble(), (gx - center.x).toDouble())
                val deltaAng = atan2(sin(gAng - bestAngle), cos(gAng - bestAngle)) * sweepSign
                val arcMatch = 18.0 - abs(deltaAng - 1.15) * 8.5
                val slopeRatio = distFromStart / max(1, dropY).toDouble()
                val slopeMatch = if (slopeRatio in 1.15..2.8) 18.0 else -abs(slopeRatio - 1.75) * 4.5
                val sc = arcMatch + slopeMatch
                if (sc > bestGroundScore) {
                    bestGroundScore = sc
                    chosen = BlockPos(gx, gy, gz)
                }
            }
            return chosen
        }

        val endGround = pickGroundSpot(0.95) ?: pickGroundSpot(0.35) ?: pickGroundSpot(0.05)
        val endPos = endGround ?: run {
            val fullDrop = max(8, startRim.y - max(minWorldY + 2, centerGroundY))
            val targetAng = bestAngle + sweepSign * 1.15
            val targetR = rMax + max(18.0, fullDrop * 1.35)
            BlockPos(
                (center.x + cos(targetAng) * targetR).roundToInt(),
                max(minWorldY + 2, startRim.y - fullDrop),
                (center.z + sin(targetAng) * targetR).roundToInt()
            )
        }

        val totalDrop = (startRim.y - endPos.y).coerceAtLeast(3)
        val horizDist = hypot((endPos.x - startRim.x).toDouble(), (endPos.z - startRim.z).toDouble()).coerceAtLeast(10.0)
        // Compute curved Bezier control point sweeping gracefully outward; widen arc if drop is tall so stairs remain walkable
        val midAng = bestAngle + sweepSign * 0.62
        val neededArcOutward = max(horizDist * 0.42, totalDrop * 0.85)
        val midRadius = max(rMax * 1.30, hypot((startRim.x - center.x).toDouble(), (startRim.z - center.z).toDouble()) + neededArcOutward)
        val ctrlX = center.x + cos(midAng) * midRadius
        val ctrlZ = center.z + sin(midAng) * midRadius

        // Sample smooth curve at ~0.45-block intervals up to 960 samples so tall sky roads never have gaps!
        val estArcLen = (horizDist * 1.45 + totalDrop * 0.75).coerceIn(18.0, 460.0)
        val sampleCount = (estArcLen / 0.45).roundToInt().coerceIn(28, 960)

        data class PathSample(
            val x: Int,
            val y: Int,
            val z: Int,
            val tx: Double,
            val tz: Double,
            val nx: Double,
            val nz: Double,
            val t: Double
        )

        val rawPts = ArrayList<Triple<Double, Double, Double>>(sampleCount + 1)
        for (i in 0..sampleCount) {
            val t = i.toDouble() / sampleCount.toDouble()
            val u = 1.0 - t
            val bx = u * u * startRim.x + 2.0 * u * t * ctrlX + t * t * endPos.x
            val bz = u * u * startRim.z + 2.0 * u * t * ctrlZ + t * t * endPos.z
            // Add subtle dreamcore wind-ribbon lateral wave in mid-air (zero at start & end)
            val sway = sin(t * 2.0 * PI) * sin(t * PI) * 2.2 * sweepSign
            val txRaw = 2.0 * u * (ctrlX - startRim.x) + 2.0 * t * (endPos.x - ctrlX)
            val tzRaw = 2.0 * u * (ctrlZ - startRim.z) + 2.0 * t * (endPos.z - ctrlZ)
            val tLen = hypot(txRaw, tzRaw).coerceAtLeast(0.01)
            val px = bx + (-tzRaw / tLen) * sway
            val pz = bz + (txRaw / tLen) * sway
            rawPts.add(Triple(px, 0.0, pz))
        }

        // Smooth elevation curve: flat departure terrace -> smooth descent -> optional mid-sky overlook terrace -> ground terrace
        val hasMidBalcony = totalDrop >= 20 && estArcLen >= 38.0
        val samples = ArrayList<PathSample>(sampleCount + 1)
        for (i in 0..sampleCount) {
            val t = i.toDouble() / sampleCount.toDouble()
            val (px, _, pz) = rawPts[i]
            val prev = rawPts[max(0, i - 1)]
            val next = rawPts[min(sampleCount, i + 1)]
            val dx = next.first - prev.first
            val dz = next.third - prev.third
            val dLen = hypot(dx, dz).coerceAtLeast(0.01)
            val tx = dx / dLen
            val tz = dz / dLen
            val nx = -tz
            val nz = tx

            // Piecewise-smooth walkable elevation profile with flat landings at ends & mid-sky overlook
            val yFrac = when {
                t < 0.08 -> 0.0
                t > 0.92 -> 1.0
                hasMidBalcony && t in 0.45..0.55 -> 0.50
                hasMidBalcony && t < 0.45 -> ((t - 0.08) / (0.45 - 0.08)) * 0.50
                hasMidBalcony -> 0.50 + ((t - 0.55) / (0.92 - 0.55)) * 0.50
                else -> (t - 0.08) / (0.92 - 0.08)
            }
            val wy = (startRim.y - yFrac * totalDrop).roundToInt().coerceIn(minWorldY + 1, maxWorldY - 4)
            samples.add(PathSample(px.roundToInt(), wy, pz.roundToInt(), tx, tz, nx, nz, t))
        }

        // Track deck & railing columns so railings never overwrite walkable deck cells
        val deckCells = HashMap<Long, Int>() // packedXZ -> deckY
        val deckDirections = HashMap<Long, Direction>() // packedXZ -> uphill direction
        val stairCells = HashSet<Long>()
        val balconyCenterIdx = if (hasMidBalcony) sampleCount / 2 else -1

        // 3. Place 3-block-wide walkable deck (widens to 5-wide at Mid-Sky Sanctuary Balcony & Gate Terraces)
        for (i in samples.indices) {
            val s = samples[i]
            val halfDeck = when {
                hasMidBalcony && abs(i - balconyCenterIdx) <= 4 -> 2.1
                s.t < 0.06 || s.t > 0.94 -> 1.6
                else -> 1.25
            }
            val prevY = samples[max(0, i - 1)].y
            val nextY = samples[min(samples.lastIndex, i + 1)].y
            val isSlopeStep = prevY > s.y || s.y > nextY
            // Uphill facing direction (towards island start)
            val uphillDir = when {
                abs(-s.tx) >= abs(-s.tz) -> if (-s.tx >= 0.0) Direction.EAST else Direction.WEST
                else -> if (-s.tz >= 0.0) Direction.SOUTH else Direction.NORTH
            }

            val scan = halfDeck.roundToInt() + 1
            for (ox in -scan..scan) {
                for (oz in -scan..scan) {
                    val perpDist = abs(ox * s.nx + oz * s.nz)
                    val alongDist = abs(ox * s.tx + oz * s.tz)
                    if (perpDist > halfDeck || alongDist > 1.1) continue

                    val wx = s.x + ox
                    val wz = s.z + oz
                    val key = packXZ(wx, wz)
                    structFootprint.add(key)

                    // Only keep the highest deck at overlapping tight curves
                    val existingY = deckCells[key]
                    if (existingY != null && existingY >= s.y) continue
                    deckCells[key] = s.y
                    deckDirections[key] = uphillDir
                    if (isSlopeStep && perpDist <= 1.15) {
                        stairCells.add(key)
                    } else {
                        stairCells.remove(key)
                    }
                }
            }
        }

        // Materialize deck blocks, underside aged structural thickness, & clear headroom
        val pathSeed = rng.nextLong()
        for ((key, wy) in deckCells) {
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            val ageNoise = fbm2d(pathSeed, wx * 0.25, wz * 0.25, 2)
            val isStair = stairCells.contains(key)
            val uphillDir = deckDirections[key] ?: Direction.NORTH

            // Clear 4 blocks of air overhead so nothing obstructs walking
            for (cy in (wy + 1)..min(maxWorldY, wy + 5)) {
                val cp = BlockPos(wx, cy, wz)
                stage0.remove(cp)
                stage1.remove(cp)
                stage2.remove(cp)
            }

            val topBlock = when {
                isStair -> {
                    val baseStair = if (ageNoise > 0.56) pal.stairAged else pal.stairMain
                    baseStair.setValue(StairBlock.FACING, uphillDir).setValue(StairBlock.HALF, Half.BOTTOM)
                }
                ageNoise > 0.66 -> pal.deckAged
                ageNoise < 0.24 -> pal.deckAccent
                else -> pal.deckMain
            }
            val deckPos = BlockPos(wx, wy, wz)
            stage0[deckPos] = topBlock
            // Solid aged support underside beneath stairs & deck so bridge has satisfying silhouette from below
            val supportBlock = if (isStair) pal.deckMain else if (ageNoise > 0.58) pal.beam else pal.deckAged
            stage0[deckPos.below()] = supportBlock
            if (ageNoise > 0.68 && wy - 2 >= minWorldY) {
                stage0[deckPos.below(2)] = pal.beam
            }
            // Subtle aged moss carpet spots on flat deck edges
            if (pal.useMossCarpets && !isStair && ageNoise > 0.78 && rng.nextDouble() < 0.22) {
                stage2[deckPos.above()] = Blocks.MOSS_CARPET.defaultBlockState()
            }
        }

        // Anchor the ground landing pad down into solid soil/stone/waterbed so it never stops shy of uneven terrain
        for ((key, wy) in deckCells) {
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            if (hypot((wx - endPos.x).toDouble(), (wz - endPos.z).toDouble()) <= 6.5) {
                for (py in 1..10) {
                    val fy = wy - py
                    if (fy < minWorldY) break
                    val fp = BlockPos(wx, fy, wz)
                    if (!stage0.containsKey(fp)) {
                        stage0[fp] = pal.beam
                    }
                }
            }
        }

        // 4. Build continuous aged Side Railings ("路旁边要有栅栏看着很有年代感") + Lantern Posts + Hanging Vines
        val railCols = HashMap<Long, Int>() // packedXZ -> deckY
        for (s in samples) {
            val halfDeck = when {
                hasMidBalcony && abs(s.t - 0.50) <= 0.05 -> 2.1
                s.t < 0.06 || s.t > 0.94 -> 1.6
                else -> 1.25
            }
            val railOffset = halfDeck + 0.75
            for (side in listOf(-1.0, 1.0)) {
                val rx = (s.x + s.nx * railOffset * side).roundToInt()
                val rz = (s.z + s.nz * railOffset * side).roundToInt()
                val rk = packXZ(rx, rz)
                if (deckCells.containsKey(rk)) continue
                structFootprint.add(rk)
                val cur = railCols[rk]
                if (cur == null || s.y > cur) {
                    railCols[rk] = s.y
                }
            }
        }

        for ((rk, ry) in railCols) {
            val wx = (rk shr 32).toInt()
            val wz = rk.toInt()
            val ageNoise = fbm2d(pathSeed + 41L, wx * 0.30, wz * 0.30, 2)
            val basePos = BlockPos(wx, ry, wz)

            // Curb block under the railing + solid trim underneath
            stage0[basePos] = if (ageNoise > 0.55) pal.deckAged else pal.deckMain
            stage0[basePos.below()] = pal.beam

            // Occasional subtle weathered 1-block moss/vine gap in old stone walls for authentic age (mostly continuous!)
            val postHash = Math.floorMod(wx * 31 + wz * 17, 11)
            val isLampPost = postHash == 0
            val isMidPillar = postHash == 5

            // Clear headroom above railing
            for (cy in (ry + 1)..min(maxWorldY, ry + 4)) {
                val cp = BlockPos(wx, cy, wz)
                stage0.remove(cp)
                stage1.remove(cp)
                stage2.remove(cp)
            }

            if (isLampPost) {
                stage0[basePos.above(1)] = pal.pillarBase
                stage0[basePos.above(2)] = pal.pillarShaft
                stage1[basePos.above(3)] = pal.lantern
            } else if (isMidPillar) {
                stage0[basePos.above(1)] = pal.pillarBase
                stage0[basePos.above(2)] = pal.railAlt
                if (pal.useMossCarpets && rng.nextDouble() < 0.35) {
                    stage2[basePos.above(3)] = pal.leafAccent
                }
            } else {
                val railState = if (ageNoise > 0.62) pal.railAlt else pal.railMain
                stage0[basePos.above(1)] = railState
            }

            // Draping vines & dreamcore glow-berries hanging gently off railing edges
            if (pal.useMossCarpets && rng.nextDouble() < 0.16) {
                val hangLen = rng.nextInt(2, 5)
                val useGlow = rng.nextDouble() < 0.38
                for (d in 1..hangLen) {
                    val hp = BlockPos(wx, ry - d, wz)
                    if (hp.y <= minWorldY || stage0.containsKey(hp) || stage1.containsKey(hp)) break
                    stage2[hp] = if (useGlow) {
                        if (d < hangLen) Blocks.CAVE_VINES_PLANT.defaultBlockState() else Blocks.CAVE_VINES.defaultBlockState()
                    } else {
                        Blocks.VINE.defaultBlockState().setValue(VineBlock.UP, d == 1)
                    }
                }
            }
        }

        // 5. Build Dreamcore Ancient Archways (Island Departure Gate, Mid-Sky Cloud Sanctuary Gate, Ground Gate)
        val gateIndices = buildList {
            add((sampleCount * 0.04).roundToInt().coerceIn(2, samples.lastIndex))
            if (hasMidBalcony) add(balconyCenterIdx)
            add((sampleCount * 0.94).roundToInt().coerceIn(2, samples.lastIndex - 1))
        }
        for (gIdx in gateIndices) {
            val gs = samples[gIdx]
            val gateHalfW = if (gIdx == balconyCenterIdx) 2 else 2
            val pillarL = BlockPos((gs.x - gs.nx * gateHalfW).roundToInt(), gs.y, (gs.z - gs.nz * gateHalfW).roundToInt())
            val pillarR = BlockPos((gs.x + gs.nx * gateHalfW).roundToInt(), gs.y, (gs.z + gs.nz * gateHalfW).roundToInt())

            for (pillarBase in listOf(pillarL, pillarR)) {
                structFootprint.add(packXZ(pillarBase.x, pillarBase.z))
                stage0[pillarBase] = pal.pillarBase
                stage0[pillarBase.above(1)] = pal.pillarBase
                stage0[pillarBase.above(2)] = pal.pillarShaft
                stage0[pillarBase.above(3)] = pal.pillarShaft
                stage0[pillarBase.above(4)] = pal.pillarBase
                stage2[pillarBase.above(5)] = pal.leafAccent
            }

            // Arch lintel bridging across the top (y + 4 / y + 5) with hanging dreamcore lantern
            val steps = 6
            for (k in 0..steps) {
                val frac = k.toDouble() / steps.toDouble()
                val lx = (pillarL.x + (pillarR.x - pillarL.x) * frac).roundToInt()
                val lz = (pillarL.z + (pillarR.z - pillarL.z) * frac).roundToInt()
                val archBoost = if (k in 2..4) 5 else 4
                val topPos = BlockPos(lx, gs.y + archBoost, lz)
                stage0[topPos] = if (k in 2..4) pal.slabMain.setValue(SlabBlock.TYPE, SlabType.BOTTOM) else pal.deckAged
                if (k == 3) {
                    stage1[BlockPos(lx, gs.y + archBoost - 1, lz)] = pal.hangingLantern
                } else if (k == 1 || k == 5) {
                    stage2[topPos.above()] = pal.leafAccent
                }
            }

            // Mid-sky Sanctuary Balcony: flower pot / mossy lantern table + drifting Dreamcore cloud wisps!
            if (gIdx == balconyCenterIdx) {
                val benchPos = BlockPos((gs.x + gs.nx * 1.4).roundToInt(), gs.y + 1, (gs.z + gs.nz * 1.4).roundToInt())
                stage0[benchPos] = pal.slabAged.setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                stage2[benchPos.above()] = Blocks.FLOWER_POT.defaultBlockState()

                // Drifting dreamcore cloud & calcite/end-rod wisps beside the balcony (strictly outside the railings)
                for (wispSide in listOf(-1.0, 1.0)) {
                    val wDist = 5.2 + rng.nextDouble() * 2.4
                    val wx = (gs.x + gs.nx * wDist * wispSide).roundToInt()
                    val wz = (gs.z + gs.nz * wDist * wispSide).roundToInt()
                    val wy = gs.y + rng.nextInt(-1, 3)
                    val wp = BlockPos(wx, wy, wz)
                    if (!deckCells.containsKey(packXZ(wx, wz)) && !railCols.containsKey(packXZ(wx, wz))) {
                        stage0[wp] = Blocks.CALCITE.defaultBlockState()
                        stage2[wp.east()] = Blocks.WHITE_STAINED_GLASS.defaultBlockState()
                        stage2[wp.west()] = Blocks.WHITE_STAINED_GLASS.defaultBlockState()
                        stage1[wp.above()] = Blocks.END_ROD.defaultBlockState()
                    }
                }
            }
        }
    }

    private fun buildSkyBridge(
        a: BlockPos,
        b: BlockPos,
        prof: BiomeProfile,
        topGrid: Map<Long, Int>,
        structFootprint: MutableSet<Long>,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>
    ) {
        val dist = hypot((b.x - a.x).toDouble(), (b.z - a.z).toDouble()).roundToInt().coerceIn(4, 64)
        for (i in 0..dist) {
            val t = i.toDouble() / dist.toDouble()
            val bx = (a.x + (b.x - a.x) * t).roundToInt()
            val bz = (a.z + (b.z - a.z) * t).roundToInt()
            val sag = sin(t * PI) * min(3.5, dist * 0.14)
            val by = (a.y + (b.y - a.y) * t - sag).roundToInt()
            val onEndpoint = i <= 1 || i >= dist - 1
            for (ox in -1..1) {
                for (oz in -1..1) {
                    if (abs(ox) + abs(oz) <= 1) {
                        val wx = bx + ox
                        val wz = bz + oz
                        val k = packXZ(wx, wz)
                        structFootprint.add(k)
                        if (onEndpoint || !topGrid.containsKey(k)) {
                            stage0[BlockPos(wx, by, wz)] = prof.structPlank
                        }
                    }
                }
            }
            if (i in 2..(dist - 2) && i % 5 == 0) {
                stage1[BlockPos(bx, by + 1, bz)] = prof.structFence
                if (i % 10 == 0) {
                    stage1[BlockPos(bx, by + 2, bz)] = prof.structLight
                }
            }
        }
    }

    private fun hasNearbyWater(key: Long, waterFootprint: Set<Long>, dist: Int): Boolean {
        if (waterFootprint.isEmpty()) return false
        val wx = (key shr 32).toInt()
        val wz = key.toInt()
        for (dx in -dist..dist) {
            for (dz in -dist..dist) {
                if (waterFootprint.contains(packXZ(wx + dx, wz + dz))) return true
            }
        }
        return false
    }

    private fun isSolidHangAnchor(state: BlockState?): Boolean {
        if (state == null || state.isAir) return false
        val b = state.block
        if (b is FallingBlock) return false
        return b != Blocks.WATER && b != Blocks.LAVA &&
            b !is LeavesBlock && b != Blocks.WHITE_STAINED_GLASS &&
            b != Blocks.LIGHT_BLUE_STAINED_GLASS && b != Blocks.ORANGE_STAINED_GLASS &&
            b != Blocks.CYAN_STAINED_GLASS && b != Blocks.TINTED_GLASS &&
            b != Blocks.ICE
    }

    private fun buildHangingDetails(
        center: BlockPos,
        minWorldY: Int,
        botGrid: Map<Long, Int>,
        profileGrid: Map<Long, BiomeProfile>,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        for ((key, bestColBot) in botGrid) {
            if (bestColBot <= minWorldY + 4) continue
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            val edgeCheck = hypot((wx - center.x).toDouble(), (wz - center.z).toDouble())
            if (edgeCheck <= 2.2 || rng.nextDouble() >= 0.13) continue

            val ceilingState = stage0[BlockPos(wx, bestColBot, wz)]
            if (!isSolidHangAnchor(ceilingState)) continue

            val prof = profileGrid[key] ?: continue
            val choice = if (rng.nextFloat() < 0.65f) prof.hangingMain else prof.hangingAlt

            when {
                choice.`is`(Blocks.HANGING_ROOTS) -> {
                    val p = BlockPos(wx, bestColBot - 1, wz)
                    if (!stage0.containsKey(p) && !stage1.containsKey(p)) {
                        stage2[p] = Blocks.HANGING_ROOTS.defaultBlockState()
                    }
                }
                choice.`is`(Blocks.VINE) -> {
                    val hLen = rng.nextInt(2, 6)
                    var placedAny = false
                    for (d in 1..hLen) {
                        val hy = bestColBot - d
                        if (hy < minWorldY) break
                        val p = BlockPos(wx, hy, wz)
                        if (stage0.containsKey(p) || stage1.containsKey(p)) break

                        val nWall = isSolidHangAnchor(stage0[BlockPos(wx, hy, wz - 1)])
                        val sWall = isSolidHangAnchor(stage0[BlockPos(wx, hy, wz + 1)])
                        val wWall = isSolidHangAnchor(stage0[BlockPos(wx - 1, hy, wz)])
                        val eWall = isSolidHangAnchor(stage0[BlockPos(wx + 1, hy, wz)])
                        if (!nWall && !sWall && !wWall && !eWall) break

                        val vs = Blocks.VINE.defaultBlockState()
                            .setValue(VineBlock.NORTH, nWall)
                            .setValue(VineBlock.SOUTH, sWall)
                            .setValue(VineBlock.WEST, wWall)
                            .setValue(VineBlock.EAST, eWall)
                            .setValue(VineBlock.UP, d == 1)
                        stage2[p] = vs
                        placedAny = true
                    }
                    if (!placedAny) {
                        if (prof.archetype == BiomeArchetype.LUSH_CAVE || prof.archetype == BiomeArchetype.JUNGLE || rng.nextFloat() < 0.30f) {
                            val clen = rng.nextInt(2, 4)
                            for (d in 1..clen) {
                                val hy = bestColBot - d
                                if (hy < minWorldY) break
                                val p = BlockPos(wx, hy, wz)
                                if (stage0.containsKey(p) || stage1.containsKey(p)) break
                                stage2[p] = if (d < clen) {
                                    Blocks.CAVE_VINES_PLANT.defaultBlockState()
                                } else {
                                    Blocks.CAVE_VINES.defaultBlockState()
                                }
                            }
                        } else {
                            val p = BlockPos(wx, bestColBot - 1, wz)
                            if (!stage0.containsKey(p) && !stage1.containsKey(p)) {
                                stage2[p] = Blocks.HANGING_ROOTS.defaultBlockState()
                            }
                        }
                    }
                }
                choice.`is`(Blocks.WEEPING_VINES) || choice.`is`(Blocks.WEEPING_VINES_PLANT) -> {
                    val hLen = rng.nextInt(2, 6)
                    for (d in 1..hLen) {
                        val hy = bestColBot - d
                        if (hy < minWorldY) break
                        val p = BlockPos(wx, hy, wz)
                        if (stage0.containsKey(p) || stage1.containsKey(p)) break
                        stage2[p] = if (d < hLen) Blocks.WEEPING_VINES_PLANT.defaultBlockState() else Blocks.WEEPING_VINES.defaultBlockState()
                    }
                }
                choice.`is`(Blocks.POINTED_DRIPSTONE) -> {
                    val hLen = rng.nextInt(1, 5)
                    var actualLen = 0
                    for (d in 1..hLen) {
                        val hy = bestColBot - d
                        if (hy < minWorldY) break
                        val p = BlockPos(wx, hy, wz)
                        if (stage0.containsKey(p) || stage1.containsKey(p)) break
                        actualLen = d
                    }
                    if (actualLen >= 1) {
                        if (actualLen >= 2) {
                            stage0[BlockPos(wx, bestColBot, wz)] = Blocks.DRIPSTONE_BLOCK.defaultBlockState()
                        }
                        for (d in 1..actualLen) {
                            val thickness = when {
                                d == actualLen -> DripstoneThickness.TIP
                                d == actualLen - 1 -> DripstoneThickness.FRUSTUM
                                d == 1 && actualLen >= 3 -> DripstoneThickness.BASE
                                else -> DripstoneThickness.MIDDLE
                            }
                            stage2[BlockPos(wx, bestColBot - d, wz)] = Blocks.POINTED_DRIPSTONE.defaultBlockState()
                                .setValue(PointedDripstoneBlock.TIP_DIRECTION, Direction.DOWN)
                                .setValue(PointedDripstoneBlock.THICKNESS, thickness)
                        }
                    }
                }
                choice.`is`(Blocks.GLOWSTONE) -> {
                    // Authentic vanilla Nether Wastes hanging glowstone stalactite cluster on underside ceiling
                    if (rng.nextFloat() < 0.25f) {
                        val hLen = rng.nextInt(1, 4)
                        for (d in 1..hLen) {
                            val hy = bestColBot - d
                            if (hy < minWorldY) break
                            val p = BlockPos(wx, hy, wz)
                            if (!stage0.containsKey(p) && !stage1.containsKey(p)) {
                                stage2[p] = Blocks.GLOWSTONE.defaultBlockState()
                            }
                        }
                    }
                }
                else -> {
                    val p = BlockPos(wx, bestColBot - 1, wz)
                    if (!stage0.containsKey(p) && !stage1.containsKey(p)) {
                        stage2[p] = choice
                    }
                }
            }
        }
    }

    private fun carveNaturalWaterFeatures(
        center: BlockPos,
        rMax: Double,
        lobes: List<IslandLobe>,
        satellitesOnly: Boolean,
        minWorldY: Int,
        topGrid: MutableMap<Long, Int>,
        structFootprint: Set<Long>,
        waterFootprint: MutableSet<Long>,
        prof: BiomeProfile,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val eligibleLobes = lobes.filter { l ->
            l.radius >= 6.5 && (!satellitesOnly || l.isSatellite)
        }
        if (eligibleLobes.isEmpty()) return

        val isBasaltDelta = prof.archetype == BiomeArchetype.NETHER_BASALT
        val isLava = prof.fluidBlock.`is`(Blocks.LAVA)
        val isDesert = prof.archetype == BiomeArchetype.DESERT
        val pondRoll = rng.nextDouble()
        val pondCount = if (satellitesOnly) {
            if (rng.nextDouble() < 0.40) 1 else 0
        } else if (isBasaltDelta) {
            when {
                rMax < 12.0 -> 2
                rMax < 26.0 -> rng.nextInt(3, 6)
                else -> rng.nextInt(4, 8)
            }
        } else if (isDesert) {
            if (pondRoll < 0.65) 0 else 1
        } else when {
            rMax < 14.0 -> if (pondRoll < 0.25) 0 else 1
            rMax < 28.0 -> when {
                pondRoll < 0.14 -> 0
                pondRoll < 0.66 -> 1
                pondRoll < 0.90 -> 2
                else -> 3
            }
            else -> when {
                pondRoll < 0.10 -> 0
                pondRoll < 0.45 -> 1
                pondRoll < 0.80 -> 2
                else -> 3
            }
        }
        if (pondCount == 0) return

        val placedCenters = ArrayList<BlockPos>(pondCount)
        val safeFloor = if (prof.subBlock.block is FallingBlock) prof.deepBlock else prof.subBlock
        val isCold = prof.archetype == BiomeArchetype.TAIGA || prof.archetype == BiomeArchetype.SNOWY_TAIGA ||
            prof.archetype == BiomeArchetype.SNOWY_PLAINS || prof.archetype == BiomeArchetype.SNOWY_PEAK ||
            prof.archetype == BiomeArchetype.ICE_SPIKES || prof.archetype == BiomeArchetype.FROZEN_OCEAN
        val isLush = prof.archetype == BiomeArchetype.SWAMP || prof.archetype == BiomeArchetype.MANGROVE_SWAMP ||
            prof.archetype == BiomeArchetype.JUNGLE || prof.archetype == BiomeArchetype.LUSH_CAVE

        val satLobes = eligibleLobes.filter { it.isSatellite }
        val mainLobes = eligibleLobes.filter { !it.isSatellite }

        for (pIdx in 0 until pondCount) {
            val targetLobe = when {
                satellitesOnly -> satLobes[rng.nextInt(satLobes.size)]
                pIdx >= 1 && satLobes.isNotEmpty() && rng.nextDouble() < 0.60 -> satLobes[rng.nextInt(satLobes.size)]
                mainLobes.isNotEmpty() -> mainLobes[rng.nextInt(mainLobes.size)]
                else -> eligibleLobes[rng.nextInt(eligibleLobes.size)]
            }
            val lobeR = targetLobe.radius
            val lobeCx = (center.x + targetLobe.dx).roundToInt()
            val lobeCz = (center.z + targetLobe.dz).roundToInt()

            // Vanilla LakeFeature / DeltaFeature proportions: shallow irregular deltas in Basalt Deltas, organic lakes elsewhere
            val baseR = if (isBasaltDelta) {
                (lobeR * (0.08 + rng.nextDouble() * 0.08)).coerceIn(1.35, 3.1)
            } else {
                (lobeR * (0.15 + rng.nextDouble() * 0.15)).coerceIn(2.2, 6.8)
            }
            val lobeCount = rng.nextInt(2, 4)
            val lobeDx = DoubleArray(lobeCount)
            val lobeDz = DoubleArray(lobeCount)
            val lobeRx = DoubleArray(lobeCount)
            val lobeRz = DoubleArray(lobeCount)
            val lobeCos = DoubleArray(lobeCount)
            val lobeSin = DoubleArray(lobeCount)
            for (li in 0 until lobeCount) {
                val ang = rng.nextDouble() * 2.0 * PI
                val off = if (li == 0) 0.0 else baseR * (0.35 + rng.nextDouble() * 0.55)
                lobeDx[li] = cos(ang) * off
                lobeDz[li] = sin(ang) * off
                lobeRx[li] = baseR * (0.62 + rng.nextDouble() * 0.52)
                lobeRz[li] = baseR * (0.54 + rng.nextDouble() * 0.48)
                val yaw = rng.nextDouble() * PI
                lobeCos[li] = cos(yaw)
                lobeSin[li] = sin(yaw)
            }
            val scanPr = (baseR * 2.0).roundToInt() + 3
            val pondSeed = rng.nextLong()

            var bestPx = lobeCx
            var bestPz = lobeCz
            var bestMinRim = Int.MIN_VALUE
            val maxOff = max(1, (lobeR * 0.45).toInt())
            var found = false

            for (attempt in 0 until 28) {
                val cx = lobeCx + rng.nextInt(-maxOff, maxOff + 1)
                val cz = lobeCz + rng.nextInt(-maxOff, maxOff + 1)
                if (hypot((cx - lobeCx).toDouble(), (cz - lobeCz).toDouble()) > lobeR * 0.62) continue
                if (placedCenters.any { hypot((it.x - cx).toDouble(), (it.z - cz).toDouble()) < baseR * 2.3 + 3.5 }) continue

                var allSolid = true
                var minRim = Int.MAX_VALUE
                var maxCenterTop = Int.MIN_VALUE
                for (dx in -scanPr..scanPr) {
                    for (dz in -scanPr..scanPr) {
                        val minD = minLobeNormDist(dx.toDouble(), dz.toDouble(), lobeDx, lobeDz, lobeRx, lobeRz, lobeCos, lobeSin)
                        if (minD > 1.42) continue
                        val k = packXZ(cx + dx, cz + dz)
                        val ty = topGrid[k]
                        if (ty == null || structFootprint.contains(k) || waterFootprint.contains(k)) {
                            allSolid = false
                            break
                        }
                        if (minD >= 0.92) {
                            minRim = min(minRim, ty)
                        } else {
                            maxCenterTop = max(maxCenterTop, ty)
                        }
                    }
                    if (!allSolid) break
                }
                if (allSolid && minRim != Int.MAX_VALUE && maxCenterTop - minRim <= 4) {
                    bestPx = cx
                    bestPz = cz
                    bestMinRim = minRim
                    found = true
                    break
                }
            }
            if (!found) continue
            placedCenters.add(BlockPos(bestPx, bestMinRim, bestPz))

            // Basalt Deltas puddles sit flush at rim level (1 block deep); vanilla lakes sit 1 block recessed in a smooth concave bowl
            val waterY = if (isBasaltDelta) max(minWorldY + 3, bestMinRim) else max(minWorldY + 3, bestMinRim - 1)
            val carvedCols = HashSet<Long>()
            val waterColsY = HashMap<Long, Int>()

            for (dx in -scanPr..scanPr) {
                for (dz in -scanPr..scanPr) {
                    val wx = bestPx + dx
                    val wz = bestPz + dz
                    val warp = (fbm2d(pondSeed, wx * 0.24, wz * 0.24, 2) - 0.5) * 0.42
                    val minD = minLobeNormDist(dx.toDouble(), dz.toDouble(), lobeDx, lobeDz, lobeRx, lobeRz, lobeCos, lobeSin) + warp
                    if (minD > 1.0) continue

                    val key = packXZ(wx, wz)
                    val topY = topGrid[key] ?: continue

                    // Authentic vanilla concave basin depth profile: shallow shore (1) -> middle (2) -> deep center (3)
                    val pondDepth = if (isBasaltDelta) {
                        1
                    } else when {
                        minD < 0.34 -> 3
                        minD < 0.68 -> 2
                        else -> 1
                    }
                    val floorY = max(minWorldY + 1, waterY - pondDepth)

                    // Carve clean open air dome above fluid surface so banks never overhang awkwardly
                    val clearTop = max(topY + 2, waterY + 3)
                    for (wy in (waterY + 1)..clearTop) {
                        stage0.remove(BlockPos(wx, wy, wz))
                    }
                    for (wy in (floorY + 1)..waterY) {
                        val p = BlockPos(wx, wy, wz)
                        stage0.remove(p)
                        val placeFrozenTop = isCold && wy == waterY && !isLava &&
                            (minD > 0.66 || fbm2d(pondSeed + 31L, wx * 0.3, wz * 0.3, 2) > 0.58)
                        stage1[p] = if (placeFrozenTop) Blocks.ICE.defaultBlockState() else prof.fluidBlock
                    }
                    val bedNoise = fbm2d(pondSeed + 97L, wx * 0.28, wz * 0.28, 2)
                    val floorMat = when {
                        isBasaltDelta -> if (bedNoise > 0.72) Blocks.MAGMA_BLOCK.defaultBlockState() else if (bedNoise > 0.42) Blocks.BLACKSTONE.defaultBlockState() else Blocks.BASALT.defaultBlockState()
                        isLava -> if (bedNoise > 0.80) Blocks.MAGMA_BLOCK.defaultBlockState() else prof.deepBlock
                        pondDepth >= 2 && bedNoise > 0.68 -> Blocks.CLAY.defaultBlockState()
                        pondDepth >= 2 && bedNoise < 0.32 -> Blocks.GRAVEL.defaultBlockState()
                        pondDepth == 1 && !isCold && bedNoise > 0.48 -> Blocks.SAND.defaultBlockState()
                        else -> safeFloor
                    }
                    stage0[BlockPos(wx, floorY, wz)] = floorMat
                    carvedCols.add(key)
                    waterFootprint.add(key)
                    waterColsY[key] = waterY
                    topGrid[key] = floorY

                    // Occasional lily pad on calm lush water
                    if (!isCold && isLush && !isLava && minD in 0.32..0.82 && rng.nextDouble() < 0.14) {
                        stage2[BlockPos(wx, waterY + 1, wz)] = Blocks.LILY_PAD.defaultBlockState()
                    }
                }
            }

            // Smooth vanilla LakeFeature concave shoreline & bank grading (NO artificial sand/magma checkerboard rings!)
            val bankScan = scanPr + 2
            for (dx in -bankScan..bankScan) {
                for (dz in -bankScan..bankScan) {
                    val wx = bestPx + dx
                    val wz = bestPz + dz
                    val key = packXZ(wx, wz)
                    if (carvedCols.contains(key)) continue
                    val origTop = topGrid[key] ?: continue

                    val warp = (fbm2d(pondSeed, wx * 0.24, wz * 0.24, 2) - 0.5) * 0.42
                    val minD = minLobeNormDist(dx.toDouble(), dz.toDouble(), lobeDx, lobeDz, lobeRx, lobeRz, lobeCos, lobeSin) + warp
                    if (minD > 1.48) continue

                    // Ensure solid containment along immediate 4-neighbor rim
                    val touchesFluid = carvedCols.contains(packXZ(wx + 1, wz)) ||
                        carvedCols.contains(packXZ(wx - 1, wz)) ||
                        carvedCols.contains(packXZ(wx, wz + 1)) ||
                        carvedCols.contains(packXZ(wx, wz - 1))

                    if (touchesFluid) {
                        for (wy in max(minWorldY + 1, waterY - 2)..waterY) {
                            val np = BlockPos(wx, wy, wz)
                            if (!stage0.containsKey(np) && !stage1.containsKey(np)) {
                                stage0[np] = if (wy == waterY) {
                                    when {
                                        isBasaltDelta -> if (rng.nextDouble() < 0.20) Blocks.MAGMA_BLOCK.defaultBlockState() else if (rng.nextDouble() < 0.45) Blocks.BLACKSTONE.defaultBlockState() else Blocks.BASALT.defaultBlockState()
                                        isLava -> prof.deepBlock
                                        isDesert -> Blocks.GRASS_BLOCK.defaultBlockState()
                                        else -> prof.topBlock
                                    }
                                } else safeFloor
                            }
                        }
                    }

                    // Smooth natural concave bank height (max waterY + 1 at inner bank, waterY + 2 at outer bank)
                    val maxAllowedBankY = if (touchesFluid) waterY + (if (minD < 1.15) 0 else 1) else waterY + 2
                    if (origTop > maxAllowedBankY) {
                        for (cy in (maxAllowedBankY + 1)..origTop) {
                            stage0.remove(BlockPos(wx, cy, wz))
                        }
                        val rimSurface = when {
                            isBasaltDelta -> {
                                val rNoise = fbm2d(pondSeed + 19L, wx * 0.32, wz * 0.32, 2)
                                when {
                                    touchesFluid && rNoise > 0.74 -> Blocks.MAGMA_BLOCK.defaultBlockState()
                                    rNoise > 0.46 -> Blocks.BLACKSTONE.defaultBlockState()
                                    else -> Blocks.BASALT.defaultBlockState()
                                }
                            }
                            isLava -> if (touchesFluid) prof.deepBlock else prof.topBlock
                            isDesert && touchesFluid -> Blocks.GRASS_BLOCK.defaultBlockState()
                            else -> prof.topBlock
                        }
                        stage0[BlockPos(wx, maxAllowedBankY, wz)] = rimSurface
                        topGrid[key] = maxAllowedBankY
                    } else if (touchesFluid && isLava) {
                        // In lava lakes, replace exposed grass/dirt directly bordering lava with natural stone/blackstone/netherrack
                        val curTop = stage0[BlockPos(wx, origTop, wz)]
                        if (curTop != null && !curTop.`is`(Blocks.BASALT) && !curTop.`is`(Blocks.BLACKSTONE) && !curTop.`is`(Blocks.MAGMA_BLOCK)) {
                            stage0[BlockPos(wx, origTop, wz)] = if (isBasaltDelta) {
                                if (rng.nextDouble() < 0.22) Blocks.MAGMA_BLOCK.defaultBlockState() else Blocks.BASALT.defaultBlockState()
                            } else prof.deepBlock
                        }
                    }
                }
            }
        }
    }

    private fun buildOceanBasin(
        center: BlockPos,
        lobes: List<IslandLobe>,
        lobeGrid: Map<Long, Int>,
        minWorldY: Int,
        maxWorldY: Int,
        topGrid: Map<Long, Int>,
        botGrid: Map<Long, Int>,
        waterFootprint: MutableSet<Long>,
        prof: BiomeProfile,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val isFrozen = prof.archetype == BiomeArchetype.FROZEN_OCEAN
        val isCoral = prof.archetype == BiomeArchetype.OCEANIC_CORAL
        val isCold = prof.archetype == BiomeArchetype.OCEANIC_COLD
        val oceanSeed = rng.nextLong()
        val coralBlocks = listOf(
            Blocks.TUBE_CORAL_BLOCK.defaultBlockState(),
            Blocks.BRAIN_CORAL_BLOCK.defaultBlockState(),
            Blocks.BUBBLE_CORAL_BLOCK.defaultBlockState(),
            Blocks.HORN_CORAL_BLOCK.defaultBlockState(),
            Blocks.FIRE_CORAL_BLOCK.defaultBlockState()
        )
        val coralPlants = listOf(
            Blocks.TUBE_CORAL.defaultBlockState(),
            Blocks.BRAIN_CORAL.defaultBlockState(),
            Blocks.BUBBLE_CORAL.defaultBlockState(),
            Blocks.HORN_CORAL.defaultBlockState(),
            Blocks.FIRE_CORAL.defaultBlockState()
        )

        val colsByLobe = HashMap<Int, ArrayList<Long>>()
        for ((key, _) in topGrid) {
            val li = lobeGrid[key] ?: 0
            colsByLobe.getOrPut(li) { ArrayList() }.add(key)
        }

        for ((_, lobeCols) in colsByLobe) {
            if (lobeCols.size < 16) continue
            val lobeSet = lobeCols.toHashSet()
            val rimCols = HashSet<Long>()
            val basinCols = ArrayList<Long>()

            for (key in lobeCols) {
                val wx = (key shr 32).toInt()
                val wz = key.toInt()
                var touchesOutside = false
                for (ox in -1..1) {
                    for (oz in -1..1) {
                        if (ox == 0 && oz == 0) continue
                        val nk = packXZ(wx + ox, wz + oz)
                        if (!topGrid.containsKey(nk) || !lobeSet.contains(nk)) {
                            touchesOutside = true
                            break
                        }
                    }
                    if (touchesOutside) break
                }
                if (touchesOutside) rimCols.add(key) else basinCols.add(key)
            }
            if (basinCols.isEmpty() || rimCols.isEmpty()) continue

            val avgRimY = rimCols.map { topGrid[it]!! }.sorted().let { it[it.size / 2] }
            val oceanWaterY = safeClamp(avgRimY, minWorldY + 5, maxWorldY - 2)

            // Seal the entire perimeter rim at oceanWaterY so ZERO water leaks off the island sides
            for (key in rimCols) {
                val wx = (key shr 32).toInt()
                val wz = key.toInt()
                val origTop = topGrid[key] ?: oceanWaterY
                val colBot = botGrid[key] ?: (origTop - 4)
                val targetRimTop = max(oceanWaterY, min(origTop, oceanWaterY + 1))
                for (wy in (targetRimTop + 1)..(origTop + 2)) {
                    stage0.remove(BlockPos(wx, wy, wz))
                }
                for (wy in max(minWorldY + 1, min(colBot, oceanWaterY - 4))..targetRimTop) {
                    val p = BlockPos(wx, wy, wz)
                    if (!stage0.containsKey(p) || wy >= origTop) {
                        val b = when {
                            wy == targetRimTop -> if (isFrozen) Blocks.SNOW_BLOCK.defaultBlockState() else prof.topBlock
                            wy >= targetRimTop - 2 -> if (prof.subBlock.block is FallingBlock) prof.deepBlock else prof.subBlock
                            else -> prof.deepBlock
                        }
                        stage0[p] = if (wy == colBot && b.block is FallingBlock) prof.deepBlock else b
                    }
                }
            }

            // Flood the interior basin cleanly with varied underwater seabed + marine life
            for (key in basinCols) {
                val wx = (key shr 32).toInt()
                val wz = key.toInt()
                val origTop = topGrid[key] ?: oceanWaterY
                val colBot = botGrid[key] ?: (origTop - 6)
                val bedNoise = fbm2d(oceanSeed, wx * 0.14, wz * 0.14, 3)

                // Tiny emergent sandbar / ice shoal only on rare peaks in large oceans
                if (basinCols.size > 160 && bedNoise > 0.83) {
                    val shoalTop = oceanWaterY + 1
                    for (wy in (shoalTop + 1)..(origTop + 2)) stage0.remove(BlockPos(wx, wy, wz))
                    for (wy in max(minWorldY + 1, oceanWaterY - 3)..shoalTop) {
                        val p = BlockPos(wx, wy, wz)
                        stage0[p] = if (wy == shoalTop) {
                            if (isFrozen) Blocks.PACKED_ICE.defaultBlockState() else prof.topBlock
                        } else {
                            prof.deepBlock
                        }
                    }
                    continue
                }

                val targetDepth = (2.0 + (1.0 - bedNoise) * 4.5).roundToInt().coerceIn(2, 6)
                val seabedY = max(minWorldY + 1, max(colBot + 2, oceanWaterY - targetDepth))
                if (seabedY >= oceanWaterY) continue

                for (wy in (oceanWaterY + 1)..(origTop + 2)) {
                    stage0.remove(BlockPos(wx, wy, wz))
                }
                for (wy in (seabedY + 1)..oceanWaterY) {
                    val p = BlockPos(wx, wy, wz)
                    stage0.remove(p)
                    val freezeTop = isFrozen && wy == oceanWaterY && fbm2d(oceanSeed + 99L, wx * 0.18, wz * 0.18, 2) > 0.50
                    stage1[p] = if (freezeTop) Blocks.ICE.defaultBlockState() else Blocks.WATER.defaultBlockState()
                }

                val seabedMat = when {
                    isCoral && bedNoise < 0.28 && rng.nextDouble() < 0.45 -> coralBlocks[rng.nextInt(coralBlocks.size)]
                    isCold || isFrozen -> if (bedNoise < 0.35) Blocks.SAND.defaultBlockState() else Blocks.GRAVEL.defaultBlockState()
                    else -> if (bedNoise < 0.22) Blocks.GRAVEL.defaultBlockState() else if (bedNoise < 0.34) Blocks.CLAY.defaultBlockState() else Blocks.SAND.defaultBlockState()
                }
                stage0[BlockPos(wx, seabedY, wz)] = seabedMat
                // Solid stone support directly beneath falling sand/gravel seabed
                if (seabedY - 1 >= minWorldY) {
                    stage0[BlockPos(wx, seabedY - 1, wz)] = prof.deepBlock
                }
                waterFootprint.add(key)

                val waterDepth = oceanWaterY - seabedY
                val surfaceIce = isFrozen && stage1[BlockPos(wx, oceanWaterY, wz)]?.`is`(Blocks.ICE) == true
                if (!surfaceIce && waterDepth >= 1) {
                    val floraRoll = rng.nextDouble()
                    if (isCoral) {
                        if (floraRoll < 0.14) {
                            stage2[BlockPos(wx, seabedY + 1, wz)] = coralPlants[rng.nextInt(coralPlants.size)]
                        } else if (floraRoll < 0.22) {
                            stage2[BlockPos(wx, seabedY + 1, wz)] = Blocks.SEA_PICKLE.defaultBlockState()
                        } else if (floraRoll < 0.38) {
                            stage2[BlockPos(wx, seabedY + 1, wz)] = Blocks.SEAGRASS.defaultBlockState()
                        }
                    } else if (!isFrozen) {
                        if (waterDepth >= 3 && floraRoll < 0.12) {
                            val kh = rng.nextInt(2, waterDepth).coerceAtMost(waterDepth - 1)
                            for (ky in 1..kh) {
                                stage2[BlockPos(wx, seabedY + ky, wz)] = if (ky == kh) Blocks.KELP.defaultBlockState() else Blocks.KELP_PLANT.defaultBlockState()
                            }
                        } else if (waterDepth >= 2 && floraRoll < 0.22) {
                            stage2[BlockPos(wx, seabedY + 1, wz)] = Blocks.TALL_SEAGRASS.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER)
                            stage2[BlockPos(wx, seabedY + 2, wz)] = Blocks.TALL_SEAGRASS.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER)
                        } else if (floraRoll < 0.44) {
                            stage2[BlockPos(wx, seabedY + 1, wz)] = Blocks.SEAGRASS.defaultBlockState()
                        }
                    } else if (floraRoll < 0.16) {
                        stage2[BlockPos(wx, seabedY + 1, wz)] = Blocks.SEAGRASS.defaultBlockState()
                    }
                }
            }
        }
    }

    private fun minLobeNormDist(
        dx: Double,
        dz: Double,
        lobeDx: DoubleArray,
        lobeDz: DoubleArray,
        lobeRx: DoubleArray,
        lobeRz: DoubleArray,
        lobeCos: DoubleArray,
        lobeSin: DoubleArray
    ): Double {
        var best = Double.MAX_VALUE
        for (i in lobeDx.indices) {
            val rx = dx - lobeDx[i]
            val rz = dz - lobeDz[i]
            val u = (rx * lobeCos[i] - rz * lobeSin[i]) / lobeRx[i]
            val v = (rx * lobeSin[i] + rz * lobeCos[i]) / lobeRz[i]
            val d = hypot(u, v)
            if (d < best) best = d
        }
        return best
    }

    private fun buildSkyWaterfall(
        center: BlockPos,
        rMax: Double,
        freefall: Boolean,
        minWorldY: Int,
        topGrid: Map<Long, Int>,
        botGrid: Map<Long, Int>,
        waterFootprint: MutableSet<Long>,
        prof: BiomeProfile,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val ang = rng.nextDouble() * 2.0 * PI
        val ux = cos(ang)
        val uz = sin(ang)
        var rimPos: BlockPos? = null
        var outStep = BlockPos.ZERO
        for (s in (rMax * 0.4).toInt()..(rMax * 1.1).toInt()) {
            val wx = (center.x + ux * s).roundToInt()
            val wz = (center.z + uz * s).roundToInt()
            val y = topGrid[packXZ(wx, wz)]
            val nx = (center.x + ux * (s + 2)).roundToInt()
            val nz = (center.z + uz * (s + 2)).roundToInt()
            if (y != null && topGrid[packXZ(nx, nz)] == null) {
                rimPos = BlockPos(wx, y, wz)
                outStep = BlockPos(nx, y, nz)
                break
            }
        }
        val rp = rimPos ?: return
        for (ox in -1..1) {
            for (oz in -1..1) {
                val bp = BlockPos(rp.x + ox, rp.y, rp.z + oz)
                val k = packXZ(bp.x, bp.z)
                if (topGrid.containsKey(k)) {
                    stage0[bp.below()] = prof.accentRock
                    stage0.remove(bp)
                    stage1[bp] = prof.fluidBlock
                    waterFootprint.add(k)
                }
            }
        }
        val localBot = botGrid[packXZ(rp.x, rp.z)] ?: (rp.y - 12)
        val fallEndY = if (freefall) {
            max(minWorldY + 1, rp.y - 96)
        } else {
            max(minWorldY + 2, localBot - 5)
        }
        if (fallEndY <= rp.y) {
            for (wy in fallEndY..rp.y) {
                stage1[BlockPos(outStep.x, wy, outStep.z)] = prof.fluidBlock
            }
            if (!freefall && fallEndY - 1 >= minWorldY) {
                for (ox in -2..2) {
                    for (oz in -2..2) {
                        val d = hypot(ox.toDouble(), oz.toDouble())
                        if (d <= 2.1 && rng.nextDouble() < (0.85 - d * 0.25)) {
                            stage2[BlockPos(outStep.x + ox, fallEndY - 1, outStep.z + oz)] = prof.waterfallMist
                        }
                    }
                }
            }
        }
    }

    private fun buildMiniStructure(
        siteCenter: BlockPos,
        type: SkyStructureType,
        topGrid: Map<Long, Int>,
        prof: BiomeProfile,
        stage0: MutableMap<BlockPos, BlockState>,
        stage1: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        footprint: MutableSet<Long>,
        rng: Random
    ) {
        val site = findFlatSummitSite(siteCenter, topGrid, prof, 18) ?: return
        val base = site.anchorTop

        val padR = if (type == SkyStructureType.TOWER) 2 else 3
        for (dx in -padR..padR) {
            for (dz in -padR..padR) {
                if (abs(dx) == padR && abs(dz) == padR && type != SkyStructureType.TOWER) continue
                val wx = base.x + dx
                val wz = base.z + dz
                footprint.add(packXZ(wx, wz))
                stage0[BlockPos(wx, base.y, wz)] = prof.structWall
                stage0[BlockPos(wx, base.y - 1, wz)] = prof.deepBlock
                for (cy in 1..6) {
                    val ap = BlockPos(wx, base.y + cy, wz)
                    stage0.remove(ap)
                    stage1.remove(ap)
                }
            }
        }

        when (type) {
            SkyStructureType.SHRINE -> {
                for (dx in listOf(-2, 2)) {
                    for (dz in listOf(-2, 2)) {
                        for (h in 1..3) {
                            stage0[BlockPos(base.x + dx, base.y + h, base.z + dz)] = prof.structTrim
                        }
                    }
                }
                for (dx in -2..2) {
                    for (dz in -2..2) {
                        stage0[BlockPos(base.x + dx, base.y + 4, base.z + dz)] = prof.structPlank
                    }
                }
                stage0[BlockPos(base.x, base.y + 5, base.z)] = prof.structTrim
                stage1[BlockPos(base.x, base.y + 1, base.z)] = prof.structTrim
                stage1[BlockPos(base.x, base.y + 2, base.z)] = prof.structLight
            }
            SkyStructureType.CAMP -> {
                stage1[BlockPos(base.x, base.y + 1, base.z)] = Blocks.CAMPFIRE.defaultBlockState()
                stage0[BlockPos(base.x - 2, base.y + 1, base.z - 1)] = prof.structPlank
                stage0[BlockPos(base.x - 2, base.y + 1, base.z + 1)] = prof.structPlank
                for (dz in -1..1) {
                    stage0[BlockPos(base.x + 2, base.y + 1, base.z + dz)] = Blocks.WHITE_WOOL.defaultBlockState()
                    stage0[BlockPos(base.x + 2, base.y + 2, base.z + dz)] = Blocks.ORANGE_WOOL.defaultBlockState()
                }
                stage1[BlockPos(base.x - 1, base.y + 1, base.z + 2)] = prof.structFence
                stage1[BlockPos(base.x - 1, base.y + 2, base.z + 2)] = prof.structLight
            }
            SkyStructureType.RUINS -> {
                for (dx in -2..2) {
                    for (dz in -2..2) {
                        if (abs(dx) == 2 || abs(dz) == 2) {
                            val h = rng.nextInt(0, 4)
                            for (y in 1..h) {
                                stage0[BlockPos(base.x + dx, base.y + y, base.z + dz)] =
                                    if (rng.nextBoolean()) prof.structWall else prof.structTrim
                            }
                        }
                    }
                }
                stage1[BlockPos(base.x, base.y + 1, base.z)] = prof.structLight
            }
            SkyStructureType.TOWER -> {
                val h = 7
                for (y in 1..h) {
                    for (dx in -1..1) {
                        for (dz in -1..1) {
                            if (abs(dx) == 1 && abs(dz) == 1) {
                                stage0[BlockPos(base.x + dx, base.y + y, base.z + dz)] = prof.structTrim
                            } else if (y == h || y == 1) {
                                stage0[BlockPos(base.x + dx, base.y + y, base.z + dz)] = prof.structWall
                            }
                        }
                    }
                }
                stage1[BlockPos(base.x, base.y + h + 1, base.z)] = prof.structLight
                stage2[BlockPos(base.x, base.y + h + 2, base.z)] = Blocks.AMETHYST_CLUSTER.defaultBlockState()
            }
            SkyStructureType.NONE -> {}
        }
    }

    private fun isValidFloraSupport(ground: BlockState?, flora: BlockState): Boolean {
        if (ground == null || ground.isAir) return false
        val gb = ground.block
        if (gb == Blocks.WATER || gb == Blocks.LAVA) return false
        val fb = flora.block
        if (fb == Blocks.SUGAR_CANE || fb == Blocks.CACTUS) {
            return gb == Blocks.SAND || gb == Blocks.RED_SAND
        }
        if (fb == Blocks.DEAD_BUSH) {
            return gb == Blocks.SAND || gb == Blocks.RED_SAND || gb == Blocks.TERRACOTTA || gb == Blocks.PODZOL || gb == Blocks.COARSE_DIRT
        }
        if (fb == Blocks.SNOW) {
            return gb != Blocks.ICE && gb != Blocks.PACKED_ICE && gb != Blocks.BLUE_ICE
        }
        if (fb == Blocks.RED_MUSHROOM || fb == Blocks.BROWN_MUSHROOM) {
            return gb == Blocks.MYCELIUM || gb == Blocks.PODZOL || gb == Blocks.CRIMSON_NYLIUM || gb == Blocks.WARPED_NYLIUM || gb == Blocks.NETHERRACK
        }
        if (fb == Blocks.CRIMSON_FUNGUS || fb == Blocks.CRIMSON_ROOTS) {
            return gb == Blocks.CRIMSON_NYLIUM || gb == Blocks.WARPED_NYLIUM || gb == Blocks.SOUL_SOIL || gb == Blocks.NETHERRACK
        }
        if (fb == Blocks.WARPED_FUNGUS || fb == Blocks.WARPED_ROOTS || fb == Blocks.NETHER_SPROUTS || fb == Blocks.TWISTING_VINES) {
            return gb == Blocks.WARPED_NYLIUM || gb == Blocks.CRIMSON_NYLIUM || gb == Blocks.SOUL_SOIL || gb == Blocks.NETHERRACK
        }
        if (fb == Blocks.SCULK_VEIN || fb == Blocks.SCULK_SENSOR || fb == Blocks.SCULK_CATALYST || fb == Blocks.SCULK_SHRIEKER) {
            return gb == Blocks.SCULK || gb == Blocks.DEEPSLATE
        }
        if (fb == Blocks.MOSS_CARPET || fb == Blocks.AZALEA || fb == Blocks.FLOWERING_AZALEA) {
            return gb == Blocks.MOSS_BLOCK || gb == Blocks.GRASS_BLOCK || gb == Blocks.DIRT || gb == Blocks.PODZOL
        }
        if (fb == Blocks.FIRE || fb == Blocks.SOUL_FIRE) {
            return gb == Blocks.NETHERRACK || gb == Blocks.SOUL_SAND || gb == Blocks.SOUL_SOIL
        }
        return gb == Blocks.GRASS_BLOCK || gb == Blocks.DIRT || gb == Blocks.COARSE_DIRT ||
            gb == Blocks.PODZOL || gb == Blocks.MOSS_BLOCK || gb == Blocks.MUD || gb == Blocks.MYCELIUM
    }

    private fun populateTreesAndFlora(
        seed: Long,
        topGrid: Map<Long, Int>,
        profileGrid: Map<Long, BiomeProfile>,
        structFootprint: Set<Long>,
        waterFootprint: Set<Long>,
        treeTrunkSpots: MutableSet<Long>,
        stage0: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val occupiedTrees = ArrayList<Pair<Int, Int>>()
        val keys = topGrid.keys.toList().shuffled(rng)

        // Pass 1: Place all procedural trees & spires FIRST so flora NEVER collides with or gets severed by trunks/leaves
        for (key in keys) {
            if (structFootprint.contains(key)) continue
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            val wy = topGrid[key] ?: continue
            val groundState = stage0[BlockPos(wx, wy, wz)] ?: continue
            val prof = profileGrid[key] ?: continue
            if (prof.isOceanBasin) continue
            val nearWater = hasNearbyWater(key, waterFootprint, 2)

            val minTreeDist = if (prof.archetype == BiomeArchetype.NETHER_BASALT) 2.6 else 4.6
            val tooClose = occupiedTrees.any { (tx, tz) -> hypot((wx - tx).toDouble(), (wz - tz).toDouble()) < minTreeDist }
            val treeChance = when (prof.archetype) {
                BiomeArchetype.NETHER_BASALT -> 0.055
                BiomeArchetype.JUNGLE, BiomeArchetype.BAMBOO_JUNGLE, BiomeArchetype.FOREST, BiomeArchetype.FLOWER_FOREST,
                BiomeArchetype.DARK_FOREST, BiomeArchetype.BIRCH, BiomeArchetype.CHERRY, BiomeArchetype.TAIGA,
                BiomeArchetype.OLD_GROWTH_TAIGA, BiomeArchetype.SNOWY_TAIGA, BiomeArchetype.MANGROVE_SWAMP,
                BiomeArchetype.NETHER_CRIMSON, BiomeArchetype.NETHER_WARPED -> 0.044
                BiomeArchetype.MUSHROOM, BiomeArchetype.SWAMP, BiomeArchetype.ICE_SPIKES -> 0.030
                BiomeArchetype.SNOWY_PEAK, BiomeArchetype.STONY_PEAK -> 0.009
                BiomeArchetype.PLAINS, BiomeArchetype.SUNFLOWER_PLAINS, BiomeArchetype.MEADOW -> 0.008
                BiomeArchetype.STONY_GRAVEL, BiomeArchetype.RIVER -> 0.004
                BiomeArchetype.DESERT, BiomeArchetype.SAVANNA, BiomeArchetype.WINDSWEPT_SAVANNA,
                BiomeArchetype.WOODED_BADLANDS, BiomeArchetype.END,
                BiomeArchetype.NETHER_SOUL_VALLEY -> 0.015
                BiomeArchetype.THE_VOID, BiomeArchetype.BEACH, BiomeArchetype.NETHER_WASTES,
                BiomeArchetype.DEEP_DARK, BiomeArchetype.DRIPSTONE_CAVE -> 0.0
                else -> 0.016
            }

            if (!nearWater && !tooClose && rng.nextDouble() < treeChance && !(groundState.block is FallingBlock && prof.archetype != BiomeArchetype.DESERT)) {
                occupiedTrees.add(wx to wz)
                treeTrunkSpots.add(key)
                growProceduralTree(BlockPos(wx, wy + 1, wz), prof.archetype, stage2, rng)
            }
        }

        // Pass 2: Place snow drifts & clustered flora ONLY into clean empty surface cells
        val fireSpots = ArrayList<Pair<Int, Int>>()
        for (key in keys) {
            if (structFootprint.contains(key) || treeTrunkSpots.contains(key)) continue
            val wx = (key shr 32).toInt()
            val wz = key.toInt()
            val wy = topGrid[key] ?: continue
            val groundState = stage0[BlockPos(wx, wy, wz)] ?: continue
            val prof = profileGrid[key] ?: continue
            if (prof.isOceanBasin) continue
            val p1 = BlockPos(wx, wy + 1, wz)
            val p2 = BlockPos(wx, wy + 2, wz)
            if (stage2.containsKey(p1) || stage0.containsKey(p1)) continue

            // Coherent FBM noise clustering for snow blankets & meadow flora (no salt-and-pepper checkerboard!)
            val clusterNoise = fbm2d(seed + 701L, wx * 0.16, wz * 0.16, 2)
            if (prof.snowCover) {
                if (isValidFloraSupport(groundState, Blocks.SNOW.defaultBlockState())) {
                    val layers = when {
                        clusterNoise > 0.72 -> 2
                        else -> 1
                    }
                    stage2[p1] = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layers)
                }
                continue
            }

            if ((prof.archetype == BiomeArchetype.NETHER_WASTES || prof.archetype == BiomeArchetype.NETHER_SOUL_VALLEY) &&
                fireSpots.size < 2 &&
                rng.nextDouble() < 0.008 &&
                fireSpots.none { (fx, fz) -> hypot((wx - fx).toDouble(), (wz - fz).toDouble()) < 9.0 }
            ) {
                val fireState = if (prof.archetype == BiomeArchetype.NETHER_SOUL_VALLEY) {
                    Blocks.SOUL_FIRE.defaultBlockState()
                } else {
                    Blocks.FIRE.defaultBlockState()
                }
                if (isValidFloraSupport(groundState, fireState)) {
                    stage2[p1] = fireState
                    fireSpots.add(wx to wz)
                    continue
                }
            }

            val clusterThreshold = when (prof.archetype) {
                BiomeArchetype.FLOWER_FOREST, BiomeArchetype.MEADOW, BiomeArchetype.SUNFLOWER_PLAINS -> 0.42
                BiomeArchetype.PLAINS, BiomeArchetype.BAMBOO_JUNGLE, BiomeArchetype.LUSH_CAVE -> 0.48
                else -> 0.54
            }
            if (clusterNoise > clusterThreshold && rng.nextDouble() < 0.70) {
                val floraList = if (clusterNoise > 0.62 && prof.flowers.isNotEmpty()) prof.flowers else prof.groundCover
                if (floraList.isNotEmpty()) {
                    val state = floraList[rng.nextInt(floraList.size)]
                    if (isValidFloraSupport(groundState, state)) {
                        if (state.block is DoublePlantBlock) {
                            val onRim = !topGrid.containsKey(packXZ(wx + 1, wz)) || !topGrid.containsKey(packXZ(wx - 1, wz)) ||
                                !topGrid.containsKey(packXZ(wx, wz + 1)) || !topGrid.containsKey(packXZ(wx, wz - 1))
                            if (!onRim && !stage2.containsKey(p2) && !stage0.containsKey(p2)) {
                                stage2[p1] = state.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER)
                                stage2[p2] = state.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER)
                            }
                        } else {
                            stage2[p1] = state
                        }
                    }
                }
            }
        }
    }

    private fun buildGlacialSpire(
        base: BlockPos,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val h = rng.nextInt(5, 13)
        val baseRad = 1.15 + rng.nextDouble() * 1.25
        val leanX = (rng.nextDouble() - 0.5) * 0.24
        val leanZ = (rng.nextDouble() - 0.5) * 0.24
        val azPhase = rng.nextDouble() * 2.0 * PI
        var prevX = base.x
        var prevZ = base.z

        for (y in -1..h) {
            val t = (max(0, y).toDouble() / h.toDouble()).coerceIn(0.0, 1.0)
            val r = baseRad * (1.0 - t).pow(0.72)
            val cx = base.x + leanX * max(0, y)
            val cz = base.z + leanZ * max(0, y)
            val curX = cx.roundToInt()
            val curZ = cz.roundToInt()
            val ice = if (t > 0.66) Blocks.BLUE_ICE.defaultBlockState() else Blocks.PACKED_ICE.defaultBlockState()

            // Always guarantee a 100% continuous, step-connected central spine (ZERO floating ice blocks!)
            stage2[BlockPos(curX, base.y + y, curZ)] = ice
            if (y > 0 && (curX != prevX || curZ != prevZ)) {
                stage2[BlockPos(prevX, base.y + y, prevZ)] = ice
            }
            prevX = curX
            prevZ = curZ

            if (y < h && r >= 0.75) {
                val ext = kotlin.math.ceil(r + 0.4).toInt()
                for (dx in -ext..ext) {
                    for (dz in -ext..ext) {
                        val wx = curX + dx
                        val wz = curZ + dz
                        val d = hypot(wx - cx, wz - cz)
                        val theta = atan2(wz - cz, wx - cx)
                        val localR = r * (1.0 + 0.18 * cos(2.0 * theta + azPhase))
                        if (d <= localR) {
                            stage2[BlockPos(wx, base.y + y, wz)] = ice
                        }
                    }
                }
            }
        }
    }

    private fun growProceduralTree(
        base: BlockPos,
        arch: BiomeArchetype,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        when (arch) {
            BiomeArchetype.CHERRY -> {
                val log = Blocks.CHERRY_LOG.defaultBlockState()
                val leaf = Blocks.CHERRY_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                val h = rng.nextInt(4, 7)
                var cx = base.x
                var cz = base.z
                for (y in 0 until h) {
                    stage2[BlockPos(cx, base.y + y, cz)] = log
                    if (y >= 2 && rng.nextBoolean()) {
                        cx += rng.nextInt(-1, 2)
                        cz += rng.nextInt(-1, 2)
                    }
                }
                val top = BlockPos(cx, base.y + h - 1, cz)
                placeLeafBlob(top, 3, 2, leaf, stage2, rng)
                placeLeafBlob(top.offset(rng.nextInt(-2, 3), 0, rng.nextInt(-2, 3)), 2, 2, leaf, stage2, rng)
            }
            BiomeArchetype.DARK_FOREST -> {
                if (rng.nextFloat() < 0.25f) {
                    val stem = Blocks.MUSHROOM_STEM.defaultBlockState()
                    val cap = if (rng.nextBoolean()) Blocks.RED_MUSHROOM_BLOCK.defaultBlockState() else Blocks.BROWN_MUSHROOM_BLOCK.defaultBlockState()
                    val h = rng.nextInt(4, 6)
                    for (y in 0 until h) stage2[base.above(y)] = stem
                    placeLeafBlob(base.above(h), 2, 1, cap, stage2, rng)
                } else {
                    val log = Blocks.DARK_OAK_LOG.defaultBlockState()
                    val leaf = Blocks.DARK_OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                    val h = rng.nextInt(5, 8)
                    for (y in 0 until h) {
                        for (dx in 0..1) for (dz in 0..1) {
                            stage2[base.offset(dx, y, dz)] = log
                        }
                    }
                    placeLeafBlob(base.above(h), 3, 2, leaf, stage2, rng)
                }
            }
            BiomeArchetype.JUNGLE -> {
                val log = Blocks.JUNGLE_LOG.defaultBlockState()
                val leaf = Blocks.JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                val h = rng.nextInt(7, 12)
                for (y in 0 until h) stage2[base.above(y)] = log
                placeLeafBlob(base.above(h), 3, 2, leaf, stage2, rng)
            }
            BiomeArchetype.BAMBOO_JUNGLE -> {
                if (rng.nextFloat() < 0.68f) {
                    val bh = rng.nextInt(5, 11)
                    for (y in 0 until bh) {
                        stage2[base.above(y)] = Blocks.BAMBOO.defaultBlockState()
                    }
                } else {
                    val log = Blocks.JUNGLE_LOG.defaultBlockState()
                    val leaf = Blocks.JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                    val h = rng.nextInt(5, 8)
                    for (y in 0 until h) stage2[base.above(y)] = log
                    placeLeafBlob(base.above(h), 2, 2, leaf, stage2, rng)
                }
            }
            BiomeArchetype.ICE_SPIKES -> {
                buildGlacialSpire(base, stage2, rng)
            }
            BiomeArchetype.TAIGA, BiomeArchetype.OLD_GROWTH_TAIGA, BiomeArchetype.SNOWY_TAIGA,
            BiomeArchetype.SNOWY_PLAINS, BiomeArchetype.SNOWY_PEAK, BiomeArchetype.STONY_PEAK,
            BiomeArchetype.STONY_GRAVEL -> {
                if (arch == BiomeArchetype.SNOWY_PEAK && rng.nextFloat() < 0.35f) {
                    buildGlacialSpire(base, stage2, rng)
                } else {
                    val log = Blocks.SPRUCE_LOG.defaultBlockState()
                    val leaf = Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                    val isGiant = arch == BiomeArchetype.OLD_GROWTH_TAIGA
                    val h = if (isGiant) rng.nextInt(9, 13) else rng.nextInt(6, 10)
                    for (y in 0 until h) {
                        stage2[base.above(y)] = log
                        if (isGiant) {
                            stage2[base.offset(1, y, 0)] = log
                            stage2[base.offset(0, y, 1)] = log
                            stage2[base.offset(1, y, 1)] = log
                        }
                    }
                    // Authentic vanilla-style tiered conical spruce crown — connected from top to base, zero bare top or floating leaves!
                    val leafStart = if (isGiant) 3 else 2
                    for (layer in leafStart until h) {
                        val frac = (h - 1 - layer).toDouble() / max(1, h - leafStart).toDouble()
                        val maxR = if (isGiant) 3.4 else 2.6
                        val ringR = if ((h - layer) % 2 == 0) max(1, (frac * maxR).roundToInt()) else max(1, (frac * maxR * 0.65).roundToInt())
                        placeLeafDisk(base.above(layer), ringR, leaf, stage2, rng)
                    }
                    // Solid enclosed top crown covering the trunk tip cleanly
                    placeLeafDisk(base.above(h), 1, leaf, stage2, rng)
                    stage2[base.above(h + 1)] = leaf
                }
            }
            BiomeArchetype.MUSHROOM -> {
                val stem = Blocks.MUSHROOM_STEM.defaultBlockState()
                val cap = if (rng.nextBoolean()) Blocks.RED_MUSHROOM_BLOCK.defaultBlockState() else Blocks.BROWN_MUSHROOM_BLOCK.defaultBlockState()
                val h = rng.nextInt(4, 7)
                for (y in 0 until h) stage2[base.above(y)] = stem
                placeLeafBlob(base.above(h), 2, 1, cap, stage2, rng)
            }
            BiomeArchetype.NETHER_CRIMSON, BiomeArchetype.NETHER_WARPED -> {
                val isC = arch == BiomeArchetype.NETHER_CRIMSON
                val stem = (if (isC) Blocks.CRIMSON_STEM else Blocks.WARPED_STEM).defaultBlockState()
                val wart = (if (isC) Blocks.NETHER_WART_BLOCK else Blocks.WARPED_WART_BLOCK).defaultBlockState()
                val h = rng.nextInt(5, 9)
                for (y in 0 until h) stage2[base.above(y)] = stem
                placeLeafBlob(base.above(h), 2, 2, wart, stage2, rng)
                stage2[base.offset(1, h - 1, 0)] = Blocks.SHROOMLIGHT.defaultBlockState()
            }
            BiomeArchetype.NETHER_SOUL_VALLEY -> {
                if (rng.nextFloat() < 0.72f) {
                    val h = rng.nextInt(4, 9)
                    for (y in -1 until h) stage2[base.above(y)] = Blocks.BASALT.defaultBlockState()
                    if (h >= 6) {
                        val h2 = h - rng.nextInt(1, 3)
                        for (y in -1 until h2) stage2[base.offset(1, y, 0)] = Blocks.BASALT.defaultBlockState()
                    }
                } else {
                    // Authentic compact nether fossil rib arch
                    val bone = Blocks.BONE_BLOCK.defaultBlockState()
                    stage2[base] = bone
                    stage2[base.above(1)] = bone
                    stage2[base.above(2)] = bone
                    stage2[base.offset(1, 2, 0)] = bone
                    stage2[base.offset(2, 2, 0)] = bone
                    stage2[base.offset(2, 1, 0)] = bone
                    stage2[base.offset(2, 0, 0)] = bone
                }
            }
            BiomeArchetype.NETHER_BASALT -> {
                // Clustered jagged vanilla Basalt Deltas columns (1x1 to 2x2 stepped heights)
                val mainH = rng.nextInt(3, 8)
                for (y in -1 until mainH) {
                    stage2[base.above(y)] = Blocks.BASALT.defaultBlockState()
                }
                val clusterDirs = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
                for ((ox, oz) in clusterDirs) {
                    if (rng.nextFloat() < 0.55f) {
                        val sh = max(1, mainH - rng.nextInt(1, 4))
                        for (y in -1 until sh) {
                            stage2[base.offset(ox, y, oz)] = Blocks.BASALT.defaultBlockState()
                        }
                    }
                }
            }
            BiomeArchetype.NETHER_WASTES, BiomeArchetype.DEEP_DARK, BiomeArchetype.DRIPSTONE_CAVE -> {}
            BiomeArchetype.OCEANIC_CORAL -> {
                val coral = when (rng.nextInt(4)) {
                    0 -> Blocks.TUBE_CORAL_BLOCK.defaultBlockState()
                    1 -> Blocks.BRAIN_CORAL_BLOCK.defaultBlockState()
                    2 -> Blocks.BUBBLE_CORAL_BLOCK.defaultBlockState()
                    else -> Blocks.HORN_CORAL_BLOCK.defaultBlockState()
                }
                for (y in 0..rng.nextInt(2, 4)) stage2[base.above(y)] = coral
            }
            BiomeArchetype.DESERT, BiomeArchetype.BADLANDS -> {
                val ch = rng.nextInt(2, 4)
                for (y in 0 until ch) stage2[base.above(y)] = Blocks.CACTUS.defaultBlockState()
            }
            BiomeArchetype.END -> {
                val h = rng.nextInt(3, 6)
                for (y in 0 until h) stage2[base.above(y)] = Blocks.CHORUS_PLANT.defaultBlockState()
                stage2[base.above(h)] = Blocks.CHORUS_FLOWER.defaultBlockState()
            }
            BiomeArchetype.BIRCH -> {
                val log = Blocks.BIRCH_LOG.defaultBlockState()
                val leaf = Blocks.BIRCH_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                val h = rng.nextInt(5, 8)
                for (y in 0 until h) stage2[base.above(y)] = log
                placeLeafBlob(base.above(h - 1), 2, 2, leaf, stage2, rng)
            }
            BiomeArchetype.SAVANNA, BiomeArchetype.WINDSWEPT_SAVANNA -> {
                val log = Blocks.ACACIA_LOG.defaultBlockState()
                val leaf = Blocks.ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                val h = rng.nextInt(4, 7)
                var cx = base.x
                var cz = base.z
                val dx = if (rng.nextBoolean()) 1 else -1
                for (y in 0 until h) {
                    stage2[BlockPos(cx, base.y + y, cz)] = log
                    if (y >= 2) cx += dx
                }
                placeLeafBlob(BlockPos(cx, base.y + h - 1, cz), 3, 1, leaf, stage2, rng)
            }
            BiomeArchetype.LUSH_CAVE -> {
                val log = Blocks.OAK_LOG.defaultBlockState()
                val leaf = Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                val h = rng.nextInt(4, 6)
                for (y in 0 until h) stage2[base.above(y)] = log
                placeLeafBlob(base.above(h - 1), 2, 2, leaf, stage2, rng)
            }
            BiomeArchetype.MANGROVE_SWAMP -> {
                val log = Blocks.MANGROVE_LOG.defaultBlockState()
                val leaf = Blocks.MANGROVE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                val h = rng.nextInt(5, 8)
                stage2[base.offset(1, 0, 0)] = Blocks.MANGROVE_ROOTS.defaultBlockState()
                stage2[base.offset(-1, 0, 0)] = Blocks.MANGROVE_ROOTS.defaultBlockState()
                for (y in 0 until h) stage2[base.above(y)] = log
                placeLeafBlob(base.above(h - 1), 2, 2, leaf, stage2, rng)
            }
            else -> {
                val log = Blocks.OAK_LOG.defaultBlockState()
                val leaf = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)
                val h = rng.nextInt(4, 7)
                for (y in 0 until h) stage2[base.above(y)] = log
                placeLeafBlob(base.above(h - 1), 2, 2, leaf, stage2, rng)
            }
        }
    }

    private fun placeLeafDisk(
        center: BlockPos,
        r: Int,
        leaf: BlockState,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        for (dx in -r..r) {
            for (dz in -r..r) {
                val dist = hypot(dx.toDouble(), dz.toDouble())
                if (dist <= r + 0.35 && !(r >= 2 && abs(dx) == r && abs(dz) == r && rng.nextBoolean())) {
                    stage2.putIfAbsent(center.offset(dx, 0, dz), leaf)
                }
            }
        }
    }

    private fun placeLeafBlob(
        center: BlockPos,
        rxz: Int,
        ry: Int,
        leaf: BlockState,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val effMinDy = if (ry >= 2) -1 else -ry
        val effMaxDy = if (ry >= 2) 1 else ry
        for (dy in effMinDy..effMaxDy) {
            val layerR = when {
                ry >= 2 && dy == 1 -> max(1, rxz - 1)
                ry == 1 && dy == 1 -> max(1, rxz - 1)
                else -> rxz
            }
            for (dx in -layerR..layerR) {
                for (dz in -layerR..layerR) {
                    val dist = hypot(dx.toDouble(), dz.toDouble())
                    val isCorner = layerR >= 1 && abs(dx) == layerR && abs(dz) == layerR
                    if (dist <= layerR + 0.45 && !(isCorner && rng.nextBoolean())) {
                        stage2.putIfAbsent(center.offset(dx, dy, dz), leaf)
                    }
                }
            }
        }
    }

    private fun buildFloatingDebrisAndClouds(
        center: BlockPos,
        rMax: Double,
        dMax: Double,
        minWorldY: Int,
        maxWorldY: Int,
        topGrid: Map<Long, Int>,
        envelopes: MutableMap<Long, ColumnEnvelope>,
        prof: BiomeProfile,
        stage0: MutableMap<BlockPos, BlockState>,
        stage2: MutableMap<BlockPos, BlockState>,
        rng: Random
    ) {
        val rockCount = rng.nextInt(1, 5)
        val placedCenters = ArrayList<BlockPos>(rockCount)
        val baseAngle = rng.nextDouble() * 2.0 * PI

        for (i in 0 until rockCount * 2) {
            if (placedCenters.size >= rockCount) break
            val ang = baseAngle + (2.0 * PI * i / max(1, rockCount)) + (rng.nextDouble() - 0.5) * 0.65
            val dist = rMax * (1.14 + rng.nextDouble() * 0.45)
            val rxCenter = (center.x + cos(ang) * dist).roundToInt()
            val rzCenter = (center.z + sin(ang) * dist).roundToInt()
            val ryCenter = safeClamp(center.y + rng.nextInt(-max(4, (dMax * 0.42).toInt()), 4), minWorldY + 3, maxWorldY - 4)

            if (hasNearbyWater(packXZ(rxCenter, rzCenter), topGrid.keys, 4)) continue
            if (placedCenters.any { hypot((it.x - rxCenter).toDouble(), (it.z - rzCenter).toDouble()) < 7.5 }) continue
            placedCenters.add(BlockPos(rxCenter, ryCenter, rzCenter))

            val rxRad = 2.1 + rng.nextDouble() * 2.3
            val rzRad = 1.8 + rng.nextDouble() * 2.2
            val rockDepth = 3.2 + rng.nextDouble() * 4.2
            val yaw = rng.nextDouble() * PI
            val cYaw = cos(yaw)
            val sYaw = sin(yaw)
            val isoSeed = rng.nextLong()
            val maxExt = ceilMax(rxRad, rzRad) + 2

            for (dx in -maxExt..maxExt) {
                for (dz in -maxExt..maxExt) {
                    val wx = rxCenter + dx
                    val wz = rzCenter + dz
                    val key = packXZ(wx, wz)
                    if (topGrid.containsKey(key)) continue

                    val lx = (dx * cYaw - dz * sYaw) / rxRad
                    val lz = (dx * sYaw + dz * cYaw) / rzRad
                    val nWarp = (fbm2d(isoSeed, wx * 0.24, wz * 0.24, 3) - 0.5) * 0.58
                    val normD = hypot(lx, lz) + nWarp
                    if (normD > 1.0) continue

                    val edge = (1.0 - normD.pow(1.9)).coerceIn(0.0, 1.0)
                    if (edge <= 0.08) continue

                    val topJitter = ((valueNoise2d(isoSeed + 19L, wx * 0.32, wz * 0.32) - 0.35) * 1.8 * edge).roundToInt()
                    val spire = valueNoise2d(isoSeed + 53L, wx * 0.38, wz * 0.38)
                    val colDepth = max(1, (rockDepth * edge.pow(0.75) * (0.55 + 0.70 * spire)).roundToInt())

                    val colTop = safeClamp(ryCenter + topJitter, minWorldY + 1, maxWorldY - 1)
                    val colBot = safeClamp(colTop - colDepth, minWorldY, colTop)

                    envelopes.putIfAbsent(key, ColumnEnvelope(colBot, colTop, false))

                    var topPlacedState: BlockState? = null
                    for (wy in colBot..colTop) {
                        val depthFromTop = colTop - wy
                        val p = BlockPos(wx, wy, wz)
                        if (stage0.containsKey(p)) continue
                        var b = when {
                            depthFromTop == 0 -> prof.topBlock
                            depthFromTop == 1 && colDepth >= 3 -> prof.subBlock
                            valueNoise3d(isoSeed + 97L, wx * 0.28, wy * 0.28, wz * 0.28) < 0.26 -> prof.accentRock
                            else -> prof.deepBlock
                        }
                        if (wy == colBot && b.block is FallingBlock) {
                            b = if (prof.subBlock.block is FallingBlock) prof.deepBlock else prof.subBlock
                        }
                        stage0[p] = b
                        if (wy == colTop) topPlacedState = b
                    }

                    if (colDepth >= 3 && rng.nextDouble() < 0.24 && prof.groundCover.isNotEmpty() && topPlacedState != null) {
                        val flora = prof.groundCover[rng.nextInt(prof.groundCover.size)]
                        if (flora.block !is DoublePlantBlock && isValidFloraSupport(topPlacedState, flora)) {
                            stage2.putIfAbsent(BlockPos(wx, colTop + 1, wz), flora)
                        }
                    }
                }
            }
        }

        // Wind-swept multi-layered organic cloud wisps well below the island & debris
        val windAng = rng.nextDouble() * PI
        val cwCos = cos(windAng)
        val cwSin = sin(windAng)
        val cloudCount = rng.nextInt(2, 5)
        for (i in 0 until cloudCount) {
            val ang = rng.nextDouble() * 2.0 * PI
            val dist = rMax * (0.45 + rng.nextDouble() * 0.75)
            val cx = (center.x + cos(ang) * dist).roundToInt()
            val cz = (center.z + sin(ang) * dist).roundToInt()
            val cy = safeClamp(center.y - (dMax * 0.62).toInt() - rng.nextInt(4, 11), minWorldY + 1, maxWorldY - 2)
            val cSeed = rng.nextLong()
            val lenR = 4.5 + rng.nextDouble() * 3.5
            val widR = 1.8 + rng.nextDouble() * 1.4
            val ext = lenR.roundToInt() + 2

            for (dx in -ext..ext) {
                for (dz in -ext..ext) {
                    val u = (dx * cwCos - dz * cwSin) / lenR
                    val v = (dx * cwSin + dz * cwCos) / widR
                    val wispNoise = (fbm2d(cSeed, (cx + dx) * 0.22, (cz + dz) * 0.22, 2) - 0.5) * 0.62
                    val nd = hypot(u, v) + wispNoise
                    if (nd > 1.0) continue
                    val thick = if (nd < 0.45 && rng.nextDouble() < 0.75) 2 else 1
                    for (dy in 0 until thick) {
                        val p = BlockPos(cx + dx, cy + dy, cz + dz)
                        if (!stage0.containsKey(p)) {
                            stage2.putIfAbsent(p, Blocks.WHITE_STAINED_GLASS.defaultBlockState())
                        }
                    }
                }
            }
        }
    }

    private fun ceilMax(a: Double, b: Double): Int = kotlin.math.ceil(max(a, b)).toInt()

    private fun fbm2d(seed: Long, x: Double, z: Double, octaves: Int): Double {
        var total = 0.0
        var amp = 1.0
        var freq = 1.0
        var norm = 0.0
        for (o in 0 until octaves) {
            total += valueNoise2d(seed + o * 1013L, x * freq, z * freq) * amp
            norm += amp
            amp *= 0.5
            freq *= 2.0
        }
        return total / norm
    }

    private fun valueNoise2d(seed: Long, x: Double, z: Double): Double {
        val ix = floor(x).toInt()
        val iz = floor(z).toInt()
        val fx = smoothstep(x - ix)
        val fz = smoothstep(z - iz)
        val v00 = hash2d(seed, ix, iz)
        val v10 = hash2d(seed, ix + 1, iz)
        val v01 = hash2d(seed, ix, iz + 1)
        val v11 = hash2d(seed, ix + 1, iz + 1)
        val a = v00 + (v10 - v00) * fx
        val b = v01 + (v11 - v01) * fx
        return a + (b - a) * fz
    }

    private fun valueNoise3d(seed: Long, x: Double, y: Double, z: Double): Double {
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        val iz = floor(z).toInt()
        val fx = smoothstep(x - ix)
        val fy = smoothstep(y - iy)
        val fz = smoothstep(z - iz)
        val c000 = hash3d(seed, ix, iy, iz)
        val c100 = hash3d(seed, ix + 1, iy, iz)
        val c010 = hash3d(seed, ix, iy + 1, iz)
        val c110 = hash3d(seed, ix + 1, iy + 1, iz)
        val c001 = hash3d(seed, ix, iy, iz + 1)
        val c101 = hash3d(seed, ix + 1, iy, iz + 1)
        val c011 = hash3d(seed, ix, iy + 1, iz + 1)
        val c111 = hash3d(seed, ix + 1, iy + 1, iz + 1)
        val x00 = c000 + (c100 - c000) * fx
        val x10 = c010 + (c110 - c010) * fx
        val x01 = c001 + (c101 - c001) * fx
        val x11 = c011 + (c111 - c011) * fx
        val y0 = x00 + (x10 - x00) * fy
        val y1 = x01 + (x11 - x01) * fy
        return y0 + (y1 - y0) * fz
    }

    private fun smoothstep(t: Double): Double = t * t * (3.0 - 2.0 * t)

    private fun hash2d(seed: Long, x: Int, z: Int): Double {
        var h = seed xor (x.toLong() * 341873128712L) xor (z.toLong() * 132897987541L)
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = (h xor (h ushr 27)) * -7723592293110705685L
        h = h xor (h ushr 31)
        return ((h ushr 11) and 0x1FFFFFL).toDouble() / 0x200000.toDouble()
    }

    private fun hash3d(seed: Long, x: Int, y: Int, z: Int): Double {
        var h = seed xor (x.toLong() * 341873128712L) xor (y.toLong() * 73856093L) xor (z.toLong() * 132897987541L)
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = (h xor (h ushr 27)) * -7723592293110705685L
        h = h xor (h ushr 31)
        return ((h ushr 11) and 0x1FFFFFL).toDouble() / 0x200000.toDouble()
    }
}
