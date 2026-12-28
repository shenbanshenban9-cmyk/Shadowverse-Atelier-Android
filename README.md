# 影之工坊 · Android

在安卓设备上为《影之诗：超凡世界》更换卡面、语音、闪卡特效、场地和主战者。支持与 Windows 版互传模组，也可以从卡牌创意工坊按需下载。这是一个非官方本地资源编辑工具。

**[下载 APK](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android/releases/latest) · [使用指南](初次使用指南.md) · [1.3.1 更新说明](docs/release/v1.3.1.md) · [Windows 版](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier)**

> 本页介绍 main 分支的 1.3.1 源码，安卓版本码为 19。安装时请核对下载页版本号，选择附件中的 APK。GitHub 的 Source code 压缩包供开发者使用。

## 第一次使用

1. 在 Android 8.0 或更高版本上安装 APK。先让游戏完成资源下载，再退出游戏。
2. 按 [Shizuku 官方教程](https://shizuku.rikka.app/guide/setup/) 启动服务并授权影之工坊。设备重启后请重新检查服务状态。
3. 在 **设置 → 自动查找游戏目录** 中选对游戏客户端，设置导出和备份目录，点 **重新读取游戏**。在 **卡牌藏馆** 搜一张卡确认预览正常。[连接与授权说明](初次使用指南.md#第一次连接游戏)

**从旧版升级**　保存编辑、保留导出文件和原始备份，使用同一签名的 APK 直接覆盖安装。遇到签名冲突时请保留现有应用，不要清除数据或先卸载。

## 1.3.1 常用操作

| 想做的事 | 从这里开始 |
| --- | --- |
| 换一张卡的插画，保留自己的语音和卡名 | 在 **卡牌创意工坊** 打开整合包，点 **选择卡牌与内容**，只选目标卡面。下载后进入 **待导入**，检查冲突，再点 **导入所选**。[选装示例](初次使用指南.md#只装一张卡的卡面) |
| 更新已经安装的作品 | 在 **模组管理器 → 检查更新** 核对作者改动。安装记录和增量清单齐全时，按原选择下载变化部分。[增量更新](初次使用指南.md#更新已装模组) |
| 整理多套搭配 | 按卡牌保存多个版本，使用搭配方案切换，按分组批量启停，查看模组、版本、备份和缓存占用。[管理本机搭配](初次使用指南.md#管理本机搭配) |
| 自己动手修改 | 调整卡面取景、语音、闪卡图层和蒙版，替换场地、主界面或主战者。一代主战者资源库需单独导入。[制作步骤](初次使用指南.md#自己制作模组) |
| 分享作品 | 可发布单卡或整合包，通过审核后公开。支持收藏、评论、回复和举报。也可[导出配置、与电脑互传或还原](初次使用指南.md#导出互传和还原)。 |

## 账号与故障处理

本机编辑无需注册。云测账号、作品和收藏未迁入正式服。注册时请阅读《用户协议》《用户隐私政策》和《境外处理告知》，登录后可在个人主页的 **账号设置** 中重读。账号与在线内容在日本横滨处理。

导入大背景会临时占用存储空间。写入前请退出游戏，保持 Shizuku 运行。遇到目录无法读取、导入失败或还原问题，先看[常见问题](初次使用指南.md#常见问题)。可通过 **设置 → 导出错误日志** 获取诊断信息。[反馈问题](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android/issues)时请说明机型、系统版本、工坊版本和复现步骤，遮去个人信息。

## 开发与致谢

[安卓构建与验证](docs/Android.md) · [v1.1.1 历史下载](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier/releases/tag/v1.1.1)

感谢 [@YoisakiKnd](https://github.com/YoisakiKnd) 贡献 Rust 核心。第三方许可见 [vendor](android_app/vendor/)、[音频组件](android_app/assets/audio-licenses/)、[Spine](shared/hero1223/LICENSE) 和 [UnityPy](shared/lib/unitypy-1.25.4.dist-info/licenses/LICENSE)。
