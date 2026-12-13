"""A small RFC 6455 WebSocket client (text frames, ping/pong, close) on the Python standard library.

Enough for Hermes's loopback gateway socket: ``ws://host:port/path`` only, no extensions, client
frames masked as the RFC requires. ``recv()`` returns one complete text message (fragments joined)
or raises ``ConnectionClosed``.
"""
from __future__ import annotations

import base64
import hashlib
import ipaddress
import os
import re
import socket
import struct
import threading

_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
MAX_MESSAGE = 16 * 1024 * 1024


class ConnectionClosed(OSError):
    pass


class HandshakeError(OSError):
    pass


_CRLF = re.compile(r"[\r\n\x00]")


def _loopback(host: str) -> bool:
    if host.lower() == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


def parse_ws_url(url: str):
    """``(host, port, path)`` of a loopback ``ws://`` URL; IPv6 hosts may be bracketed.

    Cleartext ``ws://`` carries the gateway ticket in a header, so only a loopback peer is
    accepted, and no CR, LF or NUL may reach the request line or headers."""
    if not isinstance(url, str) or _CRLF.search(url):
        raise ValueError("gateway address contains control characters")
    m = re.match(r"^ws://(\[[0-9A-Fa-f:.]+\]|[^:/?#\[\]]+)(?::(\d+))?([/?#].*)?$", (url or "").strip(), re.I)
    if not m:
        raise ValueError("only ws://host:port/path gateway addresses are supported")
    host = m.group(1).strip("[]")
    if not _loopback(host):
        raise ValueError("only a loopback gateway address is accepted (the ticket travels in cleartext)")
    port = int(m.group(2) or 80)
    path = m.group(3) or "/"
    if path.startswith("#"):
        path = "/"
    return host, port, path


class WebSocket:
    def __init__(self, sock: socket.socket):
        self.sock = sock
        self._send_lock = threading.Lock()
        self._buf = b""
        self.subprotocol = None
        self.closed = False

    @classmethod
    def connect(cls, url: str, protocols=(), timeout: float = 10.0) -> "WebSocket":
        host, port, path = parse_ws_url(url)
        sock = socket.create_connection((host, port), timeout=timeout)
        ws = cls(sock)
        try:
            ws._handshake(host, port, path, list(protocols or ()))
        except Exception:
            sock.close()
            raise
        sock.settimeout(None)
        return ws

    def _handshake(self, host, port, path, protocols):
        for value in [host, path, *protocols]:
            if not isinstance(value, str) or _CRLF.search(value) or (value in protocols and "," in value):
                raise HandshakeError("refusing a header value with control characters")
        key = base64.b64encode(os.urandom(16)).decode()
        hosthdr = f"[{host}]" if ":" in host else host
        lines = [f"GET {path} HTTP/1.1", f"Host: {hosthdr}:{port}", "Upgrade: websocket",
                 "Connection: Upgrade", f"Sec-WebSocket-Key: {key}", "Sec-WebSocket-Version: 13"]
        if protocols:
            lines.append("Sec-WebSocket-Protocol: " + ", ".join(protocols))
        self.sock.sendall(("\r\n".join(lines) + "\r\n\r\n").encode("latin-1"))
        head = b""
        while b"\r\n\r\n" not in head:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise HandshakeError("gateway closed the connection during the handshake")
            head += chunk
            if len(head) > 65536:
                raise HandshakeError("handshake response too large")
        head, self._buf = head.split(b"\r\n\r\n", 1)
        status, *header_lines = head.decode("latin-1").split("\r\n")
        if " 101 " not in status + " ":
            raise HandshakeError(f"gateway refused the upgrade ({status.strip()[:80]})")
        headers = {}
        for line in header_lines:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()
        expect = base64.b64encode(hashlib.sha1((key + _GUID).encode()).digest()).decode()
        if headers.get("sec-websocket-accept") != expect:
            raise HandshakeError("bad Sec-WebSocket-Accept")
        self.subprotocol = headers.get("sec-websocket-protocol")

    # ---- frames ---------------------------------------------------------------------------
    def _send_frame(self, opcode: int, payload: bytes) -> None:
        header = bytearray([0x80 | opcode])
        n = len(payload)
        if n < 126:
            header.append(0x80 | n)
        elif n < 65536:
            header.append(0x80 | 126)
            header += struct.pack("!H", n)
        else:
            header.append(0x80 | 127)
            header += struct.pack("!Q", n)
        mask = os.urandom(4)
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        with self._send_lock:
            if self.closed:
                raise ConnectionClosed("socket closed")
            self.sock.sendall(bytes(header) + mask + masked)

    def send(self, text: str) -> None:
        self._send_frame(0x1, text.encode("utf-8"))

    def _read(self, n: int) -> bytes:
        while len(self._buf) < n:
            try:
                chunk = self.sock.recv(65536)
            except OSError as exc:
                raise ConnectionClosed(str(exc)) from exc
            if not chunk:
                raise ConnectionClosed("gateway closed the connection")
            self._buf += chunk
        out, self._buf = self._buf[:n], self._buf[n:]
        return out

    def _read_frame(self):
        b1, b2 = self._read(2)
        fin, opcode = b1 & 0x80, b1 & 0x0F
        n = b2 & 0x7F
        if n == 126:
            n = struct.unpack("!H", self._read(2))[0]
        elif n == 127:
            n = struct.unpack("!Q", self._read(8))[0]
        if n > MAX_MESSAGE:
            raise ConnectionClosed("frame too large")
        mask = self._read(4) if b2 & 0x80 else None
        data = self._read(n)
        if mask:
            data = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
        return bool(fin), opcode, data

    def recv(self) -> str:
        parts, total = [], 0
        while True:
            fin, opcode, data = self._read_frame()
            if opcode == 0x8:
                self.closed = True
                raise ConnectionClosed("gateway closed the socket")
            if opcode == 0x9:
                self._send_frame(0xA, data)
                continue
            if opcode == 0xA:
                continue
            if opcode in (0x1, 0x2, 0x0):
                parts.append(data)
                total += len(data)
                if total > MAX_MESSAGE:
                    raise ConnectionClosed("message too large")
                if fin:
                    return b"".join(parts).decode("utf-8", "replace")

    def close(self) -> None:
        if not self.closed:
            try:
                self._send_frame(0x8, struct.pack("!H", 1000))
            except OSError:
                pass
        self.closed = True
        try:
            self.sock.close()
        except OSError:
            pass
