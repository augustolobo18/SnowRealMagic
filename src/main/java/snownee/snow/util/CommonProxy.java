package snownee.snow.util;

import java.util.List;
import java.util.function.BooleanSupplier;

import com.google.common.collect.ImmutableList;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.commands.DebugMobSpawningCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.RandomSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.material.FluidState;
import snownee.kiwi.Mod;
import snownee.kiwi.loader.Platform;
import snownee.kiwi.util.GameObjectLookup;
import snownee.snow.GameEvents;
import snownee.snow.SnowCommonConfig;
import snownee.snow.SnowRealMagic;
import snownee.snow.block.ShapeCaches;
import snownee.snow.compat.diagonalfences.DiagonalFencesCompat;
import snownee.snow.compat.diagonalwalls.DiagonalWallsCompat;
import snownee.snow.compat.sereneseasons.SereneSeasonsCompat;

@Mod(SnowRealMagic.ID)
public class CommonProxy implements ModInitializer {
	/**
	 * Fraction of snow random ticks that do any work at all. Holds back accumulation and light-driven melting;
	 * melting by temperature bypasses it so a season can ask for a rate up to eight times higher.
	 */
	public static final float RANDOM_TICK_THROTTLE = 0.125f;

	public static boolean fabricSeasons = Platform.isModLoaded("seasons");
	public static boolean sereneSeasons = Platform.isModLoaded("sereneseasons");
	public static ImmutableList<Block> snowBlocks = ImmutableList.of();

	public static boolean isHot(FluidState fluidState, Level level, BlockPos pos) {
		return fluidState.getType().getPickupSound().orElse(null) == SoundEvents.BUCKET_FILL_LAVA || fluidState.is(FluidTags.LAVA);
	}

	public static boolean weatherTick(ServerLevel level, BooleanSupplier action) {
		if (sereneSeasons) {
			return SereneSeasonsCompat.weatherTick(level, action);
		}
		return action.getAsBoolean();
	}

	public static boolean snowAccumulationNow(Level level) {
		if (!level.isRaining()) {
			return false;
		}
		if (SnowCommonConfig.snowAccumulationDuringSnowfall) {
			return true;
		}
		// there is no thundering in winter in Serene Seasons
		if (SnowCommonConfig.snowAccumulationDuringSnowstorm && (level.isThundering() || sereneSeasons)) {
			return true;
		}
		return false;
	}

	public static boolean shouldMeltByTemperature(Level level, BlockPos pos, Holder<Biome> biome, int layers) {
		if (SnowCommonConfig.snowNeverMelt || !SnowCommonConfig.snowNaturalMelt) {
			return false;
		}
		if (sereneSeasons) {
			return SereneSeasonsCompat.shouldMelt(level, pos, biome);
		}
		if (snowAndIceMeltInWarmBiomes(level.dimension(), biome)
				&& biome.value().warmEnoughToRain(pos, level.getSeaLevel())
				&& skyLightEnoughToMelt(level, pos, layers)) {
			return true;
		}
		if (layers <= 1) {
			if (SnowCommonConfig.snowAccumulationMaxLayers < 9) {
				return false;
			}
			if (!(level.getBlockState(pos.below()).getBlock() instanceof SnowLayerBlock)) {
				return false;
			}
		}
		return skyLightEnoughToMelt(level, pos, layers);
	}

	/**
	 * The 0-1 rate at which snow and ice may melt here by temperature, or 0 when they must not.
	 * <p>
	 * {@code naturalMelting} is a kill switch: when it is off, this returns 0 before any season, biome or
	 * light is consulted, the same as {@code snowNeverMelt}. Otherwise, a season that reports its own rate
	 * owns the decision outright. Every other case is the all-or-nothing check this mod has always made,
	 * and there the rate is the caller's {@code throttle} — melting then happens exactly as often as that
	 * path made it happen before rates existed. Passing a constant here instead would slow the unthrottled
	 * callers down or speed the throttled ones up.
	 */
	public static float meltSpeedByTemperature(Level level, BlockPos pos, Holder<Biome> biome, int layers, float throttle) {
		if (SnowCommonConfig.snowNeverMelt || !SnowCommonConfig.snowNaturalMelt) {
			return 0;
		}
		if (sereneSeasons && SereneSeasonsCompat.hasMeltSpeed()) {
			return SereneSeasonsCompat.meltSpeed(level, pos, biome);
		}
		return shouldMeltByTemperature(level, pos, biome, layers) ? throttle : 0;
	}

