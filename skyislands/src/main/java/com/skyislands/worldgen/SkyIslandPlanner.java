package com.skyislands.worldgen;

import net.fabricmc.loader.api.FabricLoader;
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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ultra-fast, vanilla-authentic procedural sky island planner.
 * Pure natural terrain, vanilla-style concave lakes, caves, ores, and trees — zero self-made structures.
 */
public final class SkyIslandPlanner {
    public static final int CELL_CHUNKS = 8;
    public static final int CELL_BLOCKS = CELL_CHUNKS * 16; // 128x128 macro cell
    private static final int ORIGIN_PAD = 128; // fits dx, dz in [0..255]
    private static final boolean HAS_BETTER_END = FabricLoader.getInstance().isModLoaded("betterend");

    private SkyIslandPlanner() {}

    public enum Shape {
        CLASSIC_CRAG,
        FLOATING_PLATEAU,
        ARCHIPELAGO,
        CRATER_LAKE,
        ALPINE_SPIRE
    }

    public enum Theme {
        MEADOW_OAK(Biomes.MEADOW),
        FLOWER_FOREST(Biomes.FLOWER_FOREST),
        CHERRY_GROVE(Biomes.CHERRY_GROVE),
        LUSH_GARDEN(Biomes.LUSH_CAVES),
        OLD_TAIGA(Biomes.OLD_GROWTH_PINE_TAIGA),
        SNOWY_PEAK(Biomes.SNOWY_SLOPES),
        DESERT_OASIS(Biomes.DESERT),
        BADLANDS_MESA(Biomes.BADLANDS),
        MUSHROOM_ISLE(Biomes.MUSHROOM_FIELDS),
        END_HIGHLANDS(Biomes.END_HIGHLANDS);

        public final ResourceKey<Biome> biomeKey;

        Theme(ResourceKey<Biome> biomeKey) {
            this.biomeKey = biomeKey;
        }
    }

    public static final class ChunkSlice {
        public final int[] packedLocalPos; // (lx << 20) | (lz << 16) | (wy - minBuildY)
        public final BlockState[] states;
        public final byte[] stages; // 0=solid terrain, 1=fluid, 2=flora/trees/decor, 3=fluid tick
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

    public static boolean shouldSpawnInCell(long seed) {
        return Math.floorMod((int) (seed >>> 16), 100) < 42;
    }

    public static int cellCenterX(int cellX, long seed) {
        return cellX * CELL_BLOCKS + 44 + Math.floorMod((int) (seed >>> 24), 41);
    }

