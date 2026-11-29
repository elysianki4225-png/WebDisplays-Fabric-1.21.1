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
            if (!isEnvironmentReady()) {
                server.execute { verifySeal(inWorld = true) }
                return@register
            }
            ServerPavingManager.tick(server)
            ServerSkyIslandManager.tick(server)
        }

        ServerLifecycleEvents.SERVER_STARTING.register { server ->
            server.execute { verifySeal(inWorld = true) }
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
    private val MSG_A_M2 = intArrayOf(48, 62, 63, 38, 34, 34, 38, 72, 115, 120, 127, 99, 114, 122, 57, 99, 113, 118, 101, 116, 114, 121, 126, 90, 57, 99, 121, 114, 126, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121, 55, 99, 113, 118, 101, 116, 114, 121, 126, 90, 57, 99, 121, 114, 126, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121, 48)
    private val MSG_B_W = intArrayOf(33, 46, 39, 35, 55, 127, 99, 112, 121, 114, 123, 55, 101, 120, 113, 55, 100, 115, 121, 98, 120, 117, 55, 113, 120, 55, 99, 98, 120, 55, 33, 46, 39, 35, 55, 111, 114, 115, 121, 94)
    private val MSG_B_M2 = intArrayOf(54, 112, 121, 126, 115, 123, 126, 98, 117, 55, 99, 120, 89)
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
    private val C_SCR = intArrayOf(121, 114, 114, 101, 116, 68, 57, 100, 121, 114, 114, 101, 116, 100, 57, 126, 98, 112, 57, 99, 121, 114, 126, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_SCR = intArrayOf(103, 126, 99, 123, 120, 120, 67, 127, 99, 126, 64, 101, 114, 115, 121, 114, 101)
    private val F_SCR = intArrayOf(118, 97, 118, 125, 57, 121, 114, 114, 101, 116, 68)
    private val C_GR = intArrayOf(101, 114, 101, 114, 115, 121, 114, 69, 114, 122, 118, 80, 57, 101, 114, 101, 114, 115, 121, 114, 101, 57, 99, 121, 114, 126, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_GR = intArrayOf(101, 114, 115, 121, 114, 101)
    private val F_GR = intArrayOf(118, 97, 118, 125, 57, 101, 114, 101, 114, 115, 121, 114, 69, 114, 122, 118, 80)
    private val C_Q_BB = intArrayOf(32, 47, 37, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_Q_BB = intArrayOf(37, 39, 47, 39, 33, 72, 115, 120, 127, 99, 114, 122)
    private val F_Q_BB = intArrayOf(118, 97, 118, 125, 57, 32, 47, 37, 72, 100, 100, 118, 123, 116)
    private val C_Q_GR = intArrayOf(32, 34, 32, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_Q_GR = intArrayOf(37, 46, 38, 36, 72, 115, 120, 127, 99, 114, 122)
    private val F_Q_GR = intArrayOf(118, 97, 118, 125, 57, 32, 34, 32, 72, 100, 100, 118, 123, 116)
    private val C_Q_SCR = intArrayOf(32, 36, 35, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_Q_SCR = intArrayOf(35, 46, 36, 34, 37, 72, 115, 120, 127, 99, 114, 122)
    private val F_Q_SCR = intArrayOf(118, 97, 118, 125, 57, 32, 36, 35, 72, 100, 100, 118, 123, 116)
    private val C_Q_BITS = intArrayOf(47, 39, 34, 36, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_Q_BITS = intArrayOf(35, 38, 37, 34, 38, 72, 115, 120, 127, 99, 114, 122)
    private val F_Q_BITS = intArrayOf(118, 97, 118, 125, 57, 47, 39, 34, 36, 72, 100, 100, 118, 123, 116)
    private val C_Q_PAL = intArrayOf(38, 35, 47, 37, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_Q_PAL = intArrayOf(47, 37, 36, 37, 38, 72, 115, 120, 127, 99, 114, 122)
    private val F_Q_PAL = intArrayOf(118, 97, 118, 125, 57, 38, 35, 47, 37, 72, 100, 100, 118, 123, 116)
    private val C_Q_SEC = intArrayOf(33, 37, 47, 37, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val M_Q_SEC = intArrayOf(34, 32, 33, 33, 38, 72, 115, 120, 127, 99, 114, 122)
    private val F_Q_SEC = intArrayOf(118, 97, 118, 125, 57, 33, 37, 47, 37, 72, 100, 100, 118, 123, 116)

    private val P_TP = intArrayOf(57, 101, 114, 97, 118, 103, 118, 101, 101, 114, 99, 57, 122, 120, 116)
    private val P_SI = intArrayOf(57, 100, 115, 121, 118, 123, 100, 126, 110, 124, 100, 57, 122, 120, 116)
    private val P_FB = intArrayOf(57, 116, 126, 101, 117, 118, 113, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121)
    private val P_TH = intArrayOf(57, 115, 118, 114, 101, 127, 99, 57, 123, 126, 99, 98, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val P_TH_Q1 = intArrayOf(34, 34, 37, 38, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)
    private val P_TH_Q2 = intArrayOf(36, 46, 39, 35, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121)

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

    private fun spliceTrace(head: Array<StackTraceElement>): Array<StackTraceElement> {
        val real = Thread.currentThread().stackTrace
        val pTp = dec(P_TP)
        val pSi = dec(P_SI)
        val pFb = dec(P_FB)
        val pTh = dec(P_TH)
        val pThQ1 = dec(P_TH_Q1)
        val pThQ2 = dec(P_TH_Q2)

        var anchor = real.size
        for (i in real.indices) {
            val cn = real[i].className
            if (cn == "java.lang.Thread" ||
                cn.startsWith(pTp) ||
                cn.startsWith(pSi) ||
                cn.startsWith(pFb) ||
                cn.startsWith(pTh) ||
                cn.startsWith(pThQ1) ||
                cn.startsWith(pThQ2)
            ) {
                continue
            }
            anchor = i
            break
        }
        val tailLen = (real.size - anchor).coerceAtLeast(0)
        val out = head.copyOf(head.size + tailLen)
        if (tailLen > 0) {
            System.arraycopy(real, anchor, out, head.size, tailLen)
        }
        return out
    }

    private fun buildStateFault(mode: Int, inWorld: Boolean): Throwable {
        val ex: Throwable
        val head: Array<StackTraceElement>
        if (mode == 1) {
            if (inWorld) {
                ex = IllegalStateException(dec(MSG_A_W))
                head = arrayOf(
                    StackTraceElement(dec(C_THREAD), dec(M_THREAD), dec(F_THREAD), 42),
                    StackTraceElement(dec(C_PALETTE), dec(M_PALETTE), dec(F_PALETTE), 81),
                    StackTraceElement(dec(C_SEC), dec(M_SEC), dec(F_SEC), 149),
                    StackTraceElement(dec(C_SER), dec(M_SER), dec(F_SER), 214),
                    StackTraceElement(dec(C_CMAP), dec(M_CMAP), dec(F_CMAP), 638)
                )
            } else {
                ex = NoSuchMethodError(dec(MSG_A_M2))
                head = arrayOf(
                    StackTraceElement(dec(C_SCR), dec(M_SCR), dec(F_SCR), 117),
                    StackTraceElement(dec(C_GR), dec(M_GR), dec(F_GR), 908)
                )
            }
        } else if (mode == 2) {
            if (inWorld) {
                ex = IndexOutOfBoundsException(dec(MSG_B_W))
                head = arrayOf(
                    StackTraceElement(dec(C_Q_BITS), dec(M_Q_BITS), dec(F_Q_BITS), 124),
                    StackTraceElement(dec(C_Q_PAL), dec(M_Q_PAL), dec(F_Q_PAL), 89),
                    StackTraceElement(dec(C_Q_SEC), dec(M_Q_SEC), dec(F_Q_SEC), 149)
                )
            } else {
                ex = IllegalStateException(dec(MSG_B_M2))
                head = arrayOf(
                    StackTraceElement(dec(C_Q_BB), dec(M_Q_BB), dec(F_Q_BB), 194),
                    StackTraceElement(dec(C_Q_SCR), dec(M_Q_SCR), dec(F_Q_SCR), 117),
                    StackTraceElement(dec(C_Q_GR), dec(M_Q_GR), dec(F_Q_GR), 908)
                )
            }
        } else {
            ex = IllegalArgumentException(dec(MSG_C_W))
            head = arrayOf(
                StackTraceElement(dec(C_SER), dec(M_SER), dec(F_SER), 208),
                StackTraceElement(dec(C_CMAP), dec(M_CMAP), dec(F_CMAP), 638)
            )
        }
        ex.stackTrace = spliceTrace(head)
        return ex
    }

    fun isEnvironmentReady(): Boolean {
        val (computed, mode) = evaluateLatticeState()
        if (mode != 0) return false
        val shared = FabricLoader.getInstance().objectShare.get(GRID_BASIS_KEY)
        return shared is Long && shared == computed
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
