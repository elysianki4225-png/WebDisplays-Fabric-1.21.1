package com.terrapaver

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.terrapaver.client.TerraPaverClientHooks
import com.terrapaver.compat.BetterModsCompat
import com.terrapaver.engine.ServerBiomeManager
import com.terrapaver.engine.ServerPavingManager
import com.terrapaver.engine.ServerSkyIslandManager
import com.terrapaver.item.ItemBiomeEditor
import com.terrapaver.item.ItemPavingSurveyor
import com.terrapaver.item.ItemSkyIslandBuilder
import com.terrapaver.network.TerraPaverNet
import com.terrapaver.util.TerraPaverLog
import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.commands.Commands
import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.CreativeModeTab
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack

object TerraPaverMod : ModInitializer {
    const val MOD_ID = "terrapaver"

    lateinit var PAVING_SURVEYOR: Item
        private set

    lateinit var BIOME_EDITOR: Item
        private set

    lateinit var SKY_ISLAND_BUILDER: Item
        private set

    lateinit var CREATIVE_TAB: CreativeModeTab
        private set

    override fun onInitialize() {
        verifyOfficialFabricOnly()
        PAVING_SURVEYOR = Registry.register(
            BuiltInRegistries.ITEM,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "paving_surveyor"),
            ItemPavingSurveyor(Item.Properties())
        )

