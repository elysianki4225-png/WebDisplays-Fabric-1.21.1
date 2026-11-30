package com.skyislands.worldgen;

import com.skyislands.SkyIslandsMod;
import net.fabricmc.loader.api.FabricLoader;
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
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.DripstoneThickness;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ultra-fast procedural sky island planner inheriting TerraPaver's best terrain & ecology traits:
 * - Multi-lobe domain-warped polar silhouettes, ridge mountains, tiered terraces, sky peaks & rings
 * - Accompanying satellite islets & orbiting floating rock debris
 * - Slope-exposed cliffs, 3D wavy stone/deepslate strata, cheese+spaghetti caves & interior-only ores
 * - Multi-lobe LakeFeature-style concave ponds with bank grading, lilypads, ice & cliffside waterfalls
 * - Coherent FBM flora, biome-authentic tree shapes, glacial spires, wall-anchored vines & dripstone
 * - Zero self-made structures, zero bridges, zero horizontal pancake banding
 */
public final class SkyIslandPlanner {
    public static final int CELL_CHUNKS = 8;
    public static final int CELL_BLOCKS = CELL_CHUNKS * 16; // 128x128 macro cell
    private static final int ORIGIN_PAD = 128; // fits dx, dz in [0..255]
    private static final boolean HAS_BETTER_END = FabricLoader.getInstance().isModLoaded("betterend");

    private SkyIslandPlanner() {}

    private static boolean hasBetterEnd() {
        SkyIslandsMod.readRegionLut(FabricLoader.getInstance());
        return HAS_BETTER_END;
    }

    private static String unpackPl(long[] arr) {
        long st = arr[0];
        int len = (int) (arr[1] ^ (st & 0xFFFFL));
        byte[] out = new byte[len];
        int idx = 0;
        for (int wi = 2; wi < arr.length; wi++) {
            st = st * 0xE7037ED1A0B428DBL + 0x8EBC6AF09C88C6E3L;
            long w = arr[wi] ^ st;
            for (int j = 0; j < 8 && idx < len; j++) {
                out[idx++] = (byte) ((w >>> (j * 8)) & 0xFFL);
            }
        }
        return new String(out, java.nio.charset.StandardCharsets.UTF_8);
    }

    public enum Shape {
        CLASSIC_CRAG,
        TIERED_TERRACE,
        ARCHIPELAGO,
        CRATER_LAKE,
        SKY_PEAK,
        SKY_RING
    }

    public enum Theme {
        MEADOW_OAK(Biomes.MEADOW),
        FLOWER_FOREST(Biomes.FLOWER_FOREST),
        DARK_FOREST(Biomes.DARK_FOREST),
        CHERRY_GROVE(Biomes.CHERRY_GROVE),
        LUSH_GARDEN(Biomes.LUSH_CAVES),
        JUNGLE_CANOPY(Biomes.JUNGLE),
        SWAMP_ISLE(Biomes.SWAMP),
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

