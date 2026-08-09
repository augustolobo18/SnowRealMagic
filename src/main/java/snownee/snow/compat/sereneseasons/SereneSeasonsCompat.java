package snownee.snow.compat.sereneseasons;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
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

	/**
	 * {@code SeasonHooks.getMeltSpeed}, or null when the installed Serene Seasons predates it. It is looked up
	 * reflectively rather than called directly on purpose: the published build for 26.1.2 does not have the
	 * method, and a direct call would link against it and kill the server on the first melt tick. The handle
	 * doubles as the capability probe — it asks whether the API is there instead of parsing a version string.
	 */
	private static final MethodHandle GET_MELT_SPEED = findGetMeltSpeed();

	private static MethodHandle findGetMeltSpeed() {
		try {
			return MethodHandles.lookup().findStatic(
					SeasonHooks.class,
					"getMeltSpeed",
					MethodType.methodType(float.class, Level.class, Holder.class, BlockPos.class));
		} catch (NoSuchMethodException | IllegalAccessException e) {
			return null;
		}
	}

	/**
	 * Whether the installed Serene Seasons can report a melt rate. When false, melting falls back to the
	 * all-or-nothing decision this mod made before the rate existed.
	 */
	public static boolean hasMeltSpeed() {
		return GET_MELT_SPEED != null;
	}

	/**
	 * Whether snow and ice may melt here at all. Works against every Serene Seasons: it reads the rate when
	 * there is one, and falls back to {@link #legacyShouldMelt} when there is not.
	 */
	public static boolean shouldMelt(Level level, BlockPos pos, Holder<Biome> biome) {
		if (!snowAndIceMeltInWarmBiomes(level.dimension(), biome)) {
			return false;
		}
		return GET_MELT_SPEED == null ? legacyShouldMelt(level, pos, biome) : invokeMeltSpeed(level, pos, biome) > 0;
	}

	/**
	 * How fast snow and ice should melt here, as a 0-1 multiplier, or 0 when they must not melt at all. Serene
	 * Seasons owns this decision: it folds in the season, the biome temperature, the weather, and whether snow
	 * is currently falling. This mod only decides which blocks melt and how.
	 * <p>
	 * Only meaningful when {@link #hasMeltSpeed()}; it returns 0 otherwise. A caller facing a Serene Seasons
	 * without the rate must use {@link #shouldMelt} and apply its own throttle, because the rate is what
	 * replaces that throttle.
	 */
	public static float meltSpeed(Level level, BlockPos pos, Holder<Biome> biome) {
		if (GET_MELT_SPEED == null || !snowAndIceMeltInWarmBiomes(level.dimension(), biome)) {
			return 0;
		}
		return invokeMeltSpeed(level, pos, biome);
	}

	private static float invokeMeltSpeed(Level level, BlockPos pos, Holder<Biome> biome) {
		try {
			return (float) GET_MELT_SPEED.invokeExact(level, biome, pos);
		} catch (Throwable e) {
			throw new IllegalStateException("Serene Seasons getMeltSpeed failed", e);
		}
	}

	/**
	 * The melt decision this mod made before Serene Seasons could report a rate: a season that configures no
	 * melt rolls never melts, and nothing melts where it is cold enough to snow. Built only from API that every
	 * published Serene Seasons carries, so it must stay free of {@code getMeltSpeed}.
	 */
	private static boolean legacyShouldMelt(Level level, BlockPos pos, Holder<Biome> biome) {
		Season.SubSeason subSeason = SeasonHelper.getSeasonState(level).getSubSeason();
		SeasonsConfig.SeasonProperties meltInfo = ModConfig.seasons.getSeasonProperties(subSeason);
		if (meltInfo == null) {
			return false;
		}
		return meltInfo.meltChance() > 0 && meltInfo.meltRolls() > 0 && !coldEnoughToSnow(level, pos, biome);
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