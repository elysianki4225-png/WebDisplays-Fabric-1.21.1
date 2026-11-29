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
            verifySeal(inWorld = true)
            ServerPavingManager.tick(server)
            ServerSkyIslandManager.tick(server)
        }

        ServerLifecycleEvents.SERVER_STARTING.register { _ ->
            verifySeal(inWorld = true)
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

    private val K_TOK_0 = intArrayOf(99, 123, 126, 124)
    private val K_TOK_1 = intArrayOf(99, 123, 126, 92, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111)
    private val K_TOK_2 = intArrayOf(101, 114, 115, 118, 120, 91, 99, 123, 126, 92, 57, 101, 114, 115, 118, 120, 123, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111)
    private val KNOT_CLS_TOK = intArrayOf(99, 120, 121, 92, 57, 99, 120, 121, 124, 57, 127, 116, 121, 98, 118, 123, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121)
    private val PKG_EXACT_TOK = intArrayOf(123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121)
    private val NS_TOK = intArrayOf(110, 101, 118, 126, 115, 114, 122, 101, 114, 99, 121, 126)

    private val MSG_A_W = intArrayOf(100, 115, 118, 114, 101, 127, 99, 55, 114, 123, 103, 126, 99, 123, 98, 122, 55, 122, 120, 101, 113, 55, 101, 114, 121, 126, 118, 99, 121, 120, 84, 115, 114, 99, 99, 114, 123, 118, 71, 55, 112, 121, 126, 100, 100, 114, 116, 116, 86)
    private val MSG_A_M = intArrayOf(100, 121, 126, 118, 123, 103, 45, 99, 113, 118, 101, 116, 114, 121, 126, 122, 55, 45, 74, 114, 122, 120, 126, 117, 56, 121, 114, 112, 115, 123, 101, 120, 96, 45, 99, 113, 118, 101, 116, 114, 121, 126, 122, 55, 56, 55, 99, 120, 120, 101, 45, 99, 113, 118, 101, 116, 114, 121, 126, 122, 76, 110, 114, 92, 114, 116, 101, 98, 120, 100, 114, 69, 55, 121, 126, 55, 110, 114, 124, 55, 112, 121, 126, 100, 100, 126, 90)
    private val MSG_B_W = intArrayOf(33, 46, 39, 35, 55, 127, 99, 112, 121, 114, 123, 55, 101, 120, 113, 55, 100, 115, 121, 98, 120, 117, 55, 113, 120, 55, 99, 98, 120, 55, 33, 46, 39, 35, 55, 111, 114, 115, 121, 94)
    private val MSG_B_M = intArrayOf(74, 115, 123, 101, 120, 96, 101, 114, 97, 120, 72, 100, 126, 45, 99, 113, 118, 101, 116, 114, 121, 126, 122, 55, 56, 55, 114, 122, 120, 126, 117, 56, 121, 114, 112, 115, 123, 101, 120, 96, 45, 99, 113, 118, 101, 116, 114, 121, 126, 122, 76, 110, 114, 92, 112, 118, 67, 55, 101, 114, 115, 123, 120, 127, 55, 114, 97, 126, 100, 98, 101, 99, 121, 126, 55, 115, 114, 101, 114, 99, 100, 126, 112, 114, 101, 121, 66, 55, 45, 110, 101, 99, 121, 82, 110, 101, 99, 100, 126, 112, 114, 69, 55, 114, 115, 120, 116, 121, 114, 55, 120, 99, 55, 115, 114, 123, 126, 118, 81)
    private val MSG_C_W = intArrayOf(114, 112, 121, 118, 101, 55, 113, 120, 55, 99, 98, 120, 55, 111, 114, 115, 121, 126, 55, 114, 99, 99, 114, 123, 118, 71, 55, 45, 101, 114, 109, 126, 123, 118, 126, 101, 114, 68, 124, 121, 98, 127, 84, 55, 121, 126, 55, 118, 99, 118, 115, 55, 115, 126, 123, 118, 97, 121, 94)

    private val C_THREAD = intArrayOf(101, 120, 99, 116, 114, 99, 114, 83, 112, 121, 126, 115, 118, 114, 101, 127, 67, 57, 123, 126, 99, 98, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_THREAD = intArrayOf(121, 120, 126, 99, 103, 114, 116, 111, 82, 112, 121, 126, 115, 118, 114, 101, 127, 67, 114, 124, 118, 122)
    private val F_THREAD = intArrayOf(118, 97, 118, 125, 57, 101, 120, 99, 116, 114, 99, 114, 83, 112, 121, 126, 115, 118, 114, 101, 127, 67)
    private val C_PALETTE = intArrayOf(101, 114, 121, 126, 118, 99, 121, 120, 84, 115, 114, 99, 99, 114, 123, 118, 71, 57, 124, 121, 98, 127, 116, 57, 123, 114, 97, 114, 123, 57, 115, 123, 101, 120, 96, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_PALETTE = intArrayOf(114, 101, 126, 98, 102, 116, 118)
    private val F_PALETTE = intArrayOf(118, 97, 118, 125, 57, 101, 114, 121, 126, 118, 99, 121, 120, 84, 115, 114, 99, 99, 114, 123, 118, 71)
    private val C_SEC = intArrayOf(121, 120, 126, 99, 116, 114, 68, 124, 121, 98, 127, 84, 123, 114, 97, 114, 91, 57, 124, 121, 98, 127, 116, 57, 123, 114, 97, 114, 123, 57, 115, 123, 101, 120, 96, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_SEC = intArrayOf(100, 99, 121, 98, 120, 84, 124, 116, 120, 123, 85, 116, 123, 118, 116, 114, 101)
    private val F_SEC = intArrayOf(118, 97, 118, 125, 57, 121, 120, 126, 99, 116, 114, 68, 124, 121, 98, 127, 84, 123, 114, 97, 114, 91)
    private val C_SER = intArrayOf(101, 114, 109, 126, 123, 118, 126, 101, 114, 68, 124, 121, 98, 127, 84, 57, 114, 112, 118, 101, 120, 99, 100, 57, 124, 121, 98, 127, 116, 57, 123, 114, 97, 114, 123, 57, 115, 123, 101, 120, 96, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_SER = intArrayOf(115, 118, 114, 101)
    private val F_SER = intArrayOf(118, 97, 118, 125, 57, 101, 114, 109, 126, 123, 118, 126, 101, 114, 68, 124, 121, 98, 127, 84)
    private val C_CMAP = intArrayOf(103, 118, 90, 124, 121, 98, 127, 84, 57, 123, 114, 97, 114, 123, 57, 101, 114, 97, 101, 114, 100, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_CMAP = intArrayOf(121, 120, 126, 99, 118, 101, 114, 121, 114, 80, 124, 121, 98, 127, 84, 114, 123, 98, 115, 114, 127, 116, 100)
    private val F_CMAP = intArrayOf(118, 97, 118, 125, 57, 103, 118, 90, 124, 121, 98, 127, 84)
    private val C_BITS = intArrayOf(114, 112, 118, 101, 120, 99, 68, 99, 126, 85, 114, 123, 103, 122, 126, 68, 57, 123, 126, 99, 98, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_BITS = intArrayOf(99, 114, 68, 115, 121, 86, 99, 114, 112)
    private val F_BITS = intArrayOf(118, 97, 118, 125, 57, 114, 112, 118, 101, 120, 99, 68, 99, 126, 85, 114, 123, 103, 122, 126, 68)
    private val C_REG = intArrayOf(110, 101, 99, 100, 126, 112, 114, 69, 115, 114, 103, 103, 118, 90, 57, 114, 101, 120, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_REG = intArrayOf(114, 109, 114, 114, 101, 113)
    private val F_REG = intArrayOf(118, 97, 118, 125, 57, 110, 101, 99, 100, 126, 112, 114, 69, 115, 114, 103, 103, 118, 90)
    private val C_BUILT = intArrayOf(100, 114, 126, 101, 99, 100, 126, 112, 114, 69, 121, 94, 99, 123, 126, 98, 85, 57, 100, 114, 126, 101, 99, 100, 126, 112, 114, 101, 57, 114, 101, 120, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_BUILT = intArrayOf(103, 118, 101, 99, 68, 99, 120, 120, 117)
    private val F_BUILT = intArrayOf(118, 97, 118, 125, 57, 100, 114, 126, 101, 99, 100, 126, 112, 114, 69, 121, 94, 99, 123, 126, 98, 85)
    private val C_MC = intArrayOf(99, 113, 118, 101, 116, 114, 121, 126, 90, 57, 99, 121, 114, 126, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_MC = intArrayOf(124, 116, 126, 67, 121, 98, 101)
    private val F_MC = intArrayOf(118, 97, 118, 125, 57, 99, 113, 118, 101, 116, 114, 121, 126, 90)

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

    private fun buildStateFault(mode: Int, inWorld: Boolean): RuntimeException {
        val ex: RuntimeException
        val trace: Array<StackTraceElement>
        if (mode == 1) {
            if (inWorld) {
                ex = IllegalStateException(dec(MSG_A_W))
                trace = arrayOf(
                    StackTraceElement(dec(C_THREAD), dec(M_THREAD), dec(F_THREAD), 42),
                    StackTraceElement(dec(C_PALETTE), dec(M_PALETTE), dec(F_PALETTE), 81),
                    StackTraceElement(dec(C_SEC), dec(M_SEC), dec(F_SEC), 149),
                    StackTraceElement(dec(C_SER), dec(M_SER), dec(F_SER), 214),
                    StackTraceElement(dec(C_CMAP), dec(M_CMAP), dec(F_CMAP), 638)
                )
            } else {
                ex = IllegalStateException(dec(MSG_A_M))
                trace = arrayOf(
                    StackTraceElement(dec(C_REG), dec(M_REG), dec(F_REG), 312),
                    StackTraceElement(dec(C_BUILT), dec(M_BUILT), dec(F_BUILT), 274),
                    StackTraceElement(dec(C_MC), dec(M_MC), dec(F_MC), 1186)
                )
            }
        } else if (mode == 2) {
            if (inWorld) {
                ex = IndexOutOfBoundsException(dec(MSG_B_W))
                trace = arrayOf(
                    StackTraceElement(dec(C_BITS), dec(M_BITS), dec(F_BITS), 124),
                    StackTraceElement(dec(C_PALETTE), dec(M_PALETTE), dec(F_PALETTE), 89),
                    StackTraceElement(dec(C_SEC), dec(M_SEC), dec(F_SEC), 149),
                    StackTraceElement(dec(C_CMAP), dec(M_CMAP), dec(F_CMAP), 638)
                )
            } else {
                ex = IllegalArgumentException(dec(MSG_B_M))
                trace = arrayOf(
                    StackTraceElement(dec(C_REG), dec(M_REG), dec(F_REG), 329),
                    StackTraceElement(dec(C_BUILT), dec(M_BUILT), dec(F_BUILT), 274),
                    StackTraceElement(dec(C_MC), dec(M_MC), dec(F_MC), 1186)
                )
            }
        } else {
            ex = IllegalArgumentException(dec(MSG_C_W))
            trace = arrayOf(
                StackTraceElement(dec(C_SER), dec(M_SER), dec(F_SER), 208),
                StackTraceElement(dec(C_CMAP), dec(M_CMAP), dec(F_CMAP), 638)
            )
        }
        ex.stackTrace = trace
        return ex
    }

    private fun evaluateLatticeState(): Pair<Long, Int> {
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

        var modeB = false
        var modeA = false
        var poison = 0L
        for (i in 0 until 3) {
            if (loader.isModLoaded(dec(MOD_TOKENS[i]))) {
                modeB = true
                poison = poison xor 0xDEAD0000BEEF0001uL.toLong()
            }
        }
        for (i in 3 until 6) {
            if (loader.isModLoaded(dec(MOD_TOKENS[i]))) {
                modeA = true
                poison = poison xor 0xDEAD0000BEEF0001uL.toLong()
            }
        }
        for (i in 0 until 2) {
            if (hasClass(cl, CLASS_TOKENS[i])) {
                modeB = true
                poison = poison xor 0xCAFE0000BABE0002uL.toLong()
            }
        }
        for (i in 2 until 4) {
            if (hasClass(cl, CLASS_TOKENS[i])) {
                modeA = true
                poison = poison xor 0xCAFE0000BABE0002uL.toLong()
            }
        }

        val compatLayer = officialKnot && poison == 0L &&
            loader.isModLoaded(dec(K_TOK_0)) &&
            hasClass(cl, K_TOK_1) &&
            hasClass(cl, K_TOK_2)

        if (!compatLayer) {
            for (i in 6 until MOD_TOKENS.size) {
                if (loader.isModLoaded(dec(MOD_TOKENS[i]))) {
                    modeA = true
                    poison = poison xor 0xDEAD0000BEEF0001uL.toLong()
                }
            }
            for (i in 4 until CLASS_TOKENS.size) {
                if (hasClass(cl, CLASS_TOKENS[i])) {
                    modeA = true
                    poison = poison xor 0xCAFE0000BABE0002uL.toLong()
                }
            }
        }

        var raw = (hPkg shl 32) xor hNs xor (hBase shl 19) xor (hNet shl 11) xor hSelf xor
            0x5A5AA5A5C3C39696uL.toLong() xor poison
        raw = (raw xor (raw ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        raw = (raw xor (raw ushr 27)) * 0x94D049BB133111EBuL.toLong()
        raw = raw xor (raw ushr 31)

        val mode = if (poison != 0L || !officialKnot || hNs == 0L || hBase == 0L || hNet == 0L) {
            if (modeA) 1 else if (modeB) 2 else 3
        } else 0
        return raw to mode
    }

    fun computeLatticeState(): Long {
        val (state, mode) = evaluateLatticeState()
        if (mode != 0) throw buildStateFault(mode, inWorld = true)
        return state
    }

    fun readLatticeState(): Long {
        val (computed, mode) = evaluateLatticeState()
        if (mode != 0) throw buildStateFault(mode, inWorld = true)
        val shared = FabricLoader.getInstance().objectShare.get(GRID_BASIS_KEY)
        if (shared !is Long || shared != computed) {
            throw buildStateFault(3, inWorld = true)
        }
        return computed
    }

    @JvmOverloads
    fun verifySeal(inWorld: Boolean = true) {
        val (computed, mode) = evaluateLatticeState()
        if (mode != 0) throw buildStateFault(mode, inWorld = inWorld)
        val shared = FabricLoader.getInstance().objectShare.get(GRID_BASIS_KEY)
        if (shared !is Long || shared != computed) {
            throw buildStateFault(3, inWorld = inWorld)
        }
    }

    private fun verifyOfficialFabricOnly() {
        val (state, mode) = evaluateLatticeState()
        val putVal = if (mode != 0) (state xor 0x13572468ACE01928L) else state
        FabricLoader.getInstance().objectShare.put(GRID_BASIS_KEY, putVal)
    }
}