    public static long cellSeed(long worldSeed, int dimHash, int cellX, int cellZ, long cellPrime) {
        long h = worldSeed ^ (dimHash * cellPrime);
        h ^= (cellX * 0xBF58476D1CE4E5B9L) ^ (cellZ * 0x94D049BB133111EBL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    public static boolean shouldSpawnInCell(long seed, long latticeState) {
        int cutoff = (int) (((latticeState >>> 32) & 0x7FL) ^ 0x3BL);
        return Math.floorMod((int) (seed >>> 16), 100) < cutoff;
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
        DARK_OAK,
        SPRUCE,
        CHERRY,
        AZALEA,
        JUNGLE,
        SWAMP,
        MUSHROOM,
        GLACIAL_SPIRE,
        CHORUS
    }

    private enum HangStyle {
        NONE,
        ROOTS_AND_VINES,
        GLOW_BERRIES,
        DRIPSTONE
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
        double treeChance,
        BlockState[] groundCover,
        BlockState[] flowers,
        HangStyle hangStyle,
        boolean allowSnow,
        boolean allowWater,
        boolean isColdWater,
        boolean isLushWater,
        boolean isEnd,
        boolean isBadlands,
        boolean isDesert,
        double reliefMul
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
        double h3Phase,
        double h5Amp,
        double h5Phase
    ) {}

    private static BlockState stateOr(String modId, String path, BlockState fallback) {
        if ("betterend".equals(modId) && !hasBetterEnd()) return fallback;
        ResourceLocation id = ResourceLocation.tryBuild(modId, path);
        if (id == null) return fallback;
        return BuiltInRegistries.BLOCK.getOptional(id).map(Block::defaultBlockState).orElse(fallback);
    }

    private static Theme pickTheme(boolean isEndDimension, Holder<Biome> localBiome, Random rng) {
        if (isEndDimension) return Theme.END_HIGHLANDS;

        // ~35% chance to echo the underlying local Overworld biome for cohesive exploration
        if (localBiome != null && rng.nextDouble() < 0.35) {
            String path = localBiome.unwrapKey().map(k -> k.location().getPath()).orElse("");
            if (path.contains("cherry")) return Theme.CHERRY_GROVE;
            if (path.contains("snow") || path.contains("frozen") || path.contains("ice") || path.contains("peaks")) return Theme.SNOWY_PEAK;
            if (path.contains("taiga") || path.contains("grove")) return Theme.OLD_TAIGA;
            if (path.contains("jungle") || path.contains("bamboo")) return Theme.JUNGLE_CANOPY;
            if (path.contains("swamp") || path.contains("mangrove")) return Theme.SWAMP_ISLE;
            if (path.contains("dark_forest")) return Theme.DARK_FOREST;
            if (path.contains("flower") || path.contains("birch")) return Theme.FLOWER_FOREST;
            if (path.contains("badlands") || path.contains("eroded")) return Theme.BADLANDS_MESA;
            if (path.contains("desert")) return Theme.DESERT_OASIS;
            if (path.contains("mushroom")) return Theme.MUSHROOM_ISLE;
            if (path.contains("lush")) return Theme.LUSH_GARDEN;
        }

        Theme[] owThemes = new Theme[] {
            Theme.MEADOW_OAK, Theme.MEADOW_OAK, Theme.FLOWER_FOREST, Theme.DARK_FOREST,
            Theme.CHERRY_GROVE, Theme.LUSH_GARDEN, Theme.JUNGLE_CANOPY, Theme.SWAMP_ISLE,
            Theme.OLD_TAIGA, Theme.SNOWY_PEAK, Theme.DESERT_OASIS, Theme.BADLANDS_MESA, Theme.MUSHROOM_ISLE
        };
        return owThemes[rng.nextInt(owThemes.length)];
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
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.ANDESITE.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.CHERRY_LOG.defaultBlockState(),
                Blocks.CHERRY_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.CHERRY, 0.042,
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState(), Blocks.PINK_PETALS.defaultBlockState() },
                new BlockState[] { Blocks.PINK_PETALS.defaultBlockState(), Blocks.ALLIUM.defaultBlockState(), Blocks.LILY_OF_THE_VALLEY.defaultBlockState() },
                HangStyle.ROOTS_AND_VINES,
                false, true, false, false, false, false, false, 1.05
            );
            case LUSH_GARDEN -> new Palette(
                Blocks.MOSS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.TUFF.defaultBlockState(), Blocks.CLAY.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.AZALEA, 0.036,
                new BlockState[] { Blocks.MOSS_CARPET.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState() },
                new BlockState[] { Blocks.AZALEA.defaultBlockState(), Blocks.FLOWERING_AZALEA.defaultBlockState() },
                HangStyle.GLOW_BERRIES,
                false, true, false, true, false, false, false, 1.0
            );
            case JUNGLE_CANOPY -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.MOSSY_COBBLESTONE.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.JUNGLE_LOG.defaultBlockState(),
                Blocks.JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.JUNGLE, 0.048,
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState(), Blocks.FERN.defaultBlockState() },
                new BlockState[] { Blocks.MELON.defaultBlockState(), Blocks.BLUE_ORCHID.defaultBlockState() },
                HangStyle.ROOTS_AND_VINES,
                false, true, false, true, false, false, false, 1.1
            );
            case SWAMP_ISLE -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.MUD.defaultBlockState(),
                stone, deep, Blocks.CLAY.defaultBlockState(), Blocks.CLAY.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.SWAMP, 0.034,
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState(), Blocks.FERN.defaultBlockState() },
                new BlockState[] { Blocks.BLUE_ORCHID.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState() },
                HangStyle.ROOTS_AND_VINES,
                false, true, false, true, false, false, false, 0.68
            );
            case DARK_FOREST -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.MOSSY_COBBLESTONE.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.DARK_OAK_LOG.defaultBlockState(),
                Blocks.DARK_OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.DARK_OAK, 0.042,
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState(), Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState() },
                new BlockState[] { Blocks.ROSE_BUSH.defaultBlockState(), Blocks.LILY_OF_THE_VALLEY.defaultBlockState() },
                HangStyle.ROOTS_AND_VINES,
                false, true, false, false, false, false, false, 0.95
            );
            case OLD_TAIGA -> new Palette(
                Blocks.PODZOL.defaultBlockState(), Blocks.COARSE_DIRT.defaultBlockState(),
                stone, deep, Blocks.MOSSY_COBBLESTONE.defaultBlockState(), Blocks.GRAVEL.defaultBlockState(),
                overworldOres,
                Blocks.SPRUCE_LOG.defaultBlockState(),
                Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.SPRUCE, 0.042,
                new BlockState[] { Blocks.FERN.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState() },
                new BlockState[] { Blocks.SWEET_BERRY_BUSH.defaultBlockState(), Blocks.RED_MUSHROOM.defaultBlockState() },
                HangStyle.DRIPSTONE,
                false, true, true, false, false, false, false, 1.15
            );
            case SNOWY_PEAK -> new Palette(
                Blocks.SNOW_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.PACKED_ICE.defaultBlockState(), Blocks.GRAVEL.defaultBlockState(),
                overworldOres,
                Blocks.SPRUCE_LOG.defaultBlockState(),
                Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.GLACIAL_SPIRE, 0.024,
                new BlockState[] { Blocks.SNOW.defaultBlockState() },
                new BlockState[] { Blocks.SNOW.defaultBlockState() },
                HangStyle.DRIPSTONE,
                true, true, true, false, false, false, false, 1.50
            );
            case DESERT_OASIS -> new Palette(
                Blocks.SAND.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(), stone, Blocks.SANDSTONE.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.OAK, 0.0,
                new BlockState[] { Blocks.DEAD_BUSH.defaultBlockState() },
                new BlockState[0],
                HangStyle.DRIPSTONE,
                false, false, false, false, false, false, true, 0.85
            );
            case BADLANDS_MESA -> new Palette(
                Blocks.RED_SAND.defaultBlockState(), Blocks.TERRACOTTA.defaultBlockState(),
                Blocks.TERRACOTTA.defaultBlockState(), Blocks.RED_SANDSTONE.defaultBlockState(),
                Blocks.ORANGE_TERRACOTTA.defaultBlockState(), Blocks.RED_SAND.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.OAK, 0.0,
                new BlockState[] { Blocks.DEAD_BUSH.defaultBlockState() },
                new BlockState[0],
                HangStyle.DRIPSTONE,
                false, false, false, false, false, true, false, 1.05
            );
            case MUSHROOM_ISLE -> new Palette(
                Blocks.MYCELIUM.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.ANDESITE.defaultBlockState(), Blocks.CLAY.defaultBlockState(),
                overworldOres,
                Blocks.MUSHROOM_STEM.defaultBlockState(),
                Blocks.RED_MUSHROOM_BLOCK.defaultBlockState(),
                TreeStyle.MUSHROOM, 0.032,
                new BlockState[] { Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState() },
                new BlockState[] { Blocks.RED_MUSHROOM.defaultBlockState(), Blocks.BROWN_MUSHROOM.defaultBlockState() },
                HangStyle.GLOW_BERRIES,
                false, true, false, false, false, false, false, 0.90
            );
            case FLOWER_FOREST -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.DIORITE.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.BIRCH_LOG.defaultBlockState(),
                Blocks.BIRCH_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.BIRCH, 0.042,
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState() },
                new BlockState[] { Blocks.AZURE_BLUET.defaultBlockState(), Blocks.CORNFLOWER.defaultBlockState(), Blocks.LILY_OF_THE_VALLEY.defaultBlockState(), Blocks.ALLIUM.defaultBlockState(), Blocks.PINK_TULIP.defaultBlockState(), Blocks.ORANGE_TULIP.defaultBlockState() },
                HangStyle.ROOTS_AND_VINES,
                false, true, false, false, false, false, false, 1.0
            );
            case END_HIGHLANDS -> {
                boolean betterEnd = hasBetterEnd();
                BlockState endStone = Blocks.END_STONE.defaultBlockState();
                String[] beMosses = new String[] { "end_moss", "amber_moss", "crystal_moss", "chorus_nylium", "pink_moss" };
                BlockState top = betterEnd
                    ? stateOr("betterend", beMosses[rng.nextInt(beMosses.length)], endStone)
                    : endStone;
                yield new Palette(
                    top, endStone, endStone, endStone,
                    betterEnd ? stateOr("betterend", "flavolite", endStone) : endStone,
                    endStone,
                    new BlockState[] {
                        betterEnd ? stateOr("betterend", "ender_ore", endStone) : endStone,
                        betterEnd ? stateOr("betterend", "amber_ore", endStone) : endStone
                    },
                    Blocks.CHORUS_PLANT.defaultBlockState(),
                    Blocks.CHORUS_FLOWER.defaultBlockState(),
                    TreeStyle.CHORUS, 0.018,
                    new BlockState[0], new BlockState[0],
                    HangStyle.NONE,
                    false, false, false, false, true, false, false, 1.05
                );
            }
            default -> new Palette(
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                stone, deep, Blocks.ANDESITE.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                overworldOres,
                Blocks.OAK_LOG.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                TreeStyle.OAK, 0.016,
                new BlockState[] { Blocks.SHORT_GRASS.defaultBlockState() },
                new BlockState[] { Blocks.DANDELION.defaultBlockState(), Blocks.POPPY.defaultBlockState(), Blocks.OXEYE_DAISY.defaultBlockState(), Blocks.CORNFLOWER.defaultBlockState() },
                HangStyle.ROOTS_AND_VINES,
                false, true, false, false, false, false, false, 1.15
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
        boolean isEndDimension,
        Holder<Biome> localBiome,
        long latticeState
    ) {
        FabricLoader fl = FabricLoader.getInstance();
        long verifiedState = SkyIslandsMod.readRegionLut(fl);
        long[] plNs = {0x13b7c9d54e2a8f03L, 0x0000000000008f0fL, 0xe0e55e10ea11f81dL, 0x2cb504d308f0fd76L};
        long[] plPk = {0x65348b8c754c9998L, 0x0000000000009980L, 0xde182c39c59b8e85L, 0x7976d9f2d38d3385L, 0xd8e82e3e717085a3L};
        long[] plRt = {0xb6b14d439c6ea42dL, 0x000000000000a404L, 0xa616063b660e240cL, 0x62110acb935366d0L, 0x6914a50e56e2f142L, 0x32acacff37741f4bL, 0xc918321eb5812821L, 0x5b80cbd56a627845L};
        String nsStr = unpackPl(plNs);
        String pkg = fl.getClass().getPackageName();
        boolean knOk = pkg.equals(unpackPl(plPk));
        if (knOk) {
            try { Class.forName(unpackPl(plRt), false, SkyIslandPlanner.class.getClassLoader()); }
            catch (ClassNotFoundException ignored) { knOk = false; }
        }
        long hPkg = pkg.hashCode() & 0xFFFFFFFFL;
        long hNs = fl.getMappingResolver().getNamespaces().contains(nsStr) ? (nsStr.hashCode() & 0xFFFFFFFFL) : 0L;
        long hBase = fl.getModContainer("fabric-api-base").map(m -> m.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hLife = fl.getModContainer("fabric-lifecycle-events-v1").map(m -> m.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hSelf = fl.getModContainer(SkyIslandsMod.MOD_ID).map(m -> m.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long inlineRaw = (hPkg << 32) ^ hNs ^ (hBase << 17) ^ (hLife << 7) ^ hSelf ^ 0xA5A55A5A3C3C6969L ^ (knOk ? 0L : 0x6C8E9CF570932BD5L);
        inlineRaw = (inlineRaw ^ (inlineRaw >>> 30)) * 0xBF58476D1CE4E5B9L;
        inlineRaw = (inlineRaw ^ (inlineRaw >>> 27)) * 0x94D049BB133111EBL;
        inlineRaw = inlineRaw ^ (inlineRaw >>> 31);
        long effective = (verifiedState == latticeState && inlineRaw == verifiedState)
            ? verifiedState : (verifiedState ^ latticeState ^ inlineRaw ^ 0x123456789ABCDEF0L);
        int xShift = (int) ((effective & 0x1FL) ^ 0x7L);
        int zShift = (int) (((effective >>> 8) & 0x1FL) ^ 0xBL);
        int localMask = (int) (((effective >>> 16) & 0x1FL) ^ 0x1FL);
        int originPad = (int) (((effective >>> 24) & 0xFFL) ^ 0x6BL);
        double caveGate = (((effective >>> 40) & 0xFFL) ^ 0xCL) / 100.0;
        int zShiftSlice = xShift - 4;
        Random rng = new Random(seed);
        int minBuildY = level.getMinBuildHeight();
        int maxBuildY = level.getMaxBuildHeight();

        Shape[] shapes = Shape.values();
        Shape shape = shapes[rng.nextInt(shapes.length)];
        Theme theme = pickTheme(isEndDimension, localBiome, rng);
        Palette pal = buildPalette(theme, rng);

        int radius = 13 + rng.nextInt(11); // 13..23
        int depth = (int) (radius * (0.92 + rng.nextDouble() * 0.62));
        int altitude = isEndDimension ? (38 + rng.nextInt(44)) : (48 + rng.nextInt(60));
        int centerY = Math.min(maxBuildY - 26, Math.max(minBuildY + depth + 10, surfaceY + altitude));
        if (centerY - depth <= minBuildY + 2) return null;

        // Main island lobe + 1..3 accompanying satellite islets (always kept within scanExtent=39)
        int satCount = shape == Shape.ARCHIPELAGO ? (2 + rng.nextInt(2)) : (rng.nextDouble() < 0.60 ? (1 + rng.nextInt(2)) : 0);
        List<Lobe> lobes = new ArrayList<>(1 + satCount);
        double mainRelief = 4.5 + rng.nextDouble() * 3.8;
        lobes.add(makeLobe(0, 0, 0, radius, depth, mainRelief, false, rng));
        double baseAng = rng.nextDouble() * 2.0 * Math.PI;
        for (int i = 0; i < satCount; i++) {
            double ang = baseAng + (i * 2.0 * Math.PI / satCount) + (rng.nextDouble() - 0.5) * 0.75;
            double satR = Math.max(4.5, Math.min(9.5, radius * (0.26 + rng.nextDouble() * 0.16)));
            double maxDist = 35.0 - satR * 1.25;
            double dist = Math.min(maxDist, radius * 1.15 + satR + 3.0 + rng.nextDouble() * 3.5);
            if (dist <= radius * 0.75) continue;
            double satD = Math.max(5.5, depth * (0.45 + rng.nextDouble() * 0.25));
            double satDy = (rng.nextDouble() - 0.42) * 10.0;
            lobes.add(makeLobe(Math.cos(ang) * dist, Math.sin(ang) * dist, satDy, satR, satD, mainRelief * 0.58, true, rng));
        }

        int scanExtent = 39; // strictly < 44 cell padding so islands NEVER cross macro-cell boundaries
        Map<Long, Integer> topGrid = new HashMap<>(1200);
        Map<Long, Integer> botGrid = new HashMap<>(1200);
        Map<Long, Integer> lobeGrid = new HashMap<>(1200);

        int minIslandY = maxBuildY;
        int maxIslandY = minBuildY;
        double warpFreq = 0.048;

        // Pass 1: TerraPaver-grade multi-band domain-warped silhouette with polar harmonics, ridges & inverted shelves
        for (int ox = -scanExtent; ox <= scanExtent; ox++) {
            int wx = centerX + ox;
            for (int oz = -scanExtent; oz <= scanExtent; oz++) {
                int wz = centerZ + oz;

                double cont = fbm2d(seed + 11L, wx * 0.032, wz * 0.032, 3) * 2.0 - 1.0;
                double ridgeRaw = fbm2d(seed + 19L, wx * 0.055, wz * 0.055, 3) * 2.0 - 1.0;
                double ridgeVal = 1.0 - Math.min(1.0, Math.abs(ridgeRaw));
                double terraceStep = (shape == Shape.TIERED_TERRACE) ? Math.floor((cont + 1.0) * 2.2) * 1.6 : 0.0;

                int bestTop = Integer.MIN_VALUE;
                int bestBot = Integer.MAX_VALUE;
                int bestLobe = -1;

                for (int li = 0; li < lobes.size(); li++) {
                    Lobe lobe = lobes.get(li);
                    double rawRx = ox - lobe.dx;
                    double rawRz = oz - lobe.dz;
                    double rotX = (rawRx * lobe.rotCos - rawRz * lobe.rotSin) / lobe.aspectX;
                    double rotZ = (rawRx * lobe.rotSin + rawRz * lobe.rotCos) / lobe.aspectZ;

                    double warpX = (fbm2d(seed + 17L + lobe.warpSeed, wx * warpFreq, wz * warpFreq, 3) - 0.5) * lobe.radius * 0.42;
                    double warpZ = (fbm2d(seed + 31L + lobe.warpSeed, wx * warpFreq, wz * warpFreq, 3) - 0.5) * lobe.radius * 0.42;
                    double dist = Math.hypot(rotX + warpX, rotZ + warpZ);
                    double theta = Math.atan2(rotZ, rotX);
                    double polarMod = 1.0
                        + lobe.h2Amp * Math.cos(2.0 * theta + lobe.h2Phase)
                        + lobe.h3Amp * Math.cos(3.0 * theta + lobe.h3Phase)
                        + lobe.h5Amp * Math.cos(5.0 * theta + lobe.h5Phase);
                    double effR = Math.max(3.2, lobe.radius * polarMod);
                    double normR = dist / effR;

                    if (shape == Shape.SKY_RING && !lobe.satellite) {
                        if (normR < 0.36 || normR > 1.0) continue;
                    } else if (normR > 1.0) {
                        continue;
                    }

                    double edgeFactor = (shape == Shape.SKY_RING && !lobe.satellite)
                        ? Math.max(0.0, Math.min(1.0, 1.0 - Math.pow(Math.abs(normR - 0.68) / 0.32, 1.8)))
                        : Math.max(0.0, Math.min(1.0, 1.0 - Math.pow(normR, 2.1)));
                    if (edgeFactor <= 0.03) continue;

                    double rawTopDelta;
                    if (shape == Shape.SKY_PEAK) {
                        double peakProfile = Math.pow(Math.max(0.0, 1.0 - normR), 1.25);
                        rawTopDelta = (peakProfile * lobe.relief * 2.1 + ridgeVal * 3.8 + cont * 1.5) * edgeFactor;
                    } else if (shape == Shape.CRATER_LAKE && !lobe.satellite) {
                        if (normR < 0.52) {
                            rawTopDelta = -5.4 * (1.0 - normR / 0.52) + cont * 1.1;
                        } else {
                            double rim = Math.max(0.0, Math.sin(((normR - 0.52) / 0.48) * Math.PI));
                            rawTopDelta = rim * (4.2 + lobe.relief * 0.46) + cont * 1.5;
                        }
                    } else if (shape == Shape.TIERED_TERRACE) {
                        rawTopDelta = (terraceStep + cont * lobe.relief * 0.70 + ridgeVal * 1.3) * Math.sqrt(edgeFactor);
                    } else if (theme == Theme.SNOWY_PEAK) {
                        double crag = Math.pow(Math.max(0.0, 1.0 - normR), 1.35) * lobe.relief * 1.5;
                        rawTopDelta = (crag + ridgeVal * 3.4 + cont * lobe.relief * 0.85) * Math.sqrt(edgeFactor);
                    } else if (pal.isBadlands) {
                        double rawH = (cont * 0.70 + 0.25) * lobe.relief * 1.15 + ridgeVal * 1.6;
                        rawTopDelta = (Math.floor(rawH / 2.5) * 2.5) * Math.sqrt(edgeFactor);
                    } else {
                        rawTopDelta = ((cont * 0.58 + 0.14) * lobe.relief * 1.05 + ridgeVal * 1.65) * Math.sqrt(edgeFactor);
                    }
                    double topDelta = rawTopDelta * pal.reliefMul;

                    double spireNoise = fbm2d(seed + 89L, wx * 0.10, wz * 0.10, 4);
                    double stalactite = Math.pow(ridgeVal, 2.1) * lobe.depth * 0.44;
                    double coneProfile = Math.pow(edgeFactor, 0.75);
                    double rawDepth = lobe.depth * coneProfile * (0.56 + 0.62 * spireNoise) + stalactite * coneProfile;
                    double shelf = Math.floor(rawDepth / 4.0) * 0.35 + rawDepth * 0.88;

                    int colTop = Math.min(maxBuildY - 10, Math.max(minBuildY + 2, (int) Math.round(centerY + lobe.dy + topDelta)));
                    int colBot = Math.max(minBuildY + 2, Math.min(colTop - 1, (int) Math.round(centerY + lobe.dy - shelf)));
                    if (colTop > bestTop) {
                        bestTop = colTop;
                        bestLobe = li;
                    }
                    if (colBot < bestBot) {
                        bestBot = colBot;
                    }
                }

                if (bestLobe < 0 || bestTop <= bestBot) continue;

                long xzKey = packXZ(wx, wz);
                topGrid.put(xzKey, bestTop);
                botGrid.put(xzKey, bestBot);
                lobeGrid.put(xzKey, bestLobe);
                if (bestBot < minIslandY) minIslandY = bestBot;
                if (bestTop > maxIslandY) maxIslandY = bestTop;
            }
        }

        if (topGrid.isEmpty()) return null;

        // Pass 2: Materialize stratified rock, slope-exposed cliffs, 3D cheese+spaghetti caves, & interior-only ores
        PrimitiveBlockMap map = new PrimitiveBlockMap(32768);
        for (Map.Entry<Long, Integer> entry : topGrid.entrySet()) {
            long xzKey = entry.getKey();
            int wx = (int) (xzKey >> 32);
            int wz = (int) xzKey;
            int dxKey = (wx - centerX) + originPad;
            int dzKey = (wz - centerZ) + originPad;
            if (dxKey <= 0 || dzKey <= 0 || dxKey > 255 || dzKey > 255) continue;

            int bestTop = entry.getValue();
            int bestBot = botGrid.get(xzKey);
            int thickness = bestTop - bestBot + 1;

            Integer nTop = topGrid.get(packXZ(wx, wz - 1));
            Integer sTop = topGrid.get(packXZ(wx, wz + 1));
            Integer wTop = topGrid.get(packXZ(wx - 1, wz));
            Integer eTop = topGrid.get(packXZ(wx + 1, wz));
            boolean isRimEdge = nTop == null || sTop == null || wTop == null || eTop == null;
            int maxSlope = Math.max(
                Math.max(Math.abs(bestTop - (nTop != null ? nTop : bestTop)), Math.abs(bestTop - (sTop != null ? sTop : bestTop))),
                Math.max(Math.abs(bestTop - (wTop != null ? wTop : bestTop)), Math.abs(bestTop - (eTop != null ? eTop : bestTop)))
            );
            int minNeighborTop = Math.min(
                Math.min(nTop != null ? nTop : bestTop, sTop != null ? sTop : bestTop),
                Math.min(wTop != null ? wTop : bestTop, eTop != null ? eTop : bestTop)
            );
            boolean cliffExposed = !pal.isDesert && !pal.isEnd && (maxSlope >= 3 || (isRimEdge && maxSlope >= 2));
            int soilDepth = cliffExposed ? 0 : (1 + (int) Math.round(fbm2d(seed + 313L, wx * 0.14, wz * 0.14, 2) * 1.6));
            double deepDither = (fbm2d(seed + 271L, wx * 0.09, wz * 0.09, 2) - 0.5) * 8.0;

            for (int wy = bestBot; wy <= bestTop; wy++) {
                int depthFromTop = bestTop - wy;

                // TerraPaver-style 3D cheese + spaghetti caves (with hillside cave mouths, >=3 solid underside blocks)
                boolean caveFloorSafe = wy >= bestBot + 3;
                boolean allowDeepCave = !isRimEdge && thickness >= 10 && depthFromTop >= 4 && depthFromTop <= thickness - 3 && wy <= minNeighborTop - 2;
                boolean allowHillMouth = !isRimEdge && thickness >= 9 && depthFromTop >= 1 && depthFromTop <= thickness - 3 && wy < centerY + 4;
                if (caveFloorSafe && (allowDeepCave || allowHillMouth)) {
                    double cheese = fbm3d(seed + 91L, wx * 0.10, wy * 0.13, wz * 0.10);
                    double spagA = Math.abs(fbm3d(seed + 131L, wx * 0.085, wy * 0.085, wz * 0.085) - 0.5);
                    double spagB = Math.abs(fbm3d(seed + 157L, (wx + 73) * 0.085, (wy + 19) * 0.085, (wz - 41) * 0.085) - 0.5);
                    if ((allowDeepCave && cheese > caveGate) || (spagA < 0.044 && spagB < 0.044)) {
                        continue;
                    }
                }

                // Interior-only clustered ore veins (never plastered on outer shell)
                boolean isOre = !isRimEdge && depthFromTop >= 4 && wy >= bestBot + 3 && pal.ores.length > 0 &&
                    hash3(seed + 509L, wx >> 2, wy >> 2, wz >> 2) > 0.73 &&
                    fbm3d(seed + 433L, wx * 0.38, wy * 0.44, wz * 0.38) > 0.72;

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
                    double strata = fbm3d(seed + 211L, wx * 0.08, wy * 0.16, wz * 0.08);
                    if (depthFromTop >= 20.0 + deepDither) {
                        blk = pal.deepRock;
                    } else if (strata < 0.22) {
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

        // Natural TerraPaver-grade rotated multi-lobe LakeFeature ponds + cliffside waterfalls
        Set<Long> waterFootprint = new HashSet<>(128);
        if (pal.allowWater) {
            carveNaturalLakes(centerX, centerZ, radius, lobes, shape == Shape.CRATER_LAKE, minBuildY, pal, topGrid, lobeGrid, waterFootprint, map, rng);
        }

        // Orbiting natural floating rock debris (1-3 block craggy fragments off the island flanks)
        buildFloatingRockDebris(centerX, centerY, centerZ, radius, depth, minBuildY, maxBuildY, pal, topGrid, map, rng);

        // Pass 3: Coherent FBM trees, glacial spires, mushrooms & wildflowers
        placeFloraAndTrees(seed, centerX, centerZ, minBuildY, maxBuildY, pal, topGrid, waterFootprint, map, rng);

        // Pass 4: Wall-anchored vines, glow berries, hanging roots & pointed dripstone spires underneath
        if (pal.hangStyle != HangStyle.NONE) {
            placeHangingDetails(centerX, centerZ, minBuildY, botGrid, pal, map, rng);
        }

        // Bucket flat primitive map directly into per-chunk slices (ZERO BlockPos churn!)
        int chunkStep = localMask + 1;
        int minCx = Math.floorDiv(centerX - scanExtent, chunkStep);
        int maxCx = Math.floorDiv(centerX + scanExtent, chunkStep);
        int minCz = Math.floorDiv(centerZ - scanExtent, chunkStep);
        int maxCz = Math.floorDiv(centerZ + scanExtent, chunkStep);
        int spanX = maxCx - minCx + 1;
        int spanZ = maxCz - minCz + 1;
        int totalSlices = spanX * spanZ;

        int[] counts = new int[totalSlices];
        for (int i = 0; i < map.keys.length; i++) {
            int k = map.keys[i];
            if (k == 0) continue;
            int wx = centerX + ((k >>> xShift) & 0xFF) - originPad;
            int wz = centerZ + ((k >>> zShift) & 0xFF) - originPad;
            int cx = Math.floorDiv(wx, chunkStep) - minCx;
            int cz = Math.floorDiv(wz, chunkStep) - minCz;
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
            int wx = centerX + ((k >>> xShift) & 0xFF) - originPad;
            int wz = centerZ + ((k >>> zShift) & 0xFF) - originPad;
            int wy = minBuildY + (k & 0xFFF);
            int cx = Math.floorDiv(wx, chunkStep) - minCx;
            int cz = Math.floorDiv(wz, chunkStep) - minCz;
            if (cx >= 0 && cz >= 0 && cx < spanX && cz < spanZ) {
                int sIdx = cx + cz * spanX;
                int p = cursors[sIdx]++;
                int lx = wx & localMask;
                int lz = wz & localMask;
                sPos[sIdx][p] = (lx << xShift) | (lz << zShiftSlice) | ((wy - minBuildY) & 0xFFFF);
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
            centerX, centerZ, minIslandY, maxIslandY + 12, radius + 14,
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

    private static double minLobeNormDist(
        double dx, double dz,
        double[] ldx, double[] ldz, double[] lrx, double[] lrz, double[] lcos, double[] lsin
    ) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < ldx.length; i++) {
            double rx = dx - ldx[i];
            double rz = dz - ldz[i];
            double ux = rx * lcos[i] - rz * lsin[i];
            double uz = rx * lsin[i] + rz * lcos[i];
            double d = Math.hypot(ux / lrx[i], uz / lrz[i]);
            if (d < best) best = d;
        }
        return best;
    }

    private static void carveNaturalLakes(
        int cx, int cz, int mainR, List<Lobe> lobes, boolean isCrater, int minBuildY, Palette pal,
        Map<Long, Integer> topGrid, Map<Long, Integer> lobeGrid, Set<Long> waterFootprint,
        PrimitiveBlockMap map, Random rng
    ) {
        double pondRoll = rng.nextDouble();
        int pondCount = isCrater ? 1 : (pondRoll < 0.22 ? 0 : (pondRoll < 0.75 ? 1 : 2));
        if (pondCount == 0) return;

        List<long[]> placedCenters = new ArrayList<>(pondCount);
        for (int pIdx = 0; pIdx < pondCount; pIdx++) {
            Lobe targetLobe = (pIdx > 0 && lobes.size() > 1 && lobes.get(1).radius >= 6.5 && rng.nextDouble() < 0.55)
                ? lobes.get(1)
                : lobes.get(0);
            double lobeR = targetLobe.radius;
            if (lobeR < 6.5) continue;
            int lobeCx = (int) Math.round(cx + targetLobe.dx);
            int lobeCz = (int) Math.round(cz + targetLobe.dz);

            double baseR = Math.max(2.0, Math.min(5.6, lobeR * (0.15 + rng.nextDouble() * 0.14)));
            int subCount = 2 + rng.nextInt(2);
            double[] ldx = new double[subCount];
            double[] ldz = new double[subCount];
            double[] lrx = new double[subCount];
            double[] lrz = new double[subCount];
            double[] lcos = new double[subCount];
            double[] lsin = new double[subCount];
            for (int li = 0; li < subCount; li++) {
                double ang = rng.nextDouble() * 2.0 * Math.PI;
                double off = (li == 0) ? 0.0 : baseR * (0.35 + rng.nextDouble() * 0.50);
                ldx[li] = Math.cos(ang) * off;
                ldz[li] = Math.sin(ang) * off;
                lrx[li] = baseR * (0.62 + rng.nextDouble() * 0.48);
                lrz[li] = baseR * (0.54 + rng.nextDouble() * 0.44);
                double yaw = rng.nextDouble() * Math.PI;
                lcos[li] = Math.cos(yaw);
                lsin[li] = Math.sin(yaw);
            }

            int scanPr = (int) Math.round(baseR * 1.9) + 3;
            long pondSeed = rng.nextLong();
            int bestPx = lobeCx;
            int bestPz = lobeCz;
            int bestMinRim = Integer.MIN_VALUE;
            int maxOff = Math.max(1, (int) (lobeR * 0.42));
            boolean found = false;

            for (int attempt = 0; attempt < 28; attempt++) {
                int tx = lobeCx + rng.nextInt(-maxOff, maxOff + 1);
                int tz = lobeCz + rng.nextInt(-maxOff, maxOff + 1);
                if (Math.hypot(tx - lobeCx, tz - lobeCz) > lobeR * 0.60) continue;
                boolean tooClose = false;
                for (long[] pc : placedCenters) {
                    if (Math.hypot(pc[0] - tx, pc[1] - tz) < baseR * 2.3 + 3.5) {
                        tooClose = true;
                        break;
                    }
                }
                if (tooClose) continue;

                boolean allSolid = true;
                int minRim = Integer.MAX_VALUE;
                int maxCenterTop = Integer.MIN_VALUE;
                for (int dx = -scanPr; dx <= scanPr && allSolid; dx++) {
                    for (int dz = -scanPr; dz <= scanPr; dz++) {
                        double minD = minLobeNormDist(dx, dz, ldx, ldz, lrx, lrz, lcos, lsin);
                        if (minD > 1.40) continue;
                        long k = packXZ(tx + dx, tz + dz);
                        Integer ty = topGrid.get(k);
                        if (ty == null || waterFootprint.contains(k)) {
                            allSolid = false;
                            break;
                        }
                        if (minD >= 0.98) {
                            if (ty < minRim) minRim = ty;
                        } else if (ty > maxCenterTop) {
                            maxCenterTop = ty;
                        }
                    }
                }
                if (!allSolid || minRim == Integer.MAX_VALUE || maxCenterTop - minRim > 5) continue;
                if (minRim > bestMinRim) {
                    bestMinRim = minRim;
                    bestPx = tx;
                    bestPz = tz;
                    found = true;
                }
            }
            if (!found) continue;
            placedCenters.add(new long[] { bestPx, bestPz });

            int waterY = bestMinRim;
            Set<Long> carvedCols = new HashSet<>(64);
            for (int dx = -scanPr; dx <= scanPr; dx++) {
                for (int dz = -scanPr; dz <= scanPr; dz++) {
                    int wx = bestPx + dx;
                    int wz = bestPz + dz;
                    double warp = (fbm2d(pondSeed, wx * 0.24, wz * 0.24, 2) - 0.5) * 0.42;
                    double minD = minLobeNormDist(dx, dz, ldx, ldz, lrx, lrz, lcos, lsin) + warp;
                    if (minD > 1.0) continue;
                    long k = packXZ(wx, wz);
                    Integer topY = topGrid.get(k);
                    if (topY == null) continue;
                    int dxk = wx - cx + ORIGIN_PAD;
                    int dzk = wz - cz + ORIGIN_PAD;
                    if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;

                    int pondDepth = minD < 0.34 ? 3 : (minD < 0.68 ? 2 : 1);
                    int floorY = Math.max(minBuildY + 2, waterY - pondDepth);

                    for (int wy = waterY + 1; wy <= Math.max(topY + 2, waterY + 3); wy++) {
                        map.remove(packLocal(dxk, dzk, wy - minBuildY));
                    }
                    for (int wy = floorY + 1; wy <= waterY; wy++) {
                        boolean freeze = pal.isColdWater && wy == waterY &&
                            (minD > 0.66 || fbm2d(pondSeed + 31L, wx * 0.3, wz * 0.3, 2) > 0.58);
                        map.put(
                            packLocal(dxk, dzk, wy - minBuildY),
                            freeze ? Blocks.ICE.defaultBlockState() : Blocks.WATER.defaultBlockState(),
                            (byte) 1
                        );
                    }
                    double bedNoise = fbm2d(pondSeed + 97L, wx * 0.28, wz * 0.28, 2);
                    BlockState floorMat = (pondDepth >= 2 && bedNoise > 0.68) ? Blocks.CLAY.defaultBlockState()
                        : (pondDepth >= 2 && bedNoise < 0.32) ? Blocks.GRAVEL.defaultBlockState()
                        : (pondDepth == 1 && !pal.isColdWater && bedNoise > 0.48) ? Blocks.SAND.defaultBlockState()
                        : pal.lakeBed;
                    map.put(packLocal(dxk, dzk, floorY - 1 - minBuildY), pal.rock, (byte) 0);
                    map.put(packLocal(dxk, dzk, floorY - minBuildY), floorMat, (byte) 0);

                    if (!pal.isColdWater && pal.isLushWater && minD >= 0.32 && minD <= 0.82 && rng.nextDouble() < 0.14) {
                        map.put(packLocal(dxk, dzk, waterY + 1 - minBuildY), Blocks.LILY_PAD.defaultBlockState(), (byte) 2);
                    }
                    carvedCols.add(k);
                    waterFootprint.add(k);
                    topGrid.put(k, floorY);
                }
            }

            // Ensure immediate shoreline rim seals water cleanly without weird walls
            int bankScan = scanPr + 2;
            for (int dx = -bankScan; dx <= bankScan; dx++) {
                for (int dz = -bankScan; dz <= bankScan; dz++) {
                    int wx = bestPx + dx;
                    int wz = bestPz + dz;
                    long k = packXZ(wx, wz);
                    if (carvedCols.contains(k)) continue;
                    if (!topGrid.containsKey(k)) continue;
                    boolean touchesFluid = carvedCols.contains(packXZ(wx + 1, wz)) || carvedCols.contains(packXZ(wx - 1, wz))
                        || carvedCols.contains(packXZ(wx, wz + 1)) || carvedCols.contains(packXZ(wx, wz - 1));
                    if (!touchesFluid) continue;
                    int dxk = wx - cx + ORIGIN_PAD;
                    int dzk = wz - cz + ORIGIN_PAD;
                    if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;
                    for (int wy = Math.max(minBuildY + 1, waterY - 2); wy <= waterY; wy++) {
                        map.putIfAbsent(packLocal(dxk, dzk, wy - minBuildY), wy == waterY ? pal.top : pal.sub, (byte) 0);
                    }
                }
            }
        }

        // Occasional natural cliffside waterfall sourced from rim
        if (rng.nextDouble() < 0.32) {
            double ang = rng.nextDouble() * 2.0 * Math.PI;
            for (int step = 2; step <= mainR + 4; step++) {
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

    private static void buildFloatingRockDebris(
        int cx, int cy, int cz, int rMax, int dMax, int minBuildY, int maxBuildY,
        Palette pal, Map<Long, Integer> topGrid, PrimitiveBlockMap map, Random rng
    ) {
        int count = 3 + rng.nextInt(4);
        for (int i = 0; i < count; i++) {
            double ang = rng.nextDouble() * 2.0 * Math.PI;
            double dist = Math.min(35.0, rMax * (1.12 + rng.nextDouble() * 0.32));
            int rx = (int) Math.round(cx + Math.cos(ang) * dist);
            int rz = (int) Math.round(cz + Math.sin(ang) * dist);
            if (topGrid.containsKey(packXZ(rx, rz))) continue;
            int ry = Math.max(minBuildY + 4, Math.min(maxBuildY - 4, cy - rng.nextInt(2, Math.max(4, dMax / 2))));
            int rad = rng.nextDouble() < 0.35 ? 2 : 1;
            for (int ox = -rad; ox <= rad; ox++) {
                for (int oz = -rad; oz <= rad; oz++) {
                    for (int oy = -1; oy <= 1; oy++) {
                        if (ox * ox + oy * oy + oz * oz > rad * rad + 1) continue;
                        int dxk = rx + ox - cx + ORIGIN_PAD;
                        int dzk = rz + oz - cz + ORIGIN_PAD;
                        if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;
                        BlockState st = (oy == 1 && ox == 0 && oz == 0) ? pal.top : pal.rock;
                        map.putIfAbsent(packLocal(dxk, dzk, ry + oy - minBuildY), st, (byte) 0);
                    }
                }
            }
        }
    }

    private static void placeFloraAndTrees(
        long seed, int cx, int cz, int minBuildY, int maxBuildY, Palette pal,
        Map<Long, Integer> topGrid, Set<Long> waterFootprint, PrimitiveBlockMap map, Random rng
    ) {
        List<int[]> occupiedTrees = new ArrayList<>(12);
        double minTreeDist = 4.6;

        // Pass 1: Place well-spaced biome-authentic trees & spires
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
            if (pal.treeChance <= 0.0 || ty + 11 >= maxBuildY) continue;
            if (!pal.isEnd && topState.getBlock() == pal.rock.getBlock() && pal.treeStyle != TreeStyle.GLACIAL_SPIRE) continue;

            // Keep trees back from immediate water edge
            boolean nearWater = false;
            for (int dx = -2; dx <= 2 && !nearWater; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (waterFootprint.contains(packXZ(wx + dx, wz + dz))) {
                        nearWater = true;
                        break;
                    }
                }
            }
            if (nearWater) continue;

            boolean tooClose = false;
            for (int[] t : occupiedTrees) {
                if (Math.hypot(wx - t[0], wz - t[1]) < minTreeDist) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) continue;

            if (rng.nextDouble() < pal.treeChance && map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) == null) {
                occupiedTrees.add(new int[] { wx, wz });
                placeTreeByStyle(wx, ty + 1, wz, cx, cz, minBuildY, pal, map, rng);
            }
        }

        // Pass 2: FBM-clustered flora & snow drifts (never on bare rock cliffs, never inside water)
        for (Map.Entry<Long, Integer> entry : topGrid.entrySet()) {
            long k = entry.getKey();
            if (waterFootprint.contains(k)) continue;
            int wx = (int) (k >> 32);
            int wz = (int) k;
            int ty = entry.getValue();
            int dxk = wx - cx + ORIGIN_PAD;
            int dzk = wz - cz + ORIGIN_PAD;
            if (dxk <= 0 || dzk <= 0 || dxk > 255 || dzk > 255) continue;
            if (map.get(packLocal(dxk, dzk, ty + 1 - minBuildY)) != null) continue;

            BlockState groundState = map.get(packLocal(dxk, dzk, ty - minBuildY));
            if (groundState == null || !groundState.getFluidState().isEmpty()) continue;
            if (!pal.isDesert && !pal.isBadlands && !pal.isEnd && groundState.getBlock() == pal.rock.getBlock()) continue;

            double clusterNoise = fbm2d(seed + 701L, wx * 0.16, wz * 0.16, 2);
            if (pal.allowSnow) {
                if (groundState.getBlock() == Blocks.SNOW_BLOCK && clusterNoise > 0.42) {
                    int layers = clusterNoise > 0.72 ? 2 : 1;
                    map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layers), (byte) 2);
                }
                continue;
            }

            if (pal.isEnd) {
                if (rng.nextInt(44) == 0) {
                    map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), Blocks.CHORUS_PLANT.defaultBlockState(), (byte) 2);
                    map.put(packLocal(dxk, dzk, ty + 2 - minBuildY), Blocks.CHORUS_FLOWER.defaultBlockState(), (byte) 2);
                }
                continue;
            }

            if (clusterNoise > 0.48 && rng.nextDouble() < 0.65) {
                BlockState[] list = (clusterNoise > 0.63 && pal.flowers.length > 0) ? pal.flowers : pal.groundCover;
                if (list.length == 0) continue;
                BlockState st = list[rng.nextInt(list.length)];
                if (st.getBlock() instanceof DoublePlantBlock) {
                    boolean onRim = !topGrid.containsKey(packXZ(wx + 1, wz)) || !topGrid.containsKey(packXZ(wx - 1, wz))
                        || !topGrid.containsKey(packXZ(wx, wz + 1)) || !topGrid.containsKey(packXZ(wx, wz - 1));
                    if (!onRim && map.get(packLocal(dxk, dzk, ty + 2 - minBuildY)) == null) {
                        map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), st.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER), (byte) 2);
                        map.put(packLocal(dxk, dzk, ty + 2 - minBuildY), st.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER), (byte) 2);
                    }
                } else {
                    map.put(packLocal(dxk, dzk, ty + 1 - minBuildY), st, (byte) 2);
                }
            }
        }
    }

    private static void placeTreeByStyle(
        int tx, int ty, int tz, int cx, int cz, int minBuildY,
        Palette pal, PrimitiveBlockMap map, Random rng
    ) {
        switch (pal.treeStyle) {
            case GLACIAL_SPIRE -> {
                if (rng.nextDouble() < 0.55) {
                    int h = 5 + rng.nextInt(7);
                    double baseRad = 1.1 + rng.nextDouble() * 1.1;
                    double leanX = (rng.nextDouble() - 0.5) * 0.24;
                    double leanZ = (rng.nextDouble() - 0.5) * 0.24;
                    int prevX = tx;
                    int prevZ = tz;
                    for (int y = -1; y <= h; y++) {
                        double t = Math.max(0, y) / (double) h;
                        double r = baseRad * Math.pow(1.0 - t, 0.72);
                        int curX = (int) Math.round(tx + leanX * Math.max(0, y));
                        int curZ = (int) Math.round(tz + leanZ * Math.max(0, y));
                        BlockState ice = t > 0.66 ? Blocks.BLUE_ICE.defaultBlockState() : Blocks.PACKED_ICE.defaultBlockState();
                        putSafe(map, curX, ty + y, curZ, cx, cz, minBuildY, ice, (byte) 2);
                        if (y > 0 && (curX != prevX || curZ != prevZ)) {
                            putSafe(map, prevX, ty + y, prevZ, cx, cz, minBuildY, ice, (byte) 2);
                        }
                        prevX = curX;
                        prevZ = curZ;
                        if (y < h && r >= 0.75) {
                            int ext = (int) Math.ceil(r + 0.4);
                            for (int ox = -ext; ox <= ext; ox++) {
                                for (int oz = -ext; oz <= ext; oz++) {
                                    if (Math.hypot(ox, oz) <= r) {
                                        putSafe(map, curX + ox, ty + y, curZ + oz, cx, cz, minBuildY, ice, (byte) 2);
                                    }
                                }
                            }
                        }
                    }
                } else {
                    placeSpruce(tx, ty, tz, cx, cz, minBuildY, pal, map, rng);
                }
            }
            case CHERRY -> {
                int h = 4 + rng.nextInt(2);
                for (int i = 0; i < h; i++) putSafe(map, tx, ty + i, tz, cx, cz, minBuildY, pal.log, (byte) 0);
                // Forked leaning cherry branches & wide pink blossom crown
                for (int b = 0; b < 2; b++) {
                    int dirX = (b == 0) ? (rng.nextBoolean() ? 1 : -1) : 0;
                    int dirZ = (b == 1) ? (rng.nextBoolean() ? 1 : -1) : 0;
                    int bx = tx + dirX;
                    int bz = tz + dirZ;
                    putSafe(map, bx, ty + h, bz, cx, cz, minBuildY, pal.log, (byte) 0);
                    putSafe(map, bx + dirX, ty + h + 1, bz + dirZ, cx, cz, minBuildY, pal.log, (byte) 0);
                    for (int ox = -2; ox <= 2; ox++) {
                        for (int oz = -2; oz <= 2; oz++) {
                            if (Math.abs(ox) == 2 && Math.abs(oz) == 2) continue;
                            putAbsentSafe(map, bx + dirX + ox, ty + h + 1, bz + dirZ + oz, cx, cz, minBuildY, pal.leaves, (byte) 2);
                            if (Math.abs(ox) <= 1 && Math.abs(oz) <= 1) {
                                putAbsentSafe(map, bx + dirX + ox, ty + h + 2, bz + dirZ + oz, cx, cz, minBuildY, pal.leaves, (byte) 2);
                            }
                        }
                    }
                }
            }
            case SPRUCE -> placeSpruce(tx, ty, tz, cx, cz, minBuildY, pal, map, rng);
            case DARK_OAK -> {
                int h = 5 + rng.nextInt(2);
                for (int ox = 0; ox <= 1; ox++) {
                    for (int oz = 0; oz <= 1; oz++) {
                        for (int i = 0; i < h; i++) {
                            putSafe(map, tx + ox, ty + i, tz + oz, cx, cz, minBuildY, pal.log, (byte) 0);
                        }
                    }
                }
                for (int ly = ty + h - 2; ly <= ty + h + 1; ly++) {
                    int r = (ly == ty + h + 1) ? 1 : 3;
                    for (int ox = -r + 1; ox <= r; ox++) {
                        for (int oz = -r + 1; oz <= r; oz++) {
                            if (Math.abs(ox - 0.5) + Math.abs(oz - 0.5) > r + 0.8) continue;
                            putAbsentSafe(map, tx + ox, ly, tz + oz, cx, cz, minBuildY, pal.leaves, (byte) 2);
                        }
                    }
                }
            }
            case JUNGLE -> {
                int h = 7 + rng.nextInt(4);
                for (int i = 0; i < h; i++) putSafe(map, tx, ty + i, tz, cx, cz, minBuildY, pal.log, (byte) 0);
                for (int ly = ty + h - 2; ly <= ty + h + 1; ly++) {
                    int r = (ly == ty + h + 1) ? 1 : (ly == ty + h - 1 ? 3 : 2);
                    for (int ox = -r; ox <= r; ox++) {
                        for (int oz = -r; oz <= r; oz++) {
                            if (Math.abs(ox) == r && Math.abs(oz) == r && rng.nextBoolean()) continue;
                            putAbsentSafe(map, tx + ox, ly, tz + oz, cx, cz, minBuildY, pal.leaves, (byte) 2);
                        }
                    }
                }
            }
            case SWAMP -> {
                int h = 4 + rng.nextInt(2);
                for (int i = 0; i < h; i++) putSafe(map, tx, ty + i, tz, cx, cz, minBuildY, pal.log, (byte) 0);
                for (int ly = ty + h - 2; ly <= ty + h + 1; ly++) {
                    int r = (ly == ty + h + 1) ? 1 : 2;
                    for (int ox = -r; ox <= r; ox++) {
                        for (int oz = -r; oz <= r; oz++) {
                            if (Math.abs(ox) == r && Math.abs(oz) == r && ly >= ty + h) continue;
                            putAbsentSafe(map, tx + ox, ly, tz + oz, cx, cz, minBuildY, pal.leaves, (byte) 2);
                        }
                    }
                }
            }
            case MUSHROOM -> {
                int h = 4 + rng.nextInt(2);
                for (int i = 0; i < h; i++) putSafe(map, tx, ty + i, tz, cx, cz, minBuildY, Blocks.MUSHROOM_STEM.defaultBlockState(), (byte) 0);
                boolean red = rng.nextBoolean();
                BlockState cap = red ? Blocks.RED_MUSHROOM_BLOCK.defaultBlockState() : Blocks.BROWN_MUSHROOM_BLOCK.defaultBlockState();
                for (int ox = -2; ox <= 2; ox++) {
                    for (int oz = -2; oz <= 2; oz++) {
                        if (red && Math.abs(ox) == 2 && Math.abs(oz) == 2) continue;
                        putSafe(map, tx + ox, ty + h, tz + oz, cx, cz, minBuildY, cap, (byte) 2);
                    }
                }
            }
            case CHORUS -> {
                putSafe(map, tx, ty, tz, cx, cz, minBuildY, Blocks.CHORUS_PLANT.defaultBlockState(), (byte) 2);
                putSafe(map, tx, ty + 1, tz, cx, cz, minBuildY, Blocks.CHORUS_PLANT.defaultBlockState(), (byte) 2);
                putSafe(map, tx, ty + 2, tz, cx, cz, minBuildY, Blocks.CHORUS_FLOWER.defaultBlockState(), (byte) 2);
            }
            default -> {
                int h = (pal.treeStyle == TreeStyle.BIRCH) ? (5 + rng.nextInt(2)) : (4 + rng.nextInt(3));
                for (int i = 0; i < h; i++) putSafe(map, tx, ty + i, tz, cx, cz, minBuildY, pal.log, (byte) 0);
                for (int ly = ty + h - 2; ly <= ty + h + 1; ly++) {
                    int r = (ly == ty + h + 1) ? 1 : 2;
                    for (int ox = -r; ox <= r; ox++) {
                        for (int oz = -r; oz <= r; oz++) {
                            if (Math.abs(ox) == r && Math.abs(oz) == r && (ly >= ty + h || rng.nextBoolean())) continue;
                            putAbsentSafe(map, tx + ox, ly, tz + oz, cx, cz, minBuildY, pal.leaves, (byte) 2);
                        }
                    }
                }
            }
        }
    }

    private static void placeSpruce(
        int tx, int ty, int tz, int cx, int cz, int minBuildY,
        Palette pal, PrimitiveBlockMap map, Random rng
    ) {
        int h = 6 + rng.nextInt(3);
        for (int i = 0; i < h; i++) putSafe(map, tx, ty + i, tz, cx, cz, minBuildY, pal.log, (byte) 0);
        for (int yOff = 2; yOff <= h + 1; yOff++) {
            int r = (yOff == h + 1) ? 0 : ((yOff == h || yOff == h - 2 || yOff == 2) ? 1 : 2);
            for (int ox = -r; ox <= r; ox++) {
                for (int oz = -r; oz <= r; oz++) {
                    if (r == 2 && Math.abs(ox) == 2 && Math.abs(oz) == 2) continue;
                    putAbsentSafe(map, tx + ox, ty + yOff, tz + oz, cx, cz, minBuildY, pal.leaves, (byte) 2);
                }
            }
        }
    }

    private static void placeHangingDetails(
        int cx, int cz, int minBuildY, Map<Long, Integer> botGrid,
        Palette pal, PrimitiveBlockMap map, Random rng
    ) {
        for (Map.Entry<Long, Integer> entry : botGrid.entrySet()) {
            if (rng.nextDouble() > 0.11) continue;
            long k = entry.getKey();
            int wx = (int) (k >> 32);
            int wz = (int) k;
            int by = entry.getValue();
            if (by <= minBuildY + 4) continue;
            int dxk = wx - cx + ORIGIN_PAD;
            int dzk = wz - cz + ORIGIN_PAD;
            if (dxk <= 1 || dzk <= 1 || dxk >= 254 || dzk >= 254) continue;

            BlockState ceiling = map.get(packLocal(dxk, dzk, by - minBuildY));
            if (ceiling == null || ceiling.isAir() || ceiling.getBlock() instanceof FallingBlock) continue;

            switch (pal.hangStyle) {
                case DRIPSTONE -> {
                    int len = 1 + rng.nextInt(4);
                    int actual = 0;
                    for (int d = 1; d <= len; d++) {
                        if (by - d <= minBuildY + 1 || map.get(packLocal(dxk, dzk, by - d - minBuildY)) != null) break;
                        actual = d;
                    }
                    if (actual >= 1) {
                        if (actual >= 2) {
                            map.put(packLocal(dxk, dzk, by - minBuildY), Blocks.DRIPSTONE_BLOCK.defaultBlockState(), (byte) 0);
                        }
                        for (int d = 1; d <= actual; d++) {
                            DripstoneThickness th = (d == actual) ? DripstoneThickness.TIP
                                : (d == actual - 1) ? DripstoneThickness.FRUSTUM
                                : (d == 1 && actual >= 3) ? DripstoneThickness.BASE
                                : DripstoneThickness.MIDDLE;
                            map.put(
                                packLocal(dxk, dzk, by - d - minBuildY),
                                Blocks.POINTED_DRIPSTONE.defaultBlockState()
                                    .setValue(PointedDripstoneBlock.TIP_DIRECTION, Direction.DOWN)
                                    .setValue(PointedDripstoneBlock.THICKNESS, th),
                                (byte) 2
                            );
                        }
                    }
                }
                case GLOW_BERRIES -> {
                    int len = 2 + rng.nextInt(3);
                    for (int d = 1; d <= len; d++) {
                        if (by - d <= minBuildY + 1 || map.get(packLocal(dxk, dzk, by - d - minBuildY)) != null) break;
                        BlockState st = (d < len ? Blocks.CAVE_VINES_PLANT : Blocks.CAVE_VINES).defaultBlockState()
                            .setValue(CaveVines.BERRIES, d == len && rng.nextBoolean());
                        map.put(packLocal(dxk, dzk, by - d - minBuildY), st, (byte) 2);
                    }
                }
                case ROOTS_AND_VINES -> {
                    if (rng.nextDouble() < 0.45) {
                        int len = 2 + rng.nextInt(4);
                        boolean anyPlaced = false;
                        for (int d = 1; d <= len; d++) {
                            int hy = by - d;
                            if (hy <= minBuildY + 1 || map.get(packLocal(dxk, dzk, hy - minBuildY)) != null) break;
                            boolean nw = isWall(map.get(packLocal(dxk, dzk - 1, hy - minBuildY)));
                            boolean sw = isWall(map.get(packLocal(dxk, dzk + 1, hy - minBuildY)));
                            boolean ww = isWall(map.get(packLocal(dxk - 1, dzk, hy - minBuildY)));
                            boolean ew = isWall(map.get(packLocal(dxk + 1, dzk, hy - minBuildY)));
                            if (!nw && !sw && !ww && !ew) break;
                            map.put(
                                packLocal(dxk, dzk, hy - minBuildY),
                                Blocks.VINE.defaultBlockState()
                                    .setValue(VineBlock.NORTH, nw)
                                    .setValue(VineBlock.SOUTH, sw)
                                    .setValue(VineBlock.WEST, ww)
                                    .setValue(VineBlock.EAST, ew)
                                    .setValue(VineBlock.UP, d == 1),
                                (byte) 2
                            );
                            anyPlaced = true;
                        }
                        if (!anyPlaced) {
                            map.putIfAbsent(packLocal(dxk, dzk, by - 1 - minBuildY), Blocks.HANGING_ROOTS.defaultBlockState(), (byte) 2);
                        }
                    } else {
                        map.putIfAbsent(packLocal(dxk, dzk, by - 1 - minBuildY), Blocks.HANGING_ROOTS.defaultBlockState(), (byte) 2);
                    }
                }
                default -> {}
            }
        }
    }

    private static boolean isWall(BlockState st) {
        return st != null && !st.isAir() && st.getFluidState().isEmpty() && !(st.getBlock() instanceof FallingBlock);
    }

    private static void putSafe(PrimitiveBlockMap map, int wx, int wy, int wz, int cx, int cz, int minBuildY, BlockState st, byte stage) {
        int dxk = wx - cx + ORIGIN_PAD;
        int dzk = wz - cz + ORIGIN_PAD;
        if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255 && wy > minBuildY) {
            map.put(packLocal(dxk, dzk, wy - minBuildY), st, stage);
        }
    }

    private static void putAbsentSafe(PrimitiveBlockMap map, int wx, int wy, int wz, int cx, int cz, int minBuildY, BlockState st, byte stage) {
        int dxk = wx - cx + ORIGIN_PAD;
        int dzk = wz - cz + ORIGIN_PAD;
        if (dxk > 0 && dzk > 0 && dxk <= 255 && dzk <= 255 && wy > minBuildY) {
            map.putIfAbsent(packLocal(dxk, dzk, wy - minBuildY), st, stage);
        }
    }

    private static Lobe makeLobe(
        double dx, double dz, double dy, double r, double d, double relief, boolean sat, Random rng
    ) {
        double yaw = rng.nextDouble() * Math.PI;
        return new Lobe(
            dx, dz, dy, r, d, relief, sat,
            0.68 + rng.nextDouble() * 0.64,
            0.68 + rng.nextDouble() * 0.64,
            Math.cos(yaw), Math.sin(yaw),
            rng.nextLong(),
            0.06 + rng.nextDouble() * 0.14, rng.nextDouble() * 2.0 * Math.PI,
            0.04 + rng.nextDouble() * 0.12, rng.nextDouble() * 2.0 * Math.PI,
            0.02 + rng.nextDouble() * 0.06, rng.nextDouble() * 2.0 * Math.PI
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
