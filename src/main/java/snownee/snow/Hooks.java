package snownee.snow;

import java.util.List;
import java.util.function.BiPredicate;

import org.jspecify.annotations.Nullable;

import com.google.common.collect.Lists;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.DirectionalPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import snownee.kiwi.loader.Platform;
import snownee.snow.block.SRMSnowLayerBlock;
import snownee.snow.block.SnowVariant;
import snownee.snow.block.entity.SnowBlockEntity;
import snownee.snow.convert.BlockConverter;
import snownee.snow.mixin.BlockBehaviourAccess;
import snownee.snow.network.SSnowLandEffectPacket;
import snownee.snow.util.CommonProxy;

public final class Hooks {
	private static final MapCodec<Identifier> BLOCK_ENTITY_ID = Identifier.CODEC.fieldOf("id");

	/**
	 * The 8 immediate neighbours of a column, as (dx, dz) offsets: 4 cardinal at distance 1, 4 diagonal at
	 * distance sqrt(2). Used by {@link #smoothColumn}; the legacy capped-mode scan below has its own,
	 * unrelated distance-1/distance-2 cardinal sampling and is untouched by this table.
	 */
	private static final int[] NEIGHBOR_DX = {1, -1, 0, 0, 1, 1, -1, -1};
	private static final int[] NEIGHBOR_DZ = {0, 0, 1, -1, 1, -1, 1, -1};
	private static final float[] NEIGHBOR_DISTANCES = {
			1F, 1F, 1F, 1F,
			1.4142135F, 1.4142135F, 1.4142135F, 1.4142135F};

	private static int cachedReposeAngle = -1;
	private static float cachedReposeSlope;

	private Hooks() {
	}

	public static void placeFeatureExtra(Biome biome, WorldGenLevel level, BlockPos pos, BlockPos belowPos) {
		if (!SnowCommonConfig.replaceWorldFeature || !SnowCommonConfig.placeSnowOnBlockNaturally ||
				!SnowCommonConfig.canPlaceSnowInBlock()) {
			return;
		}
		if (biome.warmEnoughToRain(pos, level.getSeaLevel()) || level.getBrightness(LightLayer.BLOCK, pos) >= 10 || !Hooks.canSnowSurvive(
				level,
				pos)) {
			return;
		}
		BlockState blockstate = level.getBlockState(pos);
		if (convert(level, pos, blockstate, 1, Block.UPDATE_CLIENTS, true)) {
//			SnowRealMagic.LOGGER.info("Place {} @ {}", level.getBlockState(pos).getBlock(), pos);
			blockstate = level.getBlockState(belowPos);
			if (blockstate.hasProperty(BlockStateProperties.SNOWY)) {
				level.setBlock(belowPos, blockstate.setValue(BlockStateProperties.SNOWY, true), Block.UPDATE_CLIENTS);
			}
		}
	}

	public static boolean canSnowSurvive(LevelReader level, BlockPos pos) {
		return Blocks.SNOW.defaultBlockState().canSurvive(level, pos);
	}

	@SuppressWarnings("BooleanMethodIsAlwaysInverted")
	public static boolean canContainState(BlockState blockState) {
		return CoreModule.CONVERTERS.of(blockState) != null;
	}

	public static boolean convert(LevelAccessor level, BlockPos pos, BlockState blockState, int layers, int flags, boolean canConvert) {
		return convert(level, pos, blockState, layers, flags, canConvert, true);
	}

	public static boolean convert(
			LevelAccessor level,
			BlockPos pos,
			BlockState blockState,
			int layers,
			int flags,
			boolean canConvert,
			boolean checkSurvive) {
		BlockState newState = getSnowBlockFor(level, pos, blockState, layers, canConvert);
		if (newState == null) {
			return false;
		}
		if (checkSurvive && !newState.canSurvive(level, pos)) {
			return false;
		}
		level.setBlock(pos, newState, flags);
		SRMSnowLayerBlock.setContainedState(level, pos, blockState);
		processFancyOverlay(level, pos, ItemStack.EMPTY);
		return true;
	}

