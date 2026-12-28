"""Offline Android distribution checks. The fixtures contain no live settings."""
import io
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import Mock


gate = runpy.run_path(str(Path(__file__).resolve().parents[1] / "tools" / "verify-release.py"))


class ReleaseGateTest(unittest.TestCase):
    @staticmethod
    def version(name, code):
        manifest = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
                         android:versionName="{name}" android:versionCode="{code}" />"""
        return gate["app_version"](io.StringIO(manifest))

    def test_manifest_version(self):
        self.assertEqual(self.version("1.3.0", "18"), ("1.3.0", 18))
        self.assertEqual(self.version("1.3.0.1", "19"), ("1.3.0.1", 19))
        self.assertEqual(self.version("1.3.0.1", "2147483647"), ("1.3.0.1", 2147483647))
        for name in ("1.3", "1.2.3.4.5", "0.0.0", "1.3.test", "1.3.-1"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.version(name, "1")
        for code in ("0", "-1", "12.3", "2147483648", ""):
            with self.subTest(code=code), self.assertRaises(ValueError):
                self.version("1.3.0", code)

    def test_channel_paths(self):
        spec = gate["package_spec"]
        version, code, apk = spec()
        dist = gate["ROOT"].parent / "android-dist"
        prefix = f"Shadowverse-Atelier-Android-v{version}"
        self.assertEqual(apk, dist / f"{prefix}.apk")
        self.assertEqual(spec("local-test"), (version, code, dist / f"{prefix}-test.apk"))
        self.assertEqual(spec("cloud-test"), (version, code, dist / "cloud-test" / f"{prefix}-test.apk"))
        with self.assertRaises(ValueError):
            spec("typo")

    def test_release_upgrade(self):
        check = gate["check_upgrade"]
        info = ("package: name='com.atelier.android' versionCode='17' versionName='1.2.10.1'\n"
                "application-label:'影之工坊'\n")
        read = Mock(return_value=info)
        with tempfile.TemporaryDirectory() as folder:
            dist = Path(folder)
            prefix = "Shadowverse-Atelier-Android-v"
            for suffix in ("1.3.0", "9.0.0-test", "9.0.0-copy", "9.0.0.1.0"):
                (dist / f"{prefix}{suffix}.apk").touch()
            self.assertEqual(check(dist, "1.3.0", 18, read), (None, None))
            read.assert_not_called()
            for name in ("1.2.9", "1.2.10", "1.2.10.1"):
                (dist / f"{prefix}{name}.apk").touch()
            self.assertEqual(check(dist, "1.3.0", 18, read), ("1.2.10.1", 17))
            read.assert_called_once_with(dist / f"{prefix}1.2.10.1.apk")
            for code in (16, 17):
                with self.subTest(code=code), self.assertRaisesRegex(ValueError, "versionCode"):
                    check(dist, "1.3.0", code, read)
            for version in ("1.2.11", "1.3.0.0"):
                with self.subTest(version=version), self.assertRaisesRegex(ValueError, "versionName"):
                    check(dist, version, 19, read)
            with self.assertRaisesRegex(ValueError, "Unexpected APK package or version"):
                check(dist, "1.3.0", 18, lambda path: info.replace("1.2.10.1", "1.2.0"))

    def test_package_name_version_and_label(self):
        info = ("package: name='com.atelier.android' versionCode='21' versionName='1.3.1.2'\n"
                "application-label:'影之工坊'\n")
        check = gate["verify_badging"]
        check(info, "1.3.1.2", 21, "release")
        for before, after in (("atelier", "other"), ("1.3.1.2", "1.3.1"), ("21", "20"),
                              ("影之工坊", "影之工坊 测试版")):
            with self.subTest(before=before), self.assertRaises(ValueError):
                check(info.replace(before, after), "1.3.1.2", 21, "release")

    def test_signed_marker_and_legacy_tests(self):
        check = gate["verify_channel"]
        variants = {
            "local-test": gate["LOCAL"].encode(),
            "release": b"X-Atelier-Test",
            "cloud-test": b"X-Atelier-Test\x00@" + b"0" * 64 + b"\x00",
        }
        for expected, dex in variants.items():
            check(expected, expected.encode(), dex)
            if expected != "release":
                check(expected, None, dex)
            for other in variants.keys() - {expected}:
                with self.subTest(expected=expected, other=other), self.assertRaises(ValueError):
                    check(expected, other.encode(), dex)
                with self.assertRaises(ValueError):
                    check(expected, expected.encode(), variants[other])
        with self.assertRaises(ValueError):
            check("release", None, variants["release"])


if __name__ == "__main__":
    unittest.main()
