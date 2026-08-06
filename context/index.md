# Context Index — SnowRealMagic

> Artifact map. Updated: 2026-08-06

## Quick Navigation

| Artifact | Path | Description |
|----------|------|-------------|
| CONTEXT_SPEC | `context/CONTEXT_SPEC.md` | Canonical spec for the context documents (immutable) |
| MetaSpec | `context/metaspec.md` | Identity, stack, architecture, current state, business rules |
| Index | `context/index.md` | This map — artifacts and critical files |
| Timeline | `context/timeline.md` | Evolutionary history by phase |

## Active Artifacts

### Analyses — context/analysis/

No artifacts.

### Walkthroughs — context/walkthroughs/

No artifacts.

### Plans — plans/

No artifacts.

## Critical Files

### Core logic

| File | Responsibility |
|------|----------------|
| `src/main/java/snownee/snow/Hooks.java` | Accumulation, melting, smooth column growth, layer placement, block conversion |
| `src/main/java/snownee/snow/WorldTickHandler.java` | Per-chunk tick: snow vs. melt vs. blizzard |
| `src/main/java/snownee/snow/util/CommonProxy.java` | Fabric init + melt/cold/season helpers and `RANDOM_TICK_THROTTLE` |
| `src/main/java/snownee/snow/CoreModule.java` | Kiwi module: blocks, tags (`CANNOT_ACCUMULATE_ON`), game rules |
| `src/main/java/snownee/snow/SnowCommonConfig.java` | Server-side config fields (`smoothAccumulation`, `snowAccumulationMaxLayers`, …) |

### Blocks

| File | Responsibility |
|------|----------------|
| `src/main/java/snownee/snow/block/SnowVariant.java` | Interface every snow-holding block implements (`srm$layers`, `srm$maxLayers`) |
| `src/main/java/snownee/snow/block/SRMSnowLayerBlock.java` | The mod's snow layer block |
| `src/main/java/snownee/snow/block/ShapeCaches.java` | Cached collision/render shapes; invalidated on config change |
| `src/main/java/snownee/snow/convert/BlockConverters.java` | Registry mapping vanilla blocks to snow-covered variants |

### Vanilla integration

| File | Responsibility |
|------|----------------|
| `src/main/java/snownee/snow/mixin/ServerLevelMixin.java` | Routes `tickChunk` into `WorldTickHandler` |
| `src/main/java/snownee/snow/mixin/SnowLayerBlockMixin.java` | Routes vanilla snow random ticks into `Hooks.randomTick` |
| `src/main/java/snownee/snow/mixin/MixinPlugin.java` | Conditionally enables compat mixins |
| `src/main/resources/snowrealmagic.mixins.json` | Mixin manifest |
| `src/main/resources/snowrealmagic.classtweaker` | Access widener |

### Compat

| File | Responsibility |
|------|----------------|
| `src/main/java/snownee/snow/compat/sereneseasons/SereneSeasonsCompat.java` | Season-driven melt speed via `SeasonHooks.getMeltSpeed` |
| `src/main/java/snownee/snow/compat/jade/JadeCompat.java` | Tooltip provider for snow-covered blocks |
| `src/main/java/snownee/snow/compat/diagonalfences/`, `diagonalwalls/` | Diagonal block variants |

### Build & config

| File | Description |
|------|-------------|
| `gradle.properties` | Pinned Minecraft/loader/dependency versions and `mod_version` |
| `build.gradle` | Loom setup, dependencies, `libs/` SereneSeasons flatDir, publish targets |
| `libs/SereneSeasons-fabric-*.jar` | Locally built Serene Seasons — keep exactly one jar here |
| `src/main/resources/fabric.mod.json` | Entrypoints, mixin/classtweaker refs, declared dependencies |
| `src/main/resources/snowrealmagic.kiwi.yaml` | Kiwi module manifest |

## Technical Documentation

| File | Description |
|------|-------------|
| `SRM_smooth_unlimited_spec.md` | Task spec for unlimited smooth accumulation: invariants, acceptance test, gotchas |
