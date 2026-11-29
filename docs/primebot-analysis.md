# PrimeBot mace mechanics — analysis and port status

Source: private repo `MinexInd/primebot-template-1.21.11` (server-side Fabric bot, vanilla-legitimate inputs, no mixins, no velocity/teleport/travel manipulation).

## What PrimeBot does

### Mace state machine

Phases in `MacePhase.java`: `IDLE, EQUIPPING, LAUNCHING, CLIMBING, APEX_UNEQUIP, APEX_REEQUIP, DIVING, UNEQUIPPING, SMASHING, RECOVERY, RECHAINING`.

`MaceController.tick()` regenerates the target every engaged tick, then applies aim → movement → actions → trace → transition. The click is issued only in `SMASHING`, and only when:

- not on ground
- not gliding
- `fallDistance >= 1.5`
- `targetReach <= 3.0` (eye to nearest hitbox point, not centre)
- target regeneration window is open (`timeUntilRegen <= 10`)
- no duplicate strike already committed for this phase

Success is detected by the vanilla fall-distance reset from `MaceItem.postDamageEntity`; a miss is a timeout into `RECOVERY`/`RECHAINING`.

### Elytra dive

- Grounded at 6–40 blocks with elytra + rockets enters `EQUIPPING`.
- Jump, start glide, rockets every 8 ticks.
- At apex, unequip chest, re-equip, re-deploy glide, dive.
- Release uses a 2-tick lead: `projectedHeight = heightAboveTarget + velocityY * 2`. Release when projected height approaches the unequip threshold (~3 blocks) and horizontal distance is within melee reach.
- Chest unequip + mace selection happen on the same tick; attack is on a later tick, after freefall starts.

### Rotation / humanization

- Melee: `HUMAN_DEFAULT = 18 yaw / 14 pitch deg/tick`, jitter applied after the step, `facingDot >= 0.7` before swing.
- Mace path snaps to aim, with uniform ±aim-error degrees except during `LAUNCHING`/`EQUIPPING`.
- Aim point: target feet with velocity lead capped at 20 ticks and 1.2 blocks/tick.
- Reaction delay on new target, never ready on acquisition tick; 4-tick grace across LOS blinks; seeded RNG; click cadence jitter capped at 0.5.
- Explicit design note: an instant 180° turn reads as a cheat from the receiving side, so the slow turn is intentional.

## Ported into `Mace.java`

- Central `strikeCommitValid()` gate shared by click, strike, spam, pre-fire and double-pop callbacks (airborne, not gliding, fall height, friend/web, 3-block reach).
- General-direction aim now stores normalized hitbox offsets, rebuilds from the live bounding box, and applies a distance-based velocity lead capped at 20 ticks.
- Elytra `Dropping` now uses a projected-height release window with a 2-tick lookahead and requires descending velocity; old height condition remains only as a late fallback.
- Existing slow rotation defaults and strike-token cancellation are preserved.

## Not yet ported

- Explicit fall-reset-based success detection in `WaitingOutcome`.
- Reaction delay / LOS grace / cadence jitter / difficulty tiers as user-facing settings.
- Full 12-phase elytra ladder (apex unequip/re-equip/re-deploy as distinct phases).
- Damage-window check (`timeUntilRegen <= 10`) in the strike gate.

No anti-cheat client can guarantee "zero flags" on every server. The port improves consistency with vanilla mechanics and PrimeBot's timing model; final verification still needs an in-game run on the target server.
