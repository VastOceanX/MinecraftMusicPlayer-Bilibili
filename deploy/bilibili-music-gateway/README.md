# 本地 Bilibili 音乐网关

把 `bilibili-music-api@0.2.2` 包装成局域网 HTTP 服务，供 Minecraft 音乐模组或脚本调用。
网关直接向 Bilibili 查询并代理音频，不依赖 GDStudio，也不保存完整音频文件。

> 仅建议在局域网内自用。`bilibili-music-api` 没有官方 HTTP 服务，且长期未更新；上游接口变化时可能失效。

## 文件

- `server.cjs`：HTTP 网关，实现搜索、取音频、流式代理和与 GDStudio 相似的 `/api.php` 兼容入口。
- `Dockerfile`：基于 `node:22-alpine` 构建服务镜像。
- `compose.yaml`：一键构建并启动容器。
- `.env.example`：可选的端口、固定访问地址和超时设置。

## 启动

需要已安装并启动 Docker（含 Compose v2）。在 PowerShell 中进入本目录：

```powershell
cd C:\path\to\MinecraftMusicPlayer\deploy\bilibili-music-gateway
docker compose up -d --build
docker compose ps
docker compose logs -f
```

默认把容器内的 `8080` 映射到宿主机的 `9528`，并监听所有网卡。启动后访问：

```text
http://192.168.1.100:9528/health
```

应返回：

```json
{"status":"ok","service":"local-bilibili-music-gateway"}
```

若本机开了 Windows 防火墙，需要允许 TCP 9528 的入站访问。服务器 IP 或宿主机端口变化时，可复制 `.env.example` 为 `.env` 后修改。

停止或更新：

```powershell
docker compose down
# 修改代码后重新构建
docker compose up -d --build
```

## 部署到 Linux 小主机

`node:22-alpine` 是多架构镜像，x86_64 和 arm64 小主机都可以构建；本项目是纯 JavaScript，不依赖宿主机的 Node.js。
把本目录复制到小主机（或在小主机上克隆仓库后进入 `deploy/bilibili-music-gateway`）：

```bash
cd /opt/bilibili-music-gateway   # 改成你实际放置本目录的路径

# Docker Engine 和 Compose v2 必须已安装
docker --version
docker compose version

cp .env.example .env
nano .env   # 把 BILI_PUBLIC_BASE_URL 改成玩家能访问的地址

docker compose up -d --build
docker compose ps
docker compose logs -f --tail=100
```

默认在宿主机监听 `0.0.0.0:9528`。若小主机防火墙已启用，需要允许局域网访问对应网段（下面的 IP 段仅为示例）：

```bash
ss -ltnp | grep 9528 || true
sudo ufw status
sudo ufw allow from 192.168.1.0/24 to any port 9528 proto tcp
```

从另一台电脑验证（把示例 IP 换成小主机实际地址）：

```powershell
curl.exe "http://192.168.1.100:9528/health"
curl.exe --get "http://192.168.1.100:9528/api/search" --data-urlencode "keyword=春日影" --data-urlencode "count=3"
curl.exe "http://192.168.1.100:9528/api/resolve?bvid=BV1JHLUz4EUy&quality=standard"
curl.exe -I "http://192.168.1.100:9528/stream/BV1JHLUz4EUy.m4s?quality=standard"
```

最后一项应返回 `HTTP/1.1 206`（或 `200`）以及 `content-type: application/octet-stream`。
`/api/resolve` 返回的 `streamUrl` 应是小主机可访问地址下的 `/stream/...`，不能是 `127.0.0.1`；如果不对，修改 `.env` 中的 `BILI_PUBLIC_BASE_URL` 后执行 `docker compose up -d`。

### 通过已有 Nginx 的 `/bili/` 路径访问

如果小主机上的 Nginx 为 `/bili/` 配置了反向代理，则需要让网关返回的音频地址也带这个路径。编辑本目录的 `.env`：

```env
# 局域网经 Nginx 访问
BILI_PUBLIC_BASE_URL=http://192.168.1.100/bili
# 或经公网 HTTPS 反向代理（证书必须受 Java 信任）
# BILI_PUBLIC_BASE_URL=https://你的域名/bili
```

然后重新创建容器，使环境变量生效：

```bash
docker compose up -d
```

此时验证地址改为：

```bash
curl -fsS http://192.168.1.100/bili/health
curl -sS -D - -o /dev/null -H 'Range: bytes=0-4095' \
  'http://192.168.1.100/bili/stream/BV1JHLUz4EUy.m4s?quality=high'
```

专用服务器上的模组地址可改为 `http://192.168.1.100/bili/api.php`；公网玩家访问时，`BILI_PUBLIC_BASE_URL` 必须使用公网可访问且证书受信任的域名，不能是小主机内网 IP。反向代理需要关闭音频响应缓冲并保留 `Range`/`206`，可参考仓库部署时使用的 Nginx 配置自行编写 `location ^~ /bili/`。

更新版本时，覆盖文件后重新构建即可：

```bash
docker compose up -d --build
docker image prune -f
```

## 音频流诊断日志

从网关 `0.1.3` 起，启动日志包含 `version`、`pid` 和 Node.js 版本；每条 `/stream/` 音频请求会生成一个 `id=sN`，同一次请求的所有事件共用该 ID。所有时间为 UTC，换成北京时间加 8 小时。

