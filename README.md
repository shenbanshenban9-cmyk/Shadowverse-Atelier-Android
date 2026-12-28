# 影之工坊 · Android

在手机和平板上制作、安装和管理《影之诗：超凡世界》模组。可以自己换卡面、做闪卡、改战斗背景，也可以从创意工坊挑选作品，或接收电脑上做好的模组。影之工坊是非官方工具，修改只在本机生效。

**[下载 APK](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android/releases/latest) · [使用指南](初次使用指南.md) · [Windows 版](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier) · [反馈问题](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android/issues)**

![影之工坊安卓平板实机首页，展示卡牌藏馆、战斗背景、主界面、主战者和模组入口](docs/screenshots/pad-home.webp)

## 在卡牌藏馆里找一张卡

按卡名或编号搜索，也可以组合费用、职业、稀有度和卡包筛选。点开一张卡，就能对照进化前、进化后和不同异画，再选想修改的那一面。

| 卡牌藏馆 · 按条件筛选 | 卡牌详情 · 对照进化前后与异画 |
| --- | --- |
| [![安卓平板实机画面，左侧筛选卡牌，右侧展示卡图](docs/screenshots/pad-cards.webp)](docs/screenshots/pad-cards.webp) | [![叮当天使·莉亚的原画、进化后卡面、异画和横幅](docs/screenshots/pad-detail.webp)](docs/screenshots/pad-detail.webp) |

## 自己动手制作

- **卡面与语音**　用手势缩放和移动图片，调整战场取景。卡名、横幅和每个动作的语音都可以单独修改，写入前能先试听。
- **闪卡特效**　叠加光效图层，调整颜色、透明度和动画。用手绘蒙版控制哪些区域发光，边画边看预览。
- **场地与主界面**　为不同战斗场地换背景，预览取景和曝光，也可以更换游戏主界面。
- **主战者**　挑选角色，预览表情、立绘和进化动画。导入一代主战者资源库后，还能使用一代角色。

## 下载、搭配与分享

**卡牌创意工坊**里可以预览、收藏和评论作品，也能投稿单卡或整合包。只喜欢整合包里一张卡的插画？[只勾选那张卡的卡面](初次使用指南.md#只装一张卡的卡面)，下载后到 **待导入** 查看冲突，确认后再写入。

**模组管理器**能给同一张卡保存多个版本，按分组批量启停，用搭配方案一键切换。作者发布新版后，可[按原选择更新](初次使用指南.md#更新已装模组)。在电脑做好的模组可以[直接传到安卓设备](初次使用指南.md#导出互传和还原)，也能导出配置文件分享。

## 初次使用

1. 在 Android 8.0 或更高版本上安装 APK。先打开游戏完成资源下载，再退出游戏。
2. 按 [Shizuku 官方教程](https://shizuku.rikka.app/guide/setup/) 启动服务并授权影之工坊。设备重启后请检查服务是否仍在运行。
3. 打开 **设置 → 自动查找游戏目录**，选对游戏客户端，设置导出和备份目录。点 **重新读取游戏**，进入卡牌藏馆查看卡图。

本机编辑无需注册。写入前请关闭游戏，保留原始备份和应用数据。遇到目录读不到、导入失败或需要还原时，请看[连接与授权](初次使用指南.md#第一次连接游戏)和[常见问题](初次使用指南.md#常见问题)。

## 开发与致谢

[安卓构建与验证](docs/Android.md) · [第三方组件](android_app/vendor/) · [音频组件许可](android_app/assets/audio-licenses/) · [Spine 许可](shared/hero1223/LICENSE) · [UnityPy 许可](shared/lib/unitypy-1.25.4.dist-info/licenses/LICENSE)

感谢 [@YoisakiKnd](https://github.com/YoisakiKnd) 贡献 Rust 核心。
