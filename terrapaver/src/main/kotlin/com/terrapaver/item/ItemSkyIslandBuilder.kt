package com.terrapaver.item

import com.terrapaver.client.TerraPaverClientHooks
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.config.SkyPlacementMode
import com.terrapaver.engine.SkyIslandGenerator
import com.terrapaver.network.TerraPaverNet
import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import kotlin.math.roundToInt

class ItemSkyIslandBuilder(properties: Properties) : Item(properties.stacksTo(1)) {
    override fun useOn(context: UseOnContext): InteractionResult {
        val level = context.level
        val player = context.player ?: return InteractionResult.PASS
        if (player.isShiftKeyDown) {
            if (level.isClientSide) {
                TerraPaverClientHooks.openSkyIslandScreen()
            }
            return InteractionResult.SUCCESS
        }

        if (level.isClientSide) {
            val cfg = SkyIslandConfig.clientConfig
            val target = resolveTargetPos(level, player, context.clickedPos, cfg)
            TerraPaverNet.sendToServer(TerraPaverNet.C2SSpawnSkyIsland(target, cfg.toJson()))
        }
        player.swing(context.hand)
        return InteractionResult.SUCCESS
    }

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        if (player.isShiftKeyDown) {
            if (level.isClientSide) {
                TerraPaverClientHooks.openSkyIslandScreen()
            }
            return InteractionResultHolder.success(stack)
        }

        if (level.isClientSide) {
            val cfg = SkyIslandConfig.clientConfig
            val target = resolveTargetPos(level, player, null, cfg)
            TerraPaverNet.sendToServer(TerraPaverNet.C2SSpawnSkyIsland(target, cfg.toJson()))
        }
        player.swing(hand)
        return InteractionResultHolder.success(stack)
    }

    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        tooltipComponents: MutableList<Component>,
        tooltipFlag: TooltipFlag
    ) {
        tooltipComponents.add(Component.translatable("item.terrapaver.sky_island_builder.tip1").withStyle(ChatFormatting.AQUA))
        tooltipComponents.add(Component.translatable("item.terrapaver.sky_island_builder.tip2").withStyle(ChatFormatting.GRAY))
        tooltipComponents.add(Component.translatable("item.terrapaver.sky_island_builder.tip3").withStyle(ChatFormatting.GOLD))
    }

    companion object {
        fun resolveTargetPos(level: Level, player: Player, clickedPos: BlockPos?, cfg: SkyIslandConfig): BlockPos {
            val base = when (cfg.placementMode) {
                SkyPlacementMode.ABOVE_GROUND -> {
                    val anchor = clickedPos ?: raycastBlock(level, player, 72.0) ?: player.blockPosition()
                    anchor.above(cfg.altitudeOffset)
                }
                SkyPlacementMode.AT_PLAYER -> {
                    player.blockPosition().above(cfg.altitudeOffset)
                }
                SkyPlacementMode.LOOK_IN_SKY -> {
                    if (clickedPos != null) {
                        clickedPos.above(cfg.altitudeOffset)
                    } else {
                        val hitBlock = raycastBlock(level, player, 56.0)
                        if (hitBlock != null) {
                            hitBlock.above(cfg.altitudeOffset)
                        } else {
                            val eye = player.getEyePosition(1.0f)
                            val look = player.lookAngle
                            val dist = 56.0
                            val p = eye.add(look.x * dist, look.y * dist, look.z * dist)
                            val minY = player.blockPosition().y + 18
                            BlockPos(p.x.roundToInt(), p.y.roundToInt().coerceAtLeast(minY), p.z.roundToInt())
                        }
                    }
                }
            }
            val (effMinY, effMaxY) = SkyIslandGenerator.detectEffectiveHeightBounds(level, base.x, base.z)
            return BlockPos(
                base.x,
                SkyIslandGenerator.safeClamp(base.y, effMinY + 2, effMaxY - 3),
                base.z
            )
        }

        private fun raycastBlock(level: Level, player: Player, maxDist: Double): BlockPos? {
            val start = player.getEyePosition(1.0f)
            val look = player.lookAngle
            val end = start.add(look.x * maxDist, look.y * maxDist, look.z * maxDist)
            val hit = level.clip(ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            return if (hit.type == HitResult.Type.BLOCK) hit.blockPos else null
        }
    }
}
