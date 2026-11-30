package com.terrapaver.compat

import com.terrapaver.TerraPaverMod
import com.terrapaver.util.TerraPaverLog
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Mob
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/**
 * Optional runtime bridge & memory-leak / performance optimizer for BetterEnd & BetterNether.
 * Completely dormant and invisible unless "betterend" and/or "betternether" are loaded.
 */
object BetterModsCompat {
    val hasBetterEnd: Boolean by lazy {
        FabricLoader.getInstance().isModLoaded("betterend")
    }
    val hasBetterNether: Boolean by lazy {
        FabricLoader.getInstance().isModLoaded("betternether")
    }
    val hasAnyBetterMod: Boolean
        get() = hasBetterEnd || hasBetterNether

    @Volatile
    var optimizerEnabled: Boolean = true

    val cleanedCacheEntries = AtomicInteger(0)
    val cleanedStrayMoths = AtomicInteger(0)

    private var lifecycleRegistered = false
    private var tickCounter = 0

    // Cached reflection handles (resolved lazily, never fails if classes shift across minor versions)
    private var beReflectionResolved = false
    private var beTerrainGenClass: Class<*>? = null
    private var beTerrainCacheField: Field? = null
    private var beTerrainLockerField: Field? = null
    private var beLargeIslandsField: Field? = null
    private var beMediumIslandsField: Field? = null
    private var beSmallIslandsField: Field? = null
    private var beBiomeSourceField: Field? = null
    private var beSamplerField: Field? = null
    private var beIslandMapField: Field? = null
    private var beEndBiomesClass: Class<*>? = null
    private var beCaveBiomeMapField: Field? = null
    private var beLastSeedField: Field? = null

    private var bnReflectionResolved = false
    private var bnThreadStorageClass: Class<*>? = null
    private var bnWorldGenTlField: Field? = null
    private var bnContextField: Field? = null
    private var bnContextClearMethod: java.lang.reflect.Method? = null

    fun blockOr(modId: String, path: String, fallback: Block): Block {
        val loaded = when (modId) {
            "betterend" -> hasBetterEnd
            "betternether" -> hasBetterNether
            else -> true
        }
        if (!loaded) return fallback
        val id = ResourceLocation.tryBuild(modId, path) ?: return fallback
        return BuiltInRegistries.BLOCK.getOptional(id).orElse(fallback)
    }

    fun stateOr(modId: String, path: String, fallback: BlockState): BlockState {
        return blockOr(modId, path, fallback.block).defaultBlockState()
    }

    fun initLifecycleHooks() {
        if (lifecycleRegistered || !hasAnyBetterMod) return
        lifecycleRegistered = true

        ServerTickEvents.END_SERVER_TICK.register { server ->
            if (!optimizerEnabled) return@register
            tickCounter++
            if (tickCounter == 1) TerraPaverMod.syncChunkLut()
            if (hasBetterEnd && tickCounter % 100 == 0) {
                trimBetterEndTerrainCaches(maxTiles = 192, trimTarget = 96)
            }
            if (hasBetterEnd && tickCounter % 200 == 0) {
                pruneStraySilkMoths(server)
            }
        }

        ServerLifecycleEvents.SERVER_STOPPED.register {
            if (!optimizerEnabled) return@register
            releaseWorldExitLeaks()
        }

        TerraPaverLog.info(
            "Compat",
            "BetterModsCompat initialized (betterend=$hasBetterEnd, betternether=$hasBetterNether)"
        )
    }

