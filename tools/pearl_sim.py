#!/usr/bin/env python3
"""
Pearl + wind-charge intercept simulator for AsdUnionsAssist's Enderpearl TP Drop.

Mirrors the exact 1.21.11 physics used by the mod:

  Ender pearl  (ThrownEntity):  v *= 0.99 ; v.y -= 0.03 ; pos += v ; speed 1.5
  Wind charge  (ExplosiveProjectileEntity, accelerationPower = 0):
                                 v *= 0.95 ; pos += v ; speed 1.5, NO gravity

It runs the same scoring loop as Mace.onPearlThrown() and reports where the
chosen wind-charge shot actually meets the pearl versus the locked target.

Run:  python3 tools/pearl_sim.py
"""

import math

PEARL_DRAG = 0.99
PEARL_GRAVITY = 0.03
PEARL_SPEED = 1.5
WIND_DRAG = 1.0
WIND_SPEED = 1.5
WIND_MAX_RANGE = float("inf")  # constant speed, no drag


def pearl_path(origin, velocity, ticks=140):
    """Return (position, velocity) per tick, starting from the spawn state."""
    pos = tuple(origin)
    vel = tuple(velocity)
    out = []
    for _ in range(ticks):
        vel = (vel[0] * PEARL_DRAG,
               vel[1] * PEARL_DRAG - PEARL_GRAVITY,
               vel[2] * PEARL_DRAG)
        pos = (pos[0] + vel[0], pos[1] + vel[1], pos[2] + vel[2])
        out.append((pos, vel))
    return out


def pearl_launch(yaw_deg, pitch_deg):
    """Minecraft's throw direction, speed 1.5."""
    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    return (-math.sin(yaw) * math.cos(pitch) * PEARL_SPEED,
            -math.sin(pitch) * PEARL_SPEED,
            math.cos(yaw) * math.cos(pitch) * PEARL_SPEED)


def solve_pearl_launch(origin, aim):
    """Closed-form pearl solve (used only to generate a test throw)."""
    dx, dz = aim[0] - origin[0], aim[2] - origin[2]
    horizontal = math.hypot(dx, dz)
    rise = aim[1] - origin[1]
    best = (float('inf'), 0, 0)
    for ticks in range(1, 140):
        f = 99 * (1 - 0.99 ** ticks)
        vh = horizontal / f
        vy = (rise + 3 * ticks) / f - 3
        error = abs(vh * vh + vy * vy - PEARL_SPEED ** 2)
        if error < best[0]:
            best = (error, ticks, vh, vy)
    _, ticks, vh, vy = best
    yaw = math.degrees(math.atan2(-dx, dz))
    pitch = -math.degrees(math.asin(max(-1, min(1, vy / PEARL_SPEED))))
    return yaw, pitch, ticks


def current_solver(origin, pearl_states, aim, delay):
    """Exact port of the scoring loop currently in Mace.onPearlThrown()."""
    best_score, best_t, intercept = float('inf'), None, None
    for t, (pos, vel) in enumerate(pearl_states, start=1):
        m = t - delay
        if m <= 0:
            continue
        horizontal_to_aim = math.hypot(pos[0] - aim[0], pos[2] - aim[2])
        need = math.dist(pos, origin)
        travel = WIND_SPEED * m
        height_error = ((aim[1] - pos[1]) * 6.0 if pos[1] < aim[1]
                        else (pos[1] - aim[1]) * 1.2)
        score = abs(need - travel) * 10.0 + horizontal_to_aim * 0.2 + height_error * 0.2 + t * 0.05
        if score < best_score:
            best_score, best_t, intercept = score, t, pos
    return best_t, intercept, best_score


def wind_shot(origin, intercept, m):
    """Where a wind charge aimed at `intercept` actually is after m ticks."""
    d = math.dist(origin, intercept)
    if d < 1e-6:
        return origin
    direction = tuple((intercept[i] - origin[i]) / d for i in range(3))
    travel = WIND_SPEED * m
    return tuple(origin[i] + direction[i] * travel for i in range(3)), travel


