# 微迹媒体服务器（wetrace-server）

一个只依赖 Go 标准库的轻量媒体服务器，用于保存微信聊天记录导出时产生的**二进制非文本媒体资源**（头像、图片缩略图、视频封面、表情包首帧、内置表情 PNG、语音 / 视频原文件等）。微迹 App 在导出 HTML / SVG 时会把这些资源的远程地址写入页面，避免把大量 base64 塞进单个导出文件；聊天文本永远不会上传到本服务器。

## 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/upload` | 上传一份二进制媒体。支持 `multipart/form-data`（字段 `file`，可选 `kind`、`name`）或直接以请求体发送原始字节；可按内容 SHA-256 自动去重。返回 `{ id, url, previewUrl, sha256, size, mime, name, kind, created }` |
| `GET` / `HEAD` | `/preview/{id}[.ext]` | 预览接口：以 `inline` 方式返回原始文件，带正确的 `Content-Type`、`ETag` 与一年强缓存，支持 `Range`（视频拖动、音频播放） |
| `GET` / `HEAD` | `/files/{id}[.ext]` | 与 `/preview` 相同的文件访问地址（HTML / SVG 中使用的远程 URL）；追加 `?download=1` 时以附件下载 |
| `GET` | `/api/files/{id}` | 查询单个文件的元数据（JSON） |
| `GET` | `/api/health`、`/healthz` | 健康检查：`{ status, version, files, maxUpload }` |
| `GET` | `/` | 浏览器预览页：以缩略图 / 音频 / 视频控件展示已上传的全部资源 |

`id` 为文件内容的 SHA-256（64 位十六进制）；请求时可以带或不带扩展名。

### 上传示例

```bash
# 原始字节上传（推荐：App 使用该方式）
curl -X POST http://127.0.0.1:8080/api/upload \
  -H 'Content-Type: image/jpeg' \
  -H 'X-WeTrace-Kind: image' \
  -H 'X-WeTrace-Name: photo.jpg' \
  -H 'X-WeTrace-Token: your-token' \
  --data-binary @photo.jpg

# multipart 表单上传
curl -X POST http://127.0.0.1:8080/api/upload \
  -F 'file=@photo.jpg' -F 'kind=image' -F 'name=photo.jpg'
```

响应：

```json
{
  "id": "3f5a…（64 位 sha256）",
  "url": "http://127.0.0.1:8080/files/3f5a….jpg",
  "previewUrl": "http://127.0.0.1:8080/preview/3f5a….jpg",
  "sha256": "3f5a…",
  "size": 128342,
  "mime": "image/jpeg",
  "name": "photo.jpg",
  "kind": "image",
  "created": true
}
```

## 二进制校验

服务器通过魔数识别文件类型，只接受图片（PNG / JPEG / GIF / WebP / BMP）、音频（AMR / SILK / MP3 / WAV / OGG / M4A）、视频（MP4 / WebM 等）、PDF、ZIP 与 `application/octet-stream`。`text/*`、`application/json`、`application/xml`、`image/svg+xml` 等文本类内容会返回 `415 Unsupported Media Type`，确保只保存二进制保存的非文本消息资源。

## 运行

```bash
cd server
go run .                         # 默认监听 :8080，数据保存到 ./data
go build -o wetrace-server .     # 或编译为单个二进制
```

环境变量 / 命令行参数：

| 环境变量 | 参数 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `WETRACE_ADDR` | `-addr` | `:8080` | 监听地址 |
| `WETRACE_DATA_DIR` | `-data` | `./data` | 数据目录（`files/` 存文件，`index.json` 存索引） |
| `WETRACE_PUBLIC_BASE` | `-public-base` | 空 | 返回 URL 的对外前缀，如 `http://192.168.1.10:8080` 或 `https://media.example.com/wetrace`；留空时按请求 `Host` / `X-Forwarded-Proto` 生成 |
| `WETRACE_TOKEN` | `-token` | 空 | 上传令牌；设置后上传请求必须携带 `Authorization: Bearer <token>` 或 `X-WeTrace-Token: <token>`（预览/读取接口保持公开，供浏览器 `<img>` 直接加载） |
| `WETRACE_MAX_MB` | `-max-mb` | `1024` | 单个文件大小上限（MB，1~1024，默认 1024 即 1 GB；非法值回退为 1024） |

数据目录布局：

```
data/
├── index.json                 # 文件元数据索引
└── files/
    └── <sha256 前 2 位>/
        └── <sha256><ext>      # 原始二进制内容（按内容去重）
```

## 在微迹 App 中配置

1. 在电脑或局域网服务器上启动 `wetrace-server`（建议设置 `WETRACE_TOKEN`）。
2. 打开微迹「设置 → 媒体服务器」，填写服务器地址（模拟器访问本机可用 `http://10.0.2.2:8080`；真机可用局域网 IP 或 `adb reverse tcp:8080 tcp:8080` 后填 `http://127.0.0.1:8080`）与上传令牌，开启「导出时上传媒体并使用远程地址」，点击「测试连接」。
3. 之后导出 HTML / SVG 时，头像、内置表情、图片缩略图、视频封面、表情包首帧会先上传到服务器（相同内容只上传一次并缓存在 App 本地），导出文件中直接写入远程地址；服务器不可达或单个上传失败时自动回退为内嵌 data URI。
4. 导出 Excel 时，图片 / 视频封面 / 表情 / 应用缩略图会直接嵌入工作簿；配置媒体服务器后，语音与视频原文件会上传并在「内容」单元格添加可点击的远程链接（Excel 本身无法内嵌播放音频/视频，文件类消息保持文本）。

## 生产部署提示

- 公网部署请放在 HTTPS 反向代理（Nginx / Caddy）之后，并设置 `WETRACE_PUBLIC_BASE=https://你的域名` 与 `X-Forwarded-Proto` 透传。
- 预览接口按 SHA-256 寻址且内容不可变，因此返回 `Cache-Control: public, max-age=31536000, immutable`；请勿把上传接口暴露给不受信任的来源（务必设置 `WETRACE_TOKEN`）。
- 媒体内容属于个人隐私，请自行评估服务器存放位置与访问控制。

## 测试

```bash
cd server
go test ./...
```
