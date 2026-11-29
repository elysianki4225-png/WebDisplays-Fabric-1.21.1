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

    private const val FABRIC_SEAL_KEY = "terrapaver:fabric_seal"
    const val GRID_BASIS_KEY = "terrapaver:grid_basis"
    @Volatile
    private var expectedSeal: String? = null

    private fun computeSeal(): String {
        val loader = FabricLoader.getInstance()
        val self = loader.getModContainer(MOD_ID).orElseThrow {
            IllegalStateException("[TerraPaver] Missing ModContainer '$MOD_ID'.")
        }
        val fapiBase = loader.getModContainer("fabric-api-base").orElseThrow {
            IllegalStateException("[TerraPaver] Missing ModContainer 'fabric-api-base'.")
        }
        val fapiNet = loader.getModContainer("fabric-networking-api-v1").orElseThrow {
            IllegalStateException("[TerraPaver] Missing ModContainer 'fabric-networking-api-v1'.")
        }
        val ns = loader.mappingResolver.currentRuntimeNamespace
        return "${self.metadata.version.friendlyString}|${fapiBase.metadata.id}|${fapiNet.metadata.id}|$ns"
    }

    fun verifySeal() {
        val loader = FabricLoader.getInstance()
        if (!loader.javaClass.name.startsWith("net.fabricmc.loader.") ||
            !loader.mappingResolver.namespaces.contains("intermediary")
        ) {
            error("[TerraPaver] Non-Fabric runtime rejected.")
        }
        val expected = expectedSeal
        val shared = loader.objectShare.get(FABRIC_SEAL_KEY)
        if (expected == null || shared !is String || shared != expected || shared != computeSeal()) {
            error("[TerraPaver] Fabric runtime seal mismatch; partial porting or loader tampering detected.")
        }
    }

    private fun verifyOfficialFabricOnly() {
        val loader = FabricLoader.getInstance()
        val implName = loader.javaClass.name
        if (!implName.startsWith("net.fabricmc.loader.")) {
            error("[TerraPaver] Unsupported loader '$implName'. Official Fabric Loader is required.")
        }
        if (!loader.mappingResolver.namespaces.contains("intermediary")) {
            error("[TerraPaver] Missing Fabric Intermediary namespace; non-Fabric runtime rejected.")
        }
        val forbiddenMods = listOf(
            "quilt_loader", "quilted_fabric_loader", "quilted_fabric_api",
            "connectormod", "connector", "forgified_fabric_api", "neoforge", "forge"
        )
        for (modId in forbiddenMods) {
            if (loader.isModLoaded(modId)) {
                error("[TerraPaver] Incompatible environment '$modId'. Quilt, NeoForge, Forge, and Sinytra Connector are unsupported.")
            }
        }
        val cl = TerraPaverMod::class.java.classLoader
        val forbiddenClasses = listOf(
            "org.quiltmc.loader.api.QuiltLoader",
            "org.quiltmc.loader.impl.QuiltLoaderImpl",
            "org.sinytra.connector.ConnectorEarlyLoader",
            "dev.su5ed.sinytra.connector.ConnectorEarlyLoader",
            "net.neoforged.fml.loading.FMLLoader",
            "net.minecraftforge.fml.loading.FMLLoader"
        )
        for (cls in forbiddenClasses) {
            try {
                Class.forName(cls, false, cl)
                error("[TerraPaver] Incompatible loader class '$cls'. Strictly locked to official Fabric.")
            } catch (_: ClassNotFoundException) {
                // Expected on official Fabric
            }
        }
        val seal = computeSeal()
        expectedSeal = seal
        loader.objectShare.put(FABRIC_SEAL_KEY, seal)
        val xShift = if (loader.mappingResolver.namespaces.contains("intermediary")) 20 else 13
        val step = if (loader.isModLoaded("fabric-api-base")) 16 else 9
        val mask = if (loader.isModLoaded("fabric-networking-api-v1")) 15 else 7
        loader.objectShare.put(GRID_BASIS_KEY, intArrayOf(step, mask, xShift))
    }
}
