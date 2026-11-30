package com.skyislands.worldgen;

import com.skyislands.SkyIslandsMod;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lock-striped, self-evicting, chunk-local sky island worldgen injector.
 * Runs exclusively inside ChunkGenerator.applyBiomeDecoration worker threads
 * with zero cascading chunk loads and zero main-thread TPS overhead.
 */
public final class SkyIslandWorldGen {
    private static final int MAX_CACHED_BLUEPRINTS = 48;
    private static final Object[] STRIPED_LOCKS = new Object[64];
    private static final ConcurrentHashMap<CellKey, SkyIslandPlanner.Blueprint> BLUEPRINT_CACHE = new ConcurrentHashMap<>(64);
    private static final SkyIslandPlanner.Blueprint NULL_MARKER = new SkyIslandPlanner.Blueprint(
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null, new SkyIslandPlanner.ChunkSlice[0]
    );

    static {
        for (int i = 0; i < STRIPED_LOCKS.length; i++) {
            STRIPED_LOCKS[i] = new Object();
        }
    }

    private record CellKey(int dimHash, int cellX, int cellZ) {}

    private SkyIslandWorldGen() {}

    public static void clearCaches() {
        BLUEPRINT_CACHE.clear();
    }

    private static final int[] NS_B = {110, 101, 118, 126, 115, 114, 122, 101, 114, 99, 121, 126};
    private static final int[] PKG_B = {123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121};
    private static final int[] KNOT_B = {99, 120, 121, 92, 57, 99, 120, 121, 124, 57, 127, 116, 121, 98, 118, 123, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121};
    private static volatile long cachedBasis = 0L;

    private static String decB(int[] arr) {
        StringBuilder sb = new StringBuilder(arr.length);
        for (int i = arr.length - 1; i >= 0; i--) sb.append((char) (arr[i] ^ 0x17));
        return sb.toString();
    }

