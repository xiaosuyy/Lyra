# Lyra

[English](README.md)

[![Downloads](https://img.shields.io/github/downloads/xiaosuyy/Lyra/total?label=downloads&color=2ea44f)](https://github.com/xiaosuyy/Lyra/releases)
[![Release](https://img.shields.io/github/v/release/xiaosuyy/Lyra?display_name=release&label=release&color=ff2d55)](https://github.com/xiaosuyy/Lyra/releases/latest)
[![Last Commit](https://img.shields.io/github/last-commit/xiaosuyy/Lyra/main?label=last%20commit&color=007aff)](https://github.com/xiaosuyy/Lyra/commits/main)
[![License](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

<p align="center">
  <img src="docs/icon.png" width="128" alt="Lyra 图标" />
</p>

<p align="center">
  使用 Kotlin + Jetpack Compose 构建的原生 Android 音乐播放器
</p>

> [!IMPORTANT]
> **本项目仍处于开发阶段。** 核心功能持续完善中；在线接口与不同系统版本仍可能带来兼容性变化。

> 本项目为非官方开源项目，与任何内容提供方不存在隶属、合作或授权关系。

## 当前版本：1.2.2

`1.2.2`（2026-12-16）为播放修复版：在线播放恢复、显示与实际播放一致、封面与下载修复。详见 CHANGELOG.md。

- 下载与完整更新日志：[GitHub Releases](https://github.com/xiaosuyy/Lyra/releases/tag/1.2.2)
- 版本历史：[CHANGELOG.md](CHANGELOG.md)

> [!WARNING]
> 在线内容由用户自行配置并依赖外部接口，无法保证任意配置长期可用。遇到问题可在“设置 → 关于”导出日志排查；日志可能包含账号状态、歌曲信息与请求地址，分享前请自行检查。

## 项目说明

Lyra 是原生 Android 音乐播放器，目标不是 WebView 套壳，而是尽可能使用 Android 原生能力实现完整的听歌体验：

- 使用 **Kotlin + Jetpack Compose** 构建界面与交互；
- 使用 **AndroidX Media3** 实现播放、后台音频与系统媒体会话；
- 多账号与在线曲库、本地音乐、歌词、下载与同步统一管理；
- 平台增强功能通过标准系统能力实现，不支持时自动降级。

Root 权限不是应用正常运行的必要条件。

## 当前已实现

### 账号与曲库

- 多账号登录与账号隔离，登录态加密持久化；
- 在线曲库搜索：歌曲、歌单、专辑、艺人与播客；
- 我喜欢的音乐、用户歌单、最近播放；
- 创建歌单、添加/移除歌曲；
- 排行榜、每日推荐与个性化推荐；
- 播客分类、订阅与节目详情；
- 云端文件读取、搜索、上传、播放与删除；
- 单曲/集合多选下载、音质选择、离线歌词、自动缓存、暂停/恢复；
- 本地库按歌曲、艺术家、专辑和文件夹浏览；
- 音乐库全局搜索。

### 播放器

- 底部播放条与两套全屏播放器外观；
- 播放队列、下一首播放、队列排序；
- 后台播放、系统媒体控制与锁屏信息；
- 封面与动态取色背景；
- 双播放器预载、淡入淡出切歌与过渡规划；
- 十段均衡器、预设与睡眠定时；
- 展开/收回动画与横屏播放器；
- 歌词画中画与悬浮歌词；
- 播放设备选择（扬声器、蓝牙、有线/USB 输出）；
- 局域网设备间的控制、投放、传输与一起听。

### 音质

- 多档音质可选，实际可播放音质由歌曲资源、账号权益与地区决定；
- 目标音质不可用时自动降级，并显示实际播放音质；
- 当前内容不可用时可从其他可用渠道获取完整音频（需在设置中开启）。

### 歌词

- 逐行与逐字歌词、翻译与注音；
- 当前行跟随、滚动、焦点与颜色过渡；
- 间奏倒计时、点击跳转与长按分享；
- 多种动态歌词构图与横屏歌词；
- 系统媒体歌词与独立歌词通知。

### 同步与数据

- 数据同步按账号隔离，换号需确认，不串号；
- 本地备份导出/导入，导入前自动留底；
- 本地歌单不参与云同步，可用备份迁移；
- 更新包完整性与签名校验；
- 日志脱敏导出。

### 其他

- 一起听房间：创建、加入、成员与队列同步；
- 联系人、会话与站内分享；
- 听歌识曲：麦克风与系统音频识别；
- 首次启动引导、应用内更新日志与日志查看；
- 内容功能开关、页面排序与设置重置；
- 用户可导入自定义解析脚本，在受限运行时中解析播放地址。

## 技术栈

| 用途 | 实现 |
| --- | --- |
| UI | Kotlin + Jetpack Compose |
| 导航 / 生命周期 | AndroidX Navigation / Lifecycle |
| 音频播放 | AndroidX Media3 |
| 系统媒体控制 | MediaSession / MediaSessionService |
| 网络请求 | OkHttp |
| 图片 / 封面加载 | Coil 3 |
| 异步任务 | Kotlin Coroutines |
| 玻璃 / 背景效果 | 原生 Backdrop 实现 |

## 运行环境

- Android 8.0（API 26）或更高版本；
- Android SDK 37；
- JDK 17；
- Gradle 9.5.0；
- 推荐使用当前版本 Android Studio 打开 `android/` 目录。

部分视觉能力仅在较新的 Android 版本上可用；旧版本会使用降级样式。

## 本地构建

1. 克隆仓库：

   ```bash
   git clone https://github.com/xiaosuyy/Lyra.git
   cd Lyra
   ```

2. 使用 Android Studio 打开 `android/` 目录，安装 Android SDK 37 并确保使用 JDK 17。

3. 也可以直接使用 Gradle 构建 Debug APK：

   ```bash
   cd android
   ./gradlew :app:assembleDebug --no-daemon --max-workers=2 --stacktrace
   ```

4. 构建产物位于：

   ```text
   android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
   android/app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk
   ```

## Release 签名验证

正式 APK 使用项目发布证书签名。证书 SHA-256 指纹为：

```text
DF:CC:A9:86:5B:87:A4:02:D3:41:98:5A:48:EB:13:2B:D8:67:9D:FA:6D:9D:50:2F:36:5D:D1:62:10:A5:EB:E9
```

可使用 Android SDK Build Tools 验证：

```bash
apksigner verify --verbose --print-certs Lyra-1.2.2.apk
```

## 项目结构

```text
.
├── android/
│   ├── app/
│   │   └── src/main/
│   │       ├── kotlin/com/lladlam/melox/
│   │       │   ├── core/          # 账号、网络、音质、歌词、音乐库模型
│   │       │   ├── playback/      # 播放服务与播放资源解析
│   │       │   ├── platform/      # 平台适配
│   │       │   └── ui/            # 页面、播放器、音乐库、玻璃效果
│   │       └── res/
│   ├── build.gradle.kts
│   └── settings.gradle.kts
├── .github/workflows/             # CI / Release
├── LICENSE
└── README.md
```

## 开源项目与特别鸣谢

本项目主体代码按照 GPLv3 发布；直接使用或随附的开源组件分别遵循其自己的许可证，GPLv3 不会替代第三方组件原有许可证。以下为随附代码与主要依赖的署名：

- 上游开源项目 [youshen2/MeloX](https://github.com/youshen2/MeloX)（GPLv3）——界面与业务逻辑的主要来源；
- AndroidX / Jetpack Compose、AndroidX Media3（Apache License 2.0）；
- 预编译音频解码组件（GPL-3.0），用于旧设备上的软件解码回退；
- Coil、OkHttp、kotlinx.coroutines、ZXing（Apache License 2.0）；
- 随附的目录解析模块（GPL-3.0），位于 `android/innertube/`；
- 流地址解析库（GPL-3.0）；
- 本地推理运行时（MIT），用于歌词对齐；
- 脚本运行时（遵循其 wrapper 与引擎许可证），用于自定义解析脚本的隔离运行；
- 玻璃效果组件及其示例适配（遵循其许可证）；
- 字体授权说明见 [SF-Pro-NOTICE.md](docs/SF-Pro-NOTICE.md)；正文默认使用系统字体，可选字体按需下载、不打包进安装包。

## 贡献指南

欢迎贡献。反馈问题请优先提交 Issue，并附上截图与日志；贡献代码请向 `contributor` 分支提交 Pull Request，并附实机录屏或截图证明功能可用。

以下情况不予采纳：与音乐/体验无关的功能、违反法律法规的内容、破坏性更改。

## 免责声明

本项目出于学习、研究与开源交流目的开发。

- 本项目不以绕过付费、版权、地区限制或服务限制为目标；
- 使用者应自行遵守所在地法律法规、所用服务的条款以及音乐内容的版权要求；
- 外部接口可能发生变化，开发者不保证持续可用；
- 本项目按许可证所述不提供任何担保，使用风险由使用者自行承担。

## 许可证

主体代码按照 **GNU General Public License version 3（GPLv3）** 发布，完整条款见 [LICENSE](LICENSE)。

复制、修改或分发本项目时，请遵守 GPLv3 关于源代码提供、版权声明、修改说明以及同许可证分发等要求。

## 赞助致谢

感谢以下朋友的赞助与支持！

| 赞助者 | 赞助金额 |
| --- | --- |
| 用户\_26d40 | CNY 50 |
| 用户\_aec4c | CNY 6 |
| Bai | CNY 5 |
| 中末 | CNY 8.88 |
| 用户\_361ef | CNY 20 |
| 用户\_f8b67 | CNY 12.24 |
| 清风与黑糖C | CNY 18 |

第三方代码、库、资源与模型继续适用各自的许可证。各贡献者保留其对应贡献的版权。
