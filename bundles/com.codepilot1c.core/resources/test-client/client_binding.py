# SPDX-License-Identifier: AGPL-3.0-only
"""Local TCP listener ownership shared by both owned UI drivers."""
import ctypes
from ctypes import wintypes


class Rejected(ValueError):
    pass


def port_owner(port):
    """TCP_TABLE_OWNER_PID_LISTENER, IPv4 loopback only."""
    size = wintypes.ULONG(0)
    api = ctypes.WinDLL("iphlpapi").GetExtendedTcpTable
    api(None, ctypes.byref(size), False, 2, 3, 0)
    if size.value > 8 * 1024 * 1024:
        raise Rejected("TCP ownership table exceeds limit")
    buffer = ctypes.create_string_buffer(size.value)
    if api(buffer, ctypes.byref(size), False, 2, 3, 0):
        raise Rejected("TCP ownership unavailable")
    data = buffer.raw
    import struct
    count = struct.unpack_from("<I", data)[0]
    matches = set()
    for index in range(count):
        state, address, local_port, remote, remote_port, pid = struct.unpack_from("<6I", data, 4 + index * 24)
        actual_port = int.from_bytes(local_port.to_bytes(4, "little")[:2], "big")
        if state == 2 and actual_port == port:
            if address not in (0, int.from_bytes(b"\x7f\x00\x00\x01", "little")):
                raise Rejected("TestClient listener is unavailable on loopback")
            matches.add(pid)
    if len(matches) != 1:
        raise Rejected("TestClient listener ownership is unavailable or ambiguous")
    return next(iter(matches))
