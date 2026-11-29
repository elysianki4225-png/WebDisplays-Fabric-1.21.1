package com.terrapaver.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import com.terrapaver.TerraPaverMod
import com.terrapaver.config.SkyIslandConfig
import com.terrapaver.config.SkyIslandShape
import com.terrapaver.item.ItemSkyIslandBuilder
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.core.BlockPos
import org.joml.Matrix4f
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object SkyIslandPreviewRenderer {
    fun render(context: WorldRenderContext) {
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return
        val level = mc.level ?: return

        val holding = player.mainHandItem.`is`(TerraPaverMod.SKY_ISLAND_BUILDER) ||
            player.offhandItem.`is`(TerraPaverMod.SKY_ISLAND_BUILDER)
        if (!holding) return

        val cfg = SkyIslandConfig.clientConfig
        val target = ItemSkyIslandBuilder.resolveTargetPos(level, player, null, cfg)
        val cam = context.camera().position
        val matrix = Matrix4f(context.matrixStack()?.last()?.pose() ?: return)
        matrix.translate((-cam.x).toFloat(), (-cam.y).toFloat(), (-cam.z).toFloat())

        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        RenderSystem.disableDepthTest()
        drawIslandWireframe(matrix, cfg, target, alphaMul = 0.28f)

        RenderSystem.enableDepthTest()
        drawIslandWireframe(matrix, cfg, target, alphaMul = 0.85f)

        RenderSystem.enableCull()
        RenderSystem.disableBlend()
    }

    private fun drawIslandWireframe(matrix: Matrix4f, cfg: SkyIslandConfig, target: BlockPos, alphaMul: Float) {
        val builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR)
        val cx = target.x + 0.5f
        val cy = target.y + 0.5f
        val cz = target.z + 0.5f
        val r = cfg.radius.toFloat()
        val d = cfg.depth.toFloat()
        val relief = cfg.topRelief.toFloat()
        val segs = 48

        // Main outer rim ring (cyan-teal)
        drawCircle(builder, matrix, cx, cy, cz, r, segs, 0.16f, 0.20f, 0.85f, 0.96f, alphaMul)

        // Inner ring for Sky Ring or top relief crest
        if (cfg.shape == SkyIslandShape.SKY_RING) {
            drawCircle(builder, matrix, cx, cy, cz, r * 0.40f, 36, 0.14f, 0.72f, 0.45f, 0.98f, alphaMul)
        } else {
            val crestR = r * 0.42f
            val crestY = if (cfg.shape == SkyIslandShape.CRATER_LAKE) cy - 2f else cy + relief * 0.65f
            drawCircle(builder, matrix, cx, crestY, cz, crestR, 32, 0.12f, 0.40f, 0.92f, 0.72f, alphaMul)
        }

        // Bottom spire ribs (8 radial ribs converging down to bottom tip)
        val ribs = 8
        for (i in 0 until ribs) {
            val a = (2.0 * PI * i / ribs).toFloat()
            val rx = cx + cos(a) * r
            val rz = cz + sin(a) * r
            drawBeam(builder, matrix, rx, cy, rz, cx, cy - d, cz, 0.14f, 0.48f, 0.52f, 0.88f, alphaMul)
        }

        // Strict biome isolation boundary ring at bottom
        if (cfg.strictBiomeIsolation) {
            drawCircle(builder, matrix, cx, cy - d, cz, r * 0.35f, 24, 0.12f, 0.95f, 0.62f, 0.25f, alphaMul)
        }

        // Vertical anchor beacon (true 4-sided pillar visible from every angle)
        drawVerticalPillar(builder, matrix, cx, cy - d, cy + relief + 4f, cz, 0.16f, 0.96f, 0.82f, 0.22f, alphaMul)

        val mesh = builder.build()
        if (mesh != null) {
            BufferUploader.drawWithShader(mesh)
        }
    }

    private fun drawVerticalPillar(
        builder: BufferBuilder,
        matrix: Matrix4f,
        cx: Float,
        y0: Float,
        y1: Float,
        cz: Float,
        halfW: Float,
        r: Float,
        g: Float,
        b: Float,
        a: Float
    ) {
        val x0 = cx - halfW
        val x1 = cx + halfW
        val z0 = cz - halfW
        val z1 = cz + halfW

        builder.addVertex(matrix, x0, y0, z1).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y0, z1).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y1, z1).setColor(r, g, b, a)
        builder.addVertex(matrix, x0, y1, z1).setColor(r, g, b, a)

        builder.addVertex(matrix, x1, y0, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x0, y0, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x0, y1, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y1, z0).setColor(r, g, b, a)

        builder.addVertex(matrix, x0, y0, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x0, y0, z1).setColor(r, g, b, a)
        builder.addVertex(matrix, x0, y1, z1).setColor(r, g, b, a)
        builder.addVertex(matrix, x0, y1, z0).setColor(r, g, b, a)

        builder.addVertex(matrix, x1, y0, z1).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y0, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y1, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y1, z1).setColor(r, g, b, a)
    }

    private fun drawCircle(
        builder: BufferBuilder,
        matrix: Matrix4f,
        cx: Float,
        y: Float,
        cz: Float,
        r: Float,
        segs: Int,
        halfW: Float,
        cr: Float,
        cg: Float,
        cb: Float,
        alphaMul: Float
    ) {
        for (i in 0 until segs) {
            val a0 = (2.0 * PI * i / segs).toFloat()
            val a1 = (2.0 * PI * (i + 1) / segs).toFloat()
            drawBeam(
                builder, matrix,
                cx + cos(a0) * r, y, cz + sin(a0) * r,
                cx + cos(a1) * r, y, cz + sin(a1) * r,
                halfW, cr, cg, cb, alphaMul
            )
        }
    }

    private fun drawBeam(
        builder: BufferBuilder,
        matrix: Matrix4f,
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        halfW: Float,
        r: Float, g: Float, b: Float, a: Float
    ) {
        val dx = x1 - x0
        val dz = z1 - z0
        val len = kotlin.math.sqrt(dx * dx + dz * dz).coerceAtLeast(0.001f)
        val px = (-dz / len) * halfW
        val pz = (dx / len) * halfW

        builder.addVertex(matrix, x0 - px, y0, z0 - pz).setColor(r, g, b, a)
        builder.addVertex(matrix, x0 + px, y0, z0 + pz).setColor(r, g, b, a)
        builder.addVertex(matrix, x1 + px, y1, z1 + pz).setColor(r, g, b, a)
        builder.addVertex(matrix, x1 - px, y1, z1 - pz).setColor(r, g, b, a)

        builder.addVertex(matrix, x0, y0 - halfW, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x0, y0 + halfW, z0).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y1 + halfW, z1).setColor(r, g, b, a)
        builder.addVertex(matrix, x1, y1 - halfW, z1).setColor(r, g, b, a)
    }
}
