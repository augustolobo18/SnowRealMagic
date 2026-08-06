# Timeline — SnowRealMagic

> Evolutionary history. 6 phases | Dec/2018 – Aug/2026.

## Phase 0: Forge origins (Dec/2018 – Aug/2022) — upstream mod on Forge, ported 1.13 → 1.19; layered snow, snow-covered blocks, gravity/blizzard

## Phase 1: Fabric + multiloader (Sep/2022 – Jun/2024) — `4e26807` port to Fabric 1.19.2; Architectury-era releases 9.x–11.0.x, Kiwi adopted for config/registration

## Phase 2: 1.21 line (Jun/2024 – Jul/2025)

- Commits: `7fcad8a` -> `8d337c6`
- Releases 11.0.x through 12.1.2 tracking Minecraft 1.21 point updates.
- Repeated lighting fixes (`89eeb36`, `5b8997a`) — snow layers computed block light wrong at partial heights.
- Rendering fixes for custom `render_type` resource packs and z-fighting on snow overlays.
- `93d8417` realigned behavior with vanilla when `snowAlwaysReplaceable` is off.

## Phase 3: 26.x port (Jan/2026 – Apr/2026)

- Commits: `cb66c10` -> `fd6eaa7`
- Multi-part port ("port part 1..5") to the Minecraft 26.x snapshot line; released as 26.0.0.
- Java target raised to 25; Loom 1.16-SNAPSHOT; Loom no longer produces `remapJar`.
- Conversion fixes: plants converting to the wrong snow variant, random ticks creating grass without snow overlay.
- Deprecated APIs deleted (`f85f0b3`) rather than carried forward.

## Phase 4: Compat + unlimited layers (May/2026 – Jul/2026)

- Commits: `c3baa1e` -> `b435f07`
- Re-added Diagonal Blocks and Serene Seasons integrations dropped during the port.
- `91ed935` fixed unlimited max snow layers not working; `a39e86a` fixed snowy fence/wall connection.
- Dependencies bumped to Minecraft 26.1.2 / Fabric API 0.147.0 on branch `26.1-fabric`.

## Phase 5: Smooth accumulation & melt speed (Jul/2026 – Aug/2026, in progress)

- Uncommitted work on `26.1-fabric`, version tagged `26.0.4-meltspeed1`.
- `Hooks.smoothColumn` compares columns by absolute surface height in 1/8 layers, so smoothing survives block boundaries in unlimited mode.
- Melt-by-temperature became a rolled 0-1 rate from `SeasonHooks.getMeltSpeed`, replacing the boolean season check.
- `RANDOM_TICK_THROTTLE` (0.125) now gates only accumulation and light melt; temperature melt bypasses it so a season can ask for a higher rate.
- Accumulation requires active snowfall (`level.isRaining()`); ice melt reuses the seasonal rate.
- Requires a locally built Serene Seasons jar in `libs/` — `getMeltSpeed` is not in the published build.

## Metrics Snapshot (2026-08-06)

| Metric | Value |
|--------|-------|
| Commits | ~510 |
| Java sources | ~95 files, ~6.1k LOC |
| Branch | `26.1-fabric` |
| Mod version | 26.0.4-meltspeed1 (Minecraft 26.1.2) |
| Tests / CI | none |
| Active development | ~7.7 years (Dec/2018 – Aug/2026) |
