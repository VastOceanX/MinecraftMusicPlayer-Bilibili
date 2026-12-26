# 更新日志

本仓库是基于 [xjuunn/MinecraftMusicPlayer](https://github.com/xjuunn/MinecraftMusicPlayer) 的修改版，以下仅记录修改版新增的内容。

## 2.3.4

- 更正作者归属：GitHub 账号 `xjuunn`（显示名 Junhsiun）与旧版源码署名 `junhsiun` 是同一位原作者；`authors` 现为 `xjuunn`、`VastOceanX`。
- 产物前缀改为 `minecraft-music-player-bilibili`，本版主 jar 为 `minecraft-music-player-bilibili-2.3.4-fabricmc26.3.jar`。

## 2.3.3

- 修复部分视频只有 low/standard、没有 high 音轨时网关返回空链接的问题；配套网关 `0.1.2` 按 high → standard → low 自动降档，并返回实际档位。
- 模组元数据 `authors` 增加维护者 `VastOceanX`，`contributors` 标注 `DeepSeek AI assistant`，来源与问题反馈链接改为修改版仓库，描述补充 Bilibili 与流式 AAC。

## 2.3.2

- 音频流客户端改用 HTTP/1.1，避免部分内网穿透/反向代理重置长时 HTTP/2 流。
- 配套网关 `0.1.1`：修复下游播放背压时 B站上游连接被 30 秒空闲超时误断开的问题。
- 网关遇到 B站 CDN 的 HTTP 403/404/410/429 或 5xx 时，首次会刷新解析并重试。

## 2.3.1

- 修正 README 和项目说明中误写的 Minecraft 26.2、Fabric Loader 0.19.3、Fabric API 0.154.2+26.2，统一为实际使用的 Minecraft 26.3、Loader 0.19.5、Fabric API 0.161.0+26.3。
- 更新 `fabric.mod.json` 的来源仓库地址为原项目 `https://github.com/xjuunn/MinecraftMusicPlayer`。
- 本版本仅修正文档与元数据，不改变游戏功能。

## 2.3.0

- Bilibili 搜索与点歌：新增 `/music bili <关键词>`，结果可点击点歌。
- 手动输入 BV 号：`/music bili <BV号>` 或 `/music bili play <BV号>`。
- Bilibili 搜索翻页：`/music bili <关键词> page <页码>`，结果下方提供上一页、下一页和跳转按钮。
- Bilibili 音质：请求 `br=192`，自建网关映射到 `high` 档（音频流 30280）。
- 新增 Bilibili AAC `.m4s` 流式解码：使用 JAAD，边接收边解码，不等待整首下载。
- 修复流式播放：音频请求不再使用贯穿整首歌的 30 秒总超时。
- 修复离开再进入世界后搜索线程池已关闭的问题。
- 新增配置项 `bilibiliApiBaseUrl` 和管理员命令 `/music config set bilibiliBaseUrl <地址>`，可切换 GDStudio 或自建兼容网关。
- 新增 `deploy/bilibili-music-gateway`：基于 `bilibili-music-api@0.2.2` 的本地 Docker 网关，提供搜索、取音频地址、Range 音频代理和 `/api.php` 兼容入口。
- 文档迁移：补充本地网关、Nginx、TLS、内网穿透和专用服务器部署说明。

## 历史基线

- `2.3.0` 之前的本地基线版本为 `2.2.0`，原有网易云搜索、歌单、播客、歌词、唱片机等功能保持不变。
