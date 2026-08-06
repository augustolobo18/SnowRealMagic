package snownee.snow.compat.sereneseasons;

import java.util.function.BooleanSupplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import sereneseasons.api.season.Season;
import sereneseasons.api.season.SeasonHelper;
import sereneseasons.config.SeasonsConfig;
import sereneseasons.init.ModConfig;
import sereneseasons.init.ModTags;
import sereneseasons.season.SeasonHooks;

public class SereneSeasonsCompat {

	public static boolean shouldMelt(Level level, BlockPos pos, Holder<Biome> biome) {
		return meltSpeed(level, pos, biome) > 0;
	}

	/**
	 * How fast snow and ice should melt here, as a 0-1 multiplier, or 0 when they must not melt at all. Serene
	 * Seasons owns this decision: it folds in the season, the biome temperature, the weather, and whether snow
	 * is currently falling. This mod only decides which blocks melt and how.
	 */
	public static float meltSpeed(Level level, BlockPos pos, Holder<Biome> biome) {
		if (!snowAndIceMeltInWarmBiomes(level.dimension(), biome)) {
			return 0;
		}
		return SeasonHooks.getMeltSpeed(level, biome, pos);
	}

	public static boolean snowAndIceMeltInWarmBiomes(ResourceKey<Level> dimension, Holder<Biome> biome) {
		if (!ModConfig.seasons.generateSnowAndIce) {
			return false;
		}
		if (biome.is(ModTags.Biomes.BLACKLISTED_BIOMES)) {
			return false;
		}
		if (!ModConfig.seasons.isDimensionWhitelisted(dimension)) {
			return false;
		}
		return true;
	}

	public static boolean coldEnoughToSnow(LevelReader level, BlockPos pos, Holder<Biome> biome) {
		return SeasonHooks.getPrecipitationAtTickIceAndSnowHook(level, biome.value(), pos, level.getSeaLevel()) == Biome.Precipitation.SNOW;
	}

	public static boolean isWinter(Level level, BlockPos pos, Holder<Biome> biome) {
		if (!isSeasonal(level.dimension(), biome)) {
			return false;
		}
		return SeasonHelper.getSeasonState(level).getSeason() == Season.WINTER;
	}

	public static boolean isSeasonal(ResourceKey<Level> dimension, Holder<Biome> biome) {
		return !biome.is(ModTags.Biomes.BLACKLISTED_BIOMES) && !biome.is(ModTags.Biomes.TROPICAL_BIOMES) &&
				ModConfig.seasons.isDimensionWhitelisted(dimension);
	}

	public static boolean weatherTick(ServerLevel level, BooleanSupplier action) {
		if (!ModConfig.seasons.isDimensionWhitelisted(level.dimension())) {
			return false;
		}
		Season.SubSeason subSeason = SeasonHelper.getSeasonState(level).getSubSeason();
		// we assume that winter is always snowy
		if (subSeason.getSeason() == Season.WINTER) {
			return action.getAsBoolean();
		}
		SeasonsConfig.SeasonProperties meltInfo = ModConfig.seasons.getSeasonProperties(subSeason);
		if (meltInfo == null) {
			return action.getAsBoolean();
		}
		int meltRolls = meltInfo.meltRolls();
		if (meltRolls == 0) {
			return false;
		}
		float meltChance = meltInfo.meltChance() * 0.01f;
		if (meltChance == 0) {
			return false;
		}
		boolean result = false;
		for (int i = 0; i < meltRolls; i++) {
			if (level.getRandom().nextFloat() < meltChance && action.getAsBoolean()) {
				result = true;
			}
		}
		return result;
	}
}