排查时执行 `docker compose logs -f --tail=200`，重点看同一个 `id` 的事件顺序：

- `stream open`：收到播放器请求，带 `bvid`、实际 `quality` 和 `range`。
- `stream start`：已经连上 B站 CDN，记录 `status`、`upstream`、`contentLength`、`contentRange`。
- `stream upstream-end`：已完整读取上游；`complete=true` 且 `upstreamBytes` 等于 `contentLength` 表示正常。
- `stream completed`：已把完整响应交给下游。
- `stream upstream-aborted` / `stream upstream-error` / `stream upstream-request-error`：B站 CDN 侧提前断开或出错，带已读 `upstreamBytes`。
- `stream closed-early`：下游响应未完成就关闭。若前面没有上游错误，通常是客户端主动停止、切歌或客户端到网关之间断开；若有上游错误，则说明网关把上游失败传导给了下游。
- `stream retry` / `stream resolve-failed` / `stream upstream-open-failed`：档次重试、解析失败或连上游失败。

`upstreamBytes` 是网关从 B站 CDN 读到的响应体字节数（不含 HTTP 头）。因播放器背压，上游可能提前读满缓冲区；比较它和 `contentLength`、以及 `complete` 判断是否完整。

## 接口

### 原生接口

搜索：

```text
GET /api/search?keyword=春日影&page=1&count=8
```

返回 `list`，每条包含 `id`（BV 号）、`title`、`artist`、`durationSeconds`、`coverUrl`。

获取音频代理地址：

```text
GET /api/resolve?bvid=BV1JHLUz4EUy&quality=standard
```

`quality` 支持 `low`、`standard`、`high`。其中 `standard` 约 128k，`high` 约 192k；上游返回的都是 AAC `.m4s`。
模组当前请求 `br=192`，网关会映射为 `high`。

音频流：

```text
GET /stream/BV1JHLUz4EUy.m4s?quality=standard
```

这是实际交给播放器的地址，服务会把请求头（含 `Range`）转发给 B 站 CDN，再把音频按块流式转发回来。

### GDStudio 形状的兼容入口

方便当前模组以后只更换 API 地址：

```text
GET /api.php?types=search&source=bilibili&name=春日影&count=8&pages=1
GET /api.php?types=url&source=bilibili&id=BV1JHLUz4EUy&br=128
```

搜索返回与 GDStudio 相似的数组字段：`id`、`name`、`artist`、`pic_id` 等。
`types=url` 返回的 `url` 是本服务的 `/stream/<BV>.m4s` 地址，而不是 B 站会过期的签名直链。

## 测试

PowerShell 7：

```powershell
curl.exe "http://192.168.1.100:9528/health"
curl.exe --get "http://192.168.1.100:9528/api/search" --data-urlencode "keyword=春日影" --data-urlencode "count=3"
curl.exe "http://192.168.1.100:9528/api/resolve?bvid=BV1JHLUz4EUy&quality=standard"
curl.exe -I "http://192.168.1.100:9528/stream/BV1JHLUz4EUy.m4s?quality=standard"
```

Windows PowerShell 5 的 `curl` 是 `Invoke-WebRequest` 的别名，应写 `curl.exe`。

## 安全与限制

- 默认无鉴权，只适合可信局域网。不要直接映射到公网；如需 Token，可在 `.env` 设置 `BILI_API_TOKEN`，但当前模组尚未适配额外请求头，需要下一步一起调整。
- 只接受合法 BV 号，不接受任意 URL，避免变成开放代理。
- 音质档位为 `high` 时单个文件更大（常见约 6–12 MB）。音频流会按播放速度持续传输，`UPSTREAM_STREAM_TIMEOUT_MS` 只用于等待 B站返回响应头，不会按整首歌的时长计时；客户端遇到上游 5xx 时会刷新解析并重试一次。
- 部分视频没有 `high` 音轨。此时网关会自动降级为 `standard`，仍没有则继续降到 `low`；`/api.php?types=url` 返回的 `url`、`br` 和 `/api/resolve` 的 `quality` 均表示实际使用的档位。
- 没有使用 `bilibili-music-api` 自带的 `download()`：它会把 `.m4s` 保存成 `.mp3`。本服务只读上游返回的 URL 并代理流。
- 不使用 `super` 档位，因为该包在只有三条音轨的视频上会越界报错；本服务将 `super` 降为 `high`。
- `bilibili-music-api` 未登录，无法保证会员、版权受限、付费或高音质视频可播放；B 站接口变化也可能导致失效。
- 该服务只提供 Bilibili 音源，不提供网易云、QQ 音乐或 LX Server 的功能。

## 提示

部署本服务后，在游戏内用管理员身份把模组的 Bilibili 接口地址改为网关：

```mcfunction
/music config set bilibiliBaseUrl http://192.168.1.100:9528/api.php
/music config status
```

这条命令会写入 `config/minecraft-music-player.json` 的 `bilibiliApiBaseUrl`；新请求立即使用该地址。直接编辑配置文件时，再执行 `/music config reload`。恢复 GDStudio 默认地址可执行 `/music config set bilibiliBaseUrl default`。
