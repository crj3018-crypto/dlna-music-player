# DLNA Music Player v2.3

安卓 DLNA 音乐播放器，为 HIFIMAN HE6 WiFi 等 DLNA 渲染器做：原文件直推（耳机自己解码，绕系统混音 SRC）+ 系统音频捕获投放两种模式。

## 功能
- 文件夹选专辑生成播放列表，上一首/下一首，横竖屏布局（竖屏上播放器下列表，横屏左播放器右列表）
- 封面显示（内嵌图/同文件夹封面），封面下两排小字：原生格式/比特/赫兹/kbps + 推流速率与采样播放形式
- 进度条可拖（DLNA Seek），音量键控制耳机音量，右上角「?」帮助页
- DSD：裸 DSD 流优先（剥 DSF/DFF 容器，bit 原样）→ DoP 打包 → PCM 逐档兜底，界面明说当前方式；首次试听先调低音量，出噪声立刻停止
- v2.3：DSD 卡顿修复（大缓冲/预缓冲/单活流/断流自动恢复）

## 安装
下载 `DLNA-Music-Player-v2.3.apk` 到安卓手机/平板，点开安装（允许未知来源）。与耳机连同一 WiFi，打开 app 搜索设备即可。

## 源码与构建
纯 Java、无第三方库。源码在 `app/src/main/java/com/coach/he6dlna/`，`build.sh` 为手动 aapt2+d8+apksigner 编译脚本（需 JDK17 + Android 平台/构建工具，无 Gradle）。

详细版本记录与限制见 `说明.md`。未保证所有渲染器兼容，DSD over DLNA 依设备而异。

## 许可
MIT
