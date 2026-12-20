# 浮读 · FloatRead

本地优先的悬浮文件阅读器：**Android 全局悬浮小窗 + Windows 置顶小窗**。  
在微信、QQ 或任何应用上方开一个可以拖动、缩放的小窗读文件；同一 Wi-Fi 下手机和电脑可以像「文件传输助手」一样互传文件，并带上阅读进度、整篇笔记和气泡批注。

> 视觉采用暖纸编辑风，参考了 [awesome-design-md](https://github.com/VoltAgent/awesome-design-md) 中的 Claude / Anthropic 类设计语言。

![书库](docs/images/desktop-library.png)
![局域网互传](docs/images/desktop-transfer.png)
![PDF 阅读与笔记](docs/images/reader-notes.png)

*截图为开发时用演示数据截取。*

## 功能

### 阅读
- 支持 PDF、DOCX、XLSX / XLS / CSV、PPTX、EPUB、TXT、Markdown、图片与常见文本文件。
- PDF：连续滚动、缩放、翻页、文字选择、搜索、进度记忆。
- Word / Excel / PowerPoint / EPUB：同一套渲染内核在手机和电脑上运行。
- 阅读进度按文件自动保存：PDF 记页码，其他文件记滚动比例（表格还记当前工作表）。
- 书库显示最近文件；「继续阅读」卡片记录上次打开的文件。
- 笔记：每个文件独立笔记，自动保存，可引用阅读区中选中的文字。
- 气泡批注：在正文中选中文字后点「添加批注」，固定在选中位置右上角；一个文件可有多条，点气泡或悬停可查看，支持编辑、删除。手机和电脑共用数据，并随局域网互传同步。

### 悬浮窗
- **Android**：全局悬浮窗通过系统「显示在其他应用上层」权限覆盖任意 App；可拖动、缩放、收起为悬浮球、展开全屏。标题栏有「选字」模式，进入后可选中文字，并用标题栏的「复制/完成」或选区旁的「添加批注」。
- **Windows**：置顶阅读窗口（阅读工具栏的图钉按钮或 `Ctrl+T` 切换置顶，`F11` 全屏），可以自由调整大小。
- 悬浮窗内可直接搜索、选中、复制、记笔记和添加气泡批注。

### 局域网互传
- 同一 Wi-Fi 下自动发现对方设备，首次配对需要对方确认。
- 手机发送 / 电脑发送、文库发送 / 发送本机文件。
- 文件按 SHA-256 去重；传输时附带阅读进度、整篇笔记和气泡批注，较新的进度会合并，批注按条合并。
- 无账号、无云端，文件不经过任何服务器；路由器阻断广播时可输入 IP 手动连接。
- 协议：TCP `42800`（HTTP API）+ UDP `42801`（局域网发现）。

### 隐私
- 阅读、转换、渲染全部在本机完成。
- 书库、进度、笔记、批注只保存在本机：
  - Android：应用私有目录；
  - Windows：`%APPDATA%\FloatRead`。
- 局域网互传仅在本机网络中进行；传输是明文 HTTP，请只在可信网络内使用。

## 下载

发布版本见 [GitHub Releases](https://github.com/dirt6/FloatRead/releases)：

- `FloatRead-1.0.4.apk`：Android 8.0+，自签名 release 构建，安装时允许未知来源。
- `FloatRead-Windows-x64-1.0.4.zip`：Windows 11 64 位便携版，解压后运行 `FloatRead.exe`。
  - 未进行代码签名，首次启动可能出现 SmartScreen 提示（更多信息 → 仍要运行）。
  - 首次启动请允许 Windows 防火墙的「专用网络」，否则手机无法发现电脑。

详细的安装、权限和操作步骤见 [docs/USER_GUIDE.zh-CN.txt](docs/USER_GUIDE.zh-CN.txt)。

## 从源码运行

### Android

环境：JDK 17、Android SDK Platform 34（`ANDROID_HOME` 或 `android/local.properties`），Gradle 8.10.2。

```bash
cd android
./gradlew :app:assembleDebug
```

Release 构建需要自己的签名（以下从仓库根目录执行）：

```bash
cp android/keystore.properties.example android/keystore.properties
# 编辑 android/keystore.properties，指向你的 jks 密钥
cd android
./gradlew :app:assembleRelease
```

说明：
- `compileSdk = 34`，`minSdk = 26`，`targetSdk = 34`。
- 默认的发布签名使用 debug 签名（当 `keystore.properties` 不存在时），仅用于本地测试。
- 如果是在 **Linux ARM64** 主机上编译：Google 的 x86_64 AAPT2 不能直接运行，需要安装 ARM64 `aapt2` 并在用户级 Gradle 配置中覆盖：
  ```properties
  # ~/.gradle/gradle.properties
  android.aapt2FromMavenOverride=/usr/bin/aapt2
  ```
  Ubuntu 24.04 的 `aapt` 包提供的是较旧的 ARM64 AAPT2，因此本项目使用 `compileSdk 34`，`aapt2FromMavenOverride` 不要提交到仓库。

### Windows / 桌面端

环境：Node.js 20+、Electron 45.8.2（`package.json` 中已声明开发依赖）。

```bash
cd desktop
npm install
npm start
```

开发时 `desktop/main.js` 会自动从仓库根目录的 `shared/` 读取阅读器资源。打包便携版时：
1. 将当前目录的 `shared/` 复制到应用包的 `resources/app/shared/`；
2. 将 `desktop/` 下除 `node_modules` 外的文件放入 `resources/app/`；
3. 使用 Electron 45.8.2 的 `win32-x64` 运行时，把 `electron.exe` 重命名为 `FloatRead.exe`；
4. 可选的图标与版本信息可以用纯 JS 的 `resedit` 写入。

阅读窗口的本地页面由 `desktop/lib/reader-server.js` 在 `127.0.0.1` 随机端口提供；它只监听本机回环地址，不会暴露给局域网。局域网互传是另一个端口（`42800`）。

## 项目结构

```
android/                 Android 应用（Kotlin / Jetpack Compose + WebView 悬浮服务）
  app/src/main/java/...  Store、阅读服务、局域网互传、书库 UI
shared/reader/           手机和电脑共用的阅读内核与第三方渲染库
desktop/                 Windows/桌面端（Electron）
  lib/library.js         书库、去重、进度/笔记
  lib/sync.js            配对、UDP 发现、文件上传下载
  lib/reader-server.js   仅本机回环的阅读页面与文件服务
  renderer/              书库 / 传送 / 设置界面
  preload-main.js        主窗口安全桥
  preload-reader.js      阅读窗口桥 + 笔记面板 + 批注桥 + 图钉按钮
samples/                 用于手动测试的 PDF / DOCX / XLSX / PPTX / EPUB 等样例
docs/                    使用说明、截图
```

### 渲染实现

- PDF：pdf.js（`pdf_viewer` 组件，自建工具栏/搜索/笔记入口）
- DOCX：mammoth.js
- XLSX / XLS / CSV：SheetJS
- PPTX：pptx-preview（版式复杂时回退为纯文本提取）
- EPUB：JSZip 解析章节、图片，连续滚动
- TXT / Markdown / 代码文本：marked 与轻量文本渲染
- 图片：原生 `<img>` 显示
- 批注：PDF 使用页码与页内相对坐标；HTML 类文档使用 DOM 文本路径并带引用文字回退。气泡不写入正文 DOM，单独覆盖在阅读页上。

## 已知限制

- 旧版 `.doc` / `.ppt` / `.wps` / `.dps` 不支持（请先另存为 `.docx` / `.pptx`）。
- 扫描版 PDF 只有图像，不能搜索，也不做 OCR。
- 图片没有文字层，不能添加文字批注；扫描版 PDF 同理。
- PPTX 是纯前端预览，复杂动画、特殊图表、嵌入对象可能无法完整还原。
- Windows 包没有代码签名；需要手动允许 SmartScreen 和防火墙。
- 互传使用明文 HTTP，只适合可信局域网；没有云端中转、端到端加密或账号体系。
- 配对令牌保存在本机；清除应用数据后需要重新配对。

## 第三方组件

- Electron（MIT）
- pdf.js（Apache-2.0）
- mammoth.js（BSD-2-Clause）
- SheetJS / xlsx（Apache-2.0）
- JSZip（MIT 或 GPLv3）
- marked（MIT）
- pptx-preview（ISC）

各组件许可全文与声明见 `desktop/THIRD_PARTY_NOTICES.txt`、`shared/reader/vendor/pdfjs/LICENSE` 及各自包内文件。

## License

本项目代码采用 [MIT License](LICENSE)。
