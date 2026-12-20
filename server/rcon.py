"""Minimal Source RCON client (stdlib only), used by the server tooling."""
import socket
import struct
import time

_AUTH, _CMD = 3, 2


class Rcon:
    def __init__(self, host: str, port: int, password: str, timeout: float = 30.0):
        self.sock = socket.create_connection((host, port), timeout=timeout)
        self._id = 0
        if self._send(_AUTH, password)[0] == -1:
            raise PermissionError("RCON authentication failed")

    def _send(self, kind: int, body: str) -> tuple[int, str]:
        self._id += 1
        data = struct.pack("<ii", self._id, kind) + body.encode() + b"\x00\x00"
        self.sock.sendall(struct.pack("<i", len(data)) + data)
        length = struct.unpack("<i", self._recv(4))[0]
        payload = self._recv(length)
        req_id = struct.unpack("<i", payload[:4])[0]
        return req_id, payload[8:-2].decode(errors="replace")

    def _recv(self, n: int) -> bytes:
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("RCON connection closed")
            buf += chunk
        return buf

    def cmd(self, command: str) -> str:
        return self._send(_CMD, command)[1]

    def close(self) -> None:
        self.sock.close()


def connect_when_ready(port: int, password: str, host: str = "127.0.0.1", wait_s: float = 180.0) -> Rcon:
    deadline = time.monotonic() + wait_s
    while True:
        try:
            return Rcon(host, port, password)
        except (ConnectionRefusedError, ConnectionResetError, socket.timeout, OSError):
            if time.monotonic() > deadline:
                raise TimeoutError(f"RCON on port {port} not ready after {wait_s:.0f}s")
            time.sleep(1.0)


if __name__ == "__main__":
    import argparse

    p = argparse.ArgumentParser(description="Send one RCON command.")
    p.add_argument("--port", type=int, required=True)
    p.add_argument("--password", required=True)
    p.add_argument("command", nargs="+")
    a = p.parse_args()
    r = Rcon("127.0.0.1", a.port, a.password)
    print(r.cmd(" ".join(a.command)))
    r.close()
