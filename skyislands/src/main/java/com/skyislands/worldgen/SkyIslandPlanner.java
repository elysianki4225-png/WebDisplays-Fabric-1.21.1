package com.skyislands.worldgen;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ultra-fast, zero-allocation-churn procedural sky island planner.
 * Uses primitive open-addressed hash tables and chunk-bucketed flat arrays.
 */
public final class SkyIslandPlanner {
    public static final int CELL_CHUNKS = 8;
    public static final int CELL_BLOCKS = CELL_CHUNKS * 16; // 128x128 macro cell
    private static final int ORIGIN_PAD = 128; // fits dx, dz in [0..255]
    private static final boolean HAS_BETTER_END = FabricLoader.getInstance().isModLoaded("betterend");

    private SkyIslandPlanner() {}

    public enum Shape {
        CLASSIC_CONE,
        FLOATING_PLATEAU,
        ARCHIPELAGO,
        CRATER_LAKE,
        CRYSTAL_SPIRE
    }

    public enum Theme {
        MEADOW_OAK(Biomes.MEADOW),
        CHERRY_SANCTUARY(Biomes.CHERRY_GROVE),
        LUSH_OASIS(Biomes.LUSH_CAVES),
        TAIGA_CRAG(Biomes.OLD_GROWTH_PINE_TAIGA),
        SNOWY_ALPINE(Biomes.SNOWY_SLOPES),
        DESERT_OASIS(Biomes.DESERT),
        BADLANDS_MESA(Biomes.BADLANDS),
        MUSHROOM_HAVEN(Biomes.MUSHROOM_FIELDS),
        AMETHYST_CITADEL(Biomes.FLOWER_FOREST),
        END_HIGHLANDS(Biomes.END_HIGHLANDS);

        public final ResourceKey<Biome> biomeKey;

        Theme(ResourceKey<Biome> biomeKey) {
            this.biomeKey = biomeKey;
        }
    }

    public static final class ChunkSlice {
        public final int[] packedLocalPos; // (lx << 20) | (lz << 16) | (wy - minBuildY)
        public final BlockState[] states;
        public final byte[] stages; // 0=solid terrain, 1=light/fluid/interactive, 2=flora/decor, 3=fluid tick
        public final int count;

        ChunkSlice(int[] packedLocalPos, BlockState[] states, byte[] stages, int count) {
            this.packedLocalPos = packedLocalPos;
            this.states = states;
            this.stages = stages;
            this.count = count;
        }
    }

    public static final class Blueprint {
        public final int minChunkX;
        public final int minChunkZ;
        public final int spanX;
        public final int spanZ;
        public final int minBuildY;
        public final int centerX;
        public final int centerZ;
        public final int minIslandY;
        public final int maxIslandY;
        public final int maxRadius;
        public final Holder<Biome> biome;
        public final ChunkSlice[] slices;
        public final AtomicInteger remainingChunks;
        public final long createdNs;

        Blueprint(
            int minChunkX,
            int minChunkZ,
            int spanX,
            int spanZ,
            int minBuildY,
            int centerX,
            int centerZ,
            int minIslandY,
            int maxIslandY,
            int maxRadius,
            Holder<Biome> biome,
            ChunkSlice[] slices
        ) {
            this.minChunkX = minChunkX;
            this.minChunkZ = minChunkZ;
            this.spanX = spanX;
            this.spanZ = spanZ;
            this.minBuildY = minBuildY;
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.minIslandY = minIslandY;
            this.maxIslandY = maxIslandY;
            this.maxRadius = maxRadius;
            this.biome = biome;
            this.slices = slices;
            int nonEmpty = 0;
            for (ChunkSlice s : slices) {
                if (s != null && s.count > 0) nonEmpty++;
            }
            this.remainingChunks = new AtomicInteger(Math.max(1, nonEmpty));
            this.createdNs = System.nanoTime();
        }

        public ChunkSlice getSlice(int chunkX, int chunkZ) {
            int ix = chunkX - minChunkX;
            int iz = chunkZ - minChunkZ;
            if (ix < 0 || iz < 0 || ix >= spanX || iz >= spanZ) return null;
            return slices[ix + iz * spanX];
        }
    }

