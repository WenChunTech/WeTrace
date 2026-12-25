# 微迹 WeTrace

> 把聊天记录，留在自己手里。

微迹（WeTrace）是一款面向 **已 root 的 Android 手机** 的本地微信聊天记录检索、归档与导出工具。它通过 `su` 以只读方式复制微信的 `EnMicroMsg.db` 快照，在应用私有目录内完成解密与索引，提供会话浏览、全文搜索、联系人检索，以及 HTML / SVG / Excel / CSV / PNG 长图等多种格式的导出能力。

- 包名：`com.wetrace.app`
- 最低系统：Android 10（API 29）
- 技术栈：Kotlin、Jetpack Compose、Material 3、Navigation Compose、DataStore、SQLCipher for Android、Coroutines；媒体服务器为 Go（仅标准库）
- 官网：[https://wetrace.paas.cc.cd/](https://wetrace.paas.cc.cd/)
- 下载：[GitHub Releases](https://github.com/WenChunTech/WeTrace/releases/latest)（提供 APK 下载）

> **说明**：本仓库不包含解密相关实现，详见下文「开源范围与解密模块」。

## 功能特性

- **本机归档**：自动发现微信数据目录与账号，读取设备凭据并尝试自动解密；自动失败时支持手动输入 7 位口令。所有解密与导出只作用于应用私有目录中的快照副本，不会写入或修改微信原始数据库。
- **只读访问**：对微信目录仅执行 `stat`、`cat`、`od`、`cp` 等只读 / 复制操作；头像、图片、视频封面、表情等媒体通过 `su` 只读读取到内存并用 `LruCache` 缓存，不复制、不落盘。
- **会话列表**：展示消息数、会话数、时间范围与最近消息预览；支持未读角标、按最后消息时间排序、全部 / 群聊 / 私聊筛选；公众号与服务号折叠为独立入口；头像优先显示真实头像，缺失时回退渐变首字。
- **全局搜索**：
  - 聊天记录：300ms 防抖、关键词高亮、按消息类型（文本 / 图片 / 语音 / 视频 / 文件链接 / 其他）与时间范围（全部 / 近一周 / 近一个月 / 近三个月 / 近半年 / 今年 / 自定义）筛选、分页加载，并可将结果直接导出；点击结果可定位到会话中的对应消息并高亮。
  - 联系人：检索用户 / 群聊 / 公众号 / 服务号 / 其他，匹配备注、昵称、微信号、群名、拼音全拼与首字母。
- **聊天详情**：气泡式对话视图、日期分隔、群成员昵称、系统与撤回提示、向上分页加载历史消息；支持文本、图片（原图优先，回退缩略图与全屏缩放查看）、语音（内置 SILK v3 解码原生库）、视频（封面与全屏播放）、表情包、引用、小程序、链接、文件、聊天记录、红包等消息类型。
- **内置表情**：文本中的 `[微笑]`、`[裂开]`、`[666]`、`/::)` 等标记按本机微信表情映射渲染为图片；加密表情与 WXGF/HEVC 动图在完整构建中支持解密、解码与循环播放。
- **多格式导出**（导出所选会话，不按会话拆分）：
  - **HTML**：单文件响应式页面，支持深浅色、会话切换、关键词搜索与过滤；可选将非文本媒体上传到自建媒体服务器并使用远程地址渲染，离线时自动回退内嵌。
  - **SVG**：可缩放矢量长图，内嵌会话切换与关键词搜索脚本，可在浏览器中查看、缩放与打印。
  - **Excel (.xlsx)**：流式 OOXML 写出，包含「聊天记录」与「会话概览」工作表；不限制导出数据量，超长文本自动续行、超出工作表行数自动分表；可内嵌图片缩略图、视频封面与表情缩略图。
  - **CSV**：带 BOM 的 UTF-8 文件，RFC 4180 转义并防护公式注入。
  - **PNG 长图**：微信风格聊天长图，包含头像、气泡、内置表情、图片 / 视频封面 / 语音 / 文件 / 链接 / 小程序 / 引用等卡片；超长内容自动分页，页数不设上限。
- **导出预览与导出中心**：导出前可预览 HTML / SVG / PNG / Excel / CSV 的生成效果（预览不写入下载目录、不上传媒体）；导出记录支持打开、分享、在文件夹中打开、清除记录或删除记录与文件。
- **后台上传**：开启后台上传后，正式导出由前台服务在后台执行并显示进度通知，离开应用也可继续完成。
- **隐私保护**：`allowBackup=false`，排除云备份与设备迁移；聊天文本永不上传；临时快照在导入完成或失败后删除；归档明文仅保存在应用私有目录。

## 开源范围与解密模块

本仓库仅开源应用框架、界面、导出引擎与媒体服务器等部分。**解密相关实现不随仓库分发**，具体包括：

- 数据库解密与口令派生（`SqlCipherDecryptor`、`CredentialParser`）
- 加密表情解密与 WXGF / HEVC 解码（`EmojiCrypto`、`HevcAnnexB`、`WxgfDecoder`）
- 对应的单元测试与测试样本（`app/src/privateTest/`）
- 合成演示库生成脚本与加密演示样本

仓库通过 `.gitignore` 忽略以下本地私有路径：

```text
app/src/private/
app/src/privateTest/
tools/generate_demo_assets.py
app/src/debug/assets/demo/snapshot.db*
app/src/debug/assets/demo/KeyInfo.bin
app/src/debug/assets/demo/auth_info_key_prefs.xml
app/src/debug/assets/demo/system_config_prefs.xml
app/src/debug/assets/demo/media/emoji/
```

`app/build.gradle.kts` 会自动判断本地是否存在 `app/src/private/`：

- **存在私有模块**（完整本地开发）：编译 `app/src/private/` 中的实现，并额外运行 `app/src/privateTest/` 中的解密相关测试（共 85 项单元测试）。
- **不存在私有模块**（公开仓库直接构建）：自动改用 `app/src/stub/` 中的占位实现，项目可正常编译、lint 与运行（68 项单元测试通过）；此时导入归档会提示「当前构建未包含数据库解密模块」，加密表情会回退为占位文本。

因此，克隆本仓库后可以直接构建并体验界面、搜索、导出与媒体服务器等全部开源功能；如需完整的微信数据导入能力，请使用 GitHub Releases 发布的安装包，或自行实现解密模块并放入 `app/src/private/`。

## 项目结构

```text
app/src/main/java/com/wetrace/app/
├── data/
│   ├── db/          # 消息解析、明文数据库查询（ChatDatabase）与解密异常定义
│   ├── export/      # HTML / SVG / XLSX / CSV / PNG 导出器、ExportMediaStore、AvatarStore
│   ├── media/       # MediaRepository：媒体只读读取与内存缓存、内置表情映射
│   ├── model/       # 数据模型
│   ├── prefs/       # DataStore 归档、导出历史与媒体服务器配置
│   ├── remote/      # 媒体服务器配置、上传客户端（SHA-256 去重、熔断、连接测试）
│   ├── repository/  # 导入管线 ArchiveRepository
│   └── source/      # root 只读访问、微信目录发现与凭据读取
├── di/              # 手动依赖容器
├── ui/              # Compose 页面、组件、主题与 ViewModel
└── util/            # 时间与展示格式化
app/src/stub/        # 开源构建使用的解密模块占位实现
app/src/private/     # 本地私有解密实现（不纳入版本控制）
app/src/debug/       # 调试版演示数据入口与合成媒体资源
app/src/release/     # 正式版禁用演示数据
app/libs/silkdecoder.aar  # SILK v3 语音解码原生库
server/              # Go 媒体服务器（上传与预览接口，仅标准库）
```

## 构建与运行

环境要求：JDK 17+、Android SDK Platform 37、Android Gradle Plugin 9.5.3、Gradle 9.9.4（随 Wrapper 提供）。未设置 `ANDROID_HOME` 时，请在项目根目录创建 `local.properties` 并写入 `sdk.dir=/path/to/Android/sdk`。

```bash
# 调试版
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 发布版（R8 压缩与资源收缩）
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

- Debug APK：`app/build/outputs/apk/debug/app-debug.apk`
- Release APK：`app/build/outputs/apk/release/app-release.apk`
- 当前两个构建共用调试签名，便于覆盖安装；正式分发前请替换为自己的 release 签名。

### 代码质量检查

```bash
./gradlew :app:testDebugUnitTest   # JVM 单元测试
./gradlew :app:lintDebug           # Android Lint（当前无告警）
./gradlew :app:assembleDebug       # 编译验证（无 Kotlin 编译警告）
```

- 完整私有构建：85 项单元测试（含解密、口令派生、表情解码相关测试）。
- 公开仓库构建：68 项单元测试（不含私有测试）。
- Go 服务器测试：`cd server && go vet ./... && go test ./...`。

## 媒体服务器（可选）

`server/` 是一个仅依赖 Go 标准库的轻量媒体服务器，用于在导出 HTML / SVG / Excel 时托管二进制非文本媒体（头像、图片、表情、语音、视频、文件附件等），按 SHA-256 去重存储并支持 `Range` 播放。**聊天文本不会上传**，服务器可在应用设置中修改或关闭。

```bash
cd server
go vet ./... && go test ./...
WETRACE_ADDR=:8080 WETRACE_DATA_DIR=./data WETRACE_TOKEN=your-token go run .
```

| 接口 | 说明 |
| --- | --- |
| `POST /api/upload` | 上传二进制媒体（原始请求体或 `multipart/form-data`），按 SHA-256 去重；空内容 400、超限 413、非二进制 415、令牌错误 401 |
| `GET/HEAD /preview/{id}[.ext]` | 内联预览（`?download=1` 转为附件），支持 Range、ETag 与长缓存 |
| `GET/HEAD /files/{id}[.ext]` | 导出文件中使用的只读文件地址 |
| `GET /api/files/{id}` | 查询文件元数据 |
| `GET /api/health` | 健康检查（App 的「测试连接」与导出前探测使用） |
| `GET /` | 浏览器预览页 |

配置项：`WETRACE_ADDR`（默认 `:8080`）、`WETRACE_DATA_DIR`（默认 `./data`）、`WETRACE_PUBLIC_BASE`（留空按请求 Host 生成）、`WETRACE_TOKEN`（上传鉴权，读取始终公开）、`WETRACE_MAX_MB`（默认 1024，合法范围 1~1024）。详见 [`server/README.md`](server/README.md)。

## 已验证范围与已知限制

- 已在 Android 10+ 模拟器与 OPPO 真机（微信 8.0.80）验证：导入、会话列表、搜索定位、聊天详情、图片 / 视频 / 语音 / 表情展示、HTML / SVG / Excel / CSV / PNG 导出、媒体服务器上传与后台上传。
- 导出文件位置为系统「下载」目录下的 `WeTrace` 子目录（`Download/WeTrace`）。
- 仅支持已 root 的 Android 设备；未 root 设备可使用调试版内置演示数据体验界面与导出。
- 微信版本更新可能改变数据库结构或媒体目录布局，导入前建议先完全退出微信以获得一致的快照。
- 本应用仅供备份与检索本人设备上的合法数据，请遵守当地法律法规及微信服务条款；与腾讯公司无关，微信为腾讯公司商标。

## 相关文档

- [`server/README.md`](server/README.md)：媒体服务器接口与部署说明
