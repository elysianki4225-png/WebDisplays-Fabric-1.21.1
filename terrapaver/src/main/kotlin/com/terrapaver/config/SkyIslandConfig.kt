package com.terrapaver.config

import com.google.gson.GsonBuilder
import com.terrapaver.compat.BetterModsCompat
import net.fabricmc.loader.api.FabricLoader
import java.nio.file.Files
import java.nio.file.Path

enum class SkyIslandShape(val key: String) {
    CLASSIC_CONE("terrapaver.island.shape.cone"),
    ARCHIPELAGO("terrapaver.island.shape.archipelago"),
    SKY_PEAK("terrapaver.island.shape.peak"),
    CRATER_LAKE("terrapaver.island.shape.crater"),
    TIERED_TERRACE("terrapaver.island.shape.terrace"),
    SKY_RING("terrapaver.island.shape.ring")
}

enum class SkyPlacementMode(val key: String) {
    ABOVE_GROUND("terrapaver.island.place.above_ground"),
    LOOK_IN_SKY("terrapaver.island.place.look_sky"),
    AT_PLAYER("terrapaver.island.place.at_player")
}

enum class SkyBiomeMode(val key: String) {
    SELECTED("terrapaver.island.bmode.selected"),
    FOLLOW_WORLD("terrapaver.island.bmode.follow"),
    RANDOM_BIOME("terrapaver.island.bmode.random")
}

enum class SkyStructureType(val key: String) {
    NONE("terrapaver.island.struct.none"),
    SHRINE("terrapaver.island.struct.shrine"),
    CAMP("terrapaver.island.struct.camp"),
    RUINS("terrapaver.island.struct.ruins"),
    TOWER("terrapaver.island.struct.tower")
}

enum class SkyVanillaRuinMode(val key: String) {
    AUTO_MATCH("terrapaver.island.vruin.auto"),
    VILLAGE_HOUSE("terrapaver.island.vruin.village"),
    RUINED_PORTAL("terrapaver.island.vruin.portal"),
    TEMPLE_OUTPOST("terrapaver.island.vruin.temple"),
    TRAIL_RUINS("terrapaver.island.vruin.trail")
}

enum class SkyPathMaterial(val key: String) {
    STONE("terrapaver.island.path.stone"),
    WOOD("terrapaver.island.path.wood")
}