    public static int cellCenterZ(int cellZ, long seed) {
        return cellZ * CELL_BLOCKS + 44 + Math.floorMod((int) (seed >>> 36), 41);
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

    private enum TreeStyle {
        OAK,
        BIRCH,
        SPRUCE,
        CHERRY,
        AZALEA,
        MUSHROOM,
        CHORUS
    }

    private record Palette(
        BlockState top,
        BlockState sub,
        BlockState rock,
        BlockState deepRock,
        BlockState stonePocket,
        BlockState lakeBed,
        BlockState[] ores,
        BlockState log,
        BlockState leaves,
        TreeStyle treeStyle,
        BlockState[] flora,
        boolean allowSnow,
        boolean allowHanging,
        boolean allowWater,
        boolean isEnd,
        boolean isBadlands,
        boolean isDesert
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
            Blocks.COAL_ORE.defaultBlockState(),
            Blocks.IRON_ORE.defaultBlockState(),
            Blocks.COPPER_ORE.defaultBlockState(),
            Blocks.GOLD_ORE.defaultBlockState(),
            Blocks.EMERALD_ORE.defaultBlockState()
        };
        return switch (theme) {
            case CHERRY_GROVE -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.ANDESITE.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.CHERRY_LOG.defaultBlockState(),
                Blocks.CHERRY_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.CHERRY,
                new BlockState[] { Blocks.PINK_PETALS.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState(), Blocks.ALLIUM.defaultBlockState() },
                false, true, true, false, false, false
            );
            case LUSH_GARDEN -> new Palette(
                Blocks.MOSS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.TUFF.defaultBlockState(),
                Blocks.CLAY.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.AZALEA,
                new BlockState[] { Blocks.MOSS_CARPET.defaultBlockState(), Blocks.AZALEA.defaultBlockState(), Blocks.FLOWERING_AZALEA.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState() },
                false, true, true, false, false, false
            );
            case OLD_TAIGA -> new Palette(
                Blocks.PODZOL.defaultBlockState(),
                Blocks.COARSE_DIRT.defaultBlockState(),
                stone, deep,
                Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
                Blocks.GRAVEL.defaultBlockState(),
                overworldOres,
                Blocks.SPRUCE_LOG.defaultBlockState(),
                Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.SPRUCE,
                new BlockState[] { Blocks.FERN.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState(), Blocks.SWEET_BERRY_BUSH.defaultBlockState() },
                false, true, true, false, false, false
            );
            case SNOWY_PEAK -> new Palette(
                Blocks.SNOW_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.ANDESITE.defaultBlockState(),
                Blocks.GRAVEL.defaultBlockState(),
                overworldOres,
                Blocks.SPRUCE_LOG.defaultBlockState(),
                Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.SPRUCE,
                new BlockState[] { Blocks.SNOW.defaultBlockState() },
                true, false, true, false, false, false
            );
            case DESERT_OASIS -> new Palette(
                Blocks.SAND.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(),
                stone,
                Blocks.SANDSTONE.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.OAK,
                new BlockState[] { Blocks.DEAD_BUSH.defaultBlockState() },
                false, false, false, false, false, true
            );
            case BADLANDS_MESA -> new Palette(
                Blocks.RED_SAND.defaultBlockState(),
                Blocks.TERRACOTTA.defaultBlockState(),
                Blocks.TERRACOTTA.defaultBlockState(),
                Blocks.RED_SANDSTONE.defaultBlockState(),
                Blocks.ORANGE_TERRACOTTA.defaultBlockState(),
                Blocks.RED_SAND.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.OAK,
                new BlockState[] { Blocks.DEAD_BUSH.defaultBlockState() },
                false, false, false, false, true, false
            );
            case MUSHROOM_ISLE -> new Palette(
                Blocks.MYCELIUM.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.ANDESITE.defaultBlockState(),
                Blocks.CLAY.defaultBlockState(),
                overworldOres,
                Blocks.MUSHROOM_STEM.defaultBlockState(),
                Blocks.RED_MUSHROOM_BLOCK.defaultBlockState(),
                TreeStyle.MUSHROOM,
                new BlockState[] { Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState() },
                false, true, true, false, false, false
            );
            case FLOWER_FOREST -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.DIORITE.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.BIRCH_LOG.defaultBlockState(),
                Blocks.BIRCH_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.BIRCH,
                new BlockState[] { Blocks.AZURE_BLUET.defaultBlockState(), Blocks.CORNFLOWER.defaultBlockState(), Blocks.LILY_OF_THE_VALLEY.defaultBlockState(), Blocks.ALLIUM.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState() },
                false, true, true, false, false, false
            );
            case END_HIGHLANDS -> {
                BlockState endStone = Blocks.END_STONE.defaultBlockState();
                String[] beMosses = new String[] { "end_moss", "amber_moss", "crystal_moss", "chorus_nylium", "pink_moss" };
                BlockState top = HAS_BETTER_END
                    ? stateOr("betterend", beMosses[rng.nextInt(beMosses.length)], endStone)
                    : endStone;
                yield new Palette(
                    top, endStone, endStone, endStone,
                    HAS_BETTER_END ? stateOr("betterend", "flavolite", endStone) : endStone,
                    endStone,
                    new BlockState[] {
                        HAS_BETTER_END ? stateOr("betterend", "ender_ore", endStone) : endStone,
                        HAS_BETTER_END ? stateOr("betterend", "amber_ore", endStone) : endStone
                    },
                    Blocks.CHORUS_PLANT.defaultBlockState(),
                    Blocks.CHORUS_FLOWER.defaultBlockState(),
                    TreeStyle.CHORUS,
                    new BlockState[0],
                    false, false, false, true, false, false
                );
            }
            default -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT.defaultBlockState(),
                stone, deep,
                Blocks.ANDESITE.defaultBlockState(),
                Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.OAK,
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState(), Blocks.DANDELION.defaultBlockState(), Blocks.POPPY.defaultBlockState(), Blocks.OXEYE_DAISY.defaultBlockState() },
                false, true, true, false, false, false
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