	public static void processFancyOverlay(LevelAccessor level, BlockPos pos, ItemStack itemStack) {
		if (itemStack.has(DataComponents.BLOCK_ENTITY_DATA) || !(level.getBlockEntity(pos) instanceof SnowBlockEntity be) ||
				be.options.renderOverlay) {
			return;
		}
		if (SnowCommonConfig.fancySnowOnUpperSlab && level.getBlockState(pos.below()).getBlock() instanceof SlabBlock) {
			be.options.renderOverlay = true;
			be.setChanged();
		}
	}

	@Nullable
	public static BlockState getSnowBlockFor(LevelAccessor level, BlockPos pos, BlockState blockState, int layers, boolean canConvert) {
		if (SnowCommonConfig.restoreOriginalBlocks || blockState.hasBlockEntity() || !blockState.getFluidState().isEmpty() || blockState.is(
				CoreModule.NOT_CONTAINABLES)) {
			return null;
		}
		if (!blockState.isAir() && (!canConvert || !SnowCommonConfig.canPlaceSnowInBlock())) {
			return null;
		}
		BlockConverter converter = CoreModule.CONVERTERS.of(blockState);
		if (converter == null) {
			return null;
		}
		blockState = converter.convert(level, pos, blockState, layers);
		if (blockState.hasProperty(SnowVariant.OPTIONAL_LAYERS)) {
			blockState = blockState.setValue(SnowVariant.OPTIONAL_LAYERS, layers);
			BlockPos posDown = pos.below();
			BlockState stateDown = level.getBlockState(posDown);
			blockState = blockState.updateShape(level, level, pos, Direction.DOWN, posDown, stateDown, level.getRandom());
		} else if (blockState.hasProperty(SnowLayerBlock.LAYERS)) {
			blockState = blockState.setValue(SnowLayerBlock.LAYERS, layers);
		}
		return blockState;
	}

	public static <T extends Comparable<T>> boolean hasAllProperties(BlockState oldState, BlockState newState) {
		for (Property<?> property : newState.getProperties()) {
			if (property == SnowVariant.OPTIONAL_LAYERS) {
				continue;
			}
			if (!oldState.hasProperty(property)) {
				return false;
			}
		}
		return true;
	}

	@SuppressWarnings("unchecked")
	public static <T extends Comparable<T>> BlockState copyProperties(BlockState oldState, BlockState newState) {
		for (Property.Value<?> value : oldState.getValues().toList()) {
			Property<T> property = (Property<T>) value.property();
			newState = newState.trySetValue(property, property.getValueClass().cast(value.value()));
		}
		return newState;
	}

	public static boolean placeLayersOn(
			Level level,
			BlockPos pos,
			int layers,
			boolean fallingEffect,
			BlockPlaceContext useContext,
			boolean playSound,
			boolean canConvert) {
		layers = Mth.clamp(layers, 1, 8);
		BlockState state = level.getBlockState(pos);
		int originLayers = 0;
		if (state.hasProperty(SnowLayerBlock.LAYERS)) {
			originLayers = state.getValue(SnowLayerBlock.LAYERS);
			level.setBlockAndUpdate(pos, state.setValue(SnowLayerBlock.LAYERS, Mth.clamp(originLayers + layers, 1, 8)));
		} else if (state.hasProperty(SnowVariant.OPTIONAL_LAYERS)) {
			originLayers = state.getValue(SnowVariant.OPTIONAL_LAYERS);
			if (originLayers == 0 && !canSnowSurvive(level, pos)) {
				return false;
			}
			level.setBlockAndUpdate(pos, state.setValue(SnowVariant.OPTIONAL_LAYERS, Mth.clamp(originLayers + layers, 1, 8)));
		} else if (state.canSurvive(level, pos) && (canConvert || state.canBeReplaced(useContext))) {
			if (!convert(level, pos, state, layers, Block.UPDATE_ALL, canConvert)) {
				return false;
			}
		} else {
			return false;
		}
		BlockState newState = level.getBlockState(pos);
		Block.pushEntitiesUp(state, newState, level, pos);
		if (fallingEffect) {
			//todo: check if it's available
			new SSnowLandEffectPacket(pos, (byte) originLayers, (byte) layers).sendToAround((ServerLevel) level);
		} else if (playSound) {
			SoundType soundtype = ((BlockBehaviourAccess) Blocks.SNOW).callGetSoundType(Blocks.SNOW.defaultBlockState());
			level.playSound(
					null,
					pos,
					soundtype.getPlaceSound(),
					SoundSource.BLOCKS,
					(soundtype.getVolume() + 1) / 2F,
					soundtype.getPitch() * 0.8F);
		}
		if (originLayers + layers > 8) {
			pos = pos.above();
			newState = level.getBlockState(pos);
			useContext = BlockPlaceContext.at(useContext, pos, Direction.UP);
			if (canSnowSurvive(level, pos) && newState.canBeReplaced(useContext)) {
				placeLayersOn(level, pos, layers - (8 - originLayers), fallingEffect, useContext, playSound, canConvert);
			}
		}
		return true;
	}