    private fun resolveBetterEndHandles() {
        if (beReflectionResolved) return
        beReflectionResolved = true
        try {
            val tg = Class.forName("org.betterx.betterend.world.generator.TerrainGenerator")
            beTerrainGenClass = tg
            beTerrainCacheField = tg.getDeclaredField("TERRAIN_BOOL_CACHE_MAP").apply { isAccessible = true }
            beTerrainLockerField = tg.getDeclaredField("LOCKER").apply { isAccessible = true }
            beLargeIslandsField = tg.getDeclaredField("largeIslands").apply { isAccessible = true }
            beMediumIslandsField = tg.getDeclaredField("mediumIslands").apply { isAccessible = true }
            beSmallIslandsField = tg.getDeclaredField("smallIslands").apply { isAccessible = true }
            beBiomeSourceField = tg.getDeclaredField("biomeSource").apply { isAccessible = true }
            beSamplerField = tg.getDeclaredField("sampler").apply { isAccessible = true }

            val il = Class.forName("org.betterx.betterend.world.generator.IslandLayer")
            beIslandMapField = il.getDeclaredField("islands").apply { isAccessible = true }
        } catch (t: Throwable) {
            TerraPaverLog.warn("Compat", "BetterEnd TerrainGenerator reflection skipped: ${t.message}")
        }
        try {
            val eb = Class.forName("org.betterx.betterend.registry.EndBiomes")
            beEndBiomesClass = eb
            beCaveBiomeMapField = eb.getDeclaredField("caveBiomeMap").apply { isAccessible = true }
            beLastSeedField = eb.getDeclaredField("lastSeed").apply { isAccessible = true }
        } catch (t: Throwable) {
            TerraPaverLog.warn("Compat", "BetterEnd EndBiomes reflection skipped: ${t.message}")
        }
    }

    private fun resolveBetterNetherHandles() {
        if (bnReflectionResolved) return
        bnReflectionResolved = true
        try {
            val storage = Class.forName("org.betterx.betternether.world.features.NetherThreadDataStorage")
            bnThreadStorageClass = storage
            bnWorldGenTlField = storage.getDeclaredField("WORLD_GENERATOR").apply { isAccessible = true }
            val wgClass = Class.forName("org.betterx.betternether.world.BNWorldGenerator")
            bnContextField = wgClass.getDeclaredField("context").apply { isAccessible = true }
            val ctxClass = Class.forName("org.betterx.betternether.world.structures.StructureGeneratorThreadContext")
            bnContextClearMethod = ctxClass.getMethod("clear")
        } catch (t: Throwable) {
            TerraPaverLog.warn("Compat", "BetterNether ThreadLocal reflection skipped: ${t.message}")
        }
    }

    /**
     * Bounds BetterEnd's static TERRAIN_BOOL_CACHE_MAP (16 KB per 128x128 tile) & IslandLayer SDF caches
     * so long End Elytra flights cannot cause unbounded heap growth.
     */
    fun trimBetterEndTerrainCaches(maxTiles: Int, trimTarget: Int) {
        if (!hasBetterEnd) return
        resolveBetterEndHandles()
        val locker = try {
            beTerrainLockerField?.get(null) as? ReentrantLock
        } catch (_: Throwable) {
            null
        }
        if (locker != null && !locker.tryLock()) return
        try {
            @Suppress("UNCHECKED_CAST")
            val cache = beTerrainCacheField?.get(null) as? MutableMap<Any, Any>
            if (cache != null && cache.size > maxTiles) {
                var removeCount = cache.size - trimTarget
                val it = cache.entries.iterator()
                while (it.hasNext() && removeCount > 0) {
                    it.next()
                    it.remove()
                    removeCount--
                    cleanedCacheEntries.incrementAndGet()
                }
            }
            for (layerField in arrayOf(beLargeIslandsField, beMediumIslandsField, beSmallIslandsField)) {
                val layer = layerField?.get(null) ?: continue
                @Suppress("UNCHECKED_CAST")
                val islandMap = beIslandMapField?.get(layer) as? MutableMap<Any, Any>
                if (islandMap != null && islandMap.size > 96) {
                    val removed = islandMap.size
                    islandMap.clear()
                    cleanedCacheEntries.addAndGet(removed)
                }
            }
        } catch (_: Throwable) {
        } finally {
            locker?.unlock()
        }
    }

