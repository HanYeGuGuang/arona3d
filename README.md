# ARONA3D · 站点部署 + 安卓壳

[![Deploy ARONA3D](https://github.com/HanYeGuGuang/arona3d/actions/workflows/deploy.yml/badge.svg)](https://github.com/HanYeGuGuang/arona3d/actions/workflows/deploy.yml)
[![Release](https://img.shields.io/github/v/release/HanYeGuGuang/arona3d?label=APK)](https://github.com/HanYeGuGuang/arona3d/releases)

把 [Lumi083/ARONA3D](https://github.com/Lumi083/ARONA3D)（《蔚蓝档案》阿罗娜 3D 教室 Web 版）部署到自己的域名，并打包成安卓应用。

- 线上示例：<https://arona3d.hanyeguguang.ccwu.cc/>
- **安卓安装包**：见 [Releases](https://github.com/HanYeGuGuang/arona3d/releases)（APK 只含 WebView 壳，不含任何上游素材）
- 本仓库只包含**部署侧与安卓壳的自有代码**，不分发上游的美术/音频素材（版权归原作者与权利人，见 [THIRD_PARTY.md](THIRD_PARTY.md)）。

## 目录

```
site/           Cloudflare Worker 站点（静态资源 + 大 glb 分片拼接）
android/        WebView 壳，加载站点并处理全屏、返回、麦克风权限
```

## 为什么要 Worker 而不是直接 Pages

Cloudflare Pages / Static Assets 有 **单文件 25 MiB** 上限，而上游的 `day.glb`（35.6 MB）、`night.glb`（32.5 MB）超了。

`site/worker.js` 的做法：

1. 构建时把两个 glb 按 20 MiB 切成 `day.glb.part00/01`、`night.glb.part00/01`，并生成 `glb-parts.json`；
2. 对外仍提供完整路径 `/day.glb`、`/night.glb`，内部按清单把分片读成一条 `ReadableStream` 拼回去，支持 `Range`（206）与 `HEAD`；
3. 顺带在 `index.html` 里注入一段 ES 垫片（老 WebView 缺 `Object.hasOwn` 会整页静默卡在加载页）和下载进度 HUD；
4. 若配置了 R2 绑定（`MODELS`），自动优先走 R2，无需改代码。

## 部署

```sh
cd site
./build-deploy-assets.sh          # 拉取上游 + 构建 + 切片，输出 ../dist-deploy
export CLOUDFLARE_API_TOKEN=...
export CLOUDFLARE_ACCOUNT_ID=...
npx wrangler@4 deploy
```

`wrangler.toml` 里把 `name` 和域名换成你自己的，然后在 Cloudflare 后台给 Worker 加 Custom Domain。

更新网页只要重跑上面两步：`index.html` 是 `no-cache`，刷新即生效；glb 分片带 `immutable`，没改就只下载一次。

## 安卓壳

```sh
cd android
./gradlew assembleRelease -Parona.url=https://你的域名/
# app/build/outputs/apk/release/app-release.apk
```

- `minSdk 26`，需要系统 WebView 支持 WebGL2
- 站点地址编译期写入 `BuildConfig.ARONA_URL`（`gradle.properties` 可改默认值）
- 自带诊断面板：页面停在加载页 90 秒会弹出 WebView 版本、机型、控制台日志，可一键复制
- **签名**：`app/keystore/arona3d.jks` 不入库，自行生成后放到位：

```sh
keytool -genkeypair -keystore app/keystore/arona3d.jks -storetype PKCS12 \
  -alias arona3d -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass 你的口令 -keypass 你的口令 -dname "CN=Arona3D"
```

并把口令同步改到 `app/build.gradle.kts` 的 `signingConfigs` 里；没有 keystore 时 release 包不签名，可用 `assembleDebug`。

## 实测数据

| 项 | 结果 |
| --- | --- |
| `GET /day.glb` | 200，37,340,868 B，SHA-256 与上游源文件一致 |
| `Range: bytes=0-1023` | 206，1024 B |
| `dist-deploy` | 69 个文件，最大 20.0 MB |
| 首屏（36 MB，4 Mbps） | 约 137 秒；缓存后秒开 |

## 自动部署（GitHub Actions）

`.github/workflows/deploy.yml`：push 到 `main`（改动 `site/**` 时）或手动 `workflow_dispatch`，会自动执行

```
clone 上游 → npm ci → vite build → glb 切片 → wrangler deploy
```

**一次性配置**：仓库 Settings → Secrets and variables → Actions 里加两个 secret

| Secret | 值 | 说明 |
| --- | --- | --- |
| `CLOUDFLARE_API_TOKEN` | CF 后台创建的 API Token | 权限只要 `Account · Workers Scripts : Edit`（要再开 R2 时加 `Workers R2 Storage : Edit`） |
| `CLOUDFLARE_ACCOUNT_ID` | 32 位 Account ID | CF 后台 Workers 页面右侧可见 |

自定义域名（`*.hanyeguguang.ccwu.cc`）挂在 Worker 名字 `arona3d` 上，改名才会掉，重新 deploy 不会影响。

注意：CI 每次运行会重新拉上游并构建，约 5–10 分钟；`node_modules` 用 `actions/cache` 缓存，命中后更快。

## 许可

本仓库代码 MIT。上游素材与《蔚蓝档案》相关内容的权利归原作者，使用前请读上游 `RIGHTS.md` 与官方二创指南。
