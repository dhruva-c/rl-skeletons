"""Constants shared with the mod (mod/.../Protocol.java and ObservationBuilder.java).

Bump PROTOCOL_VERSION on both sides whenever the message format, observation layout or action
space changes; the handshake refuses mismatches.
"""

PROTOCOL_VERSION = 2
OBS_DIM = 44
ACTION_DIMS = [5, 2, 6]

MOVEMENTS = ["approach", "retreat", "strafe_left", "strafe_right", "hold"]
LEAD_SECONDS = [0.0, 0.25, 0.5, 0.75, 1.0, 1.5]

# Observation layout (spec §6), index -> name. Every feature is already scaled and clipped to [-1, 1].
OBS_NAMES = (
    ["target_fwd", "target_up", "target_left", "distance",
     "target_vel_fwd", "target_vel_up", "target_vel_left",
     "target_on_ground", "target_sprinting", "target_blocking",
     "target_held_sword", "target_held_bow", "target_held_other",
     "skeleton_health", "target_health", "line_of_sight", "ticks_since_seen",
     "draw_progress", "fire_cooldown"]
    + [f"ray_{i}" for i in range(16)]
    + ["height_diff"]
    + [f"prev_move_{m}" for m in MOVEMENTS]
    + ["prev_fire", "prev_lead_bin", "has_target"]
)
assert len(OBS_NAMES) == OBS_DIM
