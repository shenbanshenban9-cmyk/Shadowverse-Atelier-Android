"""Offline Android distribution checks. The fixtures contain no live settings."""
import hashlib
import io
import os
from pathlib import Path
import runpy
import shutil
import subprocess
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

    def test_release_checksum_alias_must_be_current(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            apk = root / "Shadowverse-Atelier-Android-v1.3.1.apk"
            digest = "b" * 64
            line = f"{digest}  {apk.name}\n"
            versioned = root / "SHA256-v1.3.1.txt"
            alias = root / "SHA256.txt"
            versioned.write_text(line, encoding="utf8")
            check = gate["verify_checksums"]
            for previous in (None, "previous", line + "extra.apk"):
                if previous is not None:
                    alias.write_text(previous, encoding="utf8")
                with self.assertRaisesRegex(ValueError, "SHA256.txt"):
                    check(apk, "release", digest)
            alias.write_text(line, encoding="utf8")
            check(apk, "release", digest)
            versioned.write_text("stale", encoding="utf8")
            with self.assertRaisesRegex(ValueError, "SHA256-v1.3.1.txt"):
                check(apk, "release", digest)

    @unittest.skipUnless(shutil.which("pwsh"), "PowerShell 7 required for the build helper")
    def test_checksum_writer_keeps_channels_and_directories_separate(self):
        # Load just the helper, never the build, signing, or distribution commands.
        script = Path(__file__).resolve().parents[1] / "build.ps1"
        command = r"""
$ErrorActionPreference='Stop'
$tokens=$null
$errors=$null
$ast=[System.Management.Automation.Language.Parser]::ParseFile($env:TEST_BUILD_SCRIPT,[ref]$tokens,[ref]$errors)
if($errors){throw 'Invalid build script'}
$writer=$ast.Find({param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Write-AtelierApkChecksums'},$false)
. ([scriptblock]::Create($writer.Extent.Text))
Write-AtelierApkChecksums $env:TEST_APK $env:TEST_CHANNEL
"""
        with tempfile.TemporaryDirectory() as d:
            dist = Path(d)
            release = dist / "Shadowverse-Atelier-Android-v1.3.1.apk"
            alias = dist / "SHA256.txt"
            alias.write_bytes(b"outdated")
            for channel, name in (("release", release),
                                  ("local-test", dist / "Shadowverse-Atelier-Android-v1.3.1-test.apk"),
                                  ("cloud-test", dist / "cloud-test/Shadowverse-Atelier-Android-v1.3.1-test.apk"),
                                  ("release", dist / "isolated" / release.name)):
                with self.subTest(channel=channel, folder=name.parent.name):
                    name.parent.mkdir(exist_ok=True)
                    name.write_bytes((channel + name.parent.name).encode())
                    env = dict(os.environ, TEST_BUILD_SCRIPT=str(script), TEST_APK=str(name),
                               TEST_CHANNEL=channel)
                    subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", command],
                                   cwd=dist, env=env, check=True, timeout=30)
                    gate["verify_checksums"](name, channel, hashlib.sha256(name.read_bytes()).hexdigest())
                    gate["verify_checksums"](release, "release", hashlib.sha256(release.read_bytes()).hexdigest())
            self.assertFalse((dist / "cloud-test/SHA256.txt").exists())

    def test_guide_keeps_workshop_help_and_native_navigation(self):
        guide = (Path(__file__).resolve().parents[1] / "assets/guide.html").read_text("utf8")
        for text in ("卡牌创意工坊", "跳过冲突", "增量更新", "自由选装", "待导入", "用户隐私政策",
                     "境外处理告知", "注销账号", "模组管理器", "Guide.confirm(", "Guide.link('setup')",
                     'id="hide"', 'src="navigation.js"', 'href="mobile.css"'):
            self.assertIn(text, guide)


if __name__ == "__main__":
    unittest.main()