def run_case(distance, target_y=0.0, height=4.0, delay=2):
    origin = (0.0, 1.62, 0.0)
    aim = (distance, target_y + height, 0.0)

    yaw, pitch, pearl_ticks = solve_pearl_launch(origin, aim)
    velocity = pearl_launch(yaw, pitch)
    states = pearl_path(origin, velocity)

    chosen_t, intercept, score = current_solver(origin, states, aim, delay)
    if intercept is None:
        return None

    m = chosen_t - delay
    wind_pos, travel = wind_shot(origin, intercept, m)
    miss = math.dist(wind_pos, intercept)
    horizontal_goal_error = math.hypot(intercept[0] - aim[0], intercept[2] - aim[2])
    height_goal_error = intercept[1] - aim[1]

    return {
        'distance': distance,
        'pearlticks': pearl_ticks,
        'chosen_t': chosen_t,
        'intercept': intercept,
        'need': math.dist(origin, intercept),
        'windtravel': travel,
        'miss': miss,
        'horizontal_goal_error': horizontal_goal_error,
        'height_goal_error': height_goal_error,
        'reachable': math.dist(origin, intercept) <= WIND_MAX_RANGE,
        'score': score,
    }



def observed_solver(origin, states, aim, delay, observe=5, ground_y=None):
    """Fit drag/gravity from the first `observe` ticks, then solve the intercept.

    This mirrors Mace.finishPearlObservation() and is robust when the real
    projectile physics differ from the constants in this file.
    """
    samples = states[:observe]
    drag_sum = 0.0
    pairs = 0
    for i in range(1, len(samples)):
        before = samples[i - 1][1]
        after = samples[i][1]
        h = math.hypot(before[0], before[2])
        if h > 1e-6:
            drag_sum += math.hypot(after[0], after[2]) / h
            pairs += 1
    drag = drag_sum / pairs if pairs else PEARL_DRAG
    drag = max(0.9, min(1.0, drag))
    gravity = sum(samples[i - 1][1][1] * drag - samples[i][1][1]
                  for i in range(1, len(samples))) / max(1, len(samples) - 1)
    gravity = max(0.0, min(0.2, gravity))

    pos = list(samples[-1][0])
    vel = list(samples[-1][1])
    best = (float('inf'), None, None)
    for t in range(1, 101):
        vel = [vel[0] * drag, vel[1] * drag - gravity, vel[2] * drag]
        pos = [pos[i] + vel[i] for i in range(3)]
        if ground_y is not None and pos[1] < ground_y:
            break
        if pos[1] < aim[1] - 2:
            break
        m = t - delay
        if m <= 0:
            continue
        need = math.dist(origin, pos)
        travel = WIND_SPEED * m
        horiz = math.hypot(pos[0] - aim[0], pos[2] - aim[2])
        height = (aim[1] - pos[1]) * 6.0 if pos[1] < aim[1] else (pos[1] - aim[1]) * 1.2
        score = abs(need - travel) * 10.0 + horiz * 0.2 + height * 0.2 + t * 0.05
        if score < best[0]:
            best = (score, pos, (drag, gravity))
    return best


def main():
    print(f"Wind charge max straight-line range: {WIND_MAX_RANGE:.1f} blocks\n")
    print(f"{'dist':>5} {'pearlT':>7} {'intT':>5} {'intX':>7} {'intY':>7} "
          f"{'need':>7} {'travel':>7} {'miss':>6} {'horizErr':>9} {'heightErr':>10} {'ok':>4}")
    print("Observed/fitted solver (what the mod now does):")
    for distance in (5, 10, 15, 20, 25, 30, 40, 50, 60):
        origin = (0.0, 1.62, 0.0)
        aim = (distance, 4.0, 0.0)
        yaw, pitch, _ = solve_pearl_launch(origin, aim)
        states = pearl_path(origin, pearl_launch(yaw, pitch))
        _, point, params = observed_solver(origin, states, aim, delay=1, ground_y=0.0)
        if point:
            need = math.dist(origin, point)
            travel = WIND_SPEED * (1)
            print(f"  dist {distance:>2}: fitted drag={params[0]:.4f} gravity={params[1]:.4f} "
                  f"intercept=({point[0]:.1f}, {point[1]:.1f}, {point[2]:.1f})")
            _ = need, travel

    print("\nConstant-constant solver (reference):")
    for distance in (5, 10, 15, 20, 25, 28, 30, 35, 40, 50, 60):
        r = run_case(distance)
        if r is None:
            print(f"{distance:>5}  no intercept")
            continue
        print(f"{distance:>5.0f} {r['pearlticks']:>7} {r['chosen_t']:>5} "
              f"{r['intercept'][0]:>7.1f} {r['intercept'][1]:>7.1f} "
              f"{r['need']:>7.1f} {r['windtravel']:>7.1f} {r['miss']:>6.2f} "
              f"{r['horizontal_goal_error']:>9.1f} {r['height_goal_error']:>10.1f} "
              f"{'YES' if r['reachable'] and r['miss'] < 1.5 else 'NO':>4}")


if __name__ == '__main__':
    main()