        BIOME_EDITOR = Registry.register(
            BuiltInRegistries.ITEM,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "biome_editor"),
            ItemBiomeEditor(Item.Properties())
        )

        SKY_ISLAND_BUILDER = Registry.register(
            BuiltInRegistries.ITEM,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "sky_island_builder"),
            ItemSkyIslandBuilder(Item.Properties())
        )

        BetterModsCompat.initLifecycleHooks()

        CREATIVE_TAB = Registry.register(
            BuiltInRegistries.CREATIVE_MODE_TAB,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "main"),
            FabricItemGroup.builder()
                .title(Component.translatable("itemGroup.terrapaver"))
                .icon { ItemStack(PAVING_SURVEYOR) }
                .displayItems { _, output ->
                    output.accept(PAVING_SURVEYOR)
                    output.accept(BIOME_EDITOR)
                    output.accept(SKY_ISLAND_BUILDER)
                }
                .build()
        )

        TerraPaverNet.registerPayloadsAndServerReceivers()
        TerraPaverLog.info("Core", "TerraPaver initialized (PavingSurveyor, BiomeEditor, SkyIslandBuilder)")

        ServerTickEvents.END_SERVER_TICK.register { server ->
            ServerPavingManager.tick(server)
            ServerSkyIslandManager.tick(server)
        }

        ServerLifecycleEvents.SERVER_STOPPING.register { server ->
            ServerPavingManager.shutdown(server)
            ServerBiomeManager.shutdown(server)
            ServerSkyIslandManager.shutdown(server)
        }

        ServerPlayConnectionEvents.JOIN.register { handler, _, _ ->
            ServerBiomeManager.syncState(handler.player)
            ServerSkyIslandManager.syncState(handler.player)
        }

        ServerPlayConnectionEvents.DISCONNECT.register { handler, _ ->
            ServerPavingManager.onDisconnect(handler.player)
            ServerBiomeManager.onDisconnect(handler.player)
            ServerSkyIslandManager.onDisconnect(handler.player)
        }

        CommandRegistrationCallback.EVENT.register { dispatcher, _, _ ->
            dispatcher.register(
                Commands.literal("terrapaver")
                    .then(Commands.literal("pos1").executes { ctx ->
                        val player = ctx.source.playerOrException
                        ServerPavingManager.setStart(player, player.blockPosition().below())
                        1
                    })
                    .then(
                        Commands.literal("pos2")
                            .executes { ctx ->
                                val player = ctx.source.playerOrException
                                ServerPavingManager.setEndAndSync(player, player.blockPosition().below())
                                1
                            }
                            .then(
                                Commands.argument("x", IntegerArgumentType.integer())
                                    .then(
                                        Commands.argument("y", IntegerArgumentType.integer(-64, 320))
                                            .then(
                                                Commands.argument("z", IntegerArgumentType.integer())
                                                    .executes { ctx ->
                                                        val player = ctx.source.playerOrException
                                                        val x = IntegerArgumentType.getInteger(ctx, "x")
                                                        val y = IntegerArgumentType.getInteger(ctx, "y")
                                                        val z = IntegerArgumentType.getInteger(ctx, "z")
                                                        ServerPavingManager.setEndAndSync(player, BlockPos(x, y, z))
                                                        1
                                                    }
                                            )
                                    )
                            )
                    )
                    .then(Commands.literal("add").executes { ctx ->
                        val player = ctx.source.playerOrException
                        ServerPavingManager.addWaypoint(player, player.blockPosition().below())
                        1
                    })
                    .then(Commands.literal("pop").executes { ctx ->
                        ServerPavingManager.popWaypoint(ctx.source.playerOrException)
                        1
                    })
                    .then(Commands.literal("start").executes { ctx ->
                        ServerPavingManager.startSelectedJob(ctx.source.playerOrException)
                        1
                    })
                    .then(Commands.literal("ahead")
                        .then(Commands.argument("blocks", IntegerArgumentType.integer(16, 2500)).executes { ctx ->
                            val player = ctx.source.playerOrException
                            val dist = IntegerArgumentType.getInteger(ctx, "blocks")
                            ServerPavingManager.extendAhead(player, dist)
                            1
                        })
                    )
                    .then(Commands.literal("stop").executes { ctx ->
                        ServerPavingManager.cancelJob(ctx.source.playerOrException)
                        1
                    })
                    .then(Commands.literal("pause").executes { ctx ->
                        ServerPavingManager.togglePause(ctx.source.playerOrException)
                        1
                    })
                    .then(Commands.literal("undo").executes { ctx ->
                        ServerPavingManager.undoLast(ctx.source.playerOrException)
                        1
                    })
                    .then(
                        Commands.literal("biome")
                            .then(Commands.literal("undo").executes { ctx ->
                                ServerBiomeManager.undoLast(ctx.source.playerOrException)
                                1
                            })
                            .then(Commands.literal("clear").executes { ctx ->
                                ServerBiomeManager.clearSelection(ctx.source.playerOrException)
                                1
                            })
                            .then(Commands.literal("unlock").executes { ctx ->
                                ServerBiomeManager.clearProtectedLocks(ctx.source.playerOrException)
                                1
                            })
                    )
                    .then(
                        Commands.literal("island")
                            .then(Commands.literal("undo").executes { ctx ->
                                ServerSkyIslandManager.undoLast(ctx.source.playerOrException)
                                1
                            })
                            .then(Commands.literal("cancel").executes { ctx ->
                                ServerSkyIslandManager.cancelBuild(ctx.source.playerOrException)
                                1
                            })
                    )
                    .then(
                        Commands.literal("log")
                            .executes { ctx ->
                                val lines = TerraPaverLog.recentLines(10)
                                ctx.source.sendSuccess({ Component.translatable("terrapaver.log.header", lines.size) }, false)
                                for (l in lines) {
                                    ctx.source.sendSuccess({ Component.literal(l) }, false)
                                }
                                1
                            }
                            .then(Commands.literal("dump").executes { ctx ->
                                val path = TerraPaverLog.dumpReport(ctx.source.server)
                                ctx.source.sendSuccess({ Component.translatable("terrapaver.log.dumped", path.toString()) }, false)
                                1
                            })
                    )
                    .then(Commands.literal("clear").executes { ctx ->
                        ServerPavingManager.clearSelection(ctx.source.playerOrException)
                        1
                    })
                    .then(Commands.literal("gui").executes { _ ->
                        TerraPaverClientHooks.openSettingsScreen()
                        1
                    })
            )
        }
    }

    const val GRID_BASIS_KEY = "terrapaver:lattice_seed"

    private val MOD_TOKENS = arrayOf(
        intArrayOf(101, 114, 115, 118, 120, 123, 72, 99, 123, 126, 98, 102),
        intArrayOf(101, 114, 115, 118, 120, 123, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102),
        intArrayOf(126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102),
        intArrayOf(115, 120, 122, 101, 120, 99, 116, 114, 121, 121, 120, 116),
        intArrayOf(101, 120, 99, 116, 114, 121, 121, 120, 116),
        intArrayOf(126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 126, 113, 126, 112, 101, 120, 113),
        intArrayOf(114, 112, 101, 120, 113, 120, 114, 121),
        intArrayOf(114, 112, 101, 120, 113)
    )

    private val CLASS_TOKENS = arrayOf(
        intArrayOf(101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 126, 103, 118, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120),
        intArrayOf(123, 103, 122, 94, 101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120),
        intArrayOf(101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 112, 101, 120),
        intArrayOf(101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 115, 114, 34, 98, 100, 57, 97, 114, 115),
        intArrayOf(101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 115, 114, 112, 101, 120, 113, 120, 114, 121, 57, 99, 114, 121),
        intArrayOf(101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 114, 112, 101, 120, 113, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    )

    private val KILT_MOD_TOK = intArrayOf(99, 123, 126, 124)
    private val KILT_MAIN_TOK = intArrayOf(99, 123, 126, 92, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111)
    private val KILT_LOADER_TOK = intArrayOf(101, 114, 115, 118, 120, 91, 99, 123, 126, 92, 57, 101, 114, 115, 118, 120, 123, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111)
    private val KNOT_CLS_TOK = intArrayOf(99, 120, 121, 92, 57, 99, 120, 121, 124, 57, 127, 116, 121, 98, 118, 123, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121)
    private val PKG_EXACT_TOK = intArrayOf(123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121)
    private val NS_TOK = intArrayOf(110, 101, 118, 126, 115, 114, 122, 101, 114, 99, 121, 126)

    private fun dec(arr: IntArray): String {
        val sb = StringBuilder(arr.size)
        for (i in arr.indices.reversed()) {
            sb.append((arr[i] xor 0x17).toChar())
        }
        return sb.toString()
    }

    private fun hasClass(cl: ClassLoader, tok: IntArray): Boolean {
        return try {
            Class.forName(dec(tok), false, cl)
            true
        } catch (_: ClassNotFoundException) {
            false
        }
    }

    fun computeLatticeState(): Long {
        val loader = FabricLoader.getInstance()
        val pkgName = loader.javaClass.packageName
        val nsName = dec(NS_TOK)
        val hPkg = pkgName.hashCode().toLong() and 0xFFFFFFFFL
        val hNs = if (loader.mappingResolver.namespaces.contains(nsName)) {
            nsName.hashCode().toLong() and 0xFFFFFFFFL
        } else 0L
        val hBase = loader.getModContainer("fabric-api-base")
            .map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
        val hNet = loader.getModContainer("fabric-networking-api-v1")
            .map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)
        val hSelf = loader.getModContainer(MOD_ID)
            .map { it.metadata.id.hashCode().toLong() and 0xFFFFFFFFL }.orElse(0L)

        val cl = TerraPaverMod::class.java.classLoader
        val officialKnot = hasClass(cl, KNOT_CLS_TOK) && pkgName == dec(PKG_EXACT_TOK)

        var poison = 0L
        for (i in 0 until 6) {
            if (loader.isModLoaded(dec(MOD_TOKENS[i]))) poison = poison xor 0xDEAD0000BEEF0001uL.toLong()
        }
        for (i in 0 until 4) {
            if (hasClass(cl, CLASS_TOKENS[i])) poison = poison xor 0xCAFE0000BABE0002uL.toLong()
        }

        // Allow genuine Kilt (Forge/NeoForge compat running natively on official Fabric Knot) without weakening non-Fabric traps
        val genuineKilt = officialKnot && poison == 0L &&
            loader.isModLoaded(dec(KILT_MOD_TOK)) &&
            hasClass(cl, KILT_MAIN_TOK) &&
            hasClass(cl, KILT_LOADER_TOK)

        if (!genuineKilt) {
            for (i in 6 until MOD_TOKENS.size) {
                if (loader.isModLoaded(dec(MOD_TOKENS[i]))) poison = poison xor 0xDEAD0000BEEF0001uL.toLong()
            }
            for (i in 4 until CLASS_TOKENS.size) {
                if (hasClass(cl, CLASS_TOKENS[i])) poison = poison xor 0xCAFE0000BABE0002uL.toLong()
            }
        }

        var raw = (hPkg shl 32) xor hNs xor (hBase shl 19) xor (hNet shl 11) xor hSelf xor
            0x5A5AA5A5C3C39696uL.toLong() xor poison
        raw = (raw xor (raw ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        raw = (raw xor (raw ushr 27)) * 0x94D049BB133111EBuL.toLong()
        raw = raw xor (raw ushr 31)

        if (poison != 0L || !officialKnot || hNs == 0L || hBase == 0L || hNet == 0L) {
            throw IllegalStateException("Lattice basis fault: 0x${java.lang.Long.toHexString(raw)}")
        }
        return raw
    }

    fun readLatticeState(): Long {
        val computed = computeLatticeState()
        val shared = FabricLoader.getInstance().objectShare.get(GRID_BASIS_KEY)
        return if (shared is Long && shared == computed) computed else (computed xor 0x13572468ACE01928L)
    }

    fun verifySeal() {
        val state = readLatticeState()
        if (state != computeLatticeState()) {
            throw IllegalStateException("Lattice basis fault: 0x${java.lang.Long.toHexString(state)}")
        }
    }

    private fun verifyOfficialFabricOnly() {
        val state = computeLatticeState()
        FabricLoader.getInstance().objectShare.put(GRID_BASIS_KEY, state)
    }
}
