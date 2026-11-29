package com.terrapaver.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import com.terrapaver.config.PavingConfig
import com.terrapaver.engine.StationType
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext
import net.minecraft.client.renderer.GameRenderer
import org.joml.Matrix4f
import kotlin.math.hypot

object RoutePreviewRenderer {
    fun render(context: WorldRenderContext) {
        if (!PavingConfig.clientConfig.showRoutePreview) return
        val wps = ClientPavingState.waypoints
        val preview = ClientPavingState.preview
        if (wps.isEmpty() && preview == null) return

        val cam = context.camera().position
        val matrix = Matrix4f(context.matrixStack()?.last()?.pose() ?: return)
        matrix.translate((-cam.x).toFloat(), (-cam.y).toFloat(), (-cam.z).toFloat())

        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionColorShader)

        // Pass 1: Soft X-ray ghost pass visible through hills/trees
        RenderSystem.disableDepthTest()
        drawRouteGeometry(matrix, wps, preview, alphaScale = 0.24f)

        // Pass 2: Bright depth-tested pass
        RenderSystem.enableDepthTest()
        drawRouteGeometry(matrix, wps, preview, alphaScale = 0.88f)

        RenderSystem.enableCull()
        RenderSystem.disableBlend()
    }

    private fun drawRouteGeometry(
        matrix: Matrix4f,
        wps: List<net.minecraft.core.BlockPos>,
        preview: com.terrapaver.network.TerraPaverNet.S2CRoutePreview?,
        alphaScale: Float
    ) {
        val builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR)
        var hasVerts = false

        for (i in wps.indices) {
            val wp = wps[i]
            val (r, g, b) = when {
                i == 0 -> Triple(0.10f, 0.45f, 0.91f)
                i == wps.lastIndex -> Triple(0.95f, 0.35f, 0.18f)
                else -> Triple(0.98f, 0.74f, 0.05f)
            }
            drawMarkerPillar(builder, matrix, wp.x + 0.5f, wp.y + 1.0f, wp.z + 0.5f, 0.22f, 3.6f, r, g, b, alphaScale)
            if (i + 1 < wps.size) {
                val nx = wps[i + 1]
                drawLineRibbon(
                    builder, matrix,
                    wp.x + 0.5f, wp.y + 1.35f, wp.z + 0.5f,
                    nx.x + 0.5f, nx.y + 1.35f, nx.z + 0.5f,
                    0.12f, 0.25f, 0.68f, 0.96f, alphaScale * 0.75f
                )
            }
            hasVerts = true
        }

        if (preview != null && preview.xs.isNotEmpty()) {
            for (i in preview.xs.indices) {
                val px = preview.xs[i] + 0.5f
                val py = preview.ys[i] + 0.25f
                val pz = preview.zs[i] + 0.5f
                val kind = preview.kinds[i]
                val (r, g, b) = when (kind) {
                    StationType.TUNNEL.code -> Triple(0.62f, 0.32f, 0.96f)
                    StationType.VIADUCT.code -> Triple(0.05f, 0.72f, 0.88f)
                    StationType.CUT.code -> Triple(0.96f, 0.65f, 0.15f)
                    else -> Triple(0.18f, 0.82f, 0.42f)
                }
                drawMarkerPillar(builder, matrix, px, py, pz, 0.20f, 0.45f, r, g, b, alphaScale * 0.82f)
                hasVerts = true
            }
        }

        if (hasVerts) {
            val mesh = builder.build()
            if (mesh != null) {
                BufferUploader.drawWithShader(mesh)
            }
        }
    }

    private fun drawLineRibbon(
        bb: BufferBuilder, m: Matrix4f,
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        halfW: Float, r: Float, g: Float, b: Float, a: Float
    ) {
        val dx = x1 - x0
        val dz = z1 - z0
        val len = hypot(dx, dz).coerceAtLeast(0.001f)
        val px = (-dz / len) * halfW
        val pz = (dx / len) * halfW
        bb.addVertex(m, x0 - px, y0, z0 - pz).setColor(r, g, b, a)
        bb.addVertex(m, x0 + px, y0, z0 + pz).setColor(r, g, b, a)
        bb.addVertex(m, x1 + px, y1, z1 + pz).setColor(r, g, b, a)
        bb.addVertex(m, x1 - px, y1, z1 - pz).setColor(r, g, b, a)
    }

    private fun drawMarkerPillar(
        bb: BufferBuilder,
        m: Matrix4f,
        cx: Float, y0: Float, cz: Float,
        halfW: Float, height: Float,
        r: Float, g: Float, b: Float, a: Float
    ) {
        val x0 = cx - halfW
        val x1 = cx + halfW
        val z0 = cz - halfW
        val z1 = cz + halfW
        val y1 = y0 + height

        bb.addVertex(m, x0, y0, z1).setColor(r, g, b, a)
        bb.addVertex(m, x1, y0, z1).setColor(r, g, b, a)
        bb.addVertex(m, x1, y1, z1).setColor(r, g, b, a)
        bb.addVertex(m, x0, y1, z1).setColor(r, g, b, a)

        bb.addVertex(m, x1, y0, z0).setColor(r, g, b, a)
        bb.addVertex(m, x0, y0, z0).setColor(r, g, b, a)
        bb.addVertex(m, x0, y1, z0).setColor(r, g, b, a)
        bb.addVertex(m, x1, y1, z0).setColor(r, g, b, a)

        bb.addVertex(m, x0, y0, z0).setColor(r, g, b, a)
        bb.addVertex(m, x0, y0, z1).setColor(r, g, b, a)
        bb.addVertex(m, x0, y1, z1).setColor(r, g, b, a)
        bb.addVertex(m, x0, y1, z0).setColor(r, g, b, a)

        bb.addVertex(m, x1, y0, z1).setColor(r, g, b, a)
        bb.addVertex(m, x1, y0, z0).setColor(r, g, b, a)
        bb.addVertex(m, x1, y1, z0).setColor(r, g, b, a)
        bb.addVertex(m, x1, y1, z1).setColor(r, g, b, a)

        bb.addVertex(m, x0, y1, z1).setColor(r, g, b, a)
        bb.addVertex(m, x1, y1, z1).setColor(r, g, b, a)
        bb.addVertex(m, x1, y1, z0).setColor(r, g, b, a)
        bb.addVertex(m, x0, y1, z0).setColor(r, g, b, a)
    }
}
