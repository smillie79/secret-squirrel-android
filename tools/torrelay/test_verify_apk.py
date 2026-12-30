"""The finished app must keep the classes the calling library looks up by name."""
import unittest

from pathlib import Path
from unittest import mock
from verify_apk import (JNI_INIT, RTC_FACTORY, RTC_LOADER, WEBRTC_LIBRARY,
                        check_calls, missing_call_classes, read_definitions)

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


class CallPackaging(unittest.TestCase):
    def test_reference_does_not_count_as_definition(self):
        rows = [b"Class descriptor  : 'Lother;'", b"  type : 'Lorg/jni_zero/JniInit;'"]
        classes, init, factory = read_definitions(rows)
        self.assertNotIn(JNI_INIT, classes)
        self.assertFalse(init or factory)

    def test_startup_needs_correct_static_signature(self):
        rows = [b"Class descriptor : '" + JNI_INIT + b"'", b"name : 'init'",
                b"type : '()[Ljava/lang/Object;'", b"access : 0x000a (PRIVATE STATIC)"]
        self.assertTrue(read_definitions(rows)[1])
        self.assertFalse(read_definitions(rows[:-1] + [b"access : 0x0002 (PRIVATE)"])[1])
        self.assertFalse(read_definitions(rows[:2] + [b"type : '()V'", rows[3]])[1])

    def test_each_architecture_and_multidex_in_apk_and_bundle(self):
        for bundle in (False, True):
            root, dex = ("base/", "base/dex/") if bundle else ("", "")
            archive = mock.MagicMock()
            files = {root + "lib/arm64-v8a/" + WEBRTC_LIBRARY: b"org/jni_zero/JniInit",
                     dex + "classes.dex": b"one", dex + "classes2.dex": b"two"}
            archive.namelist.side_effect = files.keys
            archive.read.side_effect = files.__getitem__
            def dump(command, stdout, check):
                if Path(command[1]).read_bytes() == b"one":
                    stdout.write(b"Class descriptor : '" + JNI_INIT + b"'\nname : 'init'\n"
                                 b"type : '()[Ljava/lang/Object;'\naccess : 0x000a (PRIVATE STATIC)\n")
                else:
                    stdout.write(b"Class descriptor : '" + RTC_LOADER + b"'\n"
                                 b"Class descriptor : '" + RTC_FACTORY + b"'\nname : 'INSTANCE'\n"
                                 b"type : '" + RTC_FACTORY + b"'\naccess : 0x0019 (PUBLIC STATIC FINAL)\n")
            with mock.patch("verify_apk.subprocess.run", side_effect=dump):
                path = root + "lib/x86_64/" + WEBRTC_LIBRARY
                self.assertEqual(["missing or empty " + path], check_calls(archive, Path("dexdump"), bundle))
                files[path] = files[root + "lib/arm64-v8a/" + WEBRTC_LIBRARY]
                self.assertEqual([], check_calls(archive, Path("dexdump"), bundle))


if __name__ == "__main__":
    unittest.main()
