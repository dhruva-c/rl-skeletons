"""TCP client for the mod's EnvBridge: newline-delimited JSON, lockstep (spec §10)."""
from __future__ import annotations

import json
import socket
import time

from protocol import ACTION_DIMS, OBS_DIM, PROTOCOL_VERSION


class BridgeError(RuntimeError):
    pass


class BridgeClient:
    def __init__(self, port: int, host: str = "127.0.0.1", connect_timeout: float = 180.0, io_timeout: float = 60.0):
        self.port = port
        deadline = time.monotonic() + connect_timeout
        while True:
            try:
                self.sock = socket.create_connection((host, port), timeout=5.0)
                break
            except OSError:
                if time.monotonic() > deadline:
                    raise BridgeError(f"could not connect to the mod bridge on {host}:{port}")
                time.sleep(1.0)
        self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.sock.settimeout(io_timeout)
        self._file = self.sock.makefile("rb")
        self.send({"type": "hello", "protocol_version": PROTOCOL_VERSION, "obs_dim": OBS_DIM, "action_dims": ACTION_DIMS})
        reply = self.recv()
        if reply.get("type") != "hello" or not reply.get("ok"):
            raise BridgeError(f"handshake refused by mod on port {port}: {reply.get('error', reply)}")

    def send(self, message: dict) -> None:
        self.sock.sendall((json.dumps(message, separators=(",", ":")) + "\n").encode())

    def recv(self) -> dict:
        try:
            line = self._file.readline()
        except socket.timeout as e:
            raise BridgeError(f"no message from the mod on port {self.port} (timed out)") from e
        if not line:
            raise BridgeError(f"mod on port {self.port} closed the connection")
        return json.loads(line)

    def close(self) -> None:
        try:
            self._file.close()
            self.sock.close()
        except OSError:
            pass
