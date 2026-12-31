**[下载 APK](DLNA-Music-Player-v2.3.apk)**

# DLNA Music Player v2.3

安卓 DLNA 音乐播放器，把手机里的高码率音乐原文件直推到 DLNA 渲染器播放，尽量绕开安卓系统二次解码（SRC），保原汁原味。为 HIFIMAN HE6 WiFi 等 DLNA 渲染器而做，也可用于其他支持 DLNA/UPnP AVTransport 的设备。

> ⚠️ **测试机为联想手机。** 本软件主要在联想手机上测试开发，其他型号手机/平板如有问题（搜不到设备、播放卡顿、界面异常等），请反馈（可在 GitHub Issues 留言，注明手机型号、安卓版本和问题现象），以便适配修复。

## 已实现

- 选整个专辑文件夹，生成专辑列表和播放列表，不用一首一首选；上一首 / 下一首
- 横竖屏布局：横屏左播放器右列表，竖屏上播放器下列表
- 专辑封面显示（文件内嵌封面 / 同文件夹封面图）
- 原文件直推 FLAC / WAV / DSD 等高码率文件：手机只做 HTTP 文件服务器原样伺服文件，渲染器自己拉文件、自己解码
- 系统音频捕获投放模式：把其他音乐 app 的声音捕获后推到渲染器
- 进度条拖动（DLNA Seek）、音量键控制渲染器音量
- 封面下小字显示原生格式、比特、赫兹、kbps 和推流信息
- 右上角问号帮助页：搜不到设备、授权、进度、DSD 等连接问题

## DSD 说明

- 路线：裸 DSD 流优先（剥 DSF/DFF 容器，bit 原样）→ DoP 打包 → PCM 逐档兜底，界面明说当前方式
- v2.3 做了 DSD 卡顿修复（大缓冲 / 预缓冲 / 单活流 / 断流自动恢复）
- **DSD 播放仍可能卡顿，正在真机实测优化中；不宣称 DSD512 已完美直推**
- 不同 DLNA 渲染器对 Seek、DSD 裸流 / DoP 的支持差异较大，效果视设备固件而定
- 首次试听 DSD 先调低音量，出噪声立刻停止

## 界面图

![界面图 1](screenshots/screenshot-1.svg)

![界面图 2](screenshots/screenshot-2.svg)

![界面图 3](screenshots/screenshot-3.svg)

## 安装

下载 APK 到安卓手机/平板，点开安装（允许未知来源）。与渲染器连同一 WiFi，打开 app 搜索设备即可。

## 源码与构建

纯 Java、无第三方库。源码在 `app/src/main/java/com/coach/he6dlna/`，`build.sh` 为手动 aapt2 + d8 + apksigner 编译脚本（需 JDK 17 + Android 平台/构建工具，无 Gradle）。

详细版本记录与限制见 `说明.md`。未保证所有渲染器兼容。

## 许可

MIT
