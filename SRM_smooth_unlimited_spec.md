# Task: Make Snow! Real Magic! smooth accumulation continue seamlessly at unlimited height

## Goal (plain English)
Snow! Real Magic! (Snownee) already grows snow smoothly in 1/8-block layer
increments while a column is within a single snow block (vanilla `SnowLayerBlock`
has 8 layer states). When "unlimited" accumulation is enabled and a column grows
past one full block, the mod stacks additional snow blocks on top — but the
smooth 1/8 behavior stops applying cleanly across that block boundary, so the top
of a deep, multi-block snow field becomes uneven/jagged instead of a smooth
surface.

**Desired behavior:** the exact same smooth 1/8-layer accumulation the mod uses
within one block should continue *across block boundaries*, at any height, so the
top of a growing snow field is always a smooth partial layer. Concretely: fill the
current top block to 8 layers (full), then place a fresh snow layer block above it
at layer 1, and continue adding 1 layer per accumulation tick — indefinitely.
No height cap in "unlimited" mode. Only the topmost block in a column is ever
partial; all blocks beneath it stay full (8 layers). The visible top surface
should rise one 1/8-layer at a time, uniformly.

## Repository to clone (already verified)
- Repo: https://github.com/Snownee/SnowRealMagic
- Branch: **26.1-fabric** (this is the branch for Minecraft 26.1 Fabric; matches
  the installed jar `SnowRealMagic-mc26_1-Fabric-26.0.2`)
- License: **MIT** (editing/building/redistribution allowed; keep the notice)

```
git clone --branch 26.1-fabric --single-branch https://github.com/Snownee/SnowRealMagic.git
cd SnowRealMagic
```

## Build system notes
- Fabric Loom + Gradle (`build.gradle`, `gradle.properties`, `settings.gradle`,
  `gradlew` present).
- **Dependency:** the mod depends on Snownee's own library **Kiwi** (imports like
  `snownee.kiwi.*`). Loom should resolve it from the declared maven repo in
  `build.gradle`/`settings.gradle`. If the build fails resolving Kiwi or the
  Fabric/Yarn mapping versions, read `gradle.properties` for the pinned versions
  and fix the repo/version coordinates there rather than changing source.
- Build command: `./gradlew build` (Linux/macOS) or `gradlew.bat build` (Windows).
- Output jar: `build/libs/*.jar` (use the main jar, not `-sources`/`-dev`).
- Requires a JDK compatible with the branch (Minecraft 26.1 → Java 21). Verify
  with `java -version` and set `JAVA_HOME` if needed.

## Where the logic lives (verified from the compiled jar)
Package `snownee.snow`. The accumulation entry points are in **`Hooks.java`**:

- `Hooks.accumulate(ServerLevel, BlockPos, BlockState, BiPredicate, boolean)`
  - First line checks `SnowCommonConfig.smoothAccumulation`.
    - If **false** → calls `accumulateSingle(...)` once and returns (chunky path).
    - If **true** → this is the smooth path we care about. It reads the current
      column layer count via `SnowVariant.srm$layers(state, level, pos)`, walks
      vertically (uses `Direction.UP`/`DOWN` + a `MutableBlockPos`), consults
      `SnowCommonConfig.snowAccumulationMaxLayers`, the `CANNOT_ACCUMULATE_ON`
      block tag, `Hooks.canContainState(...)`, `Hooks.canSnowSurvive(...)`, and
      `SnowVariant.srm$maxLayers(...)`, then places/grows snow.
- `Hooks.accumulateSingle(ServerLevel, BlockPos, BlockState, boolean)`
  - Builds a `DirectionalPlaceContext` and calls
    `Hooks.placeLayersOn(level, pos, layers, ..., BlockPlaceContext, boolean, boolean)`.
- Relevant helpers (signatures verified):
  - `Hooks.placeLayersOn(Level, BlockPos, int, boolean, BlockPlaceContext, boolean, boolean) : boolean`
  - `Hooks.getSnowBlockFor(LevelAccessor, BlockPos, BlockState, int, boolean) : BlockState`
  - `Hooks.canContainState(BlockState) : boolean`
  - `SnowVariant.srm$layers(BlockState, BlockGetter, BlockPos) : int`
  - `SnowVariant.srm$maxLayers(BlockState, Level, BlockPos) : int`
  - `SnowVariant.srm$decreaseLayer(BlockState, Level, BlockPos, boolean) : BlockState`