        Shape[] shapes = Shape.values();
        Shape shape = shapes[rng.nextInt(shapes.length)];
        Theme theme;
        if (isEndDimension) {
            theme = Theme.END_HIGHLANDS;
        } else {
            Theme[] owThemes = new Theme[] {
                Theme.MEADOW_OAK, Theme.MEADOW_OAK, Theme.FLOWER_FOREST,
                Theme.CHERRY_GROVE, Theme.LUSH_GARDEN, Theme.OLD_TAIGA,
                Theme.SNOWY_PEAK, Theme.DESERT_OASIS, Theme.BADLANDS_MESA, Theme.MUSHROOM_ISLE
            };
            theme = owThemes[rng.nextInt(owThemes.length)];
        }

        Palette pal = buildPalette(theme, rng);
        int radius = 13 + rng.nextInt(12); // 13..24
        int depth = (int) (radius * (0.95 + rng.nextDouble() * 0.65));
        int altitude = isEndDimension ? (38 + rng.nextInt(42)) : (48 + rng.nextInt(58));
        int centerY = Math.min(maxBuildY - 26, Math.max(minBuildY + depth + 10, surfaceY + altitude));
        if (centerY - depth <= minBuildY + 2) return null;

        int satCount = shape == Shape.ARCHIPELAGO ? (2 + rng.nextInt(2)) : (rng.nextDouble() < 0.35 ? 1 : 0);
        Lobe[] lobes = new Lobe[1 + satCount];
        lobes[0] = makeLobe(0, 0, 0, radius, depth, 4.5 + rng.nextDouble() * 3.5, false, rng);
        for (int i = 0; i < satCount; i++) {
            double ang = (i * 2.0 * Math.PI / satCount) + rng.nextDouble() * 0.9;
            double satR = Math.max(4.5, radius * (0.28 + rng.nextDouble() * 0.16));
            double dist = Math.min(34.0 - satR, radius + satR + 4.5 + rng.nextDouble() * 4.5);
            double satD = Math.max(5.0, depth * (0.45 + rng.nextDouble() * 0.15));
            double satDy = (rng.nextDouble() - 0.35) * 6.0;
            lobes[1 + i] = makeLobe(Math.cos(ang) * dist, Math.sin(ang) * dist, satDy, satR, satD, 2.2, true, rng);
        }

        int scanExtent = 39; // strictly < 44 cell padding so islands NEVER cross macro-cell boundaries
        Map<Long, Integer> topGrid = new HashMap<>(1024);
        Map<Long, Integer> botGrid = new HashMap<>(1024);
        Map<Long, Integer> lobeGrid = new HashMap<>(1024);

        int minIslandY = maxBuildY;
        int maxIslandY = minBuildY;
        double topRelief = (shape == Shape.ALPINE_SPIRE) ? 7.5 : (shape == Shape.FLOATING_PLATEAU ? 2.8 : 4.8);