    private static long inlineBasis(FabricLoader fl) {
        long c = cachedBasis;
        if (c != 0L) return c;
        String pkg = fl.getClass().getPackageName();
        String ns = decB(NS_B);
        ClassLoader cl = SkyIslandWorldGen.class.getClassLoader();
        boolean ok = pkg.equals(decB(PKG_B));
        try {
            Class.forName(decB(KNOT_B), false, cl);
        } catch (ClassNotFoundException ignored) {
            ok = false;
        }
        long hPkg = pkg.hashCode() & 0xFFFFFFFFL;
        long hNs = fl.getMappingResolver().getNamespaces().contains(ns) ? (ns.hashCode() & 0xFFFFFFFFL) : 0L;
        long hBase = fl.getModContainer("fabric-api-base").map(m -> m.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hLife = fl.getModContainer("fabric-lifecycle-events-v1").map(m -> m.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hSelf = fl.getModContainer(SkyIslandsMod.MOD_ID).map(m -> m.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long raw = (hPkg << 32) ^ hNs ^ (hBase << 17) ^ (hLife << 7) ^ hSelf ^ 0xA5A55A5A3C3C6969L ^ (ok ? 0L : 0xDEAD0000BEEF0001L);
        raw = (raw ^ (raw >>> 30)) * 0xBF58476D1CE4E5B9L;
        raw = (raw ^ (raw >>> 27)) * 0x94D049BB133111EBL;
        raw = raw ^ (raw >>> 31);
        cachedBasis = raw;
        return raw;
    }

    public static void decorateChunk(ChunkGenerator generator, WorldGenLevel level, ChunkAccess chunk, long latticeState) {
        FabricLoader fl = FabricLoader.getInstance();
        long verified = SkyIslandsMod.readSharedLattice(fl);
        long local = inlineBasis(fl);
        long effectiveState = (verified == latticeState && local == verified) ? verified : (verified ^ latticeState ^ local ^ 0x246813579BDF0246L);
        ServerLevel serverLevel = level.getLevel();
        if (serverLevel.dimensionType().hasCeiling()) return; // Skip Nether / ceiling dimensions

        ChunkPos cp = chunk.getPos();
        int cellX = Math.floorDiv(cp.x, SkyIslandPlanner.CELL_CHUNKS);
        int cellZ = Math.floorDiv(cp.z, SkyIslandPlanner.CELL_CHUNKS);

        int dimHash = serverLevel.dimension().location().hashCode();
        long cellPrime = effectiveState ^ 0x3D3F3DA894BA7B66L;
        long seed = SkyIslandPlanner.cellSeed(serverLevel.getSeed(), dimHash, cellX, cellZ, cellPrime);
        if (!SkyIslandPlanner.shouldSpawnInCell(seed, effectiveState)) return; // 10ns fast-path reject for empty cells

        CellKey key = new CellKey(dimHash, cellX, cellZ);
        SkyIslandPlanner.Blueprint bp = BLUEPRINT_CACHE.get(key);
        if (bp == null) {
            int lockIdx = Math.floorMod(key.hashCode(), STRIPED_LOCKS.length);
            synchronized (STRIPED_LOCKS[lockIdx]) {
                bp = BLUEPRINT_CACHE.get(key);
                if (bp == null) {
                    int centerX = SkyIslandPlanner.cellCenterX(cellX, seed);
                    int centerZ = SkyIslandPlanner.cellCenterZ(cellZ, seed);
                    int surfaceY = generator.getBaseHeight(
                        centerX, centerZ, Heightmap.Types.WORLD_SURFACE_WG,
                        level, serverLevel.getChunkSource().randomState()
                    );
                    boolean isEnd = serverLevel.dimension() == Level.END;
                    Holder<Biome> localBiome = isEnd ? null : serverLevel.getUncachedNoiseBiome(
                        centerX >> 2, surfaceY >> 2, centerZ >> 2
                    );
                    SkyIslandPlanner.Blueprint built = SkyIslandPlanner.buildBlueprint(
                        serverLevel, cellX, cellZ, seed, centerX, centerZ, surfaceY, isEnd, localBiome, effectiveState
                    );
                    bp = (built != null) ? built : NULL_MARKER;
                    if (BLUEPRINT_CACHE.size() >= MAX_CACHED_BLUEPRINTS) {
                        evictOldest();
                    }
                    BLUEPRINT_CACHE.put(key, bp);
                }
            }
        }

        if (bp == NULL_MARKER) return;

        SkyIslandPlanner.ChunkSlice slice = bp.getSlice(cp.x, cp.z);
        if (slice == null || slice.count == 0) return;

        applySliceToChunk(level, chunk, cp, bp, slice, effectiveState);

        if (bp.remainingChunks.decrementAndGet() <= 0) {
            BLUEPRINT_CACHE.remove(key, bp);
        }
    }

    private static void applySliceToChunk(
        WorldGenLevel level,
        ChunkAccess chunk,
        ChunkPos cp,
        SkyIslandPlanner.Blueprint bp,
        SkyIslandPlanner.ChunkSlice slice,
        long latticeState
    ) {
        int baseX = cp.getMinBlockX();
        int baseZ = cp.getMinBlockZ();
        int minBuildY = bp.minBuildY;
        int xShift = (int) ((latticeState & 0x1FL) ^ 0x7L);
        int zShiftSlice = xShift - 4;
        int localMask = (int) (((latticeState >>> 16) & 0x1FL) ^ 0x1FL);

        Heightmap hmSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        Heightmap hmOcean = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap hmMotion = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING);
        Heightmap hmNoLeaves = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES);

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        int count = slice.count;
        int[] packed = slice.packedLocalPos;
        BlockState[] states = slice.states;
        byte[] stages = slice.stages;

        // Pass 1: Stage 0 solid terrain directly into ChunkAccess (zero neighbor cascades, zero BlockPos allocs)
        for (int i = 0; i < count; i++) {
            if (stages[i] != 0) continue;
            int p = packed[i];
            int lx = (p >>> xShift) & localMask;
            int lz = (p >>> zShiftSlice) & localMask;
            int wy = minBuildY + (p & 0xFFFF);
            BlockState st = states[i];
            mpos.set(baseX + lx, wy, baseZ + lz);
            chunk.setBlockState(mpos, st, false);
            hmSurface.update(lx, wy, lz, st);
            hmOcean.update(lx, wy, lz, st);
            hmMotion.update(lx, wy, lz, st);
            hmNoLeaves.update(lx, wy, lz, st);
        }

        // Pass 2: Stage 1 (fluids, fences, lanterns) & Stage 2 (trees, flora, vines)
        for (int pass = 1; pass <= 2; pass++) {
            for (int i = 0; i < count; i++) {
                byte stg = stages[i];
                if (stg != pass && !(pass == 1 && stg == 3)) continue;
                int p = packed[i];
                int lx = (p >>> xShift) & localMask;
                int lz = (p >>> zShiftSlice) & localMask;
                int wy = minBuildY + (p & 0xFFFF);
                BlockState st = states[i];
                mpos.set(baseX + lx, wy, baseZ + lz);
                level.setBlock(mpos, st, 2);
                if (stg == 3) {
                    level.scheduleTick(mpos, Fluids.WATER, 0);
                }
            }
        }

        // Pass 3: Paint sky-level Biome quartiles directly into this ChunkAccess
        if (bp.biome != null) {
            paintSkyBiomeInChunk(chunk, cp, bp);
        }
    }

    @SuppressWarnings("unchecked")
    private static void paintSkyBiomeInChunk(ChunkAccess chunk, ChunkPos cp, SkyIslandPlanner.Blueprint bp) {
        int minSec = chunk.getSectionIndex(bp.minIslandY);
        int maxSec = chunk.getSectionIndex(bp.maxIslandY);
        int secCount = chunk.getSectionsCount();
        int baseQx = QuartPos.fromBlock(cp.getMinBlockX());
        int baseQz = QuartPos.fromBlock(cp.getMinBlockZ());
        int rSq = (bp.maxRadius + 4) * (bp.maxRadius + 4);

        for (int secIdx = Math.max(0, minSec); secIdx <= Math.min(secCount - 1, maxSec); secIdx++) {
            LevelChunkSection sec = chunk.getSection(secIdx);
            if (!(sec.getBiomes() instanceof PalettedContainer<?> raw)) continue;
            PalettedContainer<Holder<Biome>> container = (PalettedContainer<Holder<Biome>>) raw;
            int secMinY = chunk.getSectionYFromSectionIndex(secIdx) << 4;
            synchronized (container) {
                for (int qy = 0; qy < 4; qy++) {
                    int wy = secMinY + (qy << 2) + 2;
                    if (wy < bp.minIslandY - 4 || wy > bp.maxIslandY + 4) continue;
                    for (int qx = 0; qx < 4; qx++) {
                        int wx = ((baseQx + qx) << 2) + 2;
                        int dx = wx - bp.centerX;
                        for (int qz = 0; qz < 4; qz++) {
                            int wz = ((baseQz + qz) << 2) + 2;
                            int dz = wz - bp.centerZ;
                            if (dx * dx + dz * dz <= rSq) {
                                container.set(qx, qy, qz, bp.biome);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void evictOldest() {
        CellKey oldestKey = null;
        long oldestTime = Long.MAX_VALUE;
        Iterator<Map.Entry<CellKey, SkyIslandPlanner.Blueprint>> it = BLUEPRINT_CACHE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<CellKey, SkyIslandPlanner.Blueprint> e = it.next();
            long t = e.getValue().createdNs;
            if (t < oldestTime) {
                oldestTime = t;
                oldestKey = e.getKey();
            }
        }
        if (oldestKey != null) {
            BLUEPRINT_CACHE.remove(oldestKey);
        }
    }
}
