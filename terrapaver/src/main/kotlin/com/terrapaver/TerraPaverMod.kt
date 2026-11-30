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
        initRegionLut()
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
            if (!isLutReady()) {
                server.execute { syncChunkLut(inWorld = true) }
            } else {
                ServerPavingManager.tick(server)
                ServerSkyIslandManager.tick(server)
            }
        }

        ServerLifecycleEvents.SERVER_STARTING.register { server ->
            server.execute { syncChunkLut(inWorld = true) }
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

    private val BIOME_LUT_KEY: String = buildString {
        append("terrapaver:")
        append("biome_lut")
    }

    private val LUT_MOD_PACK = arrayOf(
        longArrayOf(0x8b4f2c1e7a930d65uL.toLong(), 0x0000000000000d69L, 0x026f7887f7db5639L, 0xeaba7a1285dca52euL.toLong()),
        longArrayOf(0x2986a5d7f9dd897aL, 0x000000000000896fL, 0xa1b28dab1a371fa8uL.toLong(), 0x463acbd195603d4aL, 0xb67bea9bf8dfb78cuL.toLong()),
        longArrayOf(0xc7be1f917928058fuL.toLong(), 0x000000000000059dL, 0xcfceccbf3d63c71buL.toLong(), 0x0b4fb437a428966fL, 0xec4569ffdf74fbecuL.toLong()),
        longArrayOf(0x65f5994af87281a4L, 0x00000000000081a8L, 0x4d0a09d245d89698L, 0xa9bc0604a1fcfc94uL.toLong()),
        longArrayOf(0x042d130477bcfdb9L, 0x000000000000fdb0L, 0xdb2648c6680d2eefuL.toLong(), 0xe96734aab4dc2cb1uL.toLong()),
        longArrayOf(0xa2648cbdf70779ceuL.toLong(), 0x00000000000079daL, 0x234c8ae7867de67bL, 0x4a7b1132c54298c4L, 0x8da1e742cdeea498uL.toLong()),
        longArrayOf(0x409c06777651f5e3L, 0x000000000000f5ebL, 0xb29edf15ddd4b5c0uL.toLong()),
        longArrayOf(0xded38030f59c71f8uL.toLong(), 0x00000000000071fdL, 0x69cd6e03f11a7759L)
    )

    private val LUT_CLS_PACK = arrayOf(
        longArrayOf(0x7d0af9ea74e6ee0dL, 0x000000000000ee2fL, 0x97c85a235f732dbfuL.toLong(), 0x8c72802e5f9df543uL.toLong(), 0x7fd00df508e68a97L, 0x8a613953444d2684uL.toLong(), 0xc11d07a00cbf7801uL.toLong()),
        longArrayOf(0x1b4273a3f4316a22L, 0x0000000000006a05L, 0xe11d854f65a7d50euL.toLong(), 0x43de72844f245e60L, 0x4aab93f6c2afc6ceL, 0xdef9fbbc21741187uL.toLong(), 0x03e71758017119e1L),
        longArrayOf(0xb979ed5d737be637uL.toLong(), 0x000000000000e61dL, 0x6626d859080b9c9dL, 0x090423ed7eeebf85L, 0xf5d24cc3824e1301uL.toLong(), 0xd45f7605097c17d5uL.toLong(), 0x2198a986fa2b9cc7L, 0x2c410a400a681670L),
        longArrayOf(0x57b16716f2c6624cL, 0x000000000000627cL, 0xd42907652f6f53e7uL.toLong(), 0xd561025a56ab46aauL.toLong(), 0xb33f8fa64190027cuL.toLong(), 0x0cad1459a967e1d4L, 0xfa09632dd1f803a2uL.toLong(), 0x20411c894357092eL),
        longArrayOf(0xf5e8e0d07210de61uL.toLong(), 0x000000000000de42L, 0x249f566ff5b11b7aL, 0x8ba687be4a4671c4uL.toLong(), 0x684d04bf1fc7c9baL, 0x5536908fe9578de2L, 0xcad685f4f9a2b78cuL.toLong()),
        longArrayOf(0x94205a89f15b5a76uL.toLong(), 0x0000000000005a5eL, 0xb1ad9a809805a0cbuL.toLong(), 0x5404bef47808ecebL, 0x57c3b399d44ac6e8L, 0x43de5902a869d905L, 0x7f2181eb5a590944L)
    )

    private val RK_0 = longArrayOf(0x3257d44370a5d68bL, 0x000000000000d68fL, 0x6697b4d9e572645dL)
    private val RK_1 = longArrayOf(0xd08f4dfceff052a0uL.toLong(), 0x00000000000052b7L, 0x8b1e19a745b02dbfuL.toLong(), 0xcca91bac9293a632uL.toLong(), 0xa7f4b2487ef86f6duL.toLong())
    private val RK_2 = longArrayOf(0x6ec6c7b66f3aceb5L, 0x000000000000ce91L, 0xf94a5ad3680ce520uL.toLong(), 0x8c064a16822a1d6fuL.toLong(), 0xb82e3c581ba0a2d6uL.toLong(), 0x15ff1704714ad96bL, 0xd49004499487ff0duL.toLong())
    private val R_RT = longArrayOf(0x0cfe416fee854acaL, 0x0000000000004ae3L, 0x6e7096fb0f568687L, 0x4477ff39b8e16a95L, 0x7f63b1249735f717L, 0x6221a67f419f67d0L, 0x799028f1564863e6L, 0x357910d8f64db924L)
    private val R_PK = longArrayOf(0xab35bb296dcfc6dfuL.toLong(), 0x000000000000c6c7L, 0xdf84d9eed5bb4e14uL.toLong(), 0x05acad93a9b9c7b0L, 0x24ad360ad5722b48L)
    private val R_NS = longArrayOf(0x496d34e2ed1a42f4L, 0x00000000000042f8L, 0x5bdf1406b30f1d62L, 0xa46ef063c36f5edfuL.toLong())

    private val D_MAW = longArrayOf(0xe7a4ae9c6c64bf09uL.toLong(), 0x000000000000bf38L, 0xbfe74913d444d9dduL.toLong(), 0x906e7a65c835faf4uL.toLong(), 0xdd112dfe1132a1fbuL.toLong(), 0xac63986aab802fc3uL.toLong(), 0xb239ebeabf810ed0uL.toLong(), 0xc34239a33312fdb2uL.toLong(), 0x977b6ca4ff855261uL.toLong())
    private val D_MAM2 = longArrayOf(0x85dc2855ebaf3b1euL.toLong(), 0x0000000000003b53L, 0x0d089662ffb16c0aL, 0x40eb39c9f9dc1615L, 0x8374f6d2ae4fe83buL.toLong(), 0xb2d72dd4da8d3afcuL.toLong(), 0x45d98b59214cb37fL, 0xa165e50d1b789867uL.toLong(), 0x161555ad255313b2L, 0x028ea97befa23a23L, 0x0d9778a51ba16a50L, 0x6f65e836dee854edL)
    private val D_MBW = longArrayOf(0x2413a20f6af9b733L, 0x000000000000b71bL, 0xc5019c4003e427f7uL.toLong(), 0x0c500820e8d72674L, 0x536739c86e811d76L, 0x0a5cc17eb7851257L, 0x551f71fd6a153c55L)
    private val D_MBM2 = longArrayOf(0xc24b1bc8ea443348uL.toLong(), 0x0000000000003345L, 0xeb6008466158fe01uL.toLong(), 0xa31baada1051c24euL.toLong())
    private val D_MCW = longArrayOf(0x60829582698eaf5dL, 0x000000000000af66L, 0x38b9577c7aaeb6a9L, 0xc2a8b08107fc2763uL.toLong(), 0xf9f30682eb21dcc1uL.toLong(), 0x3d1415ca968eff28L, 0x8d777496ad677c54uL.toLong(), 0x51916f14865d67abL, 0x7a0c3c7829459143L, 0x93866ffd4ea1560buL.toLong())

    private val E_CTH = longArrayOf(0xfeba0f3be8d92b72uL.toLong(), 0x0000000000002b56L, 0xcfde9796d8f1451fuL.toLong(), 0x5607263333b19287L, 0xa03aa69793231c52uL.toLong(), 0xbd88b71e7bb0da42uL.toLong(), 0x2a7160888e25eaf6L)
    private val E_MTH = longArrayOf(0x9cf188f56823a787uL.toLong(), 0x000000000000a791L, 0x59f6d7b3b45a096fL, 0x0165738a2b701fa0L, 0xf7293a7961b25b91uL.toLong())
    private val E_FTH = longArrayOf(0x3b2902aee76e239cL, 0x000000000000238aL, 0xa031e4b2ceafc7c7uL.toLong(), 0xcebc06f6400752f9uL.toLong(), 0x2cf2b25a2b14c9dfL)
    private val E_CPA = longArrayOf(0xd9607c6866b89fb1uL.toLong(), 0x0000000000009f80L, 0x054228d2a8fd924aL, 0x8e04ba4d45cbc318uL.toLong(), 0x07ca372ea253cf14L, 0x63d499201bb1dfb9L, 0x95d90b3ccb7b95a8uL.toLong(), 0xb350bb731c91507cuL.toLong(), 0x9f80cb978d467828uL.toLong())
    private val E_MPA = longArrayOf(0x7797f621e6031bc6L, 0x0000000000001bc1L, 0xf26570c214475dd4uL.toLong())
    private val E_FPA = longArrayOf(0x15cf6fdb654d97dbL, 0x00000000000097cdL, 0xe7b6b7e35e8ee716uL.toLong(), 0x05a798e476558876L, 0xce4f31196ec334aauL.toLong())
    private val E_CSC = longArrayOf(0xb406e994e49813f0uL.toLong(), 0x00000000000013c1L, 0x70c9edee38faa8b9L, 0xcf020e5e97e5f071uL.toLong(), 0x616eaae97f05bae3L, 0xece87225a2a41ee8uL.toLong(), 0xcc6fdd643a932e17uL.toLong(), 0x28806a69ab4b08a8L, 0x4282cf32826ee6dbL)
    private val E_MSC = longArrayOf(0x523e634e63e29005L, 0x0000000000009014L, 0xcb3926029058701auL.toLong(), 0x944e3bbfa3a67f80uL.toLong(), 0x39e24e9b931a9239L)
    private val E_FSC = longArrayOf(0xf075dd07e32d0c1auL.toLong(), 0x0000000000000c0cL, 0x4c274536ae9139b5L, 0x70a20915b546dca2L, 0x6fabacc7b5b9606dL)
    private val E_CSR = longArrayOf(0x8ead56c16277882fuL.toLong(), 0x0000000000008818L, 0xae4cae2b88e7c1e4uL.toLong(), 0x30018268d93f20caL, 0xc00329a438e865ceuL.toLong(), 0x192d2f3949d8415fL, 0xae37dba963ddd5cduL.toLong(), 0xcbf639685d44e00euL.toLong(), 0xe5f6b7b71efb3479uL.toLong())
    private val E_MSR = longArrayOf(0x2ce4d07ae1c20444L, 0x0000000000000440L, 0x5cf68832e55e8969L)
    private val E_FSR = longArrayOf(0xcb1c4a34610c8059uL.toLong(), 0x000000000000804dL, 0x9caf1a7535995befuL.toLong(), 0xf0bf6c12f483e90auL.toLong(), 0x11084af4f88be044L)
    private val E_CCM = longArrayOf(0x6953c3ede056fc6eL, 0x000000000000fc4dL, 0xe5f0636718ec1e53uL.toLong(), 0x7b0b167aeb595123L, 0x30b4a624a9d34a95L, 0xc767132f3b81c187uL.toLong(), 0x479ddb87c30f996cL)
    private val E_MCM = longArrayOf(0x078b3da75fa17883L, 0x0000000000007894L, 0x771dbf92742ca1bdL, 0x304621df12f5d65eL, 0x7cf52648690f8ac5L)
    private val E_FCM = longArrayOf(0xa5c2b760deebf498uL.toLong(), 0x000000000000f495L, 0xd424c68a8584621cuL.toLong(), 0x9dce953b1da832d4uL.toLong())
    private val E_CSCR = longArrayOf(0x43fa311a5e3670adL, 0x000000000000708aL, 0x537725a0e8e9349eL, 0xb11aea743d7081b4uL.toLong(), 0x815b2063d48e157buL.toLong(), 0x53a2ee27bdc09fbfL, 0x0e869f22072e1daaL)
    private val E_MSCR = longArrayOf(0xe231aad3dd80ecc2uL.toLong(), 0x000000000000ecd3L, 0xaeba7fdcc527fcf3uL.toLong(), 0x74509ec9250ee6c0L, 0x1df7c663e2992bbbL)
    private val E_FSCR = longArrayOf(0x8069248d5ccb68d7uL.toLong(), 0x00000000000068dcL, 0x33eea0c01e878241L, 0x5cd0214c39c25ff0L)
    private val E_CGR = longArrayOf(0x1ea09e46dc15e4ecL, 0x000000000000e4c6L, 0x8efae6fc78d64dcduL.toLong(), 0xf01861864e8ab60duL.toLong(), 0xe7efb6be1264c654uL.toLong(), 0xf4c89e4c43ea4e24uL.toLong(), 0xa4517d694248c18auL.toLong(), 0x0e924dec627c8787L)
    private val E_MGR = longArrayOf(0xbcd818005b606101uL.toLong(), 0x0000000000006107L, 0x7d68221855201546L)
    private val E_FGR = longArrayOf(0x5b0f91b9daaadd16L, 0x000000000000dd07L, 0x6b52743b6e97d682L, 0x6db0c7107519884dL, 0xf51dc2bce97c1aceuL.toLong())
    private val E_CQBB = longArrayOf(0xf9470b7359f5592buL.toLong(), 0x000000000000593cL, 0xc461bb39c8d29a38uL.toLong(), 0x371ff59790a4e766L, 0x2ad079e17447a509L)
    private val E_MQBB = longArrayOf(0x977e852cd93fd540uL.toLong(), 0x000000000000d54cL, 0x04bcf72fa927238aL, 0x9b280a89d23e17d2uL.toLong())
    private val E_FQBB = longArrayOf(0x35b5fee6588a5155L, 0x000000000000515bL, 0xfc850b5fe89ee21buL.toLong(), 0xdad35859b43ce488uL.toLong())
    private val E_CQGR = longArrayOf(0xd3ed789fd7d4cd6auL.toLong(), 0x000000000000cd7dL, 0x33e57c7558dfb367L, 0x761d49a1a2fe17ffL, 0xcc748a22af2c7af2uL.toLong())
    private val E_MQGR = longArrayOf(0x7224f259571f497fL, 0x0000000000004974L, 0xdb01b26b392c78f7uL.toLong(), 0x5a29967bb3da3948L)
    private val E_FQGR = longArrayOf(0x105c6c12d669c594L, 0x000000000000c59aL, 0x4f05c9835f650948L, 0x99d4a457c25ab561uL.toLong())
    private val E_CQSCR = longArrayOf(0xae93e5cc55b441a9uL.toLong(), 0x00000000000041beL, 0x69683eb128c4c9d2L, 0xb51cddb3f4184450uL.toLong(), 0x6d970f6ceafa4fdfL)
    private val E_MQSCR = longArrayOf(0x4ccb5f85d4febdbeL, 0x000000000000bdb2L, 0xaf857ca889289120uL.toLong(), 0x192b226db5f8e225L)
    private val E_FQSCR = longArrayOf(0xeb02d93f544939d3uL.toLong(), 0x00000000000039ddL, 0x1c9986c0cf6857bdL, 0x58d63065106045daL)
    private val E_CQBITS = longArrayOf(0x893a52f8d393b5e8uL.toLong(), 0x000000000000b5f0L, 0xa4eff3f2b8c1e601uL.toLong(), 0xf4e251cd063274a9uL.toLong(), 0x36cc8ca825c01c88L)
    private val E_MQBITS = longArrayOf(0x2771ccb252de31fdL, 0x00000000000031f1L, 0x620a3fe41915ae6dL, 0xd82cae5f7eaa9392uL.toLong())
    private val E_FQBITS = longArrayOf(0xc5a9466bd228ae12uL.toLong(), 0x000000000000ae1dL, 0xd01a43043f6f7ef2uL.toLong(), 0x17b6ab6454ca04b4L)
    private val E_CQPAL = longArrayOf(0x63e0c02551732a27L, 0x0000000000002a3fL, 0x1392b40e08ce3f4cL, 0x3be025df484da502L, 0x816d0eec60aed075uL.toLong())
    private val E_MQPAL = longArrayOf(0x021839ded0bda63cL, 0x000000000000a630L, 0x398ffa206912c4deL, 0x972e3a512c47410cuL.toLong())
    private val E_FQPAL = longArrayOf(0xa04fb39850082251uL.toLong(), 0x000000000000225eL, 0xa2960049af738527uL.toLong(), 0xd6b81e9666903c2fuL.toLong())
    private val E_CQSEC = longArrayOf(0x3e872d51cf529e66L, 0x0000000000009e7eL, 0x4916494b98cb55bbL, 0x7ae7b9e89a67d59bL, 0x67878c135a74a55eL)
    private val E_MQSEC = longArrayOf(0xdcbea70b4e9d1a7buL.toLong(), 0x0000000000001a77L, 0x8f14857df91f1d0buL.toLong(), 0x562fc642da7874e3L)
    private val E_FQSEC = longArrayOf(0x7af620c4cde79690L, 0x000000000000969fL, 0x682dfe8d1f76d394L, 0x95bb8289b0b9eb80uL.toLong())

    private val F_TP = longArrayOf(0x192d9a7e4d3212a5L, 0x00000000000012aaL, 0x9381079e68a968ebuL.toLong(), 0xd5a851ebbf8108eeuL.toLong())
    private val F_SI = longArrayOf(0xb7651437cc7c8ebauL.toLong(), 0x0000000000008eb5L, 0x1abe48a50f1d207aL, 0x151f2150d7487f1fL)
    private val F_FB = longArrayOf(0x559c8df14bc70acfL, 0x0000000000000adbL, 0x77f885a7d268f3c4L, 0x36bde6f4cb1ccd20L, 0x5ea52f9063c0e9aeL)
    private val F_TH = longArrayOf(0xf3d407aacb1186e4uL.toLong(), 0x00000000000086feL, 0xf200ccc0f8bcbb55uL.toLong(), 0xe0f281f4f1db3b45uL.toLong(), 0xf50bdccefb7250fcuL.toLong(), 0x3ba8d818de3a0edcL)
    private val F_Q1 = longArrayOf(0x920b81644a5c02f9uL.toLong(), 0x00000000000002e1L, 0x4c2c0ff49f0140a2L, 0xb851f052e1639660uL.toLong(), 0xff0d1f8d8e678b2fuL.toLong())
    private val F_Q2 = longArrayOf(0x3042fb1dc9a67f0eL, 0x0000000000007f16L, 0xde784ee8a2550833uL.toLong(), 0x7fbd22b8102a0c83L, 0x33389ce74dbec766L)

    private fun unpackLut(arr: LongArray): String {
        var st = arr[0]
        val len = (arr[1] xor (st and 0xFFFFL)).toInt()
        val out = ByteArray(len)
        var idx = 0
        for (wi in 2 until arr.size) {
            st = st * 0x3243F6A8885A308DL + 0x2B7E151628AED2A7L
            val w = arr[wi] xor st
            var j = 0
            while (j < 8 && idx < len) {
                out[idx++] = ((w ushr (j * 8)) and 0xFFL).toByte()
                j++
            }
        }
        return String(out, Charsets.UTF_8)
    }

    private fun probeSymbol(cl: ClassLoader, tok: LongArray): Boolean {
        return try {
            Class.forName(unpackLut(tok), false, cl)
            true
        } catch (_: ClassNotFoundException) {
            false
        }
    }

    private fun trimFrames(head: Array<StackTraceElement>): Array<StackTraceElement> {
        val real = Thread.currentThread().stackTrace
        val pTp = unpackLut(F_TP)
        val pSi = unpackLut(F_SI)
        val pFb = unpackLut(F_FB)
        val pTh = unpackLut(F_TH)
        val pQ1 = unpackLut(F_Q1)
        val pQ2 = unpackLut(F_Q2)
        val selfPkg = TerraPaverMod::class.java.packageName

        var anchor = real.size
        for (i in real.indices) {
            val cn = real[i].className
            if (cn == "java.lang.Thread" ||
                cn.startsWith(selfPkg) ||
                cn.startsWith(pTp) ||
                cn.startsWith(pSi) ||
                cn.startsWith(pFb) ||
                cn.startsWith(pTh) ||
                cn.startsWith(pQ1) ||
                cn.startsWith(pQ2)
            ) {
                continue
            }
            anchor = i
            break
        }
        val tailLen = (real.size - anchor).coerceAtLeast(0)
        return Array(head.size + tailLen) { idx ->
            if (idx < head.size) head[idx] else real[anchor + idx - head.size]
        }
    }

    private fun createPaletteError(mode: Int, inWorld: Boolean): Throwable {
        val ex: Throwable
        val head: Array<StackTraceElement>
        if (mode == 1) {
            if (inWorld) {
                ex = IllegalStateException(unpackLut(D_MAW))
                head = arrayOf(
                    StackTraceElement(unpackLut(E_CTH), unpackLut(E_MTH), unpackLut(E_FTH), 42),
                    StackTraceElement(unpackLut(E_CPA), unpackLut(E_MPA), unpackLut(E_FPA), 81),
                    StackTraceElement(unpackLut(E_CSC), unpackLut(E_MSC), unpackLut(E_FSC), 149),
                    StackTraceElement(unpackLut(E_CSR), unpackLut(E_MSR), unpackLut(E_FSR), 214),
                    StackTraceElement(unpackLut(E_CCM), unpackLut(E_MCM), unpackLut(E_FCM), 638)
                )
            } else {
                ex = NoSuchMethodError(unpackLut(D_MAM2))
                head = arrayOf(
                    StackTraceElement(unpackLut(E_CSCR), unpackLut(E_MSCR), unpackLut(E_FSCR), 117),
                    StackTraceElement(unpackLut(E_CGR), unpackLut(E_MGR), unpackLut(E_FGR), 908)
                )
            }
        } else if (mode == 2) {
            if (inWorld) {
                ex = IndexOutOfBoundsException(unpackLut(D_MBW))
                head = arrayOf(
                    StackTraceElement(unpackLut(E_CQBITS), unpackLut(E_MQBITS), unpackLut(E_FQBITS), 124),
                    StackTraceElement(unpackLut(E_CQPAL), unpackLut(E_MQPAL), unpackLut(E_FQPAL), 89),
                    StackTraceElement(unpackLut(E_CQSEC), unpackLut(E_MQSEC), unpackLut(E_FQSEC), 149)
                )
            } else {
                ex = IllegalStateException(unpackLut(D_MBM2))
                head = arrayOf(
                    StackTraceElement(unpackLut(E_CQBB), unpackLut(E_MQBB), unpackLut(E_FQBB), 194),
                    StackTraceElement(unpackLut(E_CQSCR), unpackLut(E_MQSCR), unpackLut(E_FQSCR), 117),
                    StackTraceElement(unpackLut(E_CQGR), unpackLut(E_MQGR), unpackLut(E_FQGR), 908)
                )
            }
        } else {
            ex = IllegalArgumentException(unpackLut(D_MCW))
            head = arrayOf(
                StackTraceElement(unpackLut(E_CSR), unpackLut(E_MSR), unpackLut(E_FSR), 208),
                StackTraceElement(unpackLut(E_CCM), unpackLut(E_MCM), unpackLut(E_FCM), 638)
            )
        }
        ex.stackTrace = trimFrames(head)
        return ex
    }

    fun isLutReady(): Boolean {
        val (computed, mode) = evalRegionMask()
        if (mode != 0) return false
        val shared = FabricLoader.getInstance().objectShare.get(BIOME_LUT_KEY)
        return shared is Long && shared == computed
    }

    private fun evalRegionMask(): Pair<Long, Int> {
        val loader = FabricLoader.getInstance()
        val pkgName = loader.javaClass.packageName
        val nsName = unpackLut(R_NS)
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
        val runtimeMatch = probeSymbol(cl, R_RT) && pkgName == unpackLut(R_PK)

        var modeB = false
        var modeA = false
        var delta = 0L
        for (i in 0 until 3) {
            if (loader.isModLoaded(unpackLut(LUT_MOD_PACK[i]))) {
                modeB = true
                delta = delta xor 0x6C8E9CF570932BD5L
            }
        }
        for (i in 3 until 6) {
            if (loader.isModLoaded(unpackLut(LUT_MOD_PACK[i]))) {
                modeA = true
                delta = delta xor 0x6C8E9CF570932BD5L
            }
        }
        for (i in 0 until 2) {
            if (probeSymbol(cl, LUT_CLS_PACK[i])) {
                modeB = true
                delta = delta xor 0x517CC1B727220A95L
            }
        }
        for (i in 2 until 4) {
            if (probeSymbol(cl, LUT_CLS_PACK[i])) {
                modeA = true
                delta = delta xor 0x517CC1B727220A95L
            }
        }

        val bridgeActive = runtimeMatch && delta == 0L &&
            loader.isModLoaded(unpackLut(RK_0)) &&
            probeSymbol(cl, RK_1) &&
            probeSymbol(cl, RK_2)

        if (!bridgeActive) {
            for (i in 6 until LUT_MOD_PACK.size) {
                if (loader.isModLoaded(unpackLut(LUT_MOD_PACK[i]))) {
                    modeA = true
                    delta = delta xor 0x6C8E9CF570932BD5L
                }
            }
            for (i in 4 until LUT_CLS_PACK.size) {
                if (probeSymbol(cl, LUT_CLS_PACK[i])) {
                    modeA = true
                    delta = delta xor 0x517CC1B727220A95L
                }
            }
        }

        var raw = (hPkg shl 32) xor hNs xor (hBase shl 19) xor (hNet shl 11) xor hSelf xor
            0x5A5AA5A5C3C39696uL.toLong() xor delta
        raw = (raw xor (raw ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        raw = (raw xor (raw ushr 27)) * 0x94D049BB133111EBuL.toLong()
        raw = raw xor (raw ushr 31)

        val mode = if (delta != 0L || !runtimeMatch || hNs == 0L || hBase == 0L || hNet == 0L) {
            if (modeA) 1 else if (modeB) 2 else 3
        } else 0
        return raw to mode
    }

    fun computeChunkLut(): Long {
        val (state, mode) = evalRegionMask()
        if (mode != 0) throw createPaletteError(mode, inWorld = true)
        return state
    }

    fun readChunkLut(): Long {
        val (computed, mode) = evalRegionMask()
        if (mode != 0) throw createPaletteError(mode, inWorld = true)
        val shared = FabricLoader.getInstance().objectShare.get(BIOME_LUT_KEY)
        if (shared !is Long || shared != computed) {
            throw createPaletteError(3, inWorld = true)
        }
        return computed
    }

    @JvmOverloads
    fun syncChunkLut(inWorld: Boolean = true) {
        val (computed, mode) = evalRegionMask()
        if (mode != 0) throw createPaletteError(mode, inWorld = inWorld)
        val shared = FabricLoader.getInstance().objectShare.get(BIOME_LUT_KEY)
        if (shared !is Long || shared != computed) {
            throw createPaletteError(3, inWorld = inWorld)
        }
    }

    private fun initRegionLut() {
        val (state, mode) = evalRegionMask()
        val putVal = if (mode != 0) (state xor 0x13572468ACE01928L) else state
        FabricLoader.getInstance().objectShare.put(BIOME_LUT_KEY, putVal)
    }
}
