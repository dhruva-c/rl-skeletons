"""Gymnasium env for one training server (spec §11)."""
from __future__ import annotations

from typing import Any

import gymnasium as gym
import numpy as np

from bridge import BridgeClient, BridgeError
from protocol import ACTION_DIMS, OBS_DIM
from rewards import RewardWeights


class SkeletonArenaEnv(gym.Env):
    """One skeleton vs. one opponent in the arena of the server whose bridge listens on `port`.

    Episode seeds are base_seed + episode index, where reset(seed=...) sets base_seed and restarts the
    index; plain reset() continues the sequence. The same seed always gives the same spawn layout,
    armor and entity RNG.
    """

    metadata = {"render_modes": []}

    def __init__(self, port: int, curriculum_level: int = 1, base_seed: int = 0,
                 reward_weights: RewardWeights | None = None, host: str = "127.0.0.1",
                 io_timeout: float = 60.0, difficulty: str | None = None, cover_prob: float | None = None):
        super().__init__()
        self.observation_space = gym.spaces.Box(-1.0, 1.0, (OBS_DIM,), dtype=np.float32)
        self.action_space = gym.spaces.MultiDiscrete(ACTION_DIMS)
        self.port = port
        self.host = host
        self.io_timeout = io_timeout
        self.curriculum_level = curriculum_level
        self.difficulty = difficulty  # "normal"/"hard" sent with every reset; None keeps the server's
        self.cover_prob = cover_prob  # chance of a cover arena per episode (M8); None keeps the server's
        self.weights = reward_weights or RewardWeights()
        self._base_seed = base_seed
        self._episode_index = 0
        self._client: BridgeClient | None = None
        self._seq: int | None = None
        self._done = True

    def _bridge(self) -> BridgeClient:
        if self._client is None:
            self._client = BridgeClient(self.port, self.host, io_timeout=self.io_timeout)
        return self._client

    def reset(self, *, seed: int | None = None, options: dict[str, Any] | None = None):
        super().reset(seed=seed)
        if seed is not None:
            self._base_seed = seed
            self._episode_index = 0
        if options and "curriculum_level" in options:
            self.curriculum_level = int(options["curriculum_level"])
        difficulty = options.get("difficulty", self.difficulty) if options else self.difficulty
        cover_prob = options.get("cover_prob", self.cover_prob) if options else self.cover_prob
        episode_seed = self._base_seed + self._episode_index
        self._episode_index += 1
        client = self._bridge()
        reset_msg = {"type": "reset", "seed": episode_seed, "curriculum_level": self.curriculum_level}
        if difficulty is not None:
            reset_msg["difficulty"] = difficulty
        if cover_prob is not None:
            reset_msg["cover_prob"] = float(cover_prob)
        client.send(reset_msg)
        msg = client.recv()
        if msg.get("type") != "obs":
            raise BridgeError(f"expected obs after reset, got {msg.get('type')}")
        self._seq = msg["seq"]
        self._done = False
        obs = np.asarray(msg["obs"], dtype=np.float32)
        info = {"episode": msg["episode"], "seed": msg["seed"], "curriculum_level": self.curriculum_level, **msg.get("info", {})}
        return obs, info

    def step(self, action):
        if self._done:
            raise RuntimeError("step() called after the episode ended; call reset()")
        action = [int(a) for a in np.asarray(action).reshape(-1)]
        client = self._bridge()
        client.send({"type": "act", "seq": self._seq, "action": action})
        msg = client.recv()
        if msg.get("type") != "step":
            raise BridgeError(f"expected step, got {msg.get('type')}")
        self._seq = msg["seq"]
        events = msg["events"]
        terms = self.weights.terms(events)
        reward = float(sum(terms.values()))
        terminated, truncated = bool(msg["terminated"]), bool(msg["truncated"])
        self._done = terminated or truncated
        # No episode counter here: identical seed + actions must give identical step output (env checker).
        info = {"events": events, "reward_terms": terms, **msg.get("info", {})}
        return np.asarray(msg["obs"], dtype=np.float32), reward, terminated, truncated, info

    def set_curriculum_level(self, level: int) -> None:
        """Takes effect at the next reset (used by the training curriculum)."""
        self.curriculum_level = int(level)

    def close(self):
        if self._client is not None:
            self._client.close()
            self._client = None
