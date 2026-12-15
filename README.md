# 链接解析下载器 · Linux 插件版

本仓库是 [link-downloader](https://github.com/MoyerZhang-Claude/link-downloader) 的 Linux fork。当前 `main` 分支是插件版，也是这个 fork 的主开发线：它在原版解析、下载和界面能力的基础上加入 Linux 适配和通用插件宿主，插件包则单独安装、按需启用。

原版（Windows / 安卓）的下载、功能说明和官方帮助以[原作者仓库](https://github.com/MoyerZhang-Claude/link-downloader)为准。本 fork 只维护 Linux 插件版，不发布 Windows / 安卓安装包。

## 下载

- [v2.8.1-plugin.3](https://github.com/AndyYang12345/link-downloader/releases/tag/v2.8.1-plugin.3)：当前 Linux 插件版发布，提供以下两个 x86_64 文件：
  - 便携包：`LinkDownloader-2.8.1-plugin.3-linux-x86_64.tar.gz`。解压整个文件夹后运行 `LinkDownloader/LinkDownloader`。
  - Debian / Ubuntu 安装包：`link-downloader-plugin_2.8.1+plugin.3-1_amd64.deb`。安装命令：`sudo apt install ./link-downloader-plugin_2.8.1+plugin.3-1_amd64.deb`。
- 后续版本见 [GitHub Releases](https://github.com/AndyYang12345/link-downloader/releases)。

当前 `.deb` 构建于 Ubuntu 24.04 x86_64，要求 glibc 2.38 及以上；其他发行版可使用便携包。详细运行环境、插件安装和数据目录见压缩包内 `README-Linux.txt` 或安装包的 `/usr/share/doc/link-downloader-plugin/`。需要系统 `ffmpeg`，网站登录和验证需要 Chromium 系浏览器。两种包都不需要安装 Python。

## 分支说明

| 分支 | 用途 |
|---|---|
| `main` | **插件版主开发线（本分支，仓库默认分支）**。包含 Linux 适配、插件宿主和通用插件 API。日常功能开发在这里进行。 |
| `linux-port` | **无插件版 Linux 功能复刻分支**。只保留原版功能和 Linux 平台适配，不包含插件宿主；始终作为原版的 Linux 实现维护。 |
| `upstream-main` | **原作者主线支线**。只跟随上游 `main`，用于同步原作者代码，不加入本 fork 的插件和其他自定义修改。 |

- 插件功能（设置里的「插件」、插件页面、插件 API 等）只在 `main` 提供，不在 `linux-port`。
- 想使用不带插件的 Linux 版，请切到 `linux-port` 分支。
- 不再把插件改动合并进 `linux-port`；两条分支分别维护，上游同步通过 `upstream-main` 进行。

## 插件宿主

- **用途**：把站点解析、浏览和外部观看做成独立的插件包，通过宿主 API 接入原生解析卡片、下载队列、侧栏页面、浏览器验证、加密存储和通知。
- **不内置站点插件**：宿主仓库不包含站点专用代码、站点选择器或插件依赖。
- **安装与启用**：打开「设置 → 插件 → 安装插件…」，选择插件 zip；新插件默认关闭。在插件列表里启用后，**重启软件生效**；关闭同理。
- **插件页面**：已启用插件可以在侧栏「插件」分组注册页面，例如站点首页、搜索和详情页。
- **原生下载**：插件可以通过 `tasks.add_url(url, prefer_height=..., auto_download=...)` 把解析交给宿主原生卡片和下载队列。
- **安全边界**：插件是运行在宿主进程内的可信 Python 代码，和软件使用同一份用户数据；首版**没有沙箱**，请只安装你信任来源的插件包。没有远程商店、自动更新和热加载。
- 技术设计与 API 见 [docs/plugin-system-design.md](docs/plugin-system-design.md)。

## 当前支持的插件

- [Hanime 插件](https://github.com/AndyYang12345/hanime-plugin)：Hanime1.me 浏览、搜索、解析与下载。

## 安装依赖

推荐在项目目录里执行：

```bash
./安装依赖.sh      # 创建 .venv，安装 requirements-linux.txt
```

需要：

- **系统**：Linux（macOS 未测试）；`python3` 3.10 或更新、`ffmpeg`。
- **Python 包**（锁在 [requirements-linux.txt](requirements-linux.txt)）：
  - `yt-dlp[default,curl-cffi]==2026.12.12`
  - `yt-dlp-ejs==0.9.0`
  - `curl_cffi==0.16.3`
  - `PySide6-Essentials==6.12.0`
  - `segno==1.6.6`
  - `zxing-cpp==3.2.2`
- **可选组件**：
  - Chromium 系浏览器（Edge、Chrome、Chromium、Brave、Vivaldi）：用于网站登录、网页嗅探和插件的站点验证窗口。ffmpeg、Python 包之外不需要额外 Python 依赖。
  - Node.js 或 Deno：YouTube 等需要 JS 验证的站点会用 yt-dlp-ejs；软件也能自行下载 Deno 组件。
  - Go 1.27+：只有需要网盘、Telegram 或磁力功能、必须在本机编译 `pan/bin/pan-engine` 时才需要。
  - `ffmpeg` 不在时，高清视频（需要合并音视频）会无法下载；Ubuntu / Debian 可用 `sudo apt install ffmpeg`。

插件运行的额外第三方库由插件包自己携带（例如有些插件会自带 BeautifulSoup），不写入宿主依赖。

## 启动

```bash
./启动.sh
```

把图标放进应用菜单和桌面：

```bash
./安装应用图标.sh
```

Linux 适配细节、数据目录、网盘引擎编译和已知限制见 [LINUX.md](LINUX.md)。

## Linux 输入法（fcitx / fcitx5）

PySide6 的 wheel 自带 Qt 运行时，但不包含 fcitx5 的 Qt6 输入法插件；系统自带的插件通常按发行版较旧的 Qt 编译，和 wheel 内的 Qt 私有 ABI 不匹配。因此，从源码运行时需要为 `.venv` 单独构建一次输入法插件；预构建包已经内置。

Ubuntu / Debian 需要先安装编译工具（其他发行版请使用对应包名）：

```bash
sudo apt install cmake ninja-build pkg-config extra-cmake-modules gettext \
  libxkbcommon-dev libxcb1-dev libx11-dev libwayland-dev libgl-dev patchelf
.venv/bin/pip install -r requirements-ime-build.txt
.venv/bin/python tools/build_fcitx5_plugin.py --install
```

安装完成后重启软件。保持系统原有的 `QT_IM_MODULE=fcitx`（或 `ibus`）等设置即可，不需要改成别的值。脚本会下载与当前 PySide6 相同版本的 Qt6 SDK，编译 fcitx5-qt 插件并放进 `.venv` 的 PySide6 插件目录；编译产物、构建信息和许可证在 `build/fcitx5-plugin/`。

## 构建 Linux 可分发包

预构建包使用 PyInstaller 冻结运行环境，分发给用户后不需要安装 Python。构建前先装好额外的打包依赖和网盘引擎：

```bash
.venv/bin/pip install -r requirements-build-linux.txt
# 输入法插件（也需要按上一节安装系统编译依赖）：
.venv/bin/pip install -r requirements-ime-build.txt
.venv/bin/python tools/build_fcitx5_plugin.py --install
# 需要 Go 1.27+：
cd pan && go build -tags nowebtorrent,purego_utp -trimpath -ldflags "-s -w" -o bin/pan-engine ./cmd/pan-engine && cd ..
```

然后执行：

```bash
.venv/bin/python tools/build_linux.py
# 可选：指定产物标签
.venv/bin/python tools/build_linux.py --label 2.8.1-plugin.3
.venv/bin/python tools/build_deb.py --label 2.8.1-plugin.3
```

输出在 `dist/LinkDownloader-<label>-linux-x86_64.tar.gz` 和 `dist/link-downloader-plugin_<Debian 版本>_<架构>.deb`（Debian 版本会把 `-plugin.` 映射为 `+plugin.` 并加 `-1` 修订号）。归档里有冻结后的 `LinkDownloader` 可执行文件、`LICENSE`、`README-Linux.txt`（启动方式、运行环境、输入法和插件安装说明）以及第三方组件许可证；`.deb` 包含同样的程序和输入法插件，并带桌面启动项、图标和文档。目标机器仍需要系统 `ffmpeg`，以及可选的 Chromium 系浏览器；站点插件包本身不随宿主包发布。

构建 `.deb` 需要系统有 `dpkg-deb`（Ubuntu / Debian 默认自带）；当前 CI 在 Ubuntu 24.04 x86_64 上构建，需要 glibc 2.38 及以上。

每次推送和 PR 会在 GitHub Actions 的「插件版 CI/CD」工作流里运行完整离线测试，并构建、烟测这两个 Linux 包；成功后可在该次运行的 Artifacts 里下载。推送 `v*-plugin.*` 标签时，工作流会把 tar.gz 和 `.deb` 自动附加到对应的 GitHub Release（例如 `v2.8.1-plugin.3`）。

## 使用

插件版保留了原版的解析、下载、历史记录、登录、网页嗅探和解析内核更新等功能。把视频、图文、网盘或磁力链接粘贴进首页输入框即可解析；原版完整使用说明见[原作者仓库](https://github.com/MoyerZhang-Claude/link-downloader)和仓库内的 `使用文档/`。

插件功能：

1. **设置 → 插件**：安装、启用/关闭、卸载插件；安装后需要重启宿主。
2. **侧栏「插件」分组**：插件启用后注册的页面会出现在这里。
3. **直接粘贴链接**：插件注册的 yt-dlp 提取器会参与宿主解析；粘贴插件所支持站点的链接后，会进入原生的清晰度选择和下载卡片。

## 测试

在宿主仓库的 `.venv` 下运行离线测试（不联网、使用临时数据目录）：

```bash
.venv/bin/python tools/test_plugins_offline.py   # 插件宿主、页面桥接、任务与网站验证
.venv/bin/python tools/test_core_offline.py      # 上游解析/下载等核心逻辑
.venv/bin/python tools/test_app_update.py        # 更新检查逻辑
```

具体插件的离线、UI 和宿主集成测试由各插件自己的仓库维护。

## 相关文档

- [LINUX.md](LINUX.md)：Linux 源码运行、依赖、数据目录、适配清单和已知限制。
- [docs/plugin-system-design.md](docs/plugin-system-design.md)：插件宿主设计、API、生命周期和分支/集成说明。
- 上游原作者：[MoyerZhang-Claude/link-downloader](https://github.com/MoyerZhang-Claude/link-downloader)。

## 使用条款与免责声明

- **用途范围**：本项目主要用于技术研究、学习与个人备份。用户仅可处理其本人依法享有合法权利或已取得权利人明确授权的内容。
- **禁止侵权**：严禁利用本工具下载、复制、保存、传播或以其他方式使用侵犯他人著作权、商标权、隐私权、个人信息权益或其他合法权益的内容。
- **用户责任**：用户应自行确认内容来源、授权范围、相关平台规则及适用法律，并对自己的使用行为依法承担相应责任。本工具不授予用户任何第三方内容的下载、复制、传播或使用权。
- **免责声明**：本软件按“现状”提供，不保证解析结果、下载内容或相关服务持续可用、准确或适用于特定目的。任何免责声明均不排除适用法律规定不得排除的责任。
- **许可证说明**：本项目代码采用 GPL-3.0。代码的使用、修改和再分发权限以仓库根目录的 [LICENSE](LICENSE) 为准；本声明不改变 GPL-3.0 已授予的权利。

## 权利人联系

如果您认为本仓库中的任何内容侵犯了您的合法权益，请发送邮件至 **sen532231@gmail.com**。请尽可能在邮件中说明涉嫌侵权的具体内容、权利依据及有效联系方式，以便核实处理。

## 图标与致谢

- 原项目代码和界面由原作者 [MoyerZhang-Claude](https://github.com/MoyerZhang-Claude/link-downloader) 及 [Claude](https://claude.ai) 完成；本 fork 在其基础上加入 Linux 适配和插件宿主。图标「星芒落点」和界面风格是向 Claude 致敬的原创设计，不是 Anthropic 的官方作品。
- 视频解析来自 [yt-dlp](https://github.com/yt-dlp/yt-dlp)，网盘部分来自同一作者的 [PanDL 网盘下载器](https://github.com/MoyerZhang-Claude/cloud-drive-link-parsing)。
- 各平台 logo 是其各自商标，只用来标识对应分区。

## 许可证

本项目以 [GNU 通用公共许可证 第 3 版（GPL-3.0）](LICENSE) 开源，Copyright (C) 2026 MoyerZhang-Claude。

- 可自由使用、修改、再分发，也可收费分发；
- 分发修改过的版本时，必须同样以 GPL-3.0 公开完整源代码，并保留原作者署名和本许可证；
- 本软件不附带任何担保。

原项目使用到的第三方组件遵循各自许可证（yt-dlp、PySide6 / Qt、anacrolix/torrent、FFmpeg、Chaquopy 等）；本 fork 新增的插件宿主实现沿用 GPL-3.0，独立插件的许可与署名由各插件包自行声明。
