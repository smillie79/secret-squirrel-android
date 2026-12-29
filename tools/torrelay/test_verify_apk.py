"""The finished app must keep the classes the calling library looks up by name."""
import unittest

from verify_apk import missing_call_classes

LIBRARY = b"\0org/webrtc/WebRtcClassLoader\0org/jni_zero/JniInit\0(Lorg/jni_zero/JniUtil;)V\0"


class CallClasses(unittest.TestCase):
    def test_all_kept(self):
        dex = b"Lorg/jni_zero/JniInit;\0Lorg/jni_zero/JniUtil;"
        self.assertEqual([], missing_call_classes(dex, [LIBRARY, LIBRARY]))

    def test_removed_or_renamed(self):
        self.assertEqual(["org/jni_zero/JniInit"], missing_call_classes(b"Lorg/jni_zero/JniUtil;", [LIBRARY]))
        self.assertEqual(["org/jni_zero/JniInit", "org/jni_zero/JniUtil"], missing_call_classes(b"La/b;", [LIBRARY]))

    def test_nothing_named_in_the_library_still_needs_the_package(self):
        self.assertEqual(["org/jni_zero"], missing_call_classes(b"La/b;", [b"none"]))

    def test_library_missing(self):
        self.assertEqual(["libjingle_peerconnection_so.so"], missing_call_classes(b"", []))


if __name__ == "__main__":
    unittest.main()
