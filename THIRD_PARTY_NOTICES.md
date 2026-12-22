# 第三方组件声明

本项目的修改版源码和构建产物使用或包含以下第三方组件。各组件仍适用其原有许可证；这里仅作说明，不替代许可证原文。

| 组件 | 用途 | 许可证 | 来源 |
| --- | --- | --- | --- |
| JLayer 1.0.1 | 客户端 MP3 解码 | GNU Lesser General Public License（LGPL） | <https://repo1.maven.org/maven2/javazoom/jlayer/1.0.1/> |
| JAAD 0.8.7 | AAC 解码 | Public Domain（Maven POM 声明） | <https://repo1.maven.org/maven2/de/sfuhrm/jaad/0.8.7/> |
| OkHttp 3.14.9 / Okio 2.10.0 | HTTP 与流式读取 | Apache License 2.0 | <https://square.github.io/okhttp/> |
| bilibili-music-api 0.2.2 | 本地网关的 Bilibili 搜索与音频解析引擎 | MIT（npm 元数据声明） | <https://www.npmjs.com/package/bilibili-music-api/v/0.2.2> |
| Fabric Loader / Fabric API / Minecraft | 运行与开发环境 | 各自许可证 | <https://fabricmc.net/> / <https://www.minecraft.net/> |

说明：

- 构建出的模组 jar 会通过 Jar-in-Jar 内置 JLayer、JAAD、OkHttp 和 Okio。重新分发构建产物时，请保留本声明并遵守 LGPL、Apache 2.0 等许可证的相应要求。
- `bilibili-music-api` 不随模组 jar 分发，而是在构建本地网关镜像时由 npm 安装；请同时遵守它的许可证。
- 本项目不包含音乐、音频、视频、专辑封面或歌词内容。Bilibili、网易云音乐等在线服务的内容与接口受各自的服务条款和版权规则约束。
