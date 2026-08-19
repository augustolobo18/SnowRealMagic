# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Snow! Real Magic! — a Fabric mod for Minecraft 26.1.x that replaces vanilla snow-layer behavior with
layered accumulation/melting and snow-covered block variants. This checkout works out of
[augustolobo18/SnowRealMagic](https://github.com/augustolobo18/SnowRealMagic), a fork of
[Snownee/SnowRealMagic](https://github.com/Snownee/SnowRealMagic), carrying work on smooth
accumulation at unlimited height and Serene Seasons-driven melt speed.

`SRM_smooth_unlimited_spec.md` is the task spec for that work: it holds the behavioral invariants and
the in-game acceptance test. Read it before touching accumulation logic.

### Branch layout

`origin` is the fork; `upstream` is Snownee's repository.

| Branch | Contents |
|--------|----------|
| `personal/26.1-fabric` | **The working branch.** All fork work; this is where day-to-day changes land. |
| `26.1-fabric` | Untouched mirror of `upstream/26.1-fabric`. The base every PR branch is built from. |
| `pr/*` | One branch per contribution to upstream, each branched off `26.1-fabric`. |

A PR branch carries **only** the work its own proposal covers, and must build and play correctly on
its own — fork-only changes never ride along. `pr/snow-diffusion` currently holds the full fork
history rather than an isolated slope-diffusion change; it is owed a rebuild from `26.1-fabric`.

## Documentation language

**ALL documentation MUST be written in English (en-US).** This is non-negotiable and applies even when
the user is speaking another language in the session — reply to them in their language, but write the
artifact in English.

This covers: `CLAUDE.md`, everything under `context/` and `plans/`, walkthroughs, analyses, `README.md`,
Javadoc, code comments, commit messages, and PR descriptions.

## Build

**The machine has no JDK** — only JREs 8 and 11, and `JAVA_HOME` points at the JRE 8. Gradle 9.4.1
will not even start on those. Every Gradle invocation needs a JDK 25:

```powershell
# once per session: fetch a portable Temurin JDK 25 into the scratchpad
# https://api.adoptium.net/v3/binary/latest/25/ga/windows/x64/jdk/hotspot/normal/eclipse?project=jdk
$env:JAVA_HOME = "<scratchpad>\jdk-25"; $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"; .\gradlew.bat build
```

Check `java -version` first; if it is not 25+, set `JAVA_HOME` in the same command as the build.
Do not install a JDK system-wide.

| Task | Command |
|------|---------|
| Build the mod jar | `.\gradlew.bat build` → `build/libs/` |
| Regenerate assets/data | `.\gradlew.bat runDatagen` → `src/generated/resources` |
| Launch dev client/server | `.\gradlew.bat runClient` / `runServer` |

There are **no tests and no CI**. Verification is in-game only — build the jar, drop it into a 26.1
Fabric instance with Fabric API + Kiwi, and make sure no second SnowRealMagic jar is present.

### Two build facts that look like breakage but are not

- Loom 1.16 / MC 26.1 registers **no `remapJar` task**. The jar in `build/libs/` references *named*
  mappings with zero intermediary names, and it loads fine — other 26.1 mods ship the same way.
  There is no `build/devlibs/`.
- `libs/SereneSeasons-*.jar` may be any Serene Seasons build. `SereneSeasonsCompat` resolves
  `SeasonHooks.getMeltSpeed` **reflectively**, so the tree compiles against the published jar too; the
  locally built one from `../SereneSeasons` is only needed to exercise the seasonal melt rate at runtime.
  Keep exactly one such jar there so the `fileTree` glob stays unambiguous.

Version pins (Minecraft, loader, Fabric API, Kiwi, mod version) all live in `gradle.properties`;
`build.gradle` reads them. Fix dependency resolution failures there rather than downgrading source.

## Architecture

Everything lives under `snownee.snow`. Two entry paths drive snow behavior, and both funnel into
`Hooks`:

```
ServerLevel.tickChunk ──ServerLevelMixin──> WorldTickHandler.tick
                                             ├─ raining && cold → doSnow → Hooks.convert / doBlizzard
                                             └─ else            → doMelt → Hooks.randomTick(throttle=1)

SnowLayerBlock.randomTick ──SnowLayerBlockMixin──> Hooks.randomTick(throttle=0.125)
       └─ Hooks.accumulate ─┬─ !smoothAccumulation → accumulateSingle
                            ├─ unlimited (max > 8) → smoothColumn
                            └─ smooth, capped      → legacy neighbor scan
```

**`Hooks.java` is the center of gravity.** Accumulation, melting, layer placement, block conversion,
placement validity, and falling-snow handling are all static methods there. Mixins exist mostly to
redirect vanilla calls into it; they hold almost no logic of their own.

**The covered-block system** is what makes this mod more than layered snow. A block that can hold snow
(`CONTAINABLES` tag, `Hooks.canContainState`) is *replaced* by a snow variant that stores the original
state in a `SnowBlockEntity`. `convert/BlockConverters` maps vanilla blocks to their variants; every
snow-holding block implements `block/SnowVariant`, whose `srm$` methods (`srm$layers`, `srm$maxLayers`,
`srm$getRaw`, `srm$getSnowState`) are the only correct way to ask about a snow block.

Consequence: **never `setBlock` a raw `Blocks.SNOW` state.** Route through `Hooks.placeLayersOn`,
`Hooks.getSnowBlockFor`, or `Hooks.convert`, or the contained state and block-entity data are lost.

**Registration goes through Kiwi**, not plain Fabric. `CoreModule` is a `@KiwiModule` declaring blocks
via `KiwiGO`, tags, and game rules; `SnowCommonConfig` / `SnowClientConfig` are `@KiwiConfig` classes of
static fields with `@Path`/`@Range` annotations. `snowrealmagic.kiwi.yaml` is generated by Kiwi's
annotation processor — do not hand-edit it. Compat modules declare their mod dependency there, which is
how `DiagonalFencesCompat` and friends stay dormant when the mod is absent.

## Accumulation invariants

These are load-bearing; violating them produces the jagged surfaces the smooth path exists to prevent.

- Only the **topmost** block of a column may be partial (1-7 layers); every block below is full (8).
  `Hooks.snowSurface` stops its upward walk on that assumption.
- **One layer per accumulation tick**, added or removed. Never batch-fill.
- Unlimited mode is `snowAccumulationMaxLayers > 8` (`Hooks.isUnlimitedAccumulation`, gated behind
  `Hooks.usesSlopeDiffusion`). The value caps layers *per block*, never total column height.
- In unlimited mode, `Hooks.smoothColumn` samples the **8 immediate neighbours** (4 cardinal, 4
  diagonal) and compares them to the center by gradient, not absolute altitude. The repose slope
  (`Hooks.reposeSlope()`, derived from `snowReposeAngle`) is a **floor for avalanching**, not a
  ceiling on how far a column may talk to a neighbor: a drop steeper than it always avalanches, which
  is what turns a terrain step into a talus ramp instead of a frozen mesa wall.
- Below that floor a layer relaxes onto the **lowest** neighbour, at a flat chance
  (`Hooks.relaxChance()`, from `snowSmoothingStrength`) that must NOT be made to scale with the size
  of the drop or with snow depth. Both were tried and both produce a visibly rough surface: every
  failed relax leaves a column prouder than its neighbours, and those failures compound. Large-scale
  relief is protected by the locality of the transfer, not by weakening the relaxation.
- `CommonProxy.RANDOM_TICK_THROTTLE` (0.125) gates accumulation and light-driven melt only.
  A season that reports a rate (`SereneSeasonsCompat.meltSpeed`) **replaces** that throttle, so it can
  ask for a higher one. With no such season, the melt rate **is the caller's `throttle` argument** —
  never a constant. The throttle was historically applied once at the entry of `Hooks.randomTick`, so
  any constant is wrong in one direction or the other: `0.125` slows the unthrottled callers
  (`WorldTickHandler.doMelt`, slab, stairs) 8×, and `1` speeds the random-tick path up 8×.
- Placement validity (`CANNOT_ACCUMULATE_ON`, `canSnowSurvive`, `snowSpawnMaxLightLevel`) constrains
  where snow is **added**, never where it melts.
- The `smoothAccumulation == false` branch is legacy chunky behavior — leave it alone.

## Conventions

- Java sources use **tabs**, 140-column limit, import order `$static, java.**, org.**, com.**, *`
  (see `.editorconfig`; it is exhaustive and IntelliJ-oriented).
- Files end **without** a trailing newline, CRLF line endings.
- Mod-owned interface methods on vanilla-facing types are prefixed `srm$` to avoid collisions.
- **Never call compat-mod API that the *published* build of that mod lacks.** `Platform.isModLoaded`
  proves presence, not version, so a direct call links and dies with `NoSuchMethodError` mid-tick.
  Resolve such API with a `MethodHandle` looked up once (see `SereneSeasonsCompat.GET_MELT_SPEED`) and
  keep a fallback that uses only published API.
- New mixins must be registered in `src/main/resources/snowrealmagic.mixins.json`; widened access goes
  in `snowrealmagic.classtweaker`.

## Project context docs

`context/` holds agent-facing docs governed by `context/CONTEXT_SPEC.md` — `metaspec.md` (stack,
architecture, current state), `index.md` (file map), `timeline.md` (history). Keep them current when the
project state changes; they are the fast path into this repo.
