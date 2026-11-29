package com.terrapaver.client

import com.terrapaver.network.TerraPaverNet

object ClientSkyIslandState {
    var active: Boolean = false
        private set
    var phase: Int = TerraPaverNet.S2CSkyIslandStatus.PHASE_IDLE
        private set
    var progress: Float = 0f
        private set
    var placedBlocks: Int = 0
        private set
    var totalBlocks: Int = 0
        private set
    var biomeId: String = ""
        private set
    var isolatedChunks: Int = 0
        private set
    var canUndo: Boolean = false
        private set

    fun updateStatus(msg: TerraPaverNet.S2CSkyIslandStatus) {
        active = msg.active
        phase = msg.phase
        progress = msg.progress
        placedBlocks = msg.placedBlocks
        totalBlocks = msg.totalBlocks
        biomeId = msg.biomeId
        isolatedChunks = msg.isolatedChunks
        canUndo = msg.canUndo
    }
}
