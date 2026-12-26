# Minecraft Music Player

[![中文](https://img.shields.io/badge/README-中文-blue)](README.md) [![English](https://img.shields.io/badge/README-English-orange)](README_EN.md)

Minecraft Music Player 是一个 Fabric 双端音乐模组，提供网易云音乐搜索、点播、共享队列、歌单/播客分批播放、音乐唱片刻录与唱片机播放功能。

服务端负责命令、队列、同步与唱片机控制；客户端负责音频播放。双端协作，非纯服务端模组。

[Demo](https://www.youtube.com/watch?v=4kOa9Ak62Bk)

## 功能概览

- 搜索歌曲、作者、歌单、播客(电台)、用户
- Bilibili 精简音源：通过 `/music bili <关键词>` 搜索视频并点播单曲
- 点播单曲，自动加入队列或立即播放
- 歌单/播客播放模式：后台分批加载，完整播完整个歌单无需手动操作
- **播客(电台)支持**：查看播客详情、节目列表，播放单个节目或整个播客
- **播放顺序**：正序 / 倒序 / 随机，适用于歌单和播客
- 双队列系统：单点队列（高优）优先播放，歌单队列（低优）自动补充
- 投票跳过 / 点歌人直跳 / 管理员直跳
- **进度控制**：快进 / 快退 / 暂停 / 继续，支持可视化进度条
- 歌曲名/播客名点击在浏览器中打开
- **链接识别**：自动解析 `music.163.com` 的单曲、歌单、播客链接
- 刻录自定义音乐唱片，放入唱片机播放 URL 音乐
- 唱片机音乐可随距离移动自动切换（玩家离开唱片机自动切回全局，靠近时恢复唱片机）
- 实时歌词显示（全局 / 唱片机），支持每玩家独立开关
- 战利品箱随机音乐唱片
- 所有列表支持分页与可点击导航

## 依赖要求

- Minecraft `26.3`
- Fabric Loader `0.19.5` 或更高
- Fabric API `0.161.0+26.3` 或兼容版本
- Java `25`
- 可访问的网易云音乐 API 服务，默认 `https://mycelis.dpdns.org/`
- 使用 Bilibili 搜索点歌时，需要能访问 GD 音乐台 `https://music-api.gdstudio.xyz/api.php`

API 地址同时支持 `https://` 和 `http://`。使用本地 HTTP API 时：

```mcfunction
/music config set allowCustomServer true
/music config set baseUrl http://127.0.0.1:3000
```

设置后重启服务器，地址不会被改回默认 HTTPS。

## 安装

服务端和需要听歌的客户端均需安装本模组及 Fabric API。

## 玩家命令

### 播放控制

| 命令 | 说明 |
| --- | --- |
| `/music now` | 查看当前播放、进度条、暂停状态 |
| `/music seek <秒数>` | 快进/快退（正数快进，负数快退） |
| `/music skip` | 跳过当前歌曲（点歌人/管理员直跳，其他投票） |
| `/music mute once` | 暂时静音当前歌曲 |

### 点播

| 命令 | 说明 |
| --- | --- |
| `/music play song <ID>` | 点播单曲 |
| `/music play playlist <ID>` | 加载歌单播放模式 |
| `/music play program <ID>` | 播放播客的单个节目 |
| `/music play radio <ID>` | 播放整个播客（所有节目入列） |

### 队列管理

| 命令 | 说明 |
| --- | --- |
| `/music queue` | 查看单点队列 |
| `/music queue promote <ID>` | 提升到下一首 |
| `/music queue remove <ID>` | 从队列移除 |

### 歌单与播客

| 命令 | 说明 |
| --- | --- |
| `/music playlist` | 查看歌单状态与播放顺序 |
| `/music playlist list` | 查看已加载的歌单曲目 |
| `/music playlist stop` | 停止歌单模式 |
| `/music playlist order` | 查看当前播放顺序 |
| `/music playlist order sequential` | 正序播放 |
| `/music playlist order reverse` | 倒序播放 |
| `/music playlist order shuffle` | 随机播放 |
| `/music radio` | 播客中心 |
| `/music radio hot [页数]` | 热门播客 |
| `/music radio categories` | 播客分类 |

### 搜索

| 命令 | 说明 |
| --- | --- |
| `/music search song <关键词>` | 搜索歌曲 |
| `/music search artist <关键词>` | 搜索作者 |
| `/music search playlist <关键词>` | 搜索歌单 |
| `/music search radio <关键词>` | 搜索播客 |
| `/music search user <关键词>` | 搜索用户 |
| `/music bili <关键词>` | 通过 Bilibili 音源搜索视频，点击结果中的 `[点歌]` 播放 |
| `/music bili <关键词> page <页码>` | Bilibili 搜索结果翻页，也可点击结果下方的上一页/下一页 |
| `/music bili <BV号>` | 手动输入 BV 号，解析视频信息并直接点歌 |
| `/music bili play <BV号>` | 手动输入 BV 号的明确写法，效果与上一条相同 |

关键词可以直接包含空格和中文，不需要加引号；翻页可写 `/music search song <关键词> page <页码>`。

Bilibili 音源仅支持搜索和单曲点歌，不支持歌单、作者、播客等功能。搜索到的 BV 号也可以用 `/music play song <BV号>` 点播；播放时可能需要等待接口返回音频链接，拿不到链接的对象会提示失败。客户端会以 AAC 流式解码播放，无需等待整个音频下载完成。

为获得更好的音质，模组请求 Bilibili 接口的 `br=192`，使用自建网关时对应 `high` 档（B站音频流 ID 30280）；实际码率以平台返回为准，流量消耗也会高于 `standard`。

Bilibili 接口默认使用 GD 音乐台，也可以指向字段兼容的自建网关（例如 `deploy/bilibili-music-gateway`）：

```mcfunction
/music config set bilibiliBaseUrl http://192.168.1.100:9528/api.php
/music config status
```

恢复默认地址可执行 `/music config set bilibiliBaseUrl default`。也可以直接编辑配置文件的 `bilibiliApiBaseUrl`，然后执行 `/music config reload`。

### 查看详情

| 命令 | 说明 |
| --- | --- |
| `/music view playlist <ID>` | 查看歌单详情 |
| `/music view artist <ID>` | 查看作者详情 |
| `/music view user <ID>` | 查看用户歌单 |
| `/music view radio <ID>` | 查看播客详情与节目列表 |
| `/music view program <ID>` | 查看节目详情 |
| `/music view <URL>` | 自动识别 `music.163.com` 链接（支持 `/song`、`/playlist`、`/djradio`、`/dj`） |

### 其他

| 命令 | 说明 |
| --- | --- |
| `/music random` | 随机 10 首热门音乐 |
| `/music burn song <ID>` | 刻录唱片 |
| `/music join` | 加入当前播放 |
| `/music leave` | 退出当前播放 |
| `/music lyrics` | 切换实时歌词显示 |
| `/music lyrics on/off` | 开启/关闭歌词 |
| `/music lyrics status` | 查看歌词状态 |
| `/music help [子命令]` | 查看帮助 |

## 管理员命令

| 命令 | 说明 |
| --- | --- |
| `/music skip` | 直接跳过 |
| `/music stop` | 完全停止播放 |
| `/music pause` | 暂停播放 |
| `/music resume` | 继续播放 |
| `/music queue clear` | 清空单点队列 |
| `/music config reload` | 重载配置并清空音源缓存 |
| `/music config status` | 查看配置 |
| `/music config clearqueue` | 清空队列 |

配置项通过 `/music config set <键> <值>` 修改，支持项同配置文件。

## 配置文件

`config/minecraft-music-player.json`，默认值见文件。

## 构建

```powershell
.\gradlew.bat clean build
```


## 来源与许可

本仓库是基于 [xjuunn/MinecraftMusicPlayer](https://github.com/xjuunn/MinecraftMusicPlayer) 的修改版，原作者是 GitHub 账号 `xjuunn`（显示名 Junhsiun；旧版源码和包名中的 `junhsiun` 是同一人的历史标识）。本修改版新增了 Bilibili 搜索、手动 BV 点歌、翻页、AAC 流式解码、可配置网关和本地 Docker 网关等，详见 [CHANGELOG.md](CHANGELOG.md)。

原仓库的 LICENSE 文件采用 CC0 1.0 Universal，原仓库 README 与 fabric.mod.json 同时标注了 MIT。本包保留原许可证和原作者署名；如用于公开再发布，请以原仓库实际授权说明为准。第三方组件声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。本项目不包含音频或音乐文件，在线内容的版权归各权利人所有。


## AI 协助说明

本修改版由 VastOceanX 发起和维护，功能需求、方案选择、部署测试与发布均由维护者决定和验收。

Bilibili 音源、AAC 流式解码、本地网关、部署配置及相关文档的代码实现和故障排查，由维护者在 DeepSeek AI 编程助手的协助下完成。AI 工具不承担项目的维护、版权或合规责任，相关责任由仓库维护者承担。