    public static long cellSeed(long worldSeed, int dimHash, int cellX, int cellZ) {
        long h = worldSeed ^ (dimHash * 0x9E3779B97F4A7C15L);
        h ^= (cellX * 0xBF58476D1CE4E5B9L) ^ (cellZ * 0x94D049BB133111EBL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    /**
     * ~42% macro-cell spawn rate (1 island roughly every 190-250 blocks).
     */
    public static boolean shouldSpawnInCell(long seed) {
        return Math.floorMod((int) (seed >>> 16), 100) < 42;
    }

    public static int cellCenterX(int cellX, long seed) {
        return cellX * CELL_BLOCKS + 44 + Math.floorMod((int) (seed >>> 24), 41); // [44..84]
    }

    public static int cellCenterZ(int cellZ, long seed) {
        return cellZ * CELL_BLOCKS + 44 + Math.floorMod((int) (seed >>> 36), 41); // [44..84]
    }

    private static final class PrimitiveBlockMap {
        private int[] keys;
        private BlockState[] vals;
        private byte[] stages;
        private int mask;
        private int size;

        PrimitiveBlockMap(int initialCapacityPow2) {
            this.keys = new int[initialCapacityPow2];
            this.vals = new BlockState[initialCapacityPow2];
            this.stages = new byte[initialCapacityPow2];
            this.mask = initialCapacityPow2 - 1;
        }

        void put(int key, BlockState state, byte stage) {
            if (key <= 0 || state == null) return;
            if ((size + 1) * 4 >= keys.length * 3) {
                rehash(keys.length << 1);
            }
            int idx = mix(key) & mask;
            while (true) {
                int k = keys[idx];
                if (k == 0) {
                    keys[idx] = key;
                    vals[idx] = state;
                    stages[idx] = stage;
                    size++;
                    return;
                }
                if (k == key) {
                    vals[idx] = state;
                    stages[idx] = stage;
                    return;
                }
                idx = (idx + 1) & mask;
            }
        }

        void putIfAbsent(int key, BlockState state, byte stage) {
            if (key <= 0 || state == null) return;
            if ((size + 1) * 4 >= keys.length * 3) {
                rehash(keys.length << 1);
            }
            int idx = mix(key) & mask;
            while (true) {
                int k = keys[idx];
                if (k == 0) {
                    keys[idx] = key;
                    vals[idx] = state;
                    stages[idx] = stage;
                    size++;
                    return;
                }
                if (k == key) return;
                idx = (idx + 1) & mask;
            }
        }

        BlockState get(int key) {
            if (key <= 0) return null;
            int idx = mix(key) & mask;
            while (true) {
                int k = keys[idx];
                if (k == 0) return null;
                if (k == key) return vals[idx];
                idx = (idx + 1) & mask;
            }
        }

        void remove(int key) {
            put(key, Blocks.AIR.defaultBlockState(), (byte) 0);
        }

        private void rehash(int newCap) {
            int[] oldK = keys;
            BlockState[] oldV = vals;
            byte[] oldS = stages;
            keys = new int[newCap];
            vals = new BlockState[newCap];
            stages = new byte[newCap];
            mask = newCap - 1;
            size = 0;
            for (int i = 0; i < oldK.length; i++) {
                if (oldK[i] != 0) {
                    put(oldK[i], oldV[i], oldS[i]);
                }
            }
        }

        private static int mix(int x) {
            x ^= x >>> 16;
            x *= 0x7FEB352D;
            x ^= x >>> 15;
            x *= 0x846CA68B;
            x ^= x >>> 16;
            return x;
        }
    }

    private record Palette(
        BlockState top,
        BlockState sub,
        BlockState stone,
        BlockState deep,
        BlockState accent,
        BlockState[] ores,
        BlockState log,
        BlockState leaves,
        BlockState[] flora,
        BlockState planks,
        BlockState fence,
        BlockState lantern,
        boolean allowSnow,
        boolean allowHanging,
        boolean isEnd,
        boolean isBadlands,
        boolean isMushroom
    ) {}

    private record Lobe(
        double dx,
        double dz,
        double dy,
        double radius,
        double depth,
        double relief,
        boolean satellite,
        double aspectX,
        double aspectZ,
        double rotCos,
        double rotSin,
        long warpSeed,
        double h2Amp,
        double h2Phase,
        double h3Amp,
        double h3Phase
    ) {}

    private static BlockState stateOr(String modId, String path, BlockState fallback) {
        if ("betterend".equals(modId) && !HAS_BETTER_END) return fallback;
        ResourceLocation id = ResourceLocation.tryBuild(modId, path);
        if (id == null) return fallback;
        return BuiltInRegistries.BLOCK.getOptional(id).map(Block::defaultBlockState).orElse(fallback);
    }

    private static Palette buildPalette(Theme theme, Random rng) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState deep = Blocks.DEEPSLATE.defaultBlockState();
        BlockState[] overworldOres = new BlockState[] {
            Blocks.COAL_ORE.defaultBlockState(),
            Blocks.IRON_ORE.defaultBlockState(),
            Blocks.COPPER_ORE.defaultBlockState(),
            Blocks.GOLD_ORE.defaultBlockState(),
            Blocks.EMERALD_ORE.defaultBlockState()
        };
        return switch (theme) {
            case CHERRY_SANCTUARY -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.CALCITE.defaultBlockState(),
                overworldOres,
                Blocks.CHERRY_LOG.defaultBlockState(),
                Blocks.CHERRY_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.PINK_PETALS.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState(), Blocks.ALLIUM.defaultBlockState() },
                Blocks.CHERRY_PLANKS.defaultBlockState(),
                Blocks.CHERRY_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                false, true, false, false, false
            );
            case LUSH_OASIS -> new Palette(
                Blocks.MOSS_BLOCK.defaultBlockState(),
                Blocks.ROOTED_DIRT.defaultBlockState(),
                stone, deep,
                Blocks.CLAY.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.MOSS_CARPET.defaultBlockState(), Blocks.AZALEA.defaultBlockState(), Blocks.FLOWERING_AZALEA.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState() },
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                false, true, false, false, false
            );
            case TAIGA_CRAG -> new Palette(
                Blocks.PODZOL.defaultBlockState(),
                Blocks.COARSE_DIRT.defaultBlockState(),
                stone, deep,
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                overworldOres,
                Blocks.SPRUCE_LOG.defaultBlockState(),
                Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.FERN.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState(), Blocks.SWEET_BERRY_BUSH.defaultBlockState() },
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                false, true, false, false, false
            );
            case SNOWY_ALPINE -> new Palette(
                Blocks.SNOW_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.PACKED_ICE.defaultBlockState(),
                overworldOres,
                Blocks.SPRUCE_LOG.defaultBlockState(),
                Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.SNOW.defaultBlockState() },
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.SPRUCE_FENCE.defaultBlockState(),
                Blocks.SOUL_LANTERN.defaultBlockState(),
                true, false, false, false, false
            );
            case DESERT_OASIS -> new Palette(
                Blocks.SAND.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.TERRACOTTA.defaultBlockState(),
                overworldOres,
                Blocks.JUNGLE_LOG.defaultBlockState(),
                Blocks.JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.DEAD_BUSH.defaultBlockState() },
                Blocks.JUNGLE_PLANKS.defaultBlockState(),
                Blocks.JUNGLE_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                false, false, false, false, false
            );
            case BADLANDS_MESA -> new Palette(
                Blocks.RED_SAND.defaultBlockState(),
                Blocks.RED_SANDSTONE.defaultBlockState(),
                Blocks.TERRACOTTA.defaultBlockState(),
                Blocks.RED_TERRACOTTA.defaultBlockState(),
                Blocks.ORANGE_TERRACOTTA.defaultBlockState(),
                overworldOres,
                Blocks.ACACIA_LOG.defaultBlockState(),
                Blocks.ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.DEAD_BUSH.defaultBlockState() },
                Blocks.ACACIA_PLANKS.defaultBlockState(),
                Blocks.ACACIA_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                false, false, false, true, false
            );
            case MUSHROOM_HAVEN -> new Palette(
                Blocks.MYCELIUM.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.STONE.defaultBlockState(),
                overworldOres,
                Blocks.MUSHROOM_STEM.defaultBlockState(),
                Blocks.RED_MUSHROOM_BLOCK.defaultBlockState(),
                new BlockState[] { Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState() },
                Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                Blocks.DARK_OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                false, true, false, false, true
            );
            case AMETHYST_CITADEL -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                Blocks.CALCITE.defaultBlockState(),
                Blocks.SMOOTH_BASALT.defaultBlockState(),
                Blocks.AMETHYST_BLOCK.defaultBlockState(),
                new BlockState[] { Blocks.AMETHYST_BLOCK.defaultBlockState(), Blocks.BUDDING_AMETHYST.defaultBlockState(), Blocks.IRON_ORE.defaultBlockState(), Blocks.EMERALD_ORE.defaultBlockState() },
                Blocks.BIRCH_LOG.defaultBlockState(),
                Blocks.BIRCH_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.AZURE_BLUET.defaultBlockState(), Blocks.CORNFLOWER.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState() },
                Blocks.BIRCH_PLANKS.defaultBlockState(),
                Blocks.BIRCH_FENCE.defaultBlockState(),
                Blocks.SOUL_LANTERN.defaultBlockState(),
                false, true, false, false, false
            );
            case END_HIGHLANDS -> {
                BlockState endStone = Blocks.END_STONE.defaultBlockState();
                String[] beMosses = new String[] { "end_moss", "amber_moss", "crystal_moss", "chorus_nylium", "pink_moss" };
                BlockState top = HAS_BETTER_END
                    ? stateOr("betterend", beMosses[rng.nextInt(beMosses.length)], endStone)
                    : endStone;
                BlockState accent = HAS_BETTER_END
                    ? stateOr("betterend", "aurora_crystal", Blocks.PURPUR_BLOCK.defaultBlockState())
                    : Blocks.PURPUR_BLOCK.defaultBlockState();
                yield new Palette(
                    top, endStone, endStone, endStone, accent,
                    new BlockState[] {
                        HAS_BETTER_END ? stateOr("betterend", "ender_ore", endStone) : Blocks.END_STONE_BRICKS.defaultBlockState(),
                        HAS_BETTER_END ? stateOr("betterend", "amber_ore", endStone) : Blocks.PURPUR_BLOCK.defaultBlockState()
                    },
                    Blocks.PURPUR_PILLAR.defaultBlockState(),
                    Blocks.CHORUS_FLOWER.defaultBlockState(),
                    new BlockState[0],
                    HAS_BETTER_END ? stateOr("betterend", "end_lotus_planks", Blocks.PURPUR_BLOCK.defaultBlockState()) : Blocks.PURPUR_BLOCK.defaultBlockState(),
                    HAS_BETTER_END ? stateOr("betterend", "end_lotus_fence", Blocks.END_STONE_BRICK_WALL.defaultBlockState()) : Blocks.END_STONE_BRICK_WALL.defaultBlockState(),
                    Blocks.END_ROD.defaultBlockState(),
                    false, false, true, false, false
                );
            }
            default -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState(), Blocks.DANDELION.defaultBlockState(), Blocks.POPPY.defaultBlockState(), Blocks.OXEYE_DAISY.defaultBlockState() },
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.LANTERN.defaultBlockState(),
                false, true, false, false, false
            );
        };
    }

    public static Blueprint buildBlueprint(
        ServerLevel level,
        int cellX,
        int cellZ,
        long seed,
        int centerX,
        int centerZ,
        int surfaceY,
        boolean isEndDimension
    ) {
        Random rng = new Random(seed);
        int minBuildY = level.getMinBuildHeight();
        int maxBuildY = level.getMaxBuildHeight();

        // Pick varied shape & theme
        Shape[] shapes = Shape.values();
        Shape shape = shapes[rng.nextInt(shapes.length)];
        Theme theme;
        if (isEndDimension) {
            theme = Theme.END_HIGHLANDS;
        } else {
            Theme[] owThemes = new Theme[] {
                Theme.MEADOW_OAK, Theme.MEADOW_OAK, Theme.CHERRY_SANCTUARY,
                Theme.LUSH_OASIS, Theme.TAIGA_CRAG, Theme.SNOWY_ALPINE,
                Theme.DESERT_OASIS, Theme.BADLANDS_MESA, Theme.MUSHROOM_HAVEN, Theme.AMETHYST_CITADEL
            };
            theme = owThemes[rng.nextInt(owThemes.length)];
        }

        Palette pal = buildPalette(theme, rng);
        int radius = 12 + rng.nextInt(13); // 12..24 (stays safely inside 128x128 macro cell even with satellites)
        int depth = (int) (radius * (0.95 + rng.nextDouble() * 0.65));
        int altitude = isEndDimension ? (38 + rng.nextInt(42)) : (48 + rng.nextInt(58));
        int centerY = Math.min(maxBuildY - 26, Math.max(minBuildY + depth + 10, surfaceY + altitude));
        if (centerY - depth <= minBuildY + 2) return null;

        // Build lobes (main island + optional satellites for Archipelago or 35% chance on others)
        int satCount = shape == Shape.ARCHIPELAGO ? (2 + rng.nextInt(2)) : (rng.nextDouble() < 0.35 ? 1 : 0);
        Lobe[] lobes = new Lobe[1 + satCount];
        lobes[0] = makeLobe(0, 0, 0, radius, depth, 4.0 + rng.nextDouble() * 3.5, false, rng);
        for (int i = 0; i < satCount; i++) {
            double ang = (i * 2.0 * Math.PI / satCount) + rng.nextDouble() * 0.9;
            double satR = Math.max(4.5, radius * (0.28 + rng.nextDouble() * 0.16));
            double dist = Math.min(34.0 - satR, radius + satR + 4.5 + rng.nextDouble() * 4.5);
            double satD = Math.max(5.0, depth * (0.45 + rng.nextDouble() * 0.15));
            double satDy = (rng.nextDouble() - 0.35) * 6.0;
            lobes[1 + i] = makeLobe(Math.cos(ang) * dist, Math.sin(ang) * dist, satDy, satR, satD, 2.2, true, rng);
        }

        int scanExtent = 39; // strictly < 44 cell padding so islands NEVER cross macro-cell boundaries
        PrimitiveBlockMap map = new PrimitiveBlockMap(32768);
        Map<Long, Integer> topGrid = new HashMap<>(1024);
        Map<Long, Integer> botGrid = new HashMap<>(1024);
        Map<Long, Integer> lobeGrid = new HashMap<>(1024);

        int minIslandY = maxBuildY;
        int maxIslandY = minBuildY;
        double topRelief = (shape == Shape.CRYSTAL_SPIRE) ? 7.5 : (shape == Shape.FLOATING_PLATEAU ? 2.5 : 4.5);

        for (int ox = -scanExtent; ox <= scanExtent; ox++) {
            int wx = centerX + ox;
            int dxKey = (wx - centerX) + ORIGIN_PAD;
            if (dxKey <= 0 || dxKey > 255) continue;

            for (int oz = -scanExtent; oz <= scanExtent; oz++) {
                int wz = centerZ + oz;
                int dzKey = (wz - centerZ) + ORIGIN_PAD;
                if (dzKey <= 0 || dzKey > 255) continue;

                int bestTop = Integer.MIN_VALUE;
                int bestBot = Integer.MAX_VALUE;
                int bestLobe = -1;

                for (int li = 0; li < lobes.length; li++) {
                    Lobe lobe = lobes[li];
                    double lx = ox - lobe.dx;
                    double lz = oz - lobe.dz;
                    double rx = (lx * lobe.rotCos - lz * lobe.rotSin) / lobe.aspectX;
                    double rz = (lx * lobe.rotSin + lz * lobe.rotCos) / lobe.aspectZ;
                    double dist = Math.hypot(rx, rz);
                    double ang = Math.atan2(rz, rx);
                    double warp = Math.sin(ang * 2.0 + lobe.h2Phase) * lobe.h2Amp
                        + Math.sin(ang * 3.0 + lobe.h3Phase) * lobe.h3Amp
                        + (fbm2d(lobe.warpSeed, wx * 0.085, wz * 0.085, 2) - 0.5) * 0.28;
                    double effR = lobe.radius * Math.max(0.45, 1.0 + warp);
                    if (dist >= effR) continue;

                    double normR = dist / effR;
                    double topNoise = fbm2d(seed + 17L, wx * 0.06, wz * 0.06, 3);
                    double botNoise = fbm2d(seed + 53L, wx * 0.09, wz * 0.09, 3);

                    double topOff;
                    double botOff;
                    switch (shape) {
                        case FLOATING_PLATEAU -> {
                            topOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.35) * 2.2 + (topNoise - 0.5) * 2.0;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.75) * lobe.depth * (0.72 + botNoise * 0.45);
                        }
                        case CRATER_LAKE -> {
                            double rim = !lobe.satellite ? Math.sin(normR * Math.PI) * 3.2 - Math.max(0.0, 0.52 - normR) * 7.5 : 1.0;
                            topOff = rim + (topNoise - 0.5) * 2.2;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.85) * lobe.depth * (0.68 + botNoise * 0.45);
                        }
                        case CRYSTAL_SPIRE -> {
                            topOff = Math.pow(Math.max(0.0, 1.0 - normR), 1.35) * (lobe.satellite ? 4.0 : topRelief * 1.45) + (topNoise - 0.5) * 2.5;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR), 1.45) * lobe.depth * 1.25 * (0.7 + botNoise * 0.5);
                        }
                        default -> {
                            topOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.65) * (lobe.satellite ? 2.6 : topRelief) + (topNoise - 0.5) * 2.8;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.92) * lobe.depth * (0.68 + botNoise * 0.52);
                        }
                    }

                    int colTop = (int) Math.round(centerY + lobe.dy + topOff);
                    int colBot = (int) Math.round(centerY + lobe.dy - Math.max(1.5, botOff));
                    if (colTop > bestTop) {
                        bestTop = colTop;
                        bestLobe = li;
                    }
                    if (colBot < bestBot) {
                        bestBot = colBot;
                    }
                }

                if (bestLobe < 0 || bestTop <= bestBot) continue;
                bestTop = Math.min(maxBuildY - 10, bestTop);
                bestBot = Math.max(minBuildY + 2, bestBot);
                if (bestTop <= bestBot) continue;

                long xzKey = packXZ(wx, wz);
                topGrid.put(xzKey, bestTop);
                botGrid.put(xzKey, bestBot);
                lobeGrid.put(xzKey, bestLobe);
                if (bestBot < minIslandY) minIslandY = bestBot;
                if (bestTop > maxIslandY) maxIslandY = bestTop;

                int thickness = bestTop - bestBot + 1;
                for (int wy = bestBot; wy <= bestTop; wy++) {
                    int depthFromTop = bestTop - wy;
                    // Small interior cave cavities away from outer rim & top soil
                    if (thickness >= 9 && depthFromTop >= 4 && wy - bestBot >= 3) {
                        double c = fbm3d(seed + 91L, wx * 0.11, wy * 0.13, wz * 0.11);
                        if (c > 0.72) continue;
                    }
                    BlockState blk;
                    if (depthFromTop == 0) {
                        blk = pal.top;
                    } else if (depthFromTop <= 2) {
                        blk = pal.sub;
                    } else if (pal.isBadlands) {
                        int band = Math.floorMod(wy, 5);
                        blk = band == 0 ? Blocks.ORANGE_TERRACOTTA.defaultBlockState()
                            : band == 2 ? Blocks.YELLOW_TERRACOTTA.defaultBlockState()
                            : pal.stone;
                    } else {
                        boolean deepLayer = wy < centerY - 4;
                        blk = deepLayer ? pal.deep : pal.stone;
                        if (depthFromTop >= 4 && pal.ores.length > 0 && rng.nextInt(42) == 0) {
                            blk = pal.ores[rng.nextInt(pal.ores.length)];
                        } else if (rng.nextInt(26) == 0) {
                            blk = pal.accent;
                        }
                    }
                    if (wy == bestBot && blk.getBlock() instanceof FallingBlock) {
                        blk = pal.deep;
                    }
                    map.put(packLocal(dxKey, dzKey, wy - minBuildY), blk, (byte) 0);
                }
            }
        }

        if (topGrid.isEmpty()) return null;

        // Seal concave pond & optional edge waterfall on ~45% of islands (or 100% of Crater Lakes)
        boolean addWater = !pal.isEnd && (shape == Shape.CRATER_LAKE || rng.nextDouble() < 0.42);
        if (addWater) {
            carvePondAndWaterfall(centerX, centerY, centerZ, radius, minBuildY, pal, topGrid, map, rng);
        }

        // Bridges between satellites on Archipelago / multi-lobe islands
        for (int i = 1; i < lobes.length; i++) {
            Lobe sat = lobes[i];
            int sx = (int) Math.round(centerX + sat.dx);
            int sz = (int) Math.round(centerZ + sat.dz);
            Integer sy = topGrid.get(packXZ(sx, sz));
            Integer cyTop = topGrid.get(packXZ(centerX, centerZ));
            if (sy != null && cyTop != null) {
                buildBridge(centerX, cyTop, centerZ, sx, sy, sz, minBuildY, pal, topGrid, map);
            }
        }

        // Ancient mossy shrine arch on ~25% of islands
        if (rng.nextDouble() < 0.26) {
            Integer cyTop = topGrid.get(packXZ(centerX, centerZ));
            if (cyTop != null && map.get(packLocal(ORIGIN_PAD, ORIGIN_PAD, cyTop - minBuildY)) != null &&
                map.get(packLocal(ORIGIN_PAD, ORIGIN_PAD, cyTop + 1 - minBuildY)) == null) {
                buildShrineArch(centerX, cyTop, centerZ, centerX, centerZ, minBuildY, pal, map);
            }
        }

        // Trees, giant mushrooms, flora & snow layers
        placeFloraAndTrees(centerX, centerZ, minBuildY, maxBuildY, pal, topGrid, map, rng);

        // Hanging vines, glow berries & stalactites underneath
        if (pal.allowHanging) {
            placeHangingDetails(centerX, centerZ, minBuildY, botGrid, pal, map, rng);
        }

        // Bucket flat primitive map directly into per-chunk slices (ZERO BlockPos churn!)
        int minCx = Math.floorDiv(centerX - scanExtent, 16);
        int maxCx = Math.floorDiv(centerX + scanExtent, 16);
        int minCz = Math.floorDiv(centerZ - scanExtent, 16);
        int maxCz = Math.floorDiv(centerZ + scanExtent, 16);
        int spanX = maxCx - minCx + 1;
        int spanZ = maxCz - minCz + 1;
        int totalSlices = spanX * spanZ;

        int[] counts = new int[totalSlices];
        for (int i = 0; i < map.keys.length; i++) {
            int k = map.keys[i];
            if (k == 0) continue;
            int wx = centerX + ((k >>> 20) & 0xFF) - ORIGIN_PAD;
            int wz = centerZ + ((k >>> 12) & 0xFF) - ORIGIN_PAD;
            int cx = Math.floorDiv(wx, 16) - minCx;
            int cz = Math.floorDiv(wz, 16) - minCz;
            if (cx >= 0 && cz >= 0 && cx < spanX && cz < spanZ) {
                counts[cx + cz * spanX]++;
            }
        }

        int[][] sPos = new int[totalSlices][];
        BlockState[][] sStates = new BlockState[totalSlices][];
        byte[][] sStages = new byte[totalSlices][];
        int[] cursors = new int[totalSlices];
        for (int s = 0; s < totalSlices; s++) {
            int c = counts[s];
            if (c > 0) {
                sPos[s] = new int[c];
                sStates[s] = new BlockState[c];
                sStages[s] = new byte[c];
            }
        }

        for (int i = 0; i < map.keys.length; i++) {
            int k = map.keys[i];
            if (k == 0) continue;
            int wx = centerX + ((k >>> 20) & 0xFF) - ORIGIN_PAD;
            int wz = centerZ + ((k >>> 12) & 0xFF) - ORIGIN_PAD;
            int wy = minBuildY + (k & 0xFFF);
            int cx = Math.floorDiv(wx, 16) - minCx;
            int cz = Math.floorDiv(wz, 16) - minCz;
            if (cx >= 0 && cz >= 0 && cx < spanX && cz < spanZ) {
                int sIdx = cx + cz * spanX;
                int p = cursors[sIdx]++;
                int lx = wx & 15;
                int lz = wz & 15;
                sPos[sIdx][p] = (lx << 20) | (lz << 16) | ((wy - minBuildY) & 0xFFFF);
                sStates[sIdx][p] = map.vals[i];
                sStages[sIdx][p] = map.stages[i];
            }
        }

        ChunkSlice[] slices = new ChunkSlice[totalSlices];
        for (int s = 0; s < totalSlices; s++) {
            if (counts[s] > 0) {
                slices[s] = new ChunkSlice(sPos[s], sStates[s], sStages[s], counts[s]);
            }
        }

        Registry<Biome> biomeReg = level.registryAccess().registryOrThrow(Registries.BIOME);
        Holder<Biome> biomeHolder = biomeReg.getHolder(theme.biomeKey).orElse(null);

        return new Blueprint(
            minCx, minCz, spanX, spanZ, minBuildY,
            centerX, centerZ, minIslandY, maxIslandY + 12, radius + 12,
            biomeHolder, slices
        );
    }

    private static void carvePondAndWaterfall(
        int cx, int cy, int cz, int radius, int minBuildY, Palette pal,
        Map<Long, Integer> topGrid, PrimitiveBlockMap map, Random rng
    ) {
        int px = cx + rng.nextInt(-3, 4);
        int pz = cz + rng.nextInt(-3, 4);
        Integer baseTop = topGrid.get(packXZ(px, pz));
        if (baseTop == null) return;
        int waterY = baseTop - 1;
        int pr = Math.max(3, Math.min(6, radius / 3));

        // Verify full solid basin before filling water so ponds NEVER leak
        for (int ox = -pr - 1; ox <= pr + 1; ox++) {
            for (int oz = -pr - 1; oz <= pr + 1; oz++) {
                double d = Math.hypot(ox, oz);
                if (d > pr + 0.8) continue;
                Integer t = topGrid.get(packXZ(px + ox, pz + oz));
                if (t == null || t < waterY - 1) return;
            }
        }

        for (int ox = -pr; ox <= pr; ox++) {
            for (int oz = -pr; oz <= pr; oz++) {
                double d = Math.hypot(ox, oz);
                if (d > pr) continue;
                int wx = px + ox;
                int wz = pz + oz;
                int dxk = wx - cx + ORIGIN_PAD;
                int dzk = wz - cz + ORIGIN_PAD;
                int poolDepth = d < pr * 0.55 ? 2 : 1;
                Integer t = topGrid.get(packXZ(wx, wz));
                if (t == null) continue;

                // Seal rim & bottom
                map.put(packLocal(dxk, dzk, waterY - poolDepth - minBuildY), pal.stone, (byte) 0);
                for (int y = waterY - poolDepth + 1; y <= waterY; y++) {
                    map.put(packLocal(dxk, dzk, y - minBuildY), Blocks.WATER.defaultBlockState(), (byte) 1);
                }
                for (int y = waterY + 1; y <= t + 2; y++) {
                    map.remove(packLocal(dxk, dzk, y - minBuildY));
                }
                topGrid.put(packXZ(wx, wz), waterY);
            }
        }

        // Optional edge waterfall source
        if (rng.nextDouble() < 0.45) {
            double ang = rng.nextDouble() * 2.0 * Math.PI;
            for (int step = 2; step <= radius + 4; step++) {
                int rx = (int) Math.round(cx + Math.cos(ang) * step);
                int rz = (int) Math.round(cz + Math.sin(ang) * step);
                int nx = (int) Math.round(cx + Math.cos(ang) * (step + 1));
                int nz = (int) Math.round(cz + Math.sin(ang) * (step + 1));
                Integer rt = topGrid.get(packXZ(rx, rz));
                if (rt != null && !topGrid.containsKey(packXZ(nx, nz))) {
                    int dxk = rx - cx + ORIGIN_PAD;
                    int dzk = rz - cz + ORIGIN_PAD;
                    if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255) {
                        map.put(packLocal(dxk, dzk, rt - minBuildY), Blocks.WATER.defaultBlockState(), (byte) 3);
                        map.remove(packLocal(dxk, dzk, rt + 1 - minBuildY));
                    }
                    break;
                }
            }
        }
    }

    private static void buildBridge(
        int ax, int ay, int az, int bx, int by, int bz,
        int minBuildY, Palette pal, Map<Long, Integer> topGrid, PrimitiveBlockMap map
    ) {
        int steps = Math.max(6, (int) Math.round(Math.hypot(bx - ax, bz - az)));
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            int x = (int) Math.round(ax + (bx - ax) * t);
            int z = (int) Math.round(az + (bz - az) * t);
            int y = (int) Math.round(ay + (by - ay) * t - Math.sin(t * Math.PI) * Math.min(2.5, steps * 0.1));
            boolean endpoint = i <= 1 || i >= steps - 1;
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (Math.abs(ox) + Math.abs(oz) > 1) continue;
                    int wx = x + ox;
                    int wz = z + oz;
                    if (!endpoint && topGrid.containsKey(packXZ(wx, wz))) continue;
                    int dxk = wx - ax + ORIGIN_PAD;
                    int dzk = wz - az + ORIGIN_PAD;
                    if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255) {
                        map.put(packLocal(dxk, dzk, y - minBuildY), pal.planks, (byte) 0);
                    }
                }
            }
            if (i >= 2 && i <= steps - 2 && i % 5 == 0) {
                int dxk = x - ax + ORIGIN_PAD;
                int dzk = z - az + ORIGIN_PAD;
                if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255) {
                    map.put(packLocal(dxk, dzk, y + 1 - minBuildY), pal.fence, (byte) 1);
                    if (i % 10 == 0) {
                        map.put(packLocal(dxk, dzk, y + 2 - minBuildY), pal.lantern, (byte) 1);
                    }
                }
            }
        }
    }

    private static void buildShrineArch(
        int x, int y, int z, int cx, int cz, int minBuildY, Palette pal, PrimitiveBlockMap map
    ) {
        for (int side = -2; side <= 2; side += 4) {
            int dxk = x + side - cx + ORIGIN_PAD;
            int dzk = z - cz + ORIGIN_PAD;
            for (int h = 1; h <= 3; h++) {
                map.put(packLocal(dxk, dzk, y + h - minBuildY), pal.accent, (byte) 0);
            }
        }
        for (int ox = -2; ox <= 2; ox++) {
            int dxk = x + ox - cx + ORIGIN_PAD;
            int dzk = z - cz + ORIGIN_PAD;
            map.put(packLocal(dxk, dzk, y + 4 - minBuildY), pal.stone, (byte) 0);
        }
        map.put(packLocal(x - cx + ORIGIN_PAD, z - cz + ORIGIN_PAD, y + 3 - minBuildY), pal.lantern, (byte) 1);
    }

    private static void placeFloraAndTrees(
        int cx, int cz, int minBuildY, int maxBuildY, Palette pal,
        Map<Long, Integer> topGrid, PrimitiveBlockMap map, Random rng
    ) {
        int treeCount = 0;
        for (Map.Entry<Long, Integer> entry : topGrid.entrySet()) {
            long k = entry.getKey();
            int wx = (int) (k >> 32);
            int wz = (int) k;
            int ty = entry.getValue();
            int dxk = wx - cx + ORIGIN_PAD;
            int dzk = wz - cz + ORIGIN_PAD;
            if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;

            BlockState topState = map.get(packLocal(dxk, dzk, ty - minBuildY));
            if (topState == null || !topState.getFluidState().isEmpty()) continue;

            if (pal.allowSnow && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null && rng.nextDouble() < 0.25) {
                map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), Blocks.SNOW.defaultBlockState(), (byte) 2);
            }

            if (pal.isEnd) {
                if (rng.nextInt(42) == 0 && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null) {
                    map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), Blocks.CHORUS_PLANT.defaultBlockState(), (byte) 2);
                    map.put(packLocal(dxk, dzk, ty + 2 - minBuildY), Blocks.CHORUS_FLOWER.defaultBlockState(), (byte) 2);
                }
                continue;
            }

            if (treeCount < 9 && Math.floorMod(wx * 73 + wz * 37, 29) == 0 && rng.nextDouble() < 0.48 &&
                ty + 7 < maxBuildY && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null) {
                if (pal.isMushroom) {
                    placeGiantMushroom(wx, ty + 1, wz, cx, cz, minBuildY, map, rng.nextBoolean());
                } else {
                    placeSimpleTree(wx, ty + 1, wz, cx, cz, minBuildY, pal, map, rng);
                }
                treeCount++;
                continue;
            }

            if (pal.flora.length > 0 && rng.nextDouble() < 0.16 && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null) {
                map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), pal.flora[rng.nextInt(pal.flora.length)], (byte) 2);
            }
        }
    }

    private static void placeSimpleTree(
        int tx, int ty, int tz, int cx, int cz, int minBuildY,
        Palette pal, PrimitiveBlockMap map, Random rng
    ) {
        int h = 4 + rng.nextInt(3);
        for (int i = 0; i < h; i++) {
            int dxk = tx - cx + ORIGIN_PAD;
            int dzk = tz - cz + ORIGIN_PAD;
            map.put(packLocal(dxk, dzk, ty + i - minBuildY), pal.log, (byte) 0);
        }
        for (int ly = ty + h - 2; ly <= ty + h + 1; ly++) {
            int r = (ly == ty + h + 1) ? 1 : 2;
            for (int ox = -r; ox <= r; ox++) {
                for (int oz = -r; oz <= r; oz++) {
                    if (Math.abs(ox) == r && Math.abs(oz) == r && (ly == ty + h + 1 || rng.nextBoolean())) continue;
                    int dxk = tx + ox - cx + ORIGIN_PAD;
                    int dzk = tz + oz - cz + ORIGIN_PAD;
                    if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255) {
                        map.putIfAbsent(packLocal(dxk, dzk, ly - minBuildY), pal.leaves, (byte) 2);
                    }
                }
            }
        }
    }

    private static void placeGiantMushroom(
        int tx, int ty, int tz, int cx, int cz, int minBuildY, PrimitiveBlockMap map, boolean red
    ) {
        int h = 4;
        for (int i = 0; i < h; i++) {
            map.put(packLocal(tx - cx + ORIGIN_PAD, tz - cz + ORIGIN_PAD, ty + i - minBuildY), Blocks.MUSHROOM_STEM.defaultBlockState(), (byte) 0);
        }
        BlockState cap = red ? Blocks.RED_MUSHROOM_BLOCK.defaultBlockState() : Blocks.BROWN_MUSHROOM_BLOCK.defaultBlockState();
        for (int ox = -2; ox <= 2; ox++) {
            for (int oz = -2; oz <= 2; oz++) {
                if (red && Math.abs(ox) == 2 && Math.abs(oz) == 2) continue;
                int dxk = tx + ox - cx + ORIGIN_PAD;
                int dzk = tz + oz - cz + ORIGIN_PAD;
                if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255) {
                    map.put(packLocal(dxk, dzk, ty + h - minBuildY), cap, (byte) 2);
                }
            }
        }
    }

    private static void placeHangingDetails(
        int cx, int cz, int minBuildY, Map<Long, Integer> botGrid,
        Palette pal, PrimitiveBlockMap map, Random rng
    ) {
        for (Map.Entry<Long, Integer> entry : botGrid.entrySet()) {
            if (rng.nextDouble() > 0.08) continue;
            long k = entry.getKey();
            int wx = (int) (k >> 32);
            int wz = (int) k;
            int by = entry.getValue();
            if (by - 4 <= minBuildY) continue;
            int dxk = wx - cx + ORIGIN_PAD;
            int dzk = wz - cz + ORIGIN_PAD;
            if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;

            int roll = rng.nextInt(3);
            int len = 1 + rng.nextInt(3);
            for (int d = 1; d <= len; d++) {
                BlockState st = switch (roll) {
                    case 0 -> (d < len
                        ? Blocks.CAVE_VINES_PLANT.defaultBlockState()
                        : Blocks.CAVE_VINES.defaultBlockState()).setValue(CaveVines.BERRIES, d == len && rng.nextBoolean());
                    case 1 -> Blocks.VINE.defaultBlockState().setValue(VineBlock.UP, d == 1);
                    default -> Blocks.HANGING_ROOTS.defaultBlockState();
                };
                if (roll == 2 && d > 1) break;
                map.putIfAbsent(packLocal(dxk, dzk, by - d - minBuildY), st, (byte) 2);
            }
        }
    }

    private static Lobe makeLobe(
        double dx, double dz, double dy, double r, double d, double relief, boolean sat, Random rng
    ) {
        double yaw = rng.nextDouble() * Math.PI;
        return new Lobe(
            dx, dz, dy, r, d, relief, sat,
            0.72 + rng.nextDouble() * 0.56,
            0.72 + rng.nextDouble() * 0.56,
            Math.cos(yaw), Math.sin(yaw),
            rng.nextLong(),
            0.05 + rng.nextDouble() * 0.12, rng.nextDouble() * 2.0 * Math.PI,
            0.04 + rng.nextDouble() * 0.10, rng.nextDouble() * 2.0 * Math.PI
        );
    }

    private static int packLocal(int dxKey, int dzKey, int dy) {
        return ((dxKey & 0xFF) << 20) | ((dzKey & 0xFF) << 12) | (dy & 0xFFF);
    }

    private static long packXZ(int x, int z) {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    private static double fbm2d(long seed, double x, double z, int octaves) {
        double sum = 0.0;
        double amp = 0.5;
        double norm = 0.0;
        double fx = x;
        double fz = z;
        for (int i = 0; i < octaves; i++) {
            sum += valueNoise2d(seed + i * 1013L, fx, fz) * amp;
            norm += amp;
            amp *= 0.5;
            fx *= 2.03;
            fz *= 2.03;
        }
        return norm > 0.0 ? sum / norm : 0.5;
    }

    private static double fbm3d(long seed, double x, double y, double z) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);
        int iz = (int) Math.floor(z);
        double fx = smooth(x - ix);
        double fy = smooth(y - iy);
        double fz = smooth(z - iz);

        double c000 = hash3(seed, ix, iy, iz);
        double c100 = hash3(seed, ix + 1, iy, iz);
        double c010 = hash3(seed, ix, iy + 1, iz);
        double c110 = hash3(seed, ix + 1, iy + 1, iz);
        double c001 = hash3(seed, ix, iy, iz + 1);
        double c101 = hash3(seed, ix + 1, iy, iz + 1);
        double c011 = hash3(seed, ix, iy + 1, iz + 1);
        double c111 = hash3(seed, ix + 1, iy + 1, iz + 1);

        double x00 = c000 + (c100 - c000) * fx;
        double x10 = c010 + (c110 - c010) * fx;
        double x01 = c001 + (c101 - c001) * fx;
        double x11 = c011 + (c111 - c011) * fx;
        double y0 = x00 + (x10 - x00) * fy;
        double y1 = x01 + (x11 - x01) * fy;
        return y0 + (y1 - y0) * fz;
    }

    private static double valueNoise2d(long seed, double x, double z) {
        int ix = (int) Math.floor(x);
        int iz = (int) Math.floor(z);
        double fx = smooth(x - ix);
        double fz = smooth(z - iz);
        double a = hash2(seed, ix, iz);
        double b = hash2(seed, ix + 1, iz);
        double c = hash2(seed, ix, iz + 1);
        double d = hash2(seed, ix + 1, iz + 1);
        double ab = a + (b - a) * fx;
        double cd = c + (d - c) * fx;
        return ab + (cd - ab) * fz;
    }

    private static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    private static double hash2(long seed, int x, int z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xBF58476D1CE4E5B9L);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h ^= h >>> 27;
        return ((h >>> 11) & 0xFFFFFFFFL) / (double) 0x100000000L;
    }

    private static double hash3(long seed, int x, int y, int z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xBF58476D1CE4E5B9L) ^ (z * 0x94D049BB133111EBL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h ^= h >>> 27;
        return ((h >>> 11) & 0xFFFFFFFFL) / (double) 0x100000000L;
    }
}
