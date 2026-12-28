"""对已完成的安卓正式构建运行 JVM 回归。只使用合成数据与本机回环服务。

在项目根目录运行 python -B android_app/tests/run_jvm.py。
先用 android_app/build.ps1 完成正式构建。所需依赖为 JDK 17+、Android SDK
platforms/android-34 和 build-tools/34.0.0、Vaadin Android JSON 测试 JAR。
不会访问设备、云测构建、游戏或服务端。真实 Intent 和私有素材测试需单独执行。
"""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
from xml.etree import ElementTree
import zipfile


TESTS = Path(__file__).resolve().parent
WORK = TESTS.parents[1] / ".work"
CACHE = WORK / "android-v1.1"
RELEASE = CACHE / "build-release"
MARKER = "assets/atelier-channel.txt"
JSON_HASH = "dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79"
JSON_LIB = "com.vaadin.external.google:android-json:0.0.20131108.vaadin1"
EXE = ".exe" if os.name == "nt" else ""
NO_ARGS = (
    "AppUpdates", "ModLibrary", "WorkshopCache", "WorkshopCloud", "WorkshopFoilSync",
    "WorkshopInstall", "WorkshopStats", "GameDirectories", "MobileCompatibility",
    "NativeFoilSource", "PageMotion", "PreviewResources",
)
WITH_DIRECTORY = (
    "ApkDownload", "WorkshopAccount", "WorkshopInbox", "WorkshopUpdates", "AppliedResources",
    "BackupArchives", "CardBackups", "FoilMasks", "GameDirectoryProbe", "ResourceTransaction",
    "VoiceImport", "StageMemory", "DiskBundleLz4", "ModBatchStress", "WorkshopWebp", "WorkshopUpload",
)
HELPERS = ("WorkshopPackage", "WorkshopTransfer", "WorkshopBundle", "WorkshopHttp", "WorkshopVoices",
           "WorkshopWebpDevice")


def need(path, hint):
    if not path.is_file():
        raise ValueError(f"找不到 {path}。{hint}")
    return path


def release_version(aapt, env, work):
    # Gate the classpath before invoking javac. Do not inspect generated Java
    # source or fall back to the local-test/cloud-test build directory.
    hint = "请先在 android_app/build.ps1 中完成正式渠道构建。"
    marker = need(RELEASE / MARKER, hint)
    apk = need(RELEASE / "aligned.apk", hint)
    with zipfile.ZipFile(apk) as archive:
        if (marker.read_bytes() != b"release" or MARKER not in archive.namelist()
                or archive.read(MARKER) != b"release"):
            raise ValueError("仅支持正式渠道构建。")
    out = subprocess.check_output([aapt, "dump", "badging", apk], env=env, cwd=work,
                                  timeout=30, text=True, encoding="utf-8", errors="replace")
    fields = dict(re.findall(r"(\w+)='([^']*)'", out.partition("\n")[0]))
    version = fields.get("versionName", "")
    code = fields.get("versionCode", "")
    manifest = ElementTree.parse(TESTS.parent / "AndroidManifest.xml").getroot()
    ns = "{http://schemas.android.com/apk/res/android}"
    if (fields.get("name") != "com.atelier.android" or not re.fullmatch(r"\d{1,6}(\.\d{1,6}){1,3}", version)
            or version != manifest.get(ns + "versionName") or code != manifest.get(ns + "versionCode")):
        raise ValueError("正式构建包名或版本与当前 AndroidManifest.xml 不符，请重新构建。")
    need(RELEASE / "classes/com/atelier/android/MainActivity.class", hint)
    print(f"正式构建 v{version}，versionCode {code}", flush=True)
    return version


def run(args, work):
    java = need(args.jdk / "bin" / ("java" + EXE), "请用 --jdk 指定 JDK 17 或更高版本。")
    javac = need(args.jdk / "bin" / ("javac" + EXE), "请用 --jdk 指定包含 javac 的 JDK。")
    android = need(args.sdk / "platforms/android-34/android.jar", "请用 --sdk 指定带 API 34 的 Android SDK。")
    aapt = need(args.sdk / "build-tools/34.0.0" / ("aapt" + EXE), "请安装 Android Build Tools 34.0.0。")
    library = need(args.android_json, f"请用 --android-json 指定 {JSON_LIB} 对应的 JAR。")
    if hashlib.sha256(library.read_bytes()).hexdigest() != JSON_HASH:
        raise ValueError(f"测试 JAR 校验失败，请使用 {JSON_LIB}。")

    env = {k: v for k, v in os.environ.items() if not k.startswith("ATELIER_")
           and k not in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")}
    env.update(TMPDIR=str(work), TMP=str(work), TEMP=str(work), JAVA_HOME=str(args.jdk))
    version = release_version(aapt, env, work)
    classes = work / "classes"
    classes.mkdir()
    # The real JSON implementation must precede android.jar's stub classes.
    cp = os.pathsep.join(map(str, (classes, RELEASE / "classes", library, android)))
    names = NO_ARGS + WITH_DIRECTORY
    sources = [TESTS / f"{name}Test.java" for name in names + HELPERS]
    sources.append(TESTS / "ReleaseWorkshopSmoke.java")
    subprocess.run([javac, "-J-Djava.io.tmpdir=" + str(work), "-J-Dfile.encoding=UTF-8",
                    "-J-XX:-UsePerfData", "--release", "17", "-encoding", "UTF-8", "-cp", cp,
                    "-d", classes, *sources], cwd=work, env=env, timeout=120, check=True)
    cases = {name + "Test": [] for name in NO_ARGS}
    cases.update({name + "Test": [str(work / (name + "Test"))] for name in WITH_DIRECTORY})
    cases["VoiceImportTest"].append("16")
    cases["ReleaseWorkshopSmoke"] = [version]
    failures = []
    for test, parameters in cases.items():
        folder = work / test
        folder.mkdir()
        print("--", test, flush=True)
        try:
            heap = {"DiskBundleLz4Test": "-Xmx24m", "StageMemoryTest": "-Xmx96m",
                    "ModBatchStressTest": "-Xmx64m"}.get(test, "-Xmx384m")
            subprocess.run([java, "-ea", heap, "-XX:-UsePerfData", "-Djava.awt.headless=true",
                            "-Djava.io.tmpdir=" + str(folder), "-Dfile.encoding=UTF-8", "-cp", cp,
                            "com.atelier.android." + test, *parameters],
                           cwd=folder, env=env, check=True, timeout=90)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
            failures.append(test)
            print(f"失败 {test} ({type(error).__name__})", flush=True)
    print(f"通过 {len(cases) - len(failures)}/{len(cases)}", *failures)
    return int(bool(failures))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--sdk", type=Path, default=os.getenv("ANDROID_SDK_ROOT") or
                        os.getenv("ANDROID_HOME") or "D:/AndroidSdk", help="Android SDK 根目录")
    parser.add_argument("--jdk", type=Path, default=os.getenv("JAVA_HOME") or "C:/Program Files/Java/jdk-17",
                        help="JDK 根目录")
    parser.add_argument("--android-json", type=Path, default=CACHE / "workshop-javac/android-json.jar",
                        help=JSON_LIB)
    args = parser.parse_args()
    args.sdk, args.jdk, args.android_json = args.sdk.absolute(), args.jdk.absolute(), args.android_json.absolute()
    try:
        WORK.mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=WORK, prefix="android-release-jvm-") as tmp:
            return run(args, Path(tmp))
    except (OSError, ValueError, zipfile.BadZipFile, ElementTree.ParseError, subprocess.SubprocessError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    raise SystemExit(main())
