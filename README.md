<p align="center">
  <img src="docs/icon.png" width="128" height="128" alt="笔问 PenAsk 图标" />
</p>

<h1 align="center">笔问 · PenAsk</h1>

<p align="center">
  <strong>面向安卓平板与手写笔的「悬浮球圈题问 AI」纯本地原生客户端</strong><br/>
  免 Root · 无自建后端 · 按需零耗电截屏 · 多轮追问 · 离线 KaTeX 数学公式渲染
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-11%2B%20(API%2030)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 11+" />
  <img src="https://img.shields.io/badge/Kotlin-2.1-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.1" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/License-MIT-blue?style=flat-square" alt="MIT License" />
</p>

---

## 目录

- [产品简介](#产品简介)
- [核心功能与亮点](#核心功能与亮点)
- [快速安装步骤（直接装 APK）](#快速安装步骤直接装-apk)
- [首次使用权限配置（含国产平板防坑指引）](#首次使用权限配置含国产平板防坑指引)
- [配置 AI 模型与 API Key（零门槛上手）](#配置-ai-模型与-api-key零门槛上手)
- [日常刷题操作指南](#日常刷题操作指南)
- [常见问题排查（FAQ）](#常见问题排查faq)
- [从源码本地构建（开发者）](#从源码本地构建开发者)
- [项目结构与技术栈](#项目结构与技术栈)
- [开源致谢与协议](#开源致谢与协议)

---

## 产品简介

在安卓平板（如荣耀平板 / 小米平板 / 华为 / OPPO / vivo / 三星等）使用 **享做笔记、云记、Flexcil、荣耀笔记、WPS、PDF 阅读器或网课软件** 刷题时，遇到不会的数学、物理、化学或专业课题目：

> **点一下屏幕边缘的小悬浮球 → 用手写笔或手指原地框出题目 → 原地弹出可拖拽、可缩放、支持多轮追问的悬浮解答卡片 → 离线流式渲染带 LaTeX 公式的分步推导。**

全程**不切换 App、不打断记笔记思路、平时零录屏零后台耗电**，且为**纯本地无后端客户端**——所有题图、多轮对话与加密后的 API Key 均仅保存在你的本机，发题时由设备直连你自行配置的模型官方接口，零中转、零加价、零统计 SDK。

---

## 核心功能与亮点

### 1. 零耗电按需截屏与 1:1 无偏移框选
- 基于 Android 11+ 原生 `AccessibilityService.takeScreenshot()` 按需单帧抓取；无障碍配置关闭了所有事件订阅与界面节点读取，待机 CPU 占用近似 0%。
- 截屏前自动隐藏悬浮球并等待 VSync 帧合成完成，确保截出的题图中**不出现悬浮球残留**。
- 全屏框选层采用 `TYPE_ACCESSIBILITY_OVERLAY` 并结合 `getLocationOnScreen()` 与异形屏适配，实现横屏、竖屏与状态栏/挖孔屏下的 **1:1 像素精准裁剪**。
- 原生优化手写笔（`TOOL_TYPE_STYLUS`）落点准星与防掌压误触，松手可拖拽四角微调，支持「重选 / 全屏 / 取消」以及「松手直接弹出提问」极速模式。

### 2. 为平板笔记党打磨的悬浮交互
- **防误触侧滑返回手势**：悬浮球主动注册 `SystemGestureExclusionRects` 与内侧隐形抓握区，横竖屏独立记忆停靠位置，闲置 3 秒自动贴边半隐藏，避开 MagicOS 等系统的屏幕左右边缘返回手势。
- **边看解答边记笔记（点击外部穿透）**：悬浮卡片默认承载在 `TYPE_APPLICATION_OVERLAY` 防止遮挡软键盘；点击卡片外部**不会关闭卡片**，触控直接穿透到底层笔记 App，同时自动收起软键盘并释放焦点，返回键绝不卡死；再次点击卡片输入框立即恢复打字与手写转文字。
- **软键盘智能避让**：监听 `WindowInsetsCompat.Type.ime()`，键盘弹出时卡片自动上移或暂缩高度，不遮挡输入框与发送按钮。

### 3. 多轮追问 + 卡片锁定 + 平铺历史记录
- **多轮上下文追问**：同一张悬浮卡片内可无限连续追问，自动保留前序全部问答与首轮题图上下文，离线 WebView 按轮次增量差分渲染，历史轮次公式不闪动。
- **不点 `+` 不离开当前卡片**：无论是收起卡片后再单击悬浮球，还是写笔记中途切换，都会原样回到当前悬浮卡片；只有点击卡片右上角 **`+` 十字按钮** 时，才自动归档当前卡片并创建全新悬浮卡片。
- **平铺历史卡片墙**：点击卡片右上角 **「历史」**，所有已保存的对话以 2 列网格排开（含缩略题图、提问标题、解答摘要、轮数与时间）；点击任意一张即可查看保存的完整原图与全部多轮公式，并可继续追问或删除。

### 4. 多模型直连与完全离线公式渲染
- **双协议原生支持**：
  - **Google Gemini 原生协议**：`x-goog-api-key` 鉴权、`inline_data` 图片上传、`systemInstruction`、支持 **`⚡极速 / 🧠轻量 / 🔬深度`** 思考速度档位一键切换（实时展示思考流，防止 Gemini 2.5 Flash 静默长耗时超时，遇不支持参数自动回退重试）。
  - **OpenAI 兼容协议**：内置 **智谱 GLM、通义千问（DashScope）、DeepSeek、硅基流动、Kimi、豆包（火山方舟）、OpenRouter、局域网 Ollama / LM Studio** 及自定义中转站一键模板。
- **完全离线公式与代码排版**：本地打包 `markdown-it` + `KaTeX`（含 `mhchem` 化学方程式与本地 `woff2` 字体）+ `highlight.js`（浅/深色主题），WebView 开启 `blockNetworkLoads = true` 纯离线渲染，行内 `$...$` / `\(...\)`、独立 `$$...$$` / `\[...\]` 公式、矩阵与积分零乱码。
- **实用网络与安全工具**：一键拉取 `/models` 勾选加入、单模型首字延迟测速（ms）、IPv4 优先 DNS 防国内网络卡顿、可选 HTTP 代理（如 `127.0.0.1:7890`）、API Key 经 **Android Keystore（AES-256-GCM）** 本地加密存储并掩码展示。

---

## 快速安装步骤（直接装 APK）

### 系统要求
- **Android 11（API 30）及以上**（推荐安卓平板横屏搭配手写笔使用，同时完整兼容安卓手机）
- 无需 Root

### 安装步骤
1. 前往本仓库右侧的 **[Releases](../../releases)** 页面，下载最新版本安装包（如 `PenAsk-v1.0.1.apk`）；
2. 将 APK 传输到你的安卓平板或手机（或在平板浏览器中直接下载）；
3. 在文件管理中点击 `PenAsk-v1.0.1.apk` 进行安装：
   - 若系统提示「禁止安装未知来源应用」，点击「设置」允许当前文件管理器/浏览器安装应用即可；
   - 若国产系统弹出安全扫描提醒，选择「了解风险，继续安装」（本软件完全开源、无广告无统计，也可自行下载源码编译校验）；
4. 安装完成后桌面会出现 **暗夜笔尖光环** 图标，名称为 **「笔问」**。

> **升级提示**：所有正式 Release 安装包使用固定签名证书与相同包名 `com.screenask`，后续新版本直接覆盖安装即可，已配置的 API Key 与全部历史卡片会自动通过 Room 无损迁移完整保留。（注：若设备此前安装过早期 Debug 测试包，首次切换到正式签名版需先卸载旧测试包一次。）

---

## 首次使用权限配置（含国产平板防坑指引）

打开 **笔问** 首页，按界面清单依次开启 3 项权限：

### 1. 无障碍服务（必需）
- 点击首页 **「1. 无障碍服务 → 去开启」** → 进入系统「无障碍」→「已安装的服务」→ 找到 **「笔问（PenAsk）圈题截屏服务」** → 打开开关。
- **国产平板 / Android 13+ 遇到「受限设置（灰色无法开启）」怎么解决？**
  1. 打开系统 **设置 → 应用 → 应用管理 → 找到「笔问」**；
  2. 点击右上角 **三个点（⋮）** → 选择 **「允许受限设置」**（验证锁屏密码）；
  3. 再回到系统无障碍设置页，即可正常开启 **笔问** 无障碍服务。

### 2. 悬浮窗权限（强烈推荐）
- 点击首页 **「2. 悬浮窗权限 → 去授权」** → 允许「笔问」显示在其他应用上层。
- **原因**：开启后，悬浮提问卡片默认运行在 `TYPE_APPLICATION_OVERLAY` 层级，可避免在荣耀 MagicOS 等系统上悬浮窗遮挡系统输入法软键盘；同时首页保留了强制切换无障碍浮层的兼容开关。

### 3. 忽略电池优化（推荐）
- 点击首页 **「3. 忽略电池优化 → 去设置」** → 允许后台不受电池优化限制。
- 建议顺手在系统后台多任务界面给 **笔问** 上锁，防止平板息屏久放后系统自动清理导致悬浮球消失。

---

## 配置 AI 模型与 API Key（零门槛上手）

在 **笔问** 左侧栏点击 **「模型」**（竖屏在底部 **「模型与供应商」**），本软件自带 Key 零加价，按你的网络习惯任选其一即可：

### 方案 A：国内免 VPN 直连 + 免费看图（最推荐新手）— 智谱 AI
1. 打开 [智谱 BigModel 开放平台](https://bigmodel.cn/usercenter/proj-mgmt/apikeys)，手机号登录并在左侧 **「API Key」** 页面新建并复制密钥（免费视觉模型无需充值即可直接使用）；
2. 在笔问「模型」页点 **「+ 添加模型供应商」** → 顶部横滑一键套用 **「智谱 GLM」** 模板（Base URL 已填好 `https://open.bigmodel.cn/api/paas/v4`）；
3. 粘贴 API Key 保存；
4. 直接选用预置的免费视觉模型 **`GLM-4.6V-Flash`** 或 **`GLM-4V-Flash`** → 点 **「测速」** 看到 `✅ xxx ms` 即配置成功！

### 方案 B：国内免 VPN 直连高精看图解题 — DeepSeek / 通义千问 / 硅基流动
- **DeepSeek（原生看图 + 思考）**：在笔问点 **「+ 添加模型供应商」** → 套用 **「DeepSeek」** 模板填入 Key；官方 **DeepSeek-V4.1-Flash** 的正式 API 模型 ID 为 **`deepseek-flash`**（已预置并开启 👁️ 视觉输入，支持原生看图与思考流）；纯文本推理旗舰为 `deepseek-v4-pro`。
- **通义千问**：前往 [阿里云百炼控制台](https://bailian.console.aliyun.com/) 创建 API Key → 套用 **「通义千问（DashScope）」** 模板粘贴 Key → 选用 `qwen-vl-max-latest` 或点 **「一键拉取模型」** 勾选最新视觉模型。
- **硅基流动**：前往 [硅基流动控制台](https://cloud.siliconflow.cn/) 创建 API Key → 套用 **「硅基流动」** 模板 → 选用 `Qwen2.5-VL-72B` 等视觉模型。

### 方案 C：Google Gemini 原生协议（需平板具备访问 Google 网络环境）
1. 前往 [Google AI Studio](https://aistudio.google.com/apikey) 免费创建以 `AIza...` 开头的 API Key；
2. 在笔问「模型」页点 **「+ 添加模型供应商」** → 选用 **「Google Gemini（原生）」** 模板 → 粘贴 Key 保存（默认预填 `gemini-2.5-flash` / `gemini-2.5-pro`，也可点「一键拉取模型」）；
3. 确保平板已开启 VPN（未在代理分流中绕过「笔问」），或在笔问首页 **「可选 HTTP 代理」** 中填写本地代理端口（如 `127.0.0.1:7890`）；
4. 建议根据需求点击卡片底部的速度胶囊切换 **`⚡极速`**（1–2 秒直出）、**`🧠轻量`**（默认，带实时思考流）或 **`🔬深度`**。

> **关于纯文本模型（如 `deepseek-v4-pro`）**：纯文本接口本身不支持图片输入。笔问为保持安装体积轻量未内置离线 OCR，拍照圈题请优先选择模型名称前带 **👁️** 图标的视觉模型（如 `deepseek-flash`、`glm-4.6v-flash`、`qwen-vl-max-latest`、`gemini-2.5-flash`）；带 **📄** 图标的纯文本模型适合在新建空白卡片中直接打字追问或推导。

---

## 日常刷题操作指南

| 操作 | 触发方式 | 效果说明 |
| :--- | :--- | :--- |
| **首次圈题** | 单击屏幕边缘悬浮球 | 悬浮球自动隐藏 → 全屏冻结 → 用手写笔/手指拉框选题 → 点「确认提问」弹出悬浮卡片 |
| **多轮追问** | 在卡片底部继续输入或点快捷提示词 | 完整保留前序对话和首轮题图上下文，在同一张卡片中连续追问 |
| **边看边写笔记** | 直接用笔点卡片外部笔记区域 | 触控穿透到底层笔记 App、自动收起软键盘释放焦点，卡片保留可见不卡返回键 |
| **收起不离开** | 点卡片右上角 **「收起」** | 卡片缩回悬浮球，**不离开当前对话**；下次再单击悬浮球直接原样弹回当前卡片 |
| **新建悬浮卡片** | 点卡片右上角 **`+` 十字按钮** | 自动将当前卡片存入历史记录，并创建全新空白悬浮卡片（可点「📷 框选屏幕题目」或直接打字） |
| **查看历史记录** | 点卡片右上角 **「历史」** | 以 2 列卡片网格平铺展示全部已保存记录，点击任意一条立即还原原图与全部多轮公式并可继续追问 |
| **缩放与拖动** | 拖动卡片顶部灰色条 / 拖动右下角 `◢` | 自由移动卡片位置与调整宽高 |
| **放大核对原题** | 点击卡片内的题图缩略图 | 卡片内全幅放大核对是否截全，再点任意处返回 |
| **悬浮球快捷菜单** | 长按悬浮球 | 快速进入主界面、恢复当前卡片或暂时隐藏悬浮球 |

---

## 常见问题排查（FAQ）

- **Q：为什么选了 `GLM-4V-Plus` 提示「HTTP 429：余额不足」？**
  - `GLM-4V-Plus` 为智谱付费模型，免费使用请点击卡片底部的模型下拉框切换为 **`GLM-4V-Flash`**（或手动添加 `glm-4.6v-flash`）。
- **Q：为什么调用 Google Gemini 提示「连接服务器超时」？**
  - 请检查平板 VPN 是否已开启，并确认 VPN 的分流/白名单未绕过「笔问」；若使用本地代理端口（如 Clash / v2rayNG），可在首页填写 HTTP 代理（如 `127.0.0.1:7890`）。
- **Q：为什么调用 Gemini 2.5 Flash 等很久才出字？**
  - 请点击卡片底部模型旁的速度胶囊切换为 **`⚡极速`**（关闭思考预算，1–2 秒直出）或 **`🧠轻量`**（边思考边流式输出）。
- **Q：为什么某些网课视频或金融 App 页面提示无法截屏？**
  - 目标页面设置了系统级隐私防截屏标记（`FLAG_SECURE`），Android 系统底层禁止一切截屏接口读取此类窗口画面。
- **Q：这个软件有后端吗？我的 API Key 和题图安全吗？**
  - **完全没有后端服务器**。API Key 经 Android Keystore（AES-256-GCM）本地加密存盘，题图与历史记录仅存放在设备私有存储中，发题请求直连你自己填写的模型服务商。

---

## 从源码本地构建（开发者）

### 环境要求
- JDK 17 或 JDK 21
- Android SDK（`compileSdk = 35`、`build-tools 35.0.0`）
- Android Studio Ladybug / Meerkat 或命令行 Gradle Wrapper（内置 Gradle 8.11.1）

### 编译与测试命令
```bash
git clone https://github.com/herryjime/PenAsk.git
cd PenAsk

# 运行全部本地 JVM 单元测试（坐标映射、SSE 流式、OpenAI/Gemini 协议、多轮上下文、迁移校验）
./gradlew testDebugUnitTest

# 编译可安装 Debug APK（产物路径：app/build/outputs/apk/debug/app-debug.apk）
./gradlew assembleDebug
```

### 自动构建正式签名 APK（GitHub Actions）
仓库已配置 [`.github/workflows/release.yml`](.github/workflows/release.yml)，开启 R8 代码混淆与资源瘦身，自动运行单元测试、使用固定证书签名并把安装包与 SHA-256 校验文件发布到 GitHub Releases。

1. **生成一次永久签名证书（仅首次需要，务必本地妥善备份，切勿提交到仓库）**：
   ```bash
   # 生成 PKCS12 签名证书（有效期约 27 年）
   keytool -genkeypair -v \
     -keystore penask-release.jks \
     -storetype PKCS12 \
     -keyalg RSA \
     -keysize 2048 \
     -validity 10000 \
     -alias penask

   # 转为单行 Base64（macOS 自动复制到剪贴板；Linux 可将 pbcopy 改为 xclip 或直接输出）
   base64 -i penask-release.jks | tr -d '\n' | pbcopy
   ```
2. **在 GitHub 仓库配置 4 个 Secrets**（路径：**Settings → Secrets and variables → Actions → New repository secret**）：
   | Secret 名称 | 填写内容 |
   | :--- | :--- |
   | `KEYSTORE_BASE64` | 上一步生成的 `penask-release.jks` Base64 字符串 |
   | `KEYSTORE_PASSWORD` | 生成证书时设置的密钥库口令（Store Password） |
   | `KEY_ALIAS` | 证书别名（上面命令中为 `penask`） |
   | `KEY_PASSWORD` | 密钥口令（PKCS12 默认与 `KEYSTORE_PASSWORD` 相同） |
3. **触发自动构建与发版（二选一）**：
   - **网页一键发版**：进入仓库 **Actions → Release APK → Run workflow**，版本号可留空（自动读取 `app/build.gradle.kts` 中的 `versionName`）或手动填 `v1.0.1`；
   - **Git Tag 发版**：升级 `app/build.gradle.kts` 的 `versionCode` / `versionName` 后推送标签：
     ```bash
     git tag v1.0.2
     git push origin v1.0.2
     ```
4. **本地编译正式签名版（可选）**：在仓库根目录新建已被 `.gitignore` 忽略的 `keystore.properties`（包含 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`），运行 `./gradlew assembleRelease` 即可。

---

## 项目结构与技术栈

```text
app/src/main/
├── assets/web/                     # 完全离线前端资源（markdown-it + KaTeX + mhchem + highlight.js + woff2 字体）
├── res/
│   ├── mipmap-*/                   # 全密度自适应桌面图标（暗夜笔尖光环）
│   └── xml/
│       ├── accessibility_config.xml # canTakeScreenshot="true" + 零事件订阅
│       └── network_security_config.xml # 支持局域网 Ollama/LM Studio 明文 HTTP
└── java/com/screenask/
    ├── service/                    # ScreenAskAccessibilityService、OverlaySessionCoordinator
    ├── overlay/                    # FloatingBallController、CropOverlayView、AskPopupWindow（及 Host/Controller/Content/History/Overlays/Policies 子模块）
    ├── capture/                    # ScreenshotCapturer、BitmapCropper、ImageCompressor、OcrEngine
    ├── provider/                   # LlmProvider、SseParser、OpenAiCompatibleProvider、GeminiProvider、MultiTurnContextBuilder
    ├── data/                       # CryptoKeyStore（AES-GCM）、Room 2.7（Provider/ChatHistory）、HistoryRepository、SettingsDataStore
    ├── ui/
    │   ├── components/             # MarkdownWebView（ContextThemeWrapper + enableSlowWholeDocumentDraw）
    │   ├── providers/              # 供应商与模型配置页（模板/拉取模型/测速）
    │   └── theme/                  # Material 3 动态主题
    ├── MainActivity.kt             # 平板自适应 NavigationRail / 首页控制台
    └── ScreenAskApp.kt             # 轻量手动 DI 容器 AppContainer
```

---

## 开源致谢与协议

本项目 `app/src/main/assets/web/` 内离线打包了以下优秀开源前端库：
- [markdown-it](https://github.com/markdown-it/markdown-it) — MIT License
- [KaTeX](https://github.com/KaTeX/KaTeX) & [mhchem](https://github.com/KaTeX/KaTeX/tree/main/contrib/mhchem) — MIT License
- [highlight.js](https://github.com/highlightjs/highlight.js) — BSD-3-Clause License

本项目采用 [MIT License](LICENSE) 开源，欢迎自用与二次开发。
