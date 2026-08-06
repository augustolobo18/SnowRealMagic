# MetaSpec — SnowRealMagic

> Context for AI agents. Version: 1.0 | Updated: 2026-08-06

## IDENTITY

- Snow! Real Magic! (`snowrealmagic`) — Minecraft Fabric mod by Snownee, MIT, fork maintained locally.
- Domain: replaces vanilla snow-layer behavior with layered accumulation, melting, and snow-covered block variants.
- Purpose of this fork: smooth accumulation/melt at unlimited height + Serene Seasons-driven melt speed.
- Target: players/modpack authors on Minecraft 26.1.x Fabric; upstream at github.com/Snownee/SnowRealMagic.
- Language: Java 25, package root `snownee.snow`.

## STACK

```
runtime      Java 25 (source/target 25); JDK 25 required — machine only has JRE 8/11
game         Minecraft 26.1.2 (supported 26.1.X)
loader       Fabric Loader 0.18.6 + Fabric API 0.147.0+26.1.2
build        Gradle + Fabric Loom 1.16-SNAPSHOT; mod-publish-plugin 2.x
lib          Kiwi 26.0.4 (config, registration, annotation processor) — hard dependency
config UI    Cloth Config 26.1.154 + ModMenu 18.0.0-beta.1 (optional)
compat       Serene Seasons (local jar in libs/), Jade, DiagonalBlocks/Fences/Walls, PuzzlesLib
publish      mod_version 26.0.4-meltspeed1 → CurseForge 560441 / Modrinth iJNje1E8
```

## ARCHITECTURE

```
ServerLevel.tickChunk ──mixin(ServerLevelMixin)──> WorldTickHandler.tick
                                                     ├─ raining && cold → doSnow → Hooks.convert / doBlizzard
                                                     └─ else            → doMelt → Hooks.randomTick(throttle=1)

SnowLayerBlock.randomTick ──mixin(SnowLayerBlockMixin)──> Hooks.randomTick(throttle=0.125)
       ├─ melt?       CommonProxy.rollMeltByTemperature ─> SereneSeasonsCompat.meltSpeed
       ├─ accumulate? level.isRaining + coldEnoughToSnow + light checks
       └─ Hooks.accumulate ─┬─ !smoothAccumulation      → accumulateSingle
                            ├─ unlimited (max > 8)      → smoothColumn  (absolute 1/8 surface height)
                            └─ smooth, capped           → legacy neighbor scan
```

| Layer | Directory | Responsibility |
|-------|-----------|----------------|
| Entry points | `snownee/snow/` (`CommonProxy` via `util/`) | Fabric `main`/`client` initializers, Kiwi module bootstrap |
| Game logic | `snownee/snow/Hooks.java` | Accumulation, melting, layer placement, block conversion |
| Tick driver | `snownee/snow/WorldTickHandler.java` | Per-chunk snow/melt/blizzard pass |
| Config | `snownee/snow/SnowCommonConfig.java`, `client/SnowClientConfig.java` | Kiwi-annotated static config fields |
| Registration | `snownee/snow/CoreModule.java` | Blocks, tags, game rules, block entities |
| Blocks | `snownee/snow/block/` | Snow variants (layer, slab, stairs, fence, wall) + `SnowVariant` interface |
| Conversion | `snownee/snow/convert/` | Maps a covered block to its snow-holding counterpart |
| Vanilla hooks | `snownee/snow/mixin/` | Mixins/accessors that route vanilla calls into `Hooks` |
| Compat | `snownee/snow/compat/` | Serene Seasons, Jade, DiagonalBlocks/Fences/Walls |
| Client | `snownee/snow/client/` | Render API, models, client config |
| Datagen | `snownee/snow/datagen/` | Generates `src/generated/resources` (tags, loot) |

## CURRENT STATE (v26.0.4-meltspeed1 — 06/08/2026)

- Branch `26.1-fabric`; working tree dirty with the in-progress smooth accumulation/melt work (8 files).
- Snow accumulates smoothly by absolute surface height (1/8 layers) past block boundaries when `snowAccumulationMaxLayers > 8`.
- Melt-by-temperature is a 0-1 rate from Serene Seasons (`SeasonHooks.getMeltSpeed`) rolled per tick, not a boolean.
- Accumulation and light-driven melt stay throttled at `CommonProxy.RANDOM_TICK_THROTTLE` (0.125); temperature melt bypasses it.
- Ice melting in `WorldTickHandler.doMelt` follows the same seasonal rate as snow.
- Accumulation now requires `level.isRaining()`, not merely a cold season.

**Technical debt**

- `libs/SereneSeasons-*.jar` is a locally built jar — `SeasonHooks.getMeltSpeed` is absent from published Serene Seasons; rebuild and refresh `libs/` on API change.
- No automated tests and no CI; validation is in-game only (see acceptance test in `SRM_smooth_unlimited_spec.md`).
- `WorldTickHandler.doSnow` carries an upstream `//FIXME I should make snow melts somehow`.
- Loom 26.1 has no `remapJar`; named mappings in the final jar are expected, not a broken build.
- `Hooks.smoothColumn` is unverified in-game; the spec's invariant "only the topmost block is partial" needs a play test.

## CRITICAL BUSINESS RULES

- Column invariant: only the topmost block of a snow column may be partial (1-7 layers); every block below is full (8). `Hooks.snowSurface` relies on this to stop its upward walk.
- Pacing: at most one layer is added or removed per accumulation tick — batching restores the stepped surface the smooth path exists to avoid.
- Unlimited mode = `snowAccumulationMaxLayers > 8`; the value caps layers *per block* (1-8), never total column height.
- Never `setBlock` a raw vanilla snow state: route through `Hooks.placeLayersOn` / `getSnowBlockFor` / `convert` so covered-block and block-entity data survive.
- The `smoothAccumulation == false` branch is legacy chunky behavior and must stay untouched.
- Placement validity (`CANNOT_ACCUMULATE_ON`, `canSnowSurvive`, `snowSpawnMaxLightLevel`, slab/stairs handling) constrains only where snow is *added*, never where it melts.