	public static boolean canFallThrough(BlockState state, Level level, BlockPos pos) {
		if (state.getBlock() instanceof SnowVariant snow) {
			if (snow.srm$maxLayers(state, level, pos) == 8 && snow.srm$layers(state, level, pos) < 8) {
				return true;
			}
		}
		return FallingBlock.isFree(state) && state.getCollisionShape(level, pos).isEmpty();
	}

	private static boolean rollThrottle(RandomSource random, float throttle) {
		return throttle >= 1 || random.nextFloat() < throttle;
	}

	public static void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
		randomTick(state, level, pos, random, CommonProxy.RANDOM_TICK_THROTTLE);
	}

	/**
	 * {@code throttle} holds back accumulation and light-driven melting, so those keep the pacing this mod has
	 * always had. Melting by temperature is deliberately not throttled here: its rate comes from the season,
	 * which would otherwise be capped at an eighth of what it asks for.
	 */
	public static void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random, float throttle) {
//		level.sendParticles(ParticleTypes.CRIT, pos.getX() + 0.5, pos.getY() + 1.5, pos.getZ() + 0.5, 1, 0.0, 0.0, 0.0, 0.0);
		Holder<Biome> biome = level.getBiome(pos);
		SnowVariant snow = (SnowVariant) state.getBlock();
		int layers = snow.srm$layers(state, level, pos);
		boolean meltByTemperature = false;
		boolean meltByBrightness = false;
		// Kept separate from meltByBrightness: whether nearby light blocks accumulation must not depend on a roll.
		boolean brightEnoughToMelt = false;
		if (!SnowCommonConfig.snowNeverMelt) {
			if (layers == 8) {
				BlockPos above = pos.above();
				BlockState aboveState = level.getBlockState(above);
				boolean hasSnowLayerAbove = aboveState.getBlock() instanceof SnowVariant s && s.srm$layers(aboveState, level, above) > 0;
				if (hasSnowLayerAbove) {
					return;
				}
				brightEnoughToMelt = CommonProxy.blockLightEnoughToMelt(level, above);
			} else {
				brightEnoughToMelt = CommonProxy.blockLightEnoughToMelt(level, pos);
			}
			meltByBrightness = brightEnoughToMelt && rollThrottle(random, throttle);
			// The season gives a rate rather than a yes/no, so roll against it. A failed roll simply means
			// this layer survives the tick, which is what makes a cold season melt slowly.
			meltByTemperature = CommonProxy.rollMeltByTemperature(level, pos, biome, layers, random);
		}
		boolean melt = meltByTemperature || meltByBrightness;
		if (!melt && SnowCommonConfig.accumulationWinterOnly && !CommonProxy.isWinter(level, pos, biome)) {
			return;
		}

		boolean accumulate = false;
		if (layers < SnowCommonConfig.snowAccumulationMaxLayers && !brightEnoughToMelt && rollThrottle(random, throttle) &&
				level.isRaining() && CommonProxy.coldEnoughToSnow(
				level,
				pos,
				biome) && level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos).getY() <= pos.getY()) {
			accumulate = CommonProxy.snowAccumulationNow(level);
		}

		if (accumulate) {
			if (!level.getBlockState(pos.below()).is(CoreModule.CANNOT_ACCUMULATE_ON)) {
				accumulate(
						level,
						pos,
						state,
						(w, p) -> {
							if (SnowCommonConfig.snowAccumulationMaxLayers < 9 &&
									w.getBlockState(p.below()).getBlock() instanceof SnowLayerBlock) {
								return false;
							}
							if (SnowCommonConfig.snowSpawnMaxLightLevel < 15 && w.getBrightness(LightLayer.BLOCK, p) >
									SnowCommonConfig.snowSpawnMaxLightLevel) {
								return false;
							}
							return CommonProxy.coldEnoughToSnow(w, p, w.getBiome(p));
						},
						true,
						random);
			}
		} else if (melt) {
			accumulate(level, pos, state, (w, p) -> !(w.getBlockState(p.above()).getBlock() instanceof SnowLayerBlock), false, random);
		}
	}

	private static void accumulate(
			ServerLevel level,
			BlockPos centerPos,
			BlockState centerState,
			BiPredicate<LevelAccessor, BlockPos> filter,
			boolean accumulate,
			RandomSource random) {
		if (!SnowCommonConfig.smoothAccumulation) {
			accumulateSingle(level, centerPos, centerState, accumulate);
			return;
		}
		if (usesSlopeDiffusion()) {
			smoothColumn(level, centerPos, filter, accumulate, random);
			return;
		}
		SnowVariant centerSnowVariant = (SnowVariant) centerState.getBlock();
		int i = centerSnowVariant.srm$layers(centerState, level, centerPos);
		MutableBlockPos pos = centerPos.mutable();
		for (int j = 0; j < 8; j++) {
			int k = j / 2;
			Direction direction = Direction.from2DDataValue(k);
			pos.setWithOffset(centerPos, direction);
			if (j % 2 == 1) {
				pos.move(direction);
			}
			if (!level.isLoaded(pos) || !filter.test(level, pos)) {
				continue;
			}
			BlockState state = level.getBlockState(pos);
			BlockPos height = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos);
			if (height.getY() != pos.getY()) {
				if (height.getY() != pos.getY() + 1 || !(state.getBlock() instanceof SnowVariant)) {
					continue;
				}
			}

			if (!canSnowSurvive(level, pos)) {
				continue;
			}
			int l;
			if (state.getBlock() instanceof SnowVariant snowVariant) {
				l = snowVariant.srm$layers(state, level, pos);
				if (accumulate) {
					if (l >= snowVariant.srm$maxLayers(state, level, pos)) {
						continue;
					}
					if (level.getBlockState(pos.move(Direction.DOWN)).is(CoreModule.CANNOT_ACCUMULATE_ON)) {
						continue;
					}
					pos.move(Direction.UP);
				}
			} else if (accumulate && !SnowCommonConfig.canPlaceSnowInBlock() && !state.isAir()) {
				continue;
			} else {
				l = 0;
			}
			if (accumulate ? i > l : i < l) {
				accumulateSingle(level, pos, state, accumulate);
				return;
			}
		}
		accumulateSingle(level, centerPos, centerState, accumulate);
	}

	public static boolean isUnlimitedAccumulation() {
		return SnowCommonConfig.snowAccumulationMaxLayers > 8;
	}

	/**
	 * Whether {@link #smoothColumn}'s gradient-based model drives accumulation and melting, rather than the
	 * legacy capped-mode neighbour scan. Today this is exactly unlimited mode; widening this predicate is how
	 * capped mode would opt in later. The algorithm itself must not reference unlimited mode anywhere else.
	 */
	private static boolean usesSlopeDiffusion() {
		return isUnlimitedAccumulation();
	}

	/**
	 * The repose slope, in 1/8 layers of drop per block of horizontal distance: the steepest snow surface
	 * that holds before it avalanches. Derived from {@link SnowCommonConfig#snowReposeAngle} and cached so
	 * {@link #smoothColumn} does not call {@link Math#tan} for every neighbour on every tick. The cache
	 * invalidates itself on the angle rather than through a config listener, which keeps it correct no
	 * matter when the config is loaded relative to this class.
	 */
	private static float reposeSlope() {
		int angle = SnowCommonConfig.snowReposeAngle;
		if (angle != cachedReposeAngle) {
			cachedReposeAngle = angle;
			cachedReposeSlope = (float) (Math.tan(Math.toRadians(angle)) * 8);
		}
		return cachedReposeSlope;
	}

	/**
	 * A column's base Y (the ground-level block a bare column would occupy) and the height of its snow
	 * surface, both in 1/8 layers of {@link #snowSurface}'s units. Produced by {@link #measureColumn}, which
	 * leaves the probed position on the column's topmost (possibly partial) block.
	 */
	private record ColumnMeasurement(int baseY, int surface) {
	}

	/**
	 * Seeks the column's base via {@link #seekColumnBase}, then walks up to its snow surface via
	 * {@link #snowSurface} — the ordering the old {@code smoothColumn} already relied on for every neighbour.
	 * Leaves {@code pos} on the column's topmost block. Returns {@code null} if the column at {@code pos}
	 * cannot hold snow at all.
	 */
	@Nullable
	private static ColumnMeasurement measureColumn(LevelAccessor level, MutableBlockPos pos) {
		if (!seekColumnBase(level, pos)) {
			return null;
		}
		int baseY = pos.getY();
		int surface = snowSurface(level, pos);
		return new ColumnMeasurement(baseY, surface);
	}

	/**
	 * Measures the column that is already known to hold snow, which {@link #measureColumn} must not be used
	 * for: {@link #seekColumnBase} re-seeks from the motion-blocking heightmap and happily reports success on
	 * an air position, which would leave the caller pointing at a block that cannot give up a layer. Here the
	 * position is walked down through the column's own snow instead, so it always ends on a snow block.
	 */
	private static ColumnMeasurement measureSnowColumn(LevelAccessor level, MutableBlockPos pos) {
		while (!level.isOutsideBuildHeight(pos.below()) && isSnowLayer(level, pos.below())) {
			pos.move(Direction.DOWN);
		}
		int baseY = pos.getY();
		int surface = snowSurface(level, pos);
		return new ColumnMeasurement(baseY, surface);
	}

	/**
	 * Smooth accumulation and melting when the height is unlimited. Below the repose angle, snow relaxes
	 * diffusively toward neighbouring columns, with a strength that scales from 0 on bare rock to 1 on a deep
	 * mantle — thin snow tracks the terrain, a thick mantle flattens it. Above the repose angle, the
	 * neighbour with the steepest drop wins outright regardless of relaxation strength: this is what turns a
	 * terrain step into a talus ramp instead of a permanent mesa wall. Exactly one layer moves per call,
	 * added to (or removed from) the chosen column's top position; falls back to this column when no
	 * neighbour is a valid candidate.
	 */
	private static void smoothColumn(
			ServerLevel level,
			BlockPos centerPos,
			BiPredicate<LevelAccessor, BlockPos> filter,
			boolean accumulate,
			RandomSource random) {
		MutableBlockPos pos = centerPos.mutable();
		ColumnMeasurement center = measureSnowColumn(level, pos);
		BlockPos centerTop = pos.immutable();
		int centerDepth = center.surface() - center.baseY() * 8;
		float nu = centerDepth / (float) (centerDepth + SnowCommonConfig.snowSmoothingDepth);

		record RelaxCandidate(BlockPos pos, float chance) {
		}

		BlockPos avalancheTarget = null;
		float bestExcess = 0;
		float reposeSlope = reposeSlope();
		List<RelaxCandidate> relaxCandidates = Lists.newArrayList();

		for (int i = 0; i < NEIGHBOR_DX.length; i++) {
			pos.setWithOffset(centerPos, NEIGHBOR_DX[i], 0, NEIGHBOR_DZ[i]);
			if (!level.isLoaded(pos)) {
				continue;
			}
			ColumnMeasurement neighbor = measureColumn(level, pos);
			if (neighbor == null) {
				continue;
			}
			// placement validity only constrains where snow may be added
			if (accumulate) {
				BlockPos basePos = new BlockPos(pos.getX(), neighbor.baseY(), pos.getZ());
				if (level.getBlockState(basePos.below()).is(CoreModule.CANNOT_ACCUMULATE_ON) || !canSnowSurvive(level, basePos)) {
					continue;
				}
			}
			// toward the lower neighbor when accumulating, toward the higher one when melting
			int delta = accumulate ? center.surface() - neighbor.surface() : neighbor.surface() - center.surface();
			if (delta <= 0) {
				continue;
			}
			// melting needs snow to actually take a layer from
			if (!accumulate && !isSnowLayer(level, pos)) {
				continue;
			}
			if (!filter.test(level, pos)) {
				continue;
			}
			float threshold = reposeSlope * NEIGHBOR_DISTANCES[i];
			if (delta > threshold) {
				float excess = delta - threshold;
				if (excess > bestExcess) {
					bestExcess = excess;
					avalancheTarget = pos.immutable();
				}
			} else {
				relaxCandidates.add(new RelaxCandidate(pos.immutable(), nu * delta / threshold));
			}
		}

		BlockPos target = avalancheTarget;
		if (target == null) {
			// shuffle so the scan order doesn't bias which relaxation candidate is picked
			for (int i = relaxCandidates.size() - 1; i > 0; i--) {
				int j = random.nextInt(i + 1);
				RelaxCandidate tmp = relaxCandidates.get(i);
				relaxCandidates.set(i, relaxCandidates.get(j));
				relaxCandidates.set(j, tmp);
			}
			for (RelaxCandidate candidate : relaxCandidates) {
				if (random.nextFloat() < candidate.chance()) {
					target = candidate.pos();
					break;
				}
			}
		}
		if (target == null) {
			// no candidate passed: the snow stays where it fell
			target = centerTop;
		}
		accumulateSingle(level, target, level.getBlockState(target), accumulate);
	}

	/**
	 * Moves {@code pos} to the lowest position of its column that snow occupies, or would occupy if it were
	 * bare. Returns false if that position cannot hold snow at all.
	 */
	private static boolean seekColumnBase(LevelAccessor level, MutableBlockPos pos) {
		pos.setY(level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos).getY());
		// a thin snow layer does not block motion, so the heightmap may already point at the snow itself
		if (isSnowLayer(level, pos)) {
			return true;
		}
		if (isSnowLayer(level, pos.move(Direction.DOWN))) {
			return true;
		}
		pos.move(Direction.UP);
		BlockState state = level.getBlockState(pos);
		return state.isAir() || (SnowCommonConfig.canPlaceSnowInBlock() && canContainState(state));
	}

	/**
	 * Walks {@code pos} up to the topmost snow block of its column and returns the height of the snow
	 * surface, in 1/8 layers. Only that topmost block is ever partial, so the walk stops at the first block
	 * that is not full.
	 */
	private static int snowSurface(LevelAccessor level, MutableBlockPos pos) {
		while (true) {
			BlockState state = level.getBlockState(pos);
			if (!(state.getBlock() instanceof SnowVariant snowVariant)) {
				return pos.getY() * 8;
			}
			int layers = snowVariant.srm$layers(state, level, pos);
			if (layers == 0) {
				return pos.getY() * 8;
			}
			BlockPos above = pos.above();
			if (layers < 8 || level.isOutsideBuildHeight(above) || !isSnowLayer(level, above)) {
				return pos.getY() * 8 + layers;
			}
			pos.move(Direction.UP);
		}
	}

	private static boolean isSnowLayer(LevelAccessor level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.getBlock() instanceof SnowVariant snowVariant && snowVariant.srm$layers(state, level, pos) > 0;
	}

	private static void accumulateSingle(ServerLevel level, BlockPos pos, BlockState state, boolean accumulate) {
		if (accumulate) {
			placeLayersOn(
					level,
					pos,
					1,
					false,
					new DirectionalPlaceContext(level, pos, Direction.UP, ItemStack.EMPTY, Direction.DOWN),
					false,
					SnowCommonConfig.placeSnowOnBlockNaturally);
		} else if (state.getBlock() instanceof SnowVariant snowVariant) {
			level.setBlockAndUpdate(pos, snowVariant.srm$decreaseLayer(state, level, pos, false));
		}
		// melting a block that holds no snow is a no-op rather than a crash: callers pick the target from
		// column geometry, and a column can lose its snow between the measurement and this call
	}

	public static boolean isSnowySetting(BlockState blockState) {
		if (!blockState.is(CoreModule.SNOWY_SETTING)) {
			return false;
		}
		if (blockState.hasProperty(SnowVariant.OPTIONAL_LAYERS)) {
			return blockState.getValue(SnowVariant.OPTIONAL_LAYERS) != 0;
		}
		return true;
	}

	public static boolean canBeReplaced(BlockState blockState, BlockPlaceContext context) {
		int i;
		boolean opt = false;
		if (blockState.hasProperty(SnowVariant.OPTIONAL_LAYERS)) {
			i = blockState.getValue(SnowVariant.OPTIONAL_LAYERS);
			opt = true;
		} else if (blockState.hasProperty(SnowLayerBlock.LAYERS)) {
			i = blockState.getValue(SnowLayerBlock.LAYERS);
		} else {
			throw new IllegalStateException("Invalid block state: " + blockState);
		}
		if (i == 8) {
			return false;
		}
		if (!context.getItemInHand().is(Items.SNOW)) {
			if (!((SnowVariant) blockState.getBlock()).srm$getRaw(blockState, context.getLevel(), context.getClickedPos()).isAir()) {
				return false;
			}
			return SnowCommonConfig.snowAlwaysReplaceable || i == 1;
		}
		if (i == 0) {
			return canSnowSurvive(context.getLevel(), context.getClickedPos());
		}
		return opt || context.replacingClickedOnBlock() || context.getClickedFace() == Direction.UP;
	}

	@Nullable
	public static BlockState getStateForPlacement(Block block, BlockPlaceContext context, @Nullable BlockState originalState) {
		if (SnowCommonConfig.restoreOriginalBlocks) {
			return originalState;
		}
		Level level = context.getLevel();
		BlockPos pos = context.getClickedPos();
		if (block == Blocks.SNOW) {
			BlockState state = level.getBlockState(pos);
			if (state.hasProperty(SnowLayerBlock.LAYERS)) {
				int i = state.getValue(SnowLayerBlock.LAYERS);
				return state.setValue(SnowLayerBlock.LAYERS, Math.min(8, i + 1));
			} else if (state.hasProperty(SnowVariant.OPTIONAL_LAYERS)) {
				int i = state.getValue(SnowVariant.OPTIONAL_LAYERS);
				return state.setValue(SnowVariant.OPTIONAL_LAYERS, Math.min(8, i + 1));
			}
			if (SnowCommonConfig.fancySnowOnUpperSlab) {
				BlockState stateBelow = level.getBlockState(pos.below());
				if (stateBelow.getBlock() instanceof SlabBlock) {
					return CoreModule.SNOW_BLOCK.defaultBlockState();
				}
			}
		}
		var blockEntityData = context.getItemInHand().get(DataComponents.BLOCK_ENTITY_DATA);
		if (originalState != null && blockEntityData != null) {
			Identifier id = blockEntityData.copyTagWithoutId().read(BLOCK_ENTITY_ID).orElse(null);
			if (originalState.canSurvive(level, pos) && (CoreModule.TILE.key().equals(id) || CoreModule.TEXTURE_TILE.key().equals(id))) {
				return getSnowBlockFor(level, pos, originalState.trySetValue(BlockStateProperties.WATERLOGGED, false), 1, true);
			}
		}
		return originalState;
	}

	public static boolean canPlaceAt(Level level, BlockPos pos) {
		BlockState snowBlock = getSnowBlockFor(level, pos, level.getBlockState(pos), 1, true);
		return snowBlock != null && snowBlock.canSurvive(level, pos);
	}

	public static boolean useSnowWithItem(
			ItemStack itemStack,
			BlockState blockState,
			Level level,
			BlockPos pos,
			Player player,
			InteractionHand interactionHand, BlockHitResult hitResult,
			SnowVariant snowVariant) {
		Block block = Block.byItem(itemStack.getItem());
		if (block == Blocks.AIR || !snowVariant.srm$getRaw(blockState, level, pos).isAir()) {
			return false;
		}
		BlockPlaceContext context = new BlockPlaceContext(player, interactionHand, itemStack, hitResult);
		if (!context.replacingClickedOnBlock()) {
			return false;
		}
		BlockState state2 = block.getStateForPlacement(context);
		if (state2 == null || !Hooks.canContainState(state2) || !state2.canSurvive(level, pos)) {
			return false;
		}
		if (!level.isClientSide()) {
			int i = blockState.getValue(SnowLayerBlock.LAYERS);
			boolean hasOverlay = false;
			if (i != 0 && level.getBlockEntity(pos) instanceof SnowBlockEntity be) {
				hasOverlay = be.options.renderOverlay;
			}
			level.setBlock(pos, state2, Block.UPDATE_NEIGHBORS | Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS);
			block.setPlacedBy(level, pos, state2, player, context.getItemInHand());
			if (Hooks.placeLayersOn(level, pos, i, false, context, true, true)) {
				if (!player.isCreative()) {
					context.getItemInHand().shrink(1);
				}
				if (hasOverlay && level.getBlockEntity(pos) instanceof SnowBlockEntity be) {
					be.options.renderOverlay = true;
				}
			}
		}
		return true;
	}

	public static boolean isFallable(BlockState blockState) {
		return SnowCommonConfig.snowGravity && (blockState.is(Blocks.SNOW) || blockState.is(CoreModule.SNOW_TAG));
	}

	public static void restoreOriginalBlocks(LevelChunk chunk) {
		Level level = chunk.getLevel();
		if (!SnowCommonConfig.restoreOriginalBlocks || level.isClientSide() || level.getServer() == null ||
				chunk.getBlockEntities().isEmpty()) {
			return;
		}
		List<BlockEntity> blockEntities = Lists.newArrayList();
		for (BlockEntity be : chunk.getBlockEntities().values()) {
			BlockState blockState = be.getBlockState();
			if (blockState.getBlock() instanceof SnowVariant) {
				blockEntities.add(be);
			}
		}
		if (blockEntities.isEmpty()) {
			return;
		}
		level.getServer().execute(new TickTask(
				0, () -> {
			for (BlockEntity be : blockEntities) {
				Level level1 = be.getLevel();
				if (be.isRemoved() || level1 == null) {
					continue;
				}
				BlockState blockState = be.getBlockState();
				BlockPos pos = be.getBlockPos();
				BlockState raw = ((SnowVariant) blockState.getBlock()).srm$getRaw(blockState, level1, pos);
				if (raw.isAir()) {
					raw = ((SnowVariant) blockState.getBlock()).srm$getSnowState(blockState, level1, pos);
				}
				level1.setBlock(pos, raw, Block.UPDATE_NONE | Block.UPDATE_KNOWN_SHAPE);
				BlockPos below = pos.below();
				BlockState belowState = level1.getBlockState(below);
				if (belowState.hasProperty(BlockStateProperties.SNOWY) && belowState.getValue(BlockStateProperties.SNOWY)) {
					level1.setBlock(
							below,
							belowState.setValue(BlockStateProperties.SNOWY, false),
							Block.UPDATE_NONE | Block.UPDATE_KNOWN_SHAPE);
				}
			}
		}));
	}

	public static void logError(Throwable e, String template, Object... args) {
		if (SnowCommonConfig.logBlockError || Platform.isProduction()) {
			SnowRealMagic.LOGGER.error(template.formatted(args), e);
		}
	}
}