data class SkyIslandConfig(
    var biomeMode: SkyBiomeMode = SkyBiomeMode.SELECTED,
    var targetBiome: String = "minecraft:cherry_grove",
    var secondaryBiome: String = "minecraft:meadow",
    var dualBiomeBlend: Boolean = false,
    var shape: SkyIslandShape = SkyIslandShape.CLASSIC_CONE,
    var radius: Int = 24,
    var depth: Int = 26,
    var topRelief: Int = 8,
    var roughness: Int = 55,
    var seed: Long = 0L, // 0 = roll fresh random seed every build!
    var placementMode: SkyPlacementMode = SkyPlacementMode.ABOVE_GROUND,
    var altitudeOffset: Int = 52,
    var strictBiomeIsolation: Boolean = true,
    var islandSkyBiomePadding: Int = 22,
    var preserveExistingBlocks: Boolean = true,
    var useVanillaFeatures: Boolean = true,
    var includeVanillaRuin: Boolean = false,
    var vanillaRuinMode: SkyVanillaRuinMode = SkyVanillaRuinMode.AUTO_MATCH,
    var generateTreesAndFlora: Boolean = true,
    var generateWaterFeature: Boolean = true,
    var skyWaterfall: Boolean = true,
    var waterfallFreefall: Boolean = false,
    var generateSkyPath: Boolean = true,
    var skyPathMaterial: SkyPathMaterial = SkyPathMaterial.STONE,
    var integrateBetterEnd: Boolean = true,
    var integrateBetterNether: Boolean = true,
    var optimizeBetterMods: Boolean = true,
    var generateCavesAndOres: Boolean = true,
    var generateHangingDetails: Boolean = true,
    var generateFloatingDebris: Boolean = true,
    var generateBridges: Boolean = false,
    var structureType: SkyStructureType = SkyStructureType.NONE,
    var spawnWildlife: Boolean = true,
    var buildSpeed: Int = 850,
    var favoriteBiomes: MutableList<String> = mutableListOf(
        "minecraft:cherry_grove",
        "minecraft:meadow",
        "minecraft:frozen_peaks",
        "minecraft:jungle",
        "minecraft:mushroom_fields",
        "minecraft:crimson_forest"
    )
) {
    fun copySanitized(): SkyIslandConfig {
        val c = copy(
            favoriteBiomes = favoriteBiomes?.toMutableList() ?: mutableListOf()
        )
        @Suppress("USELESS_ELVIS")
        c.biomeMode = c.biomeMode ?: SkyBiomeMode.SELECTED
        @Suppress("USELESS_ELVIS")
        c.shape = c.shape ?: SkyIslandShape.CLASSIC_CONE
        @Suppress("USELESS_ELVIS")
        c.placementMode = c.placementMode ?: SkyPlacementMode.ABOVE_GROUND
        c.structureType = SkyStructureType.NONE
        c.includeVanillaRuin = false
        c.generateBridges = false
        @Suppress("USELESS_ELVIS")
        c.vanillaRuinMode = c.vanillaRuinMode ?: SkyVanillaRuinMode.AUTO_MATCH
        @Suppress("USELESS_ELVIS")
        c.skyPathMaterial = c.skyPathMaterial ?: SkyPathMaterial.STONE
        @Suppress("USELESS_ELVIS")
        c.targetBiome = (c.targetBiome ?: "minecraft:cherry_grove").trim().ifEmpty { "minecraft:cherry_grove" }
        @Suppress("USELESS_ELVIS")
        c.secondaryBiome = (c.secondaryBiome ?: "minecraft:meadow").trim().ifEmpty { "minecraft:meadow" }

        c.radius = c.radius.coerceIn(8, 64)
        c.depth = c.depth.coerceIn(8, 72)
        c.topRelief = c.topRelief.coerceIn(2, 32)
        c.roughness = c.roughness.coerceIn(10, 100)
        c.altitudeOffset = c.altitudeOffset.coerceIn(8, 180)
        c.islandSkyBiomePadding = c.islandSkyBiomePadding.coerceIn(0, 48)
        c.buildSpeed = c.buildSpeed.coerceIn(150, 3000)
        return c
    }

    fun toJson(): String = GSON.toJson(copySanitized())

    companion object {
        private val GSON = GsonBuilder().setPrettyPrinting().create()

        var clientConfig: SkyIslandConfig = SkyIslandConfig()
            private set

        private fun configPath(): Path =
            FabricLoader.getInstance().configDir.resolve("terrapaver_sky_island.json")

        fun fromJson(json: String): SkyIslandConfig {
            return try {
                GSON.fromJson(json, SkyIslandConfig::class.java)?.copySanitized() ?: SkyIslandConfig()
            } catch (_: Exception) {
                SkyIslandConfig()
            }
        }

        fun loadClient(): SkyIslandConfig {
            val path = configPath()
            if (Files.exists(path)) {
                try {
                    val loaded = GSON.fromJson(Files.readString(path), SkyIslandConfig::class.java)
                    if (loaded != null) {
                        clientConfig = loaded.copySanitized()
                        BetterModsCompat.optimizerEnabled = clientConfig.optimizeBetterMods
                        return clientConfig
                    }
                } catch (_: Exception) {
                }
            }
            clientConfig = SkyIslandConfig()
            saveClient(clientConfig)
            return clientConfig
        }

        fun saveClient(cfg: SkyIslandConfig) {
            clientConfig = cfg.copySanitized()
            BetterModsCompat.optimizerEnabled = clientConfig.optimizeBetterMods
            val path = configPath()
            try {
                Files.createDirectories(path.parent)
                Files.writeString(path, GSON.toJson(clientConfig))
            } catch (_: Exception) {
            }
        }
    }
}
