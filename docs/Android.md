# Android 1.3.3.2 构建与验证

包名为 `com.atelier.android`，版本码为 23，最低支持 Android 8.0。以下命令在 Windows 上的仓库根目录执行。只想安装应用的玩家请从 [GitHub Releases](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android/releases/latest) 下载已发布的 APK。

## 准备环境

使用 PowerShell 7、Python 3、JDK 17、Android SDK Platform 34、Build Tools 34.0.0、NDK 26.3.11579264、Go 1.23.3 和 Rust stable。首次编译需要获取 Rust 依赖。请按实际安装位置修改下方路径。

```powershell
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
$sdk = 'D:/AndroidSdk'
$jdk = 'C:/Program Files/Java/jdk-17'
$go = 'D:/Go/bin/go.exe'
```

- `android_app/` 包含应用、构建脚本和测试。原生源码和许可证位于该目录下的 `native/`、`vendor/` 和 `assets/audio-licenses/`。
- `shared/` 提供打包使用的创意工坊、模组管理、主战者、场地预览等界面文件，以及共用素材和 UnityPy 许可证。修改工坊界面请编辑 `shared/workshop.js` 和 `shared/workshop.css`。
- `leader-core/` 提供主战者引擎。脚本只构建 `atelier-web` 的移动端库，保留桌面依赖声明以共用 `Cargo.lock`。普通构建无需电脑端工程或游戏资源。

## 构建本机测试包

准备自己的测试签名库，通过本机安全环境设置 `ATELIER_ANDROID_KEYSTORE`、`ATELIER_ANDROID_STORE_PASSWORD` 和 `ATELIER_ANDROID_KEY_PASSWORD`。密钥库请放在仓库外。请勿提交密钥、密码或含有凭据的日志。示例假定密钥别名为 `atelier`。

自签名 APK 与官方版共用包名，签名不同，无法直接覆盖官方版。请在独立测试设备或模拟器上验证，保留正在使用的应用和数据。

```powershell
$env:ATELIER_WORKSHOP_URL = 'http://127.0.0.1:18790'
$env:ATELIER_TEST_CODE = $null
$env:ATELIER_WORKSHOP_CA = $null
$aliasName = 'atelier'
pwsh -File android_app/build.ps1 -Sdk $sdk -Jdk $jdk -Go $go -SigningKeyAlias $aliasName
```

产物为 `android-dist/Shadowverse-Atelier-Android-v1.3.3.2-test.apk`。回环地址指向安卓设备本机，在线功能需要另行提供测试服务。构建后从自己的签名库导出公开证书，核对测试包。

```powershell
& "$jdk/bin/keytool.exe" -exportcert -keystore $env:ATELIER_ANDROID_KEYSTORE -alias $aliasName -storepass:env ATELIER_ANDROID_STORE_PASSWORD -file .work/test-signer.der
$cert = (Get-FileHash -LiteralPath .work/test-signer.der -Algorithm SHA256).Hash.ToLowerInvariant()
python -B android_app/tools/verify-release.py --sdk $sdk --jdk $jdk --channel local-test --certificate $cert
```

## 其他渠道与校验

- 云测使用受信任的 HTTPS 测试地址、`-CloudTest` 和由 64 个小写十六进制字符组成的 `ATELIER_TEST_CODE`。如使用自有测试根证书，`ATELIER_WORKSHOP_CA` 指向仅含一张公开根证书的 PEM 文件。测试码会写入 APK，请勿公开分发云测包。产物在 `android-dist/cloud-test/`，验证时使用 `--channel cloud-test` 并保留构建时的环境。自签名测试包仍需传入 `--certificate $cert`。
- 正式渠道使用 HTTPS 地址，省略 `-CloudTest` 并清空测试码和测试证书变量。校验器要求原始签名。下方命令仅验证已有的官方 1.3.3.2 安装包，不会上传文件。使用默认路径时，请把 APK、`SHA256-v1.3.3.2.txt` 和 `SHA256.txt` 同时放入 `android-dist/`，两份摘要的内容应相同。仅有官方 APK 时，可按下文指定文件路径校验。

```powershell
$env:ATELIER_WORKSHOP_URL = 'https://svatelier.hyw.mom'
$env:ATELIER_TEST_CODE = $null
$env:ATELIER_WORKSHOP_CA = $null
pwsh -File android_app/tools/verify-source.ps1
python -B android_app/tools/verify-release.py --sdk $sdk --jdk $jdk --channel release
```

完整校验会核对版本、证书、渠道、工坊地址和源码指纹。指纹包含文件原始字节和构建地址，请保留仓库中的换行格式。仅有 APK 时，可在校验命令中加 `--apk <文件路径> --offline`，此时跳过工坊配置和源码指纹比对。若 APK 位于默认路径，仍需上述两份校验文件。

## 回归测试

渠道规则测试无需构建 APK。JVM 回归需先在本机完成常规正式渠道编译，保留 `.work/android-v1.1/build-release/`，并准备 `com.vaadin.external.google:android-json:0.0.20131108.vaadin1` 测试 JAR。运行器会核对 JAR 的 SHA-256。更多设备与素材测试见 [测试说明](../android_app/tests/README.md)。

```powershell
python -B -m unittest discover -s android_app/tests -p test_release_channel.py
python -B android_app/tests/run_jvm.py --sdk $sdk --jdk $jdk --android-json D:/Tools/android-json.jar
```

## 取景回归

将 `$master` 设为本地未修改的 11.10.15 主表副本路径。测试仅在内存内改写表，验证三组卡的取景。主表不随源码分发。

```powershell
New-Item -ItemType Directory -Force .work/test | Out-Null
& "$jdk/bin/javac.exe" -encoding UTF-8 -d .work/test android_app/src/MasterTable.java maintenance/SharedFieldTest.java
& "$jdk/bin/java.exe" -cp .work/test com.atelier.android.SharedFieldTest $master
```

构建 APK 直接使用仓库内的 `android_app/assets/stages.json`。如需重新生成场地索引，请按 `android_app/tools/stage_profiles.py` 中的路径准备本地游戏样本和电脑端工程依赖。
