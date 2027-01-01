# FreeForm · 自由小窗

FreeForm 是一款面向原生及类原生 Android 系统的多任务增强模块。基于 Android 原生自由窗口机制，FreeForm 提供 HyperOS 与 Flyme 两套小窗交互方案，支持在全屏、小窗、迷你小窗与分屏之间切换。

[下载最新版本](https://github.com/wushidia/AOSPFreeForm/releases/latest) · [查看更新日志](https://github.com/wushidia/AOSPFreeForm/releases)

## 主要功能

- **自由小窗**：支持多个应用同时悬浮运行。拖动窗口即可调整位置，还可以分别设置窗口大小和窗内内容的显示比例。
- **迷你小窗**：将应用缩小悬浮，单击恢复小窗，双击切换至全屏。暂时不用时，可将窗口拖至屏幕边缘收纳。
- **侧边栏**：从屏幕边缘向内滑动，快速打开常用应用。支持自定义应用排序，横屏和竖屏可分别设置侧边栏的位置。
- **手势轮盘**：从屏幕底角滑出轮盘，滑向应用图标后松手即可打开小窗。支持多层轮盘与独立振动反馈。
- **通知小窗**：下拉悬浮通知，或点击通知栏中的小窗按钮，即可在当前页面上方查看和回复消息。
- **轻量打开**：分享内容或调用其他应用登录时，可自动以小窗打开目标应用，完成操作后继续使用原来的应用。
- **多任务联动**：通过上滑手势或最近任务菜单打开小窗，也可使用快捷设置中的「迷你小窗」磁贴将当前应用缩小悬浮。
- **双主题交互**：HyperOS 与 Flyme 各有一套窗口布局、操作手势、收纳方式和过渡动画，可在设置中切换。

## 系统支持

- Android 16、Android 17
- AOSP Launcher3、Pixel Launcher
- 支持 libxposed API 102 的 LSPosed 框架
- 支持模块热重载

## 安装与启用

1. 从 [Releases](https://github.com/wushidia/AOSPFreeForm/releases/latest) 下载并安装 APK。
2. 在 LSPosed 中启用模块，勾选系统框架、系统界面（SystemUI）和设备使用的系统桌面（Launcher3 或 Pixel Launcher）。
3. 首次启用后重启设备，打开模块确认激活状态，选择小窗主题并设置常用应用。
