# Android v1.2.2.1

使用 PowerShell 7、Python 3、JDK 17、Android SDK platform 34、build-tools 34.0.0、NDK 26.3.11579264、Go 1.23.3 和 Rust stable。请在仓库根目录运行下列命令。签名密钥和密码由构建者在本机配置。自行签名的 APK 无法覆盖官方签名版本。校验自签名包时请传入对应的证书 SHA256。

```powershell
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
pwsh -File android_app/build.ps1 -Sdk D:/AndroidSdk -Jdk 'C:/Program Files/Java/jdk-17' -Go D:/Go/bin/go.exe -SigningKeystore $env:ATELIER_ANDROID_KEYSTORE
python android_app/tools/verify-release.py
```

原生组件的授权和源码位于 android_app/vendor、android_app/native 和 android_app/assets/audio-licenses。构建会使用 shared 下的共用素材及 UnityPy 许可证。

## 取景回归

使用本地未修改的 11.10.15 主表副本。测试仅在内存内改写表，验证三组卡的取景。主表不随源码分发。

```powershell
New-Item -Type Directory -Force .work/test | Out-Null
javac -encoding UTF-8 -d .work/test android_app/src/MasterTable.java maintenance/SharedFieldTest.java
java -cp .work/test com.atelier.android.SharedFieldTest $master
```

构建 APK 直接使用仓库内的 `android_app/assets/stages.json`，无需 Windows 工坊。

主战者引擎从 `leader-core` 构建，仅编译 `atelier-web` 的移动端库。桌面程序只保留依赖声明，以复用相同的 Cargo.lock。签名密码用环境变量 `ATELIER_ANDROID_STORE_PASSWORD` 和 `ATELIER_ANDROID_KEY_PASSWORD` 提供。

如需重新生成场地索引，使用已有的本地游戏样本，按 `android_app/tools/stage_profiles.py` 的路径准备原版 Windows 工程依赖。正常构建 APK 无需生成索引。
