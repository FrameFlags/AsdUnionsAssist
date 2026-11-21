# AsdUnion's Assist

A [Meteor Client](https://meteorclient.com) addon for **Minecraft 1.21.11**.

## Modules

### Mace

When enabled, attacking a player with left click performs an **attribute swap**: the mod briefly switches to the best mace in your hotbar so the mace's enchantments apply to that hit, then switches back.

- **Grounded hit** → uses the **highest-level Breach** mace (armor penetration).
- **Smash eligible** (airborne, fall distance > 1.5, not gliding, no Slow Falling) → uses the **highest-level Density** mace (fall-damage scaling). Density always wins over Breach on these hits, even if the Breach mace has a higher level.
- With no enchanted mace, it falls back to any mace in the hotbar. With no mace at all, it does nothing.

Settings (all configurable in the module's ClickGUI screen):
- `entities` — Meteor's entity picker. Defaults to **all animals, all hostile mobs, and players**; you can deselect any type or use the picker's group shortcuts (`animal`, `monster`, `wateranimal`, `ambient`, `misc`).
- `slam-threshold` — fall distance required for a smash (default 1.5).
- `swap-back-delay` — ticks before restoring your old item (default 2).
- `breach-on-ground` / `density-on-slam` — prefer the matching enchantment.
- `post-landing-slam` (on by default) — for latency servers: after a real fall, keep using the slam mace for a short window *after you land*, because the server may still see you airborne when it processes your hit.
- `post-landing-ticks` (default 5) — size of that window in ticks. Raise it if your ping is high and the slam still doesn't register; set it to 0 to disable the grace without hiding the option.

**Targeting group** (modeled on the KillAura targeter and polar rotation code from your 1.8.9 client):

- `auto-target` (on) — when a left click misses a crosshair entity, cast a ray from your eyes along your look direction, test it against expanded entity hitboxes, then rotate and attack the best candidate.
- `target-range` (4.2), `target-angle` (70°) — range and max deviation from your crosshair.
- `hitbox-padding` (0.15), `through-walls` (off) — raycast generosity and visibility.
- `target-priority` — `Direction` (closest to crosshair, ray hits first), `Distance` (closest entity), or `Adaptive` (40% angle / 30% distance / 30% health).
- `rotation-mode` — `Silent` (server-facing rotation; your view stays put), `Client` (also turns your view), or `None`.

The attack is issued from Meteor's rotation callback — i.e. **after** the rotation packet is sent — so the server sees the target angles when it processes the hit.

### Perma Sprint

A replacement for Meteor's flickering Sprint module. It re-asserts sprint every tick while you are moving, without vanilla's strict hunger/collision checks that make the built-in module stop and start on flat ground.

- `sprint-in-water` (off) — keep sprinting while touching water.
- `sprint-while-stationary` (off) — sprint even with no movement input.

The module is intentionally named **`perma-sprint`**, not `sprint`: Meteor's registry removes any module sharing an existing name, and its mixins call `Modules.get().get(Sprint.class)` without a null check, so a literal `sprint` duplicate would crash the game. Leave Meteor's built-in Sprint **off** while this one is on.

## Versions

| Component | Version |
| --- | --- |
| Minecraft | 1.21.11 |
| Java | 21 |
| Fabric Loader | 0.19.3 |
| Loom | 1.17-SNAPSHOT (`fabric-loom-remap`) |
| Meteor Client | 1.21.11-SNAPSHOT (build 86) |

The build files follow the same proven pattern as the other 1.21.11 mods in this workspace.
Meteor is consumed with `modImplementation` from `maven.meteordev.org` and is **not** shaded
into the addon JAR. Meteor only publishes snapshots for addon development, so
`1.21.11-SNAPSHOT` is used; it currently resolves to build 86 (verified byte-identical to the
released jar). If Meteor republishes that snapshot, CI will catch any API drift.

## Building

**The mod is built only in GitHub Actions.** Every push runs `.github/workflows/build.yml`, which
installs Temurin 21 and Gradle 9.5.0, runs `gradle build`, and uploads the finished JAR as a
workflow artifact. Download it from the Actions run for that commit.

There is no build step you need to run locally.

## Installing

1. Install Fabric Loader 0.19.3+ for Minecraft 1.21.11.
2. Install Meteor Client for 1.21.11 (build 86 or matching API).
3. Put the built `asdunions-assist-1.0.0.jar` into your `mods` folder next to Meteor.
4. In game, open Meteor's module list (ClickGUI, default `Right Shift`), find the **AsdUnion's Assist** category and toggle **Mace**.

## License

MIT — see [LICENSE](LICENSE). Meteor Client itself is GPL-3.0; this addon only uses its public API.