	/**
	 * Rolls against {@link #meltSpeedByTemperature}. A failed roll means this tick leaves the snow alone,
	 * which is how a slow season melts slowly instead of clearing everything at once.
	 */
	public static boolean rollMeltByTemperature(
			Level level,
			BlockPos pos,
			Holder<Biome> biome,
			int layers,
			float throttle,
			RandomSource random) {
		float speed = meltSpeedByTemperature(level, pos, biome, layers, throttle);
		return speed > 0 && (speed >= 1 || random.nextFloat() < speed);
	}

	/**
	 * Whether snow at {@code pos} melts this tick, from either the season or nearby block light. Block light
	 * melts at full speed regardless of the season.
	 */
	public static boolean rollMeltInGeneral(Level level, BlockPos pos, int layers, float throttle, RandomSource random) {
		return blockLightEnoughToMelt(level, pos) || rollMeltByTemperature(level, pos, level.getBiome(pos), layers, throttle, random);
	}

	public static boolean snowAndIceMeltInWarmBiomes(ResourceKey<Level> dimension, Holder<Biome> biome) {
		if (SnowCommonConfig.snowAndIceMeltInWarmBiomes) {
			return true;
		}
		if (sereneSeasons) {
			return SereneSeasonsCompat.snowAndIceMeltInWarmBiomes(dimension, biome);
		}
		return fabricSeasons;
	}

	public static boolean skyLightEnoughToMelt(Level level, BlockPos pos, int layers) {
		return level.getBrightness(LightLayer.SKY, layers == 8 ? pos.above() : pos) > 2;
	}

	public static boolean blockLightEnoughToMelt(Level level, BlockPos pos) {
		return level.getBrightness(LightLayer.BLOCK, pos) > SnowCommonConfig.snowPersistMaxLightLevel;
	}

	public static boolean coldEnoughToSnow(LevelReader level, BlockPos pos, Holder<Biome> biome) {
		if (sereneSeasons) {
			return SereneSeasonsCompat.coldEnoughToSnow(level, pos, biome);
		}
		return biome.value().coldEnoughToSnow(pos, level.getSeaLevel());
	}

	public static boolean isWinter(Level level, BlockPos pos, Holder<Biome> biome) {
		if (sereneSeasons) {
			return SereneSeasonsCompat.isWinter(level, pos, biome);
		}
		return false;
	}

	/**
	 * Whether {@code accumulationWinterOnly} should block accumulation here. Fails open rather than
	 * closed: with no season able to answer the winter question, the option must go inert instead of
	 * stopping accumulation forever, because that failure mode has nothing in the UI to explain it.
	 * {@link #isWinter} keeps meaning "it is winter" — this method owns the policy of what to do when
	 * nobody can say.
	 */
	public static boolean blockedByWinterOnly(Level level, BlockPos pos, Holder<Biome> biome) {
		if (!SnowCommonConfig.accumulationWinterOnly) {
			return false;
		}
		if (!sereneSeasons) {
			return false;
		}
		return !isWinter(level, pos, biome);
	}

	@Override
	public void onInitialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
			if (SnowCommonConfig.debugSpawningCommand) {
				DebugMobSpawningCommand.register(dispatcher);
			}
		});
		UseBlockCallback.EVENT.register(GameEvents::onItemUse);
		PlayerBlockBreakEvents.BEFORE.register(GameEvents::onDestroyedByPlayer);
		CommonLifecycleEvents.TAGS_LOADED.register((_, _) -> {
			ShapeCaches.invalidateAll();
		});
		if (sereneSeasons) {
			SnowRealMagic.LOGGER.info("SereneSeasons detected. Overriding weather behavior.");
			if (SereneSeasonsCompat.hasMeltSpeed()) {
				SnowRealMagic.LOGGER.info("SereneSeasons reports a melt speed. Melting follows the season's rate.");
			} else {
				SnowRealMagic.LOGGER.info(
						"This SereneSeasons has no getMeltSpeed. Falling back to all-or-nothing melting; update SereneSeasons for seasonal melt rates.");
			}
		}
	}

	public static List<Block> allSnowBlocks() {
		if (snowBlocks.isEmpty()) {
			var list = ImmutableList.<Block>builder();
			list.addAll(GameObjectLookup.all(BuiltInRegistries.BLOCK, SnowRealMagic.ID).toList());
			if (Platform.isModLoaded("diagonalfences")) {
				DiagonalFencesCompat.getBlockConversions().values().forEach(list::add);
			}
			if (Platform.isModLoaded("diagonalwalls")) {
				DiagonalWallsCompat.getBlockConversions().values().forEach(list::add);
			}
			snowBlocks = list.build();
		}
		return snowBlocks;
	}
}
