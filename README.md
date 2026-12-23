# 影之工坊 Android

《影之诗：超凡世界》安卓本地资源编辑工具。国服游戏目录访问需要 Shizuku。

[安卓构建与回归测试](docs/Android.md) · [Windows 版](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier) · [v1.1.1 历史下载](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier/releases/tag/v1.1.1)

## 仓库结构

- `android_app/` 包含应用代码、界面、原生组件、构建和验证脚本。
- `shared/` 保留构建所需的共用素材和许可文件。
- `maintenance/` 包含战场取景回归测试。

本仓库从 [原项目 v1.1.1 源码](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier/tree/968215a5b7fb138d5473cacc22be54b53a12b50b/android_app) 拆分。历史版本及讨论仍保留在原仓库。自行编译的 APK 需要自行签名，签名不同时无法直接覆盖安装。

第三方组件沿用各自许可，详见 `android_app/vendor/`、`android_app/assets/audio-licenses/`、`shared/hero1223/LICENSE` 及 `shared/lib/`。本次拆分没有变更原创代码的授权。
