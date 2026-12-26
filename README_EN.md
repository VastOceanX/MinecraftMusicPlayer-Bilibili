# Minecraft Music Player

[![中文](https://img.shields.io/badge/README-中文-blue)](README.md) [![English](https://img.shields.io/badge/README-English-orange)](README_EN.md)

Minecraft Music Player is a Fabric dual-side music mod that provides NetEase Cloud Music search, song requests, shared queue playback, batched playlist/podcast playback, custom music disc burning, and jukebox URL playback.

The server handles commands, queue, sync, and jukebox control. The client handles audio playback. Both sides are required for full functionality.

## Features

- Search songs, artists, playlists, podcasts (radio), users
- Lightweight Bilibili source: search videos with `/music bili <keyword>` and request a single track
- Request single songs; auto-queues or plays immediately
- Playlist/Podcast mode: loads tracks in batches in the background, plays through the entire playlist seamlessly
- **Podcast (Radio) support**: browse podcast details, program list, play single programs or entire podcasts
- **Play order**: Sequential / Reverse / Shuffle, applies to both playlists and podcasts
- Dual-queue system: request queue (high priority) plays first, playlist queue (low priority) fills in when empty
- Skip: requester/admin skips instantly, others vote
- **Playback control**: Seek forward/backward, pause/resume, visual progress bar
- Click song/podcast titles to open in browser
- **URL detection**: Auto-parse `music.163.com` links for songs, playlists, and podcasts
- Burn custom music discs, play URL-based music in jukeboxes
- Jukebox music switches automatically based on distance (leave range → global audio, re-enter → resume jukebox)
- Real-time lyrics for both global and jukebox music, per-player toggle
- Loot container random music discs
- Paginated lists with clickable navigation

## Requirements

- Minecraft `26.3`
- Fabric Loader `0.19.5` or newer
- Fabric API `0.161.0+26.3` or compatible
- Java `25`
- A reachable NetEase music API service, default `https://mycelis.dpdns.org/`
- Network access to the GD Studio endpoint `https://music-api.gdstudio.xyz/api.php` when using Bilibili search

## Installation

Install the mod and Fabric API on both server and clients that need to hear music.

## Player Commands

### Playback Control

| Command | Description |
| --- | --- |
| `/music now` | Show current track, progress bar, and paused state |
| `/music seek <seconds>` | Seek forward/backward (positive = forward, negative = backward) |
| `/music skip` | Skip current track (requester/admin skips, others vote) |
| `/music mute once` | Mute current song |

### Request

| Command | Description |
| --- | --- |
| `/music play song <ID>` | Request a single song |
| `/music play playlist <ID>` | Start playlist mode |
| `/music play program <ID>` | Play a single podcast program |
| `/music play radio <ID>` | Play an entire podcast (all programs queued) |

### Queue Management

| Command | Description |
| --- | --- |
| `/music queue` | View request queue |
| `/music queue promote <ID>` | Move to next position |
| `/music queue remove <ID>` | Remove from queue |

### Playlist & Podcast

| Command | Description |
| --- | --- |
| `/music playlist` | View playlist status and play order |
| `/music playlist list` | View loaded playlist tracks |
| `/music playlist stop` | Stop playlist mode |
| `/music playlist order sequential` | Set sequential playback order |
| `/music playlist order reverse` | Set reverse playback order |
| `/music playlist order shuffle` | Set shuffle playback order |
| `/music radio` | Podcast center |
| `/music radio hot [page]` | Hot podcasts |
| `/music radio categories` | Browse podcast categories |

### Search

| Command | Description |
| --- | --- |
| `/music search song <keyword>` | Search songs |
| `/music search artist <keyword>` | Search artists |
| `/music search playlist <keyword>` | Search playlists |
| `/music search radio <keyword>` | Search podcasts |
| `/music search user <keyword>` | Search users |
| `/music bili <keyword>` | Search Bilibili videos and click `[点歌]` to play |
| `/music bili <keyword> page <page>` | Paginate Bilibili search results, or use the previous/next links |
| `/music bili <BV ID>` | Resolve a BV ID directly and request that video |
| `/music bili play <BV ID>` | Explicit form of direct BV ID request |

Keywords may contain spaces and non-ASCII characters without quotes. Use `/music search song <keyword> page <page>` to paginate.

The Bilibili source supports search and single-track requests only; playlists, artists, and podcasts are not available for it. A search result's BV ID can also be requested with `/music play song <BV ID>`. The API may fail to return an audio URL for a video, in which case the request fails with a message. Playback uses streaming AAC decoding on the client instead of downloading the whole file first.

The mod now requests `br=192` from the Bilibili endpoint, which maps to the `high` stream (Bilibili audio stream ID 30280) when using the self-hosted gateway. Actual bitrate depends on the platform response and consumes more bandwidth than `standard`.

The Bilibili endpoint defaults to GD Studio and can be pointed at a compatible self-hosted gateway such as `deploy/bilibili-music-gateway`:

```mcfunction
/music config set bilibiliBaseUrl http://192.168.1.100:9528/api.php
/music config status
```

Use `/music config set bilibiliBaseUrl default` to restore the default. You can also edit `bilibiliApiBaseUrl` in the config file and run `/music config reload`.

### View Details

| Command | Description |
| --- | --- |
| `/music view playlist <ID>` | View playlist details |
| `/music view artist <ID>` | View artist details |
| `/music view user <ID>` | View user playlists |
| `/music view radio <ID>` | View podcast details and program list |
| `/music view program <ID>` | View program details |
| `/music view <URL>` | Auto-detect `music.163.com` links (supports `/song`, `/playlist`, `/djradio`, `/dj`) |

### Other

| Command | Description |
| --- | --- |
| `/music random` | Generate 10 random hot songs |
| `/music burn song <ID>` | Burn disc |
| `/music join` | Join current playback |
| `/music leave` | Leave current playback |
| `/music lyrics` | Toggle real-time lyrics |
| `/music lyrics on/off` | Enable/disable lyrics |
| `/music lyrics status` | Check lyrics status |
| `/music help [subcommand]` | Show help |

## Admin Commands

| Command | Description |
| --- | --- |
| `/music skip` | Skip instantly |
| `/music stop` | Stop all playback |
| `/music pause` | Pause playback |
| `/music resume` | Resume playback |
| `/music queue clear` | Clear request queue |
| `/music config reload` | Reload config and clear URL cache |
| `/music config status` | View config |
| `/music config clearqueue` | Clear queue |

Config values are changed via `/music config set <key> <value>`.

## Configuration

`config/minecraft-music-player.json`. See default values in the file.

## Build

```powershell
.\gradlew.bat clean build
```


## Credits and License

This repository is a modified version of [xjuunn/MinecraftMusicPlayer](https://github.com/xjuunn/MinecraftMusicPlayer), originally written by xjuunn (display name Junhsiun; the earlier `junhsiun` identifier in the source and package names refers to the same person). This fork adds Bilibili search, direct BV requests, pagination, streaming AAC decoding, a configurable gateway, and a local Docker gateway. See [CHANGELOG.md](CHANGELOG.md).

The upstream LICENSE file is CC0 1.0 Universal, while the upstream README and fabric.mod.json also mention MIT. This package retains the upstream license and attribution; check the upstream repository for the authoritative grant before redistribution. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for third-party components. No audio or music files are included.


## AI Assistance

This fork was initiated and is maintained by VastOceanX. Feature requirements, design decisions, deployment testing, and release decisions were made and verified by the maintainer.

The implementation and troubleshooting of the Bilibili source, streaming AAC decoding, local gateway, deployment configuration, and related documentation were completed with assistance from the DeepSeek AI coding assistant under the maintainer's direction. The AI tool does not assume maintenance, copyright, or compliance responsibility for the project; that responsibility remains with the repository maintainer.