- Config fields in **`SnowCommonConfig.java`** (all present):
  `smoothAccumulation` (boolean), `snowAccumulationMaxLayers` (int),
  `snowAccumulationDuringSnowfall`, `snowAccumulationDuringSnowstorm`,
  `snowGravity`, `placeSnowOnBlock`, `placeSnowOnBlockNaturally`.

> NOTE: the above is reconstructed from the release jar's bytecode. Method names
> are stable, but **trust the actual source in the branch** for exact bodies and
> parameter order; use it to locate the real logic, not as a literal transcription.

## The actual change to make
In `Hooks.accumulate(...)`, on the **smooth path** (`smoothAccumulation == true`),
the current logic effectively stops treating the column as smoothly growable once
the topmost block is full and a new block must be started above — that boundary is
where uniform 1/8 growth breaks down and neighboring columns diverge.

Change the smooth path so that a single accumulation tick does this, at any height:
1. Find the **topmost snow block** in this column (walk up from `pos` while the
   block is a snow variant / `canContainState`).
2. Read its layer count `n = srm$layers(top)`.
3. If `n < 8`: increase that top block by exactly **one** layer (n → n+1), same as
   the existing within-block smooth step. (Reuse the mod's existing
   place/grow call — `placeLayersOn` / `getSnowBlockFor` / `srm$getSnowState` —
   so behavior/visuals/block-entity handling match the mod exactly.)
4. If `n == 8` (top block already full): move to the position **directly above**;
   if it is air (or a `canContainState`/replaceable spot) and snow can survive
   there, place a **new snow layer block at layer 1** there. This continues the
   smooth rise into the next block.
5. Respect `snowAccumulationMaxLayers` **only as a per-block (1..8) semantic**, NOT
   as a total-height cap. In unlimited mode there is no total cap: step 4 always
   allows starting the next block. (If the mod currently uses
   `snowAccumulationMaxLayers` as an absolute ceiling on total height, gate that so
   that when unlimited/max is configured, height is uncapped while each block still
   caps at 8. Preserve the existing meaning of the config value for non-unlimited
   setups.)

Key invariants to preserve:
- Only the **topmost** block in a column is ever partial (1..7). Every block below
  the top must be full (8). Never leave a partial block with another block on top.
- Add **at most one layer per accumulation tick** (keep the mod's existing pacing;
  do not batch-fill, or the surface will look stepped again).
- Reuse existing mod helpers for placing/growing snow and for block-entity /
  covered-block handling. Do NOT hand-roll `setBlock` with a raw vanilla snow
  state — that is what loses the mod's smoothing/rendering data. Route through the
  same code path the within-block smooth step already uses.
- Keep the `snowGravity`, slab/stairs (`BlockTags.SLABS`/`STAIRS`),
  `CANNOT_ACCUMULATE_ON`, light-level (`snowSpawnMaxLightLevel`), and
  `canSnowSurvive` checks intact — don't bypass placement validity.
- Do not touch the `smoothAccumulation == false` branch (leave chunky mode as-is).
- Do not change melting (`doMelt` / `randomTick`) — only accumulation growth.

## Acceptance test (in-game, creative)
1. Build with the change; drop the built jar into a 26.1 Fabric instance that also
   has Fabric API + Kiwi. Remove the original SRM jar so only one loads.
2. Enable smooth accumulation and unlimited accumulation in the config
   (`smoothAccumulation = true`; set unlimited / `snowAccumulationMaxLayers` to the
   unlimited setting the mod uses).
3. Make it snow over a flat open area (or use the mod's debug spawning command if
   present — bytecode shows a `debugSpawningCommand` flag).
4. Expected: the snow field rises evenly, one 1/8 layer at a time, and continues
   smoothly past the first full block into the second, third, etc. — the top
   surface stays flat/uniform across the whole field at all heights, with no
   jagged single-layer spikes appearing once it passes block boundaries.
5. Regression: with `smoothAccumulation = false`, behavior is unchanged (chunky).
   With a finite `snowAccumulationMaxLayers` (non-unlimited), total height is still
   capped as before.

## Deliverable
- The single built mod jar from `build/libs/` (the loadable one, not sources/dev).
- A one-paragraph summary of exactly what changed in `Hooks.java` (method + the
  branch condition edited), so it can be re-applied after a future mod update.

## Gotchas
- If Gradle can't fetch Kiwi or mappings, fix versions/repos in
  `gradle.properties` / `build.gradle` — do not downgrade the source to compile.
- Match the JDK to the branch (Java 21 for 26.1). A wrong JDK causes cryptic
  Loom/compile errors.
- First Loom build downloads Minecraft + mappings and is slow; let it finish.
- Confirm only ONE SnowRealMagic jar is in `mods/` when testing.
