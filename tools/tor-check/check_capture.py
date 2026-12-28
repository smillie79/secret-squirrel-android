#!/usr/bin/env python3
"""Did the app contact the Secret Squirrel servers directly while Top Secret was on?

Record with the Android emulator's own capture, then run this on the file:

    emulator -avd <name> -tcpdump top-secret.pcap
    python3 tools/tor-check/check_capture.py top-secret.pcap
    python3 tools/tor-check/check_capture.py --expect-direct normal.pcap

It looks for a connection to a server's address, and for a server's name in a DNS lookup or
the start of a TLS connection. The second command is the control: with Top Secret off the
servers must show up, or the capture is not seeing the app and a pass means nothing.
"""
import argparse
import ipaddress
import socket
import struct
import sys

HOSTS = ("secret.comsend.com.au", "comsend.com.au")
NAMES = (b"secret.comsend", b"comsend.com.au", b"\x07comsend\x03com\x02au")


def packets(data):
    """Yields the link type and bytes of each packet in a classic pcap file."""
    magic = data[:4]
    order = {b"\xd4\xc3\xb2\xa1": "<", b"\x4d\x3c\xb2\xa1": "<",
             b"\xa1\xb2\xc3\xd4": ">", b"\xa1\xb2\x3c\x4d": ">"}.get(magic)
    if order is None:
        raise ValueError("not a pcap file (pcapng is not supported)")
    link = struct.unpack(order + "I", data[20:24])[0] & 0xFFFF
    at = 24
    while at + 16 <= len(data):
        size = struct.unpack(order + "I", data[at + 8:at + 12])[0]
        yield link, data[at + 16:at + 16 + size]
        at += 16 + size


def destination(link, frame):
    """The IP packet's destination address and payload, or None if it is not IP."""
    if link == 1:
        kind, body = frame[12:14], frame[14:]
        if kind == b"\x81\x00":
            kind, body = frame[16:18], frame[18:]
        if kind not in (b"\x08\x00", b"\x86\xdd"):
            return None
    elif link in (12, 101):
        body = frame
    elif link == 113:
        body = frame[16:]
    else:
        raise ValueError(f"unsupported capture type {link}")
    if len(body) >= 20 and body[0] >> 4 == 4:
        return ipaddress.ip_address(body[16:20]), body
    if len(body) >= 40 and body[0] >> 4 == 6:
        return ipaddress.ip_address(body[24:40]), body
    return None


def look(data, addresses):
    seen = 0
    found = {}
    for link, frame in packets(data):
        parsed = destination(link, frame)
        if parsed is None:
            continue
        seen += 1
        target, body = parsed
        if target in addresses:
            found[f"connected to a server at {target}"] = found.get(f"connected to a server at {target}", 0) + 1
        if any(name in body.lower() for name in NAMES):
            found["a server's name was visible"] = found.get("a server's name was visible", 0) + 1
    return seen, found


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("capture")
    parser.add_argument("--expect-direct", action="store_true", help="control run with Top Secret off")
    parser.add_argument("--address", action="append", default=[], help="server address, instead of looking them up")
    args = parser.parse_args()
    addresses = {ipaddress.ip_address(value) for value in args.address}
    if not addresses:
        for host in HOSTS:
            addresses |= {ipaddress.ip_address(item[4][0]) for item in socket.getaddrinfo(host, 443)}
    with open(args.capture, "rb") as handle:
        seen, found = look(handle.read(), addresses)
    print(f"{seen} packets, looking for {', '.join(sorted(map(str, addresses)))}")
    for what, count in found.items():
        print(f"  {what} ({count} packets)")
    if seen < 20:
        print("FAIL: almost nothing was captured, so this shows nothing")
        return 2
    if bool(found) != args.expect_direct:
        print("FAIL: " + ("the servers were contacted directly" if found else "the servers never showed up, so the capture is not seeing the app"))
        return 1
    print("PASS: " + ("the capture sees the app" if args.expect_direct else "no direct contact with the servers"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
