import ipaddress
import struct
import unittest

from check_capture import look

SERVER = "203.0.113.9"


def capture(*frames, link=1):
    out = struct.pack("<IHHiIII", 0xA1B2C3D4, 2, 4, 0, 0, 65535, link)
    for frame in frames:
        out += struct.pack("<IIII", 0, 0, len(frame), len(frame)) + frame
    return out


def ip4(target, body=b""):
    return b"\x45" + bytes(15) + ipaddress.ip_address(target).packed + body


def ether(packet, kind=b"\x08\x00"):
    return bytes(12) + kind + packet


class CaptureTest(unittest.TestCase):
    def run_look(self, data):
        return look(data, {ipaddress.ip_address(SERVER)})

    def test_tor_traffic_is_clean(self):
        self.assertEqual((2, {}), self.run_look(capture(ether(ip4("198.51.100.1", b"tls")), ether(ip4("198.51.100.2")))))

    def test_direct_connection_dns_and_tls_name_are_found(self):
        for frame in (ether(ip4(SERVER)), ether(ip4("8.8.8.8", b"\x06secret\x07ComSend\x03com\x02au\x00")),
                      ether(ip4("198.51.100.1", b"..secret.comsend.com.au.."))):
            self.assertTrue(self.run_look(capture(frame))[1])

    def test_ipv6_vlan_and_raw_captures(self):
        six = b"\x60" + bytes(23) + ipaddress.ip_address("2001:db8::9").packed
        self.assertTrue(look(capture(ether(six, b"\x86\xdd")), {ipaddress.ip_address("2001:db8::9")})[1])
        self.assertTrue(self.run_look(capture(bytes(12) + b"\x81\x00\x00\x01\x08\x00" + ip4(SERVER)))[1])
        self.assertTrue(self.run_look(capture(ip4(SERVER), link=101))[1])

    def test_other_files_are_refused(self):
        with self.assertRaises(ValueError):
            self.run_look(b"not a capture")


if __name__ == "__main__":
    unittest.main()
