package com.terrapaver.network

import com.terrapaver.config.BiomeConfig
import com.terrapaver.config.PavingConfig
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.engine.ServerBiomeManager
import com.terrapaver.engine.ServerPavingManager
import com.terrapaver.engine.ServerSkyIslandManager
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.core.BlockPos
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer

object TerraPaverNet {
    const val ACTION_TOGGLE_PAUSE = 0
    const val ACTION_CANCEL = 1
    const val ACTION_UNDO = 2
    const val ACTION_POP_WAYPOINT = 3
    const val ACTION_CLEAR_SELECTION = 4
    const val ACTION_START_SELECTED = 5

    const val BIOME_ACTION_UNDO = 0
    const val BIOME_ACTION_CLEAR = 1
    const val BIOME_ACTION_CLEAR_LOCKS = 2

    const val ISLAND_ACTION_UNDO = 0
    const val ISLAND_ACTION_CANCEL = 1

    data class C2SStartPave(
        val waypoints: List<BlockPos>,
        val configJson: String
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SStartPave>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "start_pave")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SStartPave> = StreamCodec.of(
                { buf, p ->
                    buf.writeVarInt(p.waypoints.size)
                    for (wp in p.waypoints) buf.writeBlockPos(wp)
                    buf.writeUtf(p.configJson, 32767)
                },
                { buf ->
                    val n = buf.readVarInt().coerceIn(0, 512)
                    val list = ArrayList<BlockPos>(n)
                    for (i in 0 until n) list.add(buf.readBlockPos())
                    C2SStartPave(list, buf.readUtf(32767))
                }
            )
        }
    }

    data class C2SPreviewRoute(
        val waypoints: List<BlockPos>,
        val configJson: String
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SPreviewRoute>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "preview_route")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SPreviewRoute> = StreamCodec.of(
                { buf, p ->
                    buf.writeVarInt(p.waypoints.size)
                    for (wp in p.waypoints) buf.writeBlockPos(wp)
                    buf.writeUtf(p.configJson, 32767)
                },
                { buf ->
                    val n = buf.readVarInt().coerceIn(0, 512)
                    val list = ArrayList<BlockPos>(n)
                    for (i in 0 until n) list.add(buf.readBlockPos())
                    C2SPreviewRoute(list, buf.readUtf(32767))
                }
            )
        }
    }

    data class C2SControlPave(val action: Int) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SControlPave>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "control_pave")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SControlPave> = StreamCodec.of(
                { buf, p -> buf.writeVarInt(p.action) },
                { buf -> C2SControlPave(buf.readVarInt()) }
            )
        }
    }

    data class C2SAddWaypoint(val pos: BlockPos) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SAddWaypoint>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "add_waypoint")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SAddWaypoint> = StreamCodec.of(
                { buf, p -> buf.writeBlockPos(p.pos) },
                { buf -> C2SAddWaypoint(buf.readBlockPos()) }
            )
        }
    }

    data class C2SSurveyorClick(
        val pos: BlockPos,
        val isAir: Boolean,
        val configJson: String
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SSurveyorClick>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "surveyor_click")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SSurveyorClick> = StreamCodec.of(
                { buf, p ->
                    buf.writeBlockPos(p.pos)
                    buf.writeBoolean(p.isAir)
                    buf.writeUtf(p.configJson, 32767)
                },
                { buf -> C2SSurveyorClick(buf.readBlockPos(), buf.readBoolean(), buf.readUtf(32767)) }
            )
        }
    }

    data class C2SSyncPavingConfig(val configJson: String) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SSyncPavingConfig>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "sync_paving_config")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SSyncPavingConfig> = StreamCodec.of(
                { buf, p -> buf.writeUtf(p.configJson, 32767) },
                { buf -> C2SSyncPavingConfig(buf.readUtf(32767)) }
            )
        }
    }

    data class C2SApplyBiomeBrush(
        val pos: BlockPos,
        val configJson: String
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SApplyBiomeBrush>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "apply_biome_brush")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SApplyBiomeBrush> = StreamCodec.of(
                { buf, p ->
                    buf.writeBlockPos(p.pos)
                    buf.writeUtf(p.configJson, 32767)
                },
                { buf -> C2SApplyBiomeBrush(buf.readBlockPos(), buf.readUtf(32767)) }
            )
        }
    }

    data class C2SSelectBiomePoint(
        val pos: BlockPos,
        val configJson: String
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SSelectBiomePoint>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "select_biome_point")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SSelectBiomePoint> = StreamCodec.of(
                { buf, p ->
                    buf.writeBlockPos(p.pos)
                    buf.writeUtf(p.configJson, 32767)
                },
                { buf -> C2SSelectBiomePoint(buf.readBlockPos(), buf.readUtf(32767)) }
            )
        }
    }

    data class C2SBiomeControl(val action: Int) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SBiomeControl>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "biome_control")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SBiomeControl> = StreamCodec.of(
                { buf, p -> buf.writeVarInt(p.action) },
                { buf -> C2SBiomeControl(buf.readVarInt()) }
            )
        }
    }

    data class S2CBiomeState(
        val hasCorner1: Boolean,
        val corner1: BlockPos,
        val canUndo: Boolean
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<S2CBiomeState>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "biome_state")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, S2CBiomeState> = StreamCodec.of(
                { buf, p ->
                    buf.writeBoolean(p.hasCorner1)
                    buf.writeBlockPos(p.corner1)
                    buf.writeBoolean(p.canUndo)
                },
                { buf -> S2CBiomeState(buf.readBoolean(), buf.readBlockPos(), buf.readBoolean()) }
            )
        }
    }

    data class S2CBiomeCatalog(
        val currentDimension: String,
        val dimIds: List<String>,
        val minYs: IntArray,
        val maxYs: IntArray
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is S2CBiomeCatalog) return false
            return currentDimension == other.currentDimension && dimIds == other.dimIds &&
                minYs.contentEquals(other.minYs) && maxYs.contentEquals(other.maxYs)
        }

        override fun hashCode(): Int {
            var r = currentDimension.hashCode()
            r = 31 * r + dimIds.hashCode()
            r = 31 * r + minYs.contentHashCode()
            r = 31 * r + maxYs.contentHashCode()
            return r
        }

        companion object {
            val TYPE = CustomPacketPayload.Type<S2CBiomeCatalog>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "biome_catalog")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, S2CBiomeCatalog> = StreamCodec.of(
                { buf, p ->
                    buf.writeUtf(p.currentDimension, 256)
                    val n = p.dimIds.size
                    buf.writeVarInt(n)
                    for (i in 0 until n) {
                        buf.writeUtf(p.dimIds[i], 256)
                        buf.writeVarInt(p.minYs[i])
                        buf.writeVarInt(p.maxYs[i])
                    }
                },
                { buf ->
                    val cur = buf.readUtf(256)
                    val n = buf.readVarInt().coerceIn(0, 256)
                    val ids = ArrayList<String>(n)
                    val mins = IntArray(n)
                    val maxs = IntArray(n)
                    for (i in 0 until n) {
                        ids.add(buf.readUtf(256))
                        mins[i] = buf.readVarInt()
                        maxs[i] = buf.readVarInt()
                    }
                    S2CBiomeCatalog(cur, ids, mins, maxs)
                }
            )
        }
    }

    data class S2CPavingStatus(
        val active: Boolean,
        val paused: Boolean,
        val phase: Int,
        val progress: Float,
        val currentStep: Int,
        val totalSteps: Int,
        val placedBlocks: Int,
        val tunnelSegments: Int,
        val viaductSegments: Int,
        val statusKey: String,
        val headX: Int,
        val headY: Int,
        val headZ: Int
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            const val PHASE_IDLE = 0
            const val PHASE_SURVEYING = 1
            const val PHASE_PAVING = 2
            const val PHASE_DONE = 3

            val TYPE = CustomPacketPayload.Type<S2CPavingStatus>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "paving_status")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, S2CPavingStatus> = StreamCodec.of(
                { buf, p ->
                    buf.writeBoolean(p.active)
                    buf.writeBoolean(p.paused)
                    buf.writeVarInt(p.phase)
                    buf.writeFloat(p.progress)
                    buf.writeVarInt(p.currentStep)
                    buf.writeVarInt(p.totalSteps)
                    buf.writeVarInt(p.placedBlocks)
                    buf.writeVarInt(p.tunnelSegments)
                    buf.writeVarInt(p.viaductSegments)
                    buf.writeUtf(p.statusKey, 256)
                    buf.writeVarInt(p.headX)
                    buf.writeVarInt(p.headY)
                    buf.writeVarInt(p.headZ)
                },
                { buf ->
                    S2CPavingStatus(
                        buf.readBoolean(),
                        buf.readBoolean(),
                        buf.readVarInt(),
                        buf.readFloat(),
                        buf.readVarInt(),
                        buf.readVarInt(),
                        buf.readVarInt(),
                        buf.readVarInt(),
                        buf.readVarInt(),
                        buf.readUtf(256),
                        buf.readVarInt(),
                        buf.readVarInt(),
                        buf.readVarInt()
                    )
                }
            )
        }
    }

    data class S2CSyncSelection(
        val waypoints: List<BlockPos>,
        val canUndo: Boolean
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<S2CSyncSelection>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "sync_selection")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, S2CSyncSelection> = StreamCodec.of(
                { buf, p ->
                    buf.writeVarInt(p.waypoints.size)
                    for (wp in p.waypoints) buf.writeBlockPos(wp)
                    buf.writeBoolean(p.canUndo)
                },
                { buf ->
                    val n = buf.readVarInt().coerceIn(0, 512)
                    val list = ArrayList<BlockPos>(n)
                    for (i in 0 until n) list.add(buf.readBlockPos())
                    S2CSyncSelection(list, buf.readBoolean())
                }
            )
        }
    }

    data class S2CRoutePreview(
        val xs: IntArray,
        val ys: IntArray,
        val zs: IntArray,
        val kinds: ByteArray
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is S2CRoutePreview) return false
            return xs.contentEquals(other.xs) && ys.contentEquals(other.ys) && zs.contentEquals(other.zs) && kinds.contentEquals(other.kinds)
        }

        override fun hashCode(): Int {
            var r = xs.contentHashCode()
            r = 31 * r + ys.contentHashCode()
            r = 31 * r + zs.contentHashCode()
            r = 31 * r + kinds.contentHashCode()
            return r
        }

        companion object {
            val TYPE = CustomPacketPayload.Type<S2CRoutePreview>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "route_preview")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, S2CRoutePreview> = StreamCodec.of(
                { buf, p ->
                    val n = p.xs.size
                    buf.writeVarInt(n)
                    for (i in 0 until n) {
                        buf.writeVarInt(p.xs[i])
                        buf.writeVarInt(p.ys[i])
                        buf.writeVarInt(p.zs[i])
                        buf.writeByte(p.kinds[i].toInt())
                    }
                },
                { buf ->
                    val n = buf.readVarInt().coerceIn(0, 4096)
                    val xs = IntArray(n)
                    val ys = IntArray(n)
                    val zs = IntArray(n)
                    val kinds = ByteArray(n)
                    for (i in 0 until n) {
                        xs[i] = buf.readVarInt()
                        ys[i] = buf.readVarInt()
                        zs[i] = buf.readVarInt()
                        kinds[i] = buf.readByte()
                    }
                    S2CRoutePreview(xs, ys, zs, kinds)
                }
            )
        }
    }

    data class C2SSpawnSkyIsland(
        val pos: BlockPos,
        val configJson: String
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SSpawnSkyIsland>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "spawn_sky_island")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SSpawnSkyIsland> = StreamCodec.of(
                { buf, p ->
                    buf.writeVarInt(p.pos.x)
                    buf.writeVarInt(p.pos.y)
                    buf.writeVarInt(p.pos.z)
                    buf.writeUtf(p.configJson, 32767)
                },
                { buf ->
                    val x = buf.readVarInt()
                    val y = buf.readVarInt()
                    val z = buf.readVarInt()
                    C2SSpawnSkyIsland(BlockPos(x, y, z), buf.readUtf(32767))
                }
            )
        }
    }

    data class C2SSkyIslandControl(val action: Int) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<C2SSkyIslandControl>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "sky_island_control")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, C2SSkyIslandControl> = StreamCodec.of(
                { buf, p -> buf.writeVarInt(p.action) },
                { buf -> C2SSkyIslandControl(buf.readVarInt()) }
            )
        }
    }

    data class S2CSkyIslandStatus(
        val active: Boolean,
        val phase: Int,
        val progress: Float,
        val placedBlocks: Int,
        val totalBlocks: Int,
        val biomeId: String,
        val isolatedChunks: Int,
        val canUndo: Boolean
    ) : CustomPacketPayload {
        override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

        companion object {
            const val PHASE_IDLE = 0
            const val PHASE_BUILDING = 1
            const val PHASE_DONE = 2

            val TYPE = CustomPacketPayload.Type<S2CSkyIslandStatus>(
                ResourceLocation.fromNamespaceAndPath("terrapaver", "sky_island_status")
            )
            val CODEC: StreamCodec<RegistryFriendlyByteBuf, S2CSkyIslandStatus> = StreamCodec.of(
                { buf, p ->
                    buf.writeBoolean(p.active)
                    buf.writeVarInt(p.phase)
                    buf.writeFloat(p.progress)
                    buf.writeVarInt(p.placedBlocks)
                    buf.writeVarInt(p.totalBlocks)
                    buf.writeUtf(p.biomeId, 256)
                    buf.writeVarInt(p.isolatedChunks)
                    buf.writeBoolean(p.canUndo)
                },
                { buf ->
                    S2CSkyIslandStatus(
                        buf.readBoolean(),
                        buf.readVarInt(),
                        buf.readFloat(),
                        buf.readVarInt(),
                        buf.readVarInt(),
                        buf.readUtf(256),
                        buf.readVarInt(),
                        buf.readBoolean()
                    )
                }
            )
        }
    }

    private var payloadsRegistered = false

    fun registerPayloadsAndServerReceivers() {
        if (!payloadsRegistered) {
            payloadsRegistered = true
            PayloadTypeRegistry.playC2S().register(C2SStartPave.TYPE, C2SStartPave.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SPreviewRoute.TYPE, C2SPreviewRoute.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SControlPave.TYPE, C2SControlPave.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SAddWaypoint.TYPE, C2SAddWaypoint.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SSurveyorClick.TYPE, C2SSurveyorClick.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SSyncPavingConfig.TYPE, C2SSyncPavingConfig.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SApplyBiomeBrush.TYPE, C2SApplyBiomeBrush.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SSelectBiomePoint.TYPE, C2SSelectBiomePoint.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SBiomeControl.TYPE, C2SBiomeControl.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SSpawnSkyIsland.TYPE, C2SSpawnSkyIsland.CODEC)
            PayloadTypeRegistry.playC2S().register(C2SSkyIslandControl.TYPE, C2SSkyIslandControl.CODEC)

            PayloadTypeRegistry.playS2C().register(S2CPavingStatus.TYPE, S2CPavingStatus.CODEC)
            PayloadTypeRegistry.playS2C().register(S2CSyncSelection.TYPE, S2CSyncSelection.CODEC)
            PayloadTypeRegistry.playS2C().register(S2CRoutePreview.TYPE, S2CRoutePreview.CODEC)
            PayloadTypeRegistry.playS2C().register(S2CBiomeState.TYPE, S2CBiomeState.CODEC)
            PayloadTypeRegistry.playS2C().register(S2CBiomeCatalog.TYPE, S2CBiomeCatalog.CODEC)
            PayloadTypeRegistry.playS2C().register(S2CSkyIslandStatus.TYPE, S2CSkyIslandStatus.CODEC)
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SStartPave.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                val cfg = PavingConfig.fromJson(payload.configJson)
                ServerPavingManager.startJob(player, payload.waypoints, cfg)
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SPreviewRoute.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                val cfg = PavingConfig.fromJson(payload.configJson)
                ServerPavingManager.sendQuickPreview(player, payload.waypoints, cfg)
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SControlPave.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                when (payload.action) {
                    ACTION_TOGGLE_PAUSE -> ServerPavingManager.togglePause(player)
                    ACTION_CANCEL -> ServerPavingManager.cancelJob(player)
                    ACTION_UNDO -> ServerPavingManager.undoLast(player)
                    ACTION_POP_WAYPOINT -> ServerPavingManager.popWaypoint(player)
                    ACTION_CLEAR_SELECTION -> ServerPavingManager.clearSelection(player)
                    ACTION_START_SELECTED -> ServerPavingManager.startSelectedJob(player)
                }
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SAddWaypoint.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                ServerPavingManager.addWaypoint(player, payload.pos)
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SSurveyorClick.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                val cfg = PavingConfig.fromJson(payload.configJson)
                ServerPavingManager.updatePlayerConfig(player, cfg)
                if (payload.isAir) {
                    ServerPavingManager.handleSurveyorAirClick(player)
                } else {
                    ServerPavingManager.handleSurveyorClick(player, payload.pos)
                }
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SSyncPavingConfig.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                ServerPavingManager.updatePlayerConfig(player, PavingConfig.fromJson(payload.configJson))
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SApplyBiomeBrush.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                val cfg = BiomeConfig.fromJson(payload.configJson)
                ServerBiomeManager.applyBrush(player, payload.pos, cfg)
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SSelectBiomePoint.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                val cfg = BiomeConfig.fromJson(payload.configJson)
                ServerBiomeManager.selectBoxPoint(player, payload.pos, cfg)
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SBiomeControl.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                when (payload.action) {
                    BIOME_ACTION_UNDO -> ServerBiomeManager.undoLast(player)
                    BIOME_ACTION_CLEAR -> ServerBiomeManager.clearSelection(player)
                    BIOME_ACTION_CLEAR_LOCKS -> ServerBiomeManager.clearProtectedLocks(player)
                }
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SSpawnSkyIsland.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                val cfg = SkyIslandConfig.fromJson(payload.configJson)
                ServerSkyIslandManager.startBuild(player, payload.pos, cfg)
            }
        }

        ServerPlayNetworking.registerGlobalReceiver(C2SSkyIslandControl.TYPE) { payload, ctx ->
            val player = ctx.player()
            ctx.server().execute {
                when (payload.action) {
                    ISLAND_ACTION_UNDO -> ServerSkyIslandManager.undoLast(player)
                    ISLAND_ACTION_CANCEL -> ServerSkyIslandManager.cancelBuild(player)
                }
            }
        }
    }

    fun registerClientReceivers(
        onStatus: (S2CPavingStatus) -> Unit,
        onSelection: (S2CSyncSelection) -> Unit,
        onPreview: (S2CRoutePreview) -> Unit,
        onBiomeState: (S2CBiomeState) -> Unit,
        onBiomeCatalog: (S2CBiomeCatalog) -> Unit,
        onSkyIslandStatus: (S2CSkyIslandStatus) -> Unit
    ) {
        ClientPlayNetworking.registerGlobalReceiver(S2CPavingStatus.TYPE) { payload, ctx ->
            ctx.client().execute { onStatus(payload) }
        }
        ClientPlayNetworking.registerGlobalReceiver(S2CSyncSelection.TYPE) { payload, ctx ->
            ctx.client().execute { onSelection(payload) }
        }
        ClientPlayNetworking.registerGlobalReceiver(S2CRoutePreview.TYPE) { payload, ctx ->
            ctx.client().execute { onPreview(payload) }
        }
        ClientPlayNetworking.registerGlobalReceiver(S2CBiomeState.TYPE) { payload, ctx ->
            ctx.client().execute { onBiomeState(payload) }
        }
        ClientPlayNetworking.registerGlobalReceiver(S2CBiomeCatalog.TYPE) { payload, ctx ->
            ctx.client().execute { onBiomeCatalog(payload) }
        }
        ClientPlayNetworking.registerGlobalReceiver(S2CSkyIslandStatus.TYPE) { payload, ctx ->
            ctx.client().execute { onSkyIslandStatus(payload) }
        }
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) {
        ServerPlayNetworking.send(player, payload)
    }

    fun sendToServer(payload: CustomPacketPayload) {
        ClientPlayNetworking.send(payload)
    }
}
