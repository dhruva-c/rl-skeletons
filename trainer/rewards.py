"""Reward from the mod's raw event counts (spec §11). Weights are config, not code."""
from __future__ import annotations

from dataclasses import asdict, dataclass


@dataclass
class RewardWeights:
    damage_dealt: float = 0.1    # per HP
    damage_taken: float = -0.05  # per HP
    kill: float = 5.0
    death: float = -1.0
    arrow_missed: float = -0.02  # per arrow
    step: float = -0.001         # every decision step

    def terms(self, events: dict) -> dict[str, float]:
        """Each reward term separately (logged individually); the reward is their sum."""
        return {
            "damage_dealt": self.damage_dealt * events.get("damage_dealt", 0.0),
            "damage_taken": self.damage_taken * events.get("damage_taken", 0.0),
            "kill": self.kill * events.get("kill", 0),
            "death": self.death * events.get("death", 0),
            "arrow_missed": self.arrow_missed * events.get("arrows_missed", 0),
            "step": self.step,
        }

    def to_dict(self) -> dict:
        return asdict(self)