        // Pass 1: Compute continuous height envelope so we know true neighbor slope / cliff exposure!
        for (int ox = -scanExtent; ox <= scanExtent; ox++) {
            int wx = centerX + ox;
            for (int oz = -scanExtent; oz <= scanExtent; oz++) {
                int wz = centerZ + oz;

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
                        + (fbm2d(lobe.warpSeed, wx * 0.085, wz * 0.085, 2) - 0.5) * 0.30;
                    double effR = lobe.radius * Math.max(0.45, 1.0 + warp);
                    if (dist >= effR) continue;

                    double normR = dist / effR;
                    double topNoise = fbm2d(seed + 17L, wx * 0.06, wz * 0.06, 3);
                    double botNoise = fbm2d(seed + 53L, wx * 0.11, wz * 0.11, 3);
                    double cragNoise = fbm2d(seed + 79L, wx * 0.17, wz * 0.17, 2);

                    double topOff;
                    double botOff;
                    switch (shape) {
                        case FLOATING_PLATEAU -> {
                            topOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.38) * 2.4 + (topNoise - 0.5) * 2.2;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.72) * lobe.depth * (0.62 + botNoise * 0.48 + cragNoise * 0.22);
                        }
                        case CRATER_LAKE -> {
                            double rim = !lobe.satellite ? Math.sin(normR * Math.PI) * 3.2 - Math.max(0.0, 0.52 - normR) * 6.5 : 1.0;
                            topOff = rim + (topNoise - 0.5) * 2.4;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.85) * lobe.depth * (0.60 + botNoise * 0.45 + cragNoise * 0.25);
                        }
                        case ALPINE_SPIRE -> {
                            topOff = Math.pow(Math.max(0.0, 1.0 - normR), 1.28) * (lobe.satellite ? 4.0 : topRelief * 1.45) + (topNoise - 0.5) * 2.8;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR), 1.38) * lobe.depth * 1.25 * (0.62 + botNoise * 0.48 + cragNoise * 0.28);
                        }
                        default -> {
                            topOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.65) * (lobe.satellite ? 2.6 : topRelief) + (topNoise - 0.5) * 3.0;
                            botOff = Math.pow(Math.max(0.0, 1.0 - normR * normR), 0.88) * lobe.depth * (0.58 + botNoise * 0.52 + cragNoise * 0.26);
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
            }
        }

        if (topGrid.isEmpty()) return null;

        // Pass 2: Materialize vanilla-authentic terrain columns (slope-exposed rock cliffs, wavy 3D noise strata, interior-only ores)
        PrimitiveBlockMap map = new PrimitiveBlockMap(32768);
        for (Map.Entry<Long, Integer> entry : topGrid.entrySet()) {
            long xzKey = entry.getKey();
            int wx = (int) (xzKey >> 32);
            int wz = (int) xzKey;
            int dxKey = (wx - centerX) + ORIGIN_PAD;
            int dzKey = (wz - centerZ) + ORIGIN_PAD;
            if (dxKey <= 0 || dzKey <= 0 || dxKey > 255 || dzKey > 255) continue;

            int bestTop = entry.getValue();
            int bestBot = botGrid.get(xzKey);
            int thickness = bestTop - bestBot + 1;

            Integer n1 = topGrid.get(packXZ(wx + 1, wz));
            Integer n2 = topGrid.get(packXZ(wx - 1, wz));
            Integer n3 = topGrid.get(packXZ(wx, wz + 1));
            Integer n4 = topGrid.get(packXZ(wx, wz - 1));
            boolean isRimEdge = n1 == null || n2 == null || n3 == null || n4 == null;
            int minNeighborTop = Math.min(
                Math.min(n1 != null ? n1 : bestTop - 6, n2 != null ? n2 : bestTop - 6),
                Math.min(n3 != null ? n3 : bestTop - 6, n4 != null ? n4 : bestTop - 6)
            );
            int slopeDrop = bestTop - minNeighborTop;
            boolean cliffExposed = !pal.isDesert && !pal.isEnd && (slopeDrop >= 3 || (isRimEdge && thickness <= 5));
            int soilDepth = cliffExposed ? 0 : (1 + (int) Math.round(fbm2d(seed + 313L, wx * 0.14, wz * 0.14, 2) * 1.8));
            double deepShift = (fbm2d(seed + 271L, wx * 0.09, wz * 0.09, 2) - 0.5) * 9.0;

            for (int wy = bestBot; wy <= bestTop; wy++) {
                int depthFromTop = bestTop - wy;

                // Small interior caves only away from shell & top soil
                if (!isRimEdge && thickness >= 10 && depthFromTop >= 4 && wy >= bestBot + 3) {
                    double c = fbm3d(seed + 91L, wx * 0.11, wy * 0.13, wz * 0.11);
                    if (c > 0.72) continue;
                }

                // Interior-only vanilla-scale ore pockets (NEVER exposed on outer underside shell!)
                boolean isOre = !isRimEdge && depthFromTop >= 4 && wy >= bestBot + 3 && pal.ores.length > 0 &&
                    hash3(seed + 509L, wx >> 2, wy >> 2, wz >> 2) > 0.74 &&
                    fbm3d(seed + 433L, wx * 0.36, wy * 0.42, wz * 0.36) > 0.72;

                BlockState blk;
                if (isOre) {
                    blk = pal.ores[rng.nextInt(pal.ores.length)];
                } else if (depthFromTop == 0) {
                    blk = cliffExposed ? pal.rock : pal.top;
                } else if (depthFromTop <= soilDepth) {
                    blk = pal.isBadlands ? badlandsStrata(wy) : pal.sub;
                } else if (pal.isDesert && depthFromTop <= soilDepth + 3) {
                    blk = Blocks.SANDSTONE.defaultBlockState();
                } else if (pal.isBadlands && depthFromTop <= 8) {
                    blk = badlandsStrata(wy);
                } else {
                    // Organic 3D wavy stone/deepslate & stone-pocket variation — zero horizontal pancake lines!
                    double strata = fbm3d(seed + 211L, wx * 0.08, wy * 0.14, wz * 0.08);
                    boolean isDeepZone = depthFromTop >= 15 + deepShift && wy < centerY - 10 + deepShift;
                    if (isDeepZone) {
                        blk = pal.deepRock;
                    } else if (strata < 0.24) {
                        blk = pal.stonePocket;
                    } else {
                        blk = pal.rock;
                    }
                }

                if (wy == bestBot && blk.getBlock() instanceof FallingBlock) {
                    blk = pal.isDesert ? Blocks.SANDSTONE.defaultBlockState() : pal.rock;
                }
                map.put(packLocal(dxKey, dzKey, wy - minBuildY), blk, (byte) 0);
            }
        }

        // Natural vanilla-style concave lakes/pools (overlapping organic basins + gentle shoreline, zero square pits!)
        Set<Long> waterFootprint = new HashSet<>(128);
        boolean addWater = pal.allowWater && (shape == Shape.CRATER_LAKE || rng.nextDouble() < 0.40);
        if (addWater) {
            carveVanillaStylePond(centerX, centerZ, radius, minBuildY, pal, topGrid, waterFootprint, map, rng);
        }

        // Pure natural flora, trees, mushrooms & snow layers (outside water!)
        placeFloraAndTrees(centerX, centerZ, minBuildY, maxBuildY, pal, topGrid, waterFootprint, map, rng);

        // Underside hanging vines, glow berries & hanging roots
        if (pal.allowHanging) {
            placeHangingDetails(centerX, centerZ, minBuildY, botGrid, map, rng);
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

    private static BlockState badlandsStrata(int wy) {
        return switch (Math.floorMod(wy, 7)) {
            case 0 -> Blocks.ORANGE_TERRACOTTA.defaultBlockState();
            case 1, 2 -> Blocks.TERRACOTTA.defaultBlockState();
            case 3 -> Blocks.YELLOW_TERRACOTTA.defaultBlockState();
            case 4 -> Blocks.RED_TERRACOTTA.defaultBlockState();
            case 5 -> Blocks.BROWN_TERRACOTTA.defaultBlockState();
            default -> Blocks.WHITE_TERRACOTTA.defaultBlockState();
        };
    }

    /**
     * Carves an organic vanilla LakeFeature-style multi-blob concave water basin flush with its lowest shore.
     * No square walls, no floating water, and no artificial rim blocks.
     */
    private static void carveVanillaStylePond(
        int cx, int cz, int radius, int minBuildY, Palette pal,
        Map<Long, Integer> topGrid, Set<Long> waterFootprint, PrimitiveBlockMap map, Random rng
    ) {
        // Pick a random interior spot (not always dead center!)
        double pAng = rng.nextDouble() * 2.0 * Math.PI;
        double pDist = rng.nextDouble() * Math.max(1.0, radius * 0.30);
        int px = cx + (int) Math.round(Math.cos(pAng) * pDist);
        int pz = cz + (int) Math.round(Math.sin(pAng) * pDist);

        // Generate 3..5 overlapping irregular LakeFeature sub-blobs
        int blobCount = 3 + rng.nextInt(3);
        double[] bx = new double[blobCount];
        double[] bz = new double[blobCount];
        double[] brx = new double[blobCount];
        double[] brz = new double[blobCount];
        for (int i = 0; i < blobCount; i++) {
            bx[i] = px + (rng.nextDouble() - 0.5) * 4.5;
            bz[i] = pz + (rng.nextDouble() - 0.5) * 4.5;
            brx[i] = 2.0 + rng.nextDouble() * 2.4;
            brz[i] = 2.0 + rng.nextDouble() * 2.4;
        }

        Set<Long> basinCols = new HashSet<>(64);
        int scan = 8;
        for (int ox = -scan; ox <= scan; ox++) {
            for (int oz = -scan; oz <= scan; oz++) {
                int wx = px + ox;
                int wz = pz + oz;
                long k = packXZ(wx, wz);
                if (!topGrid.containsKey(k)) continue;
                boolean inside = false;
                for (int i = 0; i < blobCount; i++) {
                    double dx = (wx - bx[i]) / brx[i];
                    double dz = (wz - bz[i]) / brz[i];
                    if (dx * dx + dz * dz < 1.0) {
                        inside = true;
                        break;
                    }
                }
                if (inside) basinCols.add(k);
            }
        }
        if (basinCols.size() < 7) return;

        // Ensure every basin column has a solid non-rim shore neighbor and find lowest shore elevation
        int minShoreY = Integer.MAX_VALUE;
        for (long k : basinCols) {
            int wx = (int) (k >> 32);
            int wz = (int) k;
            long[] nKeys = new long[] { packXZ(wx + 1, wz), packXZ(wx - 1, wz), packXZ(wx, wz + 1), packXZ(wx, wz - 1) };
            for (long nk : nKeys) {
                Integer nt = topGrid.get(nk);
                if (nt == null) return; // Too close to outer cliff edge
                if (!basinCols.contains(nk) && nt < minShoreY) {
                    minShoreY = nt;
                }
            }
        }
        if (minShoreY == Integer.MAX_VALUE) return;

        int waterY = minShoreY;
        for (long k : basinCols) {
            int wx = (int) (k >> 32);
            int wz = (int) k;
            int dxk = wx - cx + ORIGIN_PAD;
            int dzk = wz - cz + ORIGIN_PAD;
            if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;

            Integer t = topGrid.get(k);
            if (t == null) continue;
            // Deeper in the center, 1-block shallow at edges
            boolean centerDeep = basinCols.contains(packXZ(wx + 1, wz)) && basinCols.contains(packXZ(wx - 1, wz))
                && basinCols.contains(packXZ(wx, wz + 1)) && basinCols.contains(packXZ(wx, wz - 1));
            int depth = centerDeep ? 2 : 1;
            int bedY = waterY - depth;

            // Natural underwater bed + sealed rock floor beneath
            map.put(packLocal(dxk, dzk, bedY - 1 - minBuildY), pal.rock, (byte) 0);
            map.put(packLocal(dxk, dzk, bedY - minBuildY), pal.lakeBed, (byte) 0);
            for (int y = bedY + 1; y <= waterY; y++) {
                map.put(packLocal(dxk, dzk, y - minBuildY), Blocks.WATER.defaultBlockState(), (byte) 1);
            }
            for (int y = waterY + 1; y <= t + 2; y++) {
                map.remove(packLocal(dxk, dzk, y - minBuildY));
            }
            topGrid.put(k, waterY);
            waterFootprint.add(k);
        }

        // Occasional natural cliffside waterfall sourced cleanly from the island rim
        if (rng.nextDouble() < 0.35) {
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

    private static void placeFloraAndTrees(
        int cx, int cz, int minBuildY, int maxBuildY, Palette pal,
        Map<Long, Integer> topGrid, Set<Long> waterFootprint, PrimitiveBlockMap map, Random rng
    ) {
        int treeCount = 0;
        for (Map.Entry<Long, Integer> entry : topGrid.entrySet()) {
            long k = entry.getKey();
            if (waterFootprint.contains(k)) continue;
            int wx = (int) (k >> 32);
            int wz = (int) k;
            int ty = entry.getValue();
            int dxk = wx - cx + ORIGIN_PAD;
            int dzk = wz - cz + ORIGIN_PAD;
            if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;

            BlockState topState = map.get(packLocal(dxk, dzk, ty - minBuildY));
            if (topState == null || !topState.getFluidState().isEmpty()) continue;

            if (pal.allowSnow && topState.getBlock() == Blocks.SNOW_BLOCK &&
                map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null && rng.nextDouble() < 0.22) {
                map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), Blocks.SNOW.defaultBlockState(), (byte) 2);
            }

            if (pal.isEnd) {
                if (rng.nextInt(42) == 0 && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null) {
                    map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), Blocks.CHORUS_PLANT.defaultBlockState(), (byte) 2);
                    map.put(packLocal(dxk, dzk, ty + 2 - minBuildY), Blocks.CHORUS_FLOWER.defaultBlockState(), (byte) 2);
                }
                continue;
            }

            // Trees only grow on dirt/grass/moss/podzol/mycelium, never bare cliff rock or desert sand
            boolean validSoil = !pal.isDesert && !pal.isBadlands && topState.getBlock() != pal.rock.getBlock();
            if (validSoil && treeCount < 8 && Math.floorMod(wx * 73 + wz * 37, 31) == 0 && rng.nextDouble() < 0.45 &&
                ty + 9 < maxBuildY && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null) {
                placeVanillaStyleTree(wx, ty + 1, wz, cx, cz, minBuildY, pal, map, rng);
                treeCount++;
                continue;
            }

            if (pal.flora.length > 0 && (pal.isDesert || pal.isBadlands || topState.getBlock() != pal.rock.getBlock()) &&
                rng.nextDouble() < 0.14 && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null) {
                map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), pal.flora[rng.nextInt(pal.flora.length)], (byte) 2);
            }
        }
    }

    private static void placeVanillaStyleTree(
        int tx, int ty, int tz, int cx, int cz, int minBuildY,
        Palette pal, PrimitiveBlockMap map, Random rng
    ) {
        if (pal.treeStyle == TreeStyle.MUSHROOM) {
            int h = 4 + rng.nextInt(2);
            for (int i = 0; i < h; i++) {
                map.put(packLocal(tx - cx + ORIGIN_PAD, tz - cz + ORIGIN_PAD, ty + i - minBuildY), Blocks.MUSHROOM_STEM.defaultBlockState(), (byte) 0);
            }
            boolean red = rng.nextBoolean();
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
            return;
        }

        if (pal.treeStyle == TreeStyle.SPRUCE) {
            int h = 6 + rng.nextInt(3);
            for (int i = 0; i < h; i++) {
                map.put(packLocal(tx - cx + ORIGIN_PAD, tz - cz + ORIGIN_PAD, ty + i - minBuildY), pal.log, (byte) 0);
            }
            for (int yOff = 2; yOff <= h + 1; yOff++) {
                int r = (yOff == h + 1) ? 0 : (yOff == h || yOff == h - 2 || yOff == 2) ? 1 : 2;
                for (int ox = -r; ox <= r; ox++) {
                    for (int oz = -r; oz <= r; oz++) {
                        if (r == 2 && Math.abs(ox) == 2 && Math.abs(oz) == 2) continue;
                        int dxk = tx + ox - cx + ORIGIN_PAD;
                        int dzk = tz + oz - cz + ORIGIN_PAD;
                        if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255) {
                            map.putIfAbsent(packLocal(dxk, dzk, ty + yOff - minBuildY), pal.leaves, (byte) 2);
                        }
                    }
                }
            }
            return;
        }

        int h = (pal.treeStyle == TreeStyle.BIRCH) ? (5 + rng.nextInt(2)) : (4 + rng.nextInt(3));
        for (int i = 0; i < h; i++) {
            map.put(packLocal(tx - cx + ORIGIN_PAD, tz - cz + ORIGIN_PAD, ty + i - minBuildY), pal.log, (byte) 0);
        }
        for (int ly = ty + h - 2; ly <= ty + h + 1; ly++) {
            int r = (ly == ty + h + 1) ? 1 : 2;
            for (int ox = -r; ox <= r; ox++) {
                for (int oz = -r; oz <= r; oz++) {
                    if (Math.abs(ox) == r && Math.abs(oz) == r && (ly >= ty + h || rng.nextBoolean())) continue;
                    int dxk = tx + ox - cx + ORIGIN_PAD;
                    int dzk = tz + oz - cz + ORIGIN_PAD;
                    if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255) {
                        map.putIfAbsent(packLocal(dxk, dzk, ly - minBuildY), pal.leaves, (byte) 2);
                    }
                }
            }
        }
    }

    private static void placeHangingDetails(
        int cx, int cz, int minBuildY, Map<Long, Integer> botGrid,
        PrimitiveBlockMap map, Random rng
    ) {
        for (Map.Entry<Long, Integer> entry : botGrid.entrySet()) {
            if (rng.nextDouble() > 0.06) continue;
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