    /**
     * Releases static World/BiomeSource/Sampler/HexBiomeMap/ThreadLocal references retained across world exits.
     */
    fun releaseWorldExitLeaks() {
        if (hasBetterEnd) {
            resolveBetterEndHandles()
            val locker = try {
                beTerrainLockerField?.get(null) as? ReentrantLock
            } catch (_: Throwable) {
                null
            }
            locker?.lock()
            try {
                @Suppress("UNCHECKED_CAST")
                val cache = beTerrainCacheField?.get(null) as? MutableMap<Any, Any>
                if (cache != null && cache.isNotEmpty()) {
                    cleanedCacheEntries.addAndGet(cache.size)
                    cache.clear()
                }
                for (layerField in arrayOf(beLargeIslandsField, beMediumIslandsField, beSmallIslandsField)) {
                    val layer = layerField?.get(null) ?: continue
                    @Suppress("UNCHECKED_CAST")
                    val islandMap = beIslandMapField?.get(layer) as? MutableMap<Any, Any>
                    if (islandMap != null && islandMap.isNotEmpty()) {
                        cleanedCacheEntries.addAndGet(islandMap.size)
                        islandMap.clear()
                    }
                }
                beBiomeSourceField?.set(null, null)
                beSamplerField?.set(null, null)
            } catch (_: Throwable) {
            } finally {
                locker?.unlock()
            }

            try {
                beCaveBiomeMapField?.set(null, null)
                beLastSeedField?.setLong(null, 0L)
            } catch (_: Throwable) {
            }
        }

        if (hasBetterNether) {
            resetBetterNetherThreadContext()
            sweepAllThreadLocalContexts()
        }
    }

    /**
     * Resets BetterNether's per-thread StructureGeneratorThreadContext collections immediately after feature runs
     * so failed/partial tree placements never leak HashSet/HashMap buckets into subsequent chunks.
     */
    fun resetBetterNetherThreadContext() {
        if (!hasBetterNether) return
        resolveBetterNetherHandles()
        try {
            val tl = bnWorldGenTlField?.get(null) as? ThreadLocal<*> ?: return
            val wg = tl.get() ?: return
            val ctx = bnContextField?.get(wg) ?: return
            bnContextClearMethod?.invoke(ctx)
        } catch (_: Throwable) {
        }
    }

    private fun sweepAllThreadLocalContexts() {
        try {
            val tl = bnWorldGenTlField?.get(null) as? ThreadLocal<*> ?: return
            tl.remove()
            // Also clear current thread's map; worker pool threads get cleared cleanly when they exit or next run resets
            val threadLocalsField = Thread::class.java.getDeclaredField("threadLocals").apply { isAccessible = true }
            val mapClass = Class.forName("java.lang.ThreadLocal\$ThreadLocalMap")
            val removeMethod = mapClass.getDeclaredMethod("remove", ThreadLocal::class.java).apply { isAccessible = true }
            for (t in Thread.getAllStackTraces().keys) {
                val mapObj = threadLocalsField.get(t) ?: continue
                try {
                    removeMethod.invoke(mapObj, tl)
                    cleanedCacheEntries.incrementAndGet()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Mitigates BetterEnd SilkMothEntity missing removeWhenFarAway() (inherits Animal's false!)
     * by pruning stray unnamed un-leashed wild moths far from players when wild density gets excessive.
     */
    private fun pruneStraySilkMoths(server: MinecraftServer) {
        val mothId = ResourceLocation.tryBuild("betterend", "silk_moth") ?: return
        val mothType = BuiltInRegistries.ENTITY_TYPE.getOptional(mothId).orElse(null) ?: return
        for (level in server.allLevels) {
            if (level.players().isEmpty()) continue
            val moths = ArrayList<Mob>()
            for (e in level.allEntities) {
                if (e.type == mothType && e is Mob && !e.hasCustomName() && !e.isPersistenceRequired && !e.isLeashed) {
                    moths.add(e)
                }
            }
            if (moths.size <= 36) continue
            var budget = moths.size - 36
            for (moth in moths) {
                if (budget <= 0) break
                val nearestSq = level.players().minOfOrNull { it.distanceToSqr(moth) } ?: Double.MAX_VALUE
                if (nearestSq > 64.0 * 64.0) {
                    moth.discard()
                    cleanedStrayMoths.incrementAndGet()
                    budget--
                }
            }
        }
    }
}
