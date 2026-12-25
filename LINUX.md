# Linux 运行说明（插件版主线）

官方只发 Windows 安装包和安卓 apk，本仓库的 `main` 分支是 Linux 插件版主开发线：在原版功能和 Linux 平台适配之上加入通用插件宿主（macOS 应该也能跑，没测）。插件包本身独立发布、另行安装。

当前基线：上游 **v2.9.7** + Linux 平台适配 + 插件宿主。分支关系：

- `main`（本分支）：插件版开发主线；
- `linux-port`：无插件 Linux 功能复刻分支，不包含插件宿主；
- `upstream-main`：只跟随原作者 `main` 的上游支线。

插件宿主的设计、API 和实现说明见 [docs/plugin-system-design.md](docs/plugin-system-design.md)；插件功能不在 `linux-port` 上开发。

下表的「相对原版改了哪些地方」主要是 Linux 平台适配清单；插件宿主相关改动不逐项列在这里。

## 装依赖

```bash
./安装依赖.sh          # 建 .venv，装 requirements-linux.txt
```

系统需要安装 `python3`（3.10+）和 `ffmpeg`：

```bash
sudo apt install ffmpeg     # Ubuntu / Debian
```

## 启动

```bash
./启动.sh
```

想把图标放进应用菜单和桌面：

```bash
./安装应用图标.sh
```

## 数据放在哪

| 内容 | 路径 |
|---|---|
| 设置、下载历史、登录信息、头像、日志 | `~/.local/share/VideoDownloader/`（设了 `XDG_DATA_HOME` 就跟着走；显式设了 `APPDATA` 也认，用来做便携版或测试） |
| 下载的文件 | 系统「下载」文件夹下的 `链接解析下载器/`（中文系统是 `~/下载/链接解析下载器/`；Windows 仍是 `~/Downloads/链接解析下载器/`；可在设置里改） |
| 登录信息密钥 | `~/.local/share/VideoDownloader/.secure_key`（权限 0600） |

## 相对原版改了哪些地方

| 文件 | 改动 |
|---|---|
| `app/config.py` | 数据目录按 XDG 放 `~/.local/share`；默认下载目录读 XDG 的「下载」目录（`XDG_DOWNLOAD_DIR` / `xdg-user-dir`），不再写死 `~/Downloads`，旧版本写下的默认路径会迁过来；`ffmpeg_dir()` 找不到自带的 ffmpeg 时回退到系统 PATH，通过 `ffmpeg_executable()` / `ffprobe_for()` 定位工具 |
| `app/bilibili.py` | 数据目录跟 `config.DATA` 走（不再只看 `%APPDATA%`） |
| `app/core/` | 弹幕版合成、字幕嵌入、GIF 转换等用 ffmpeg 时走跨平台的 `ffmpeg_executable()`；Linux 上启用已经可用的浏览器登录 Cookie 自动刷新（与 Windows 相同） |
| `app/danmaku.py` | ffprobe 改成跟 ffmpeg 同目录查找（兼容 `ffprobe.exe` / `ffprobe`） |
| `app/pan.py` | 网盘引擎文件名按平台取 `pan-engine.exe` / `pan-engine`。Linux 仅向引擎子进程传递派生的账号密钥，重启后可继续读取账号 |
| `app/browser.py` | 上游 v2.8.1 的多浏览器、独立 profile、`extra` 启动参数与 Linux 适配合并：Linux / macOS 在 PATH 和固定路径里找 Edge / Chrome / Brave / Chromium / Vivaldi，用 `ps` 找进程（排除后台网页使用的 `-page-` profile）、`kill` 结束（浏览器进程自成一组，退出时整组收掉）；多浏览器登录/嗅探/网页读取走同一套接口 |
| `app/gif.py` | ffprobe 改成用 `config.ffprobe_for()`，不再写死 `ffprobe.exe` |
| `app/library_ui.py` | 新增的“已下载的视频”页面改用 `sysopen.open_path` 打开文件，ffmpeg/ffprobe 路径改走 `ffmpeg_executable()` |
| `app/single_instance.py` | 加 POSIX 单实例：先在 `XDG_RUNTIME_DIR`（写不了就临时目录）建 Unix socket，后开的连上去说一声就退出，前一个把窗口抬出来；socket 文件残留时能自己接管 |
| `app/secure_store.py` | Linux / macOS 上用 AES-GCM 加密（密钥文件 0600），不再明文落盘 |
| `app/gui.py` | 找不到 ffmpeg 的提示按平台给（Linux 提示 apt 装 ffmpeg）；非 Windows 上用 `setDesktopFileName` 把窗口和 `.desktop` 关联（dock 里显示对的图标）；全局快捷键在非 Windows 上静默跳过，不再弹「注册失败」；上游新增的“打开已有文件”改走 `sysopen` |
| `app/app_update.py` | 非 Windows 不检查“软件新版本”（官方只发 exe / apk），避免弹出装不了的安装包 |
| `app/sysopen.py` | 新增：`os.startfile` 的跨平台封装（Windows `startfile` / macOS `open` / Linux `xdg-open`），「打开文件」「打开下载文件夹」「在文件夹中显示」都走它 |
| `requirements-linux.txt` | 和上游 v2.9.7 的解析依赖对齐（`yt-dlp 2026.12.12` / `yt-dlp-ejs 0.9.0` / 新增 `zxing-cpp 3.2.2`，去掉仅打包用的 pyinstaller） |
| `requirements-linux.txt` / `启动.sh` / `安装依赖.sh` / `安装应用图标.sh` / `链接解析下载器.desktop.in` | 新增的启动和安装脚本 |

## 网盘 / Telegram / 磁力（pan-engine）

这些功能靠 `pan/` 里的 Go 引擎。Linux 上要自己编译一份：

```bash
# 装 Go 1.27+（go.mod 要求），然后
cd pan && go build -tags nowebtorrent,purego_utp,nosqlite -trimpath -ldflags "-s -w" -o bin/pan-engine ./cmd/pan-engine
```

编出来的 `pan/bin/pan-engine` 会被源码版直接使用（打包版找的是 `_MEIPASS` 里的同名文件）。

## 已知限制

- **AI 助手（MCP）**依赖 Windows 的 DPAPI、文件锁和进程通知。Linux 不启动助手，也不显示对应的设置页。
- YouTube 的 JS 验证可使用系统安装的 Node.js 或 Deno。上游的 Deno 自动安装仅适用于 Windows。

- **从浏览器导入 Cookie / 网页嗅探**要电脑上装着 Edge / Chrome / Chromium（Linux 下也在 PATH 里找）：给软件一个独立配置目录，登录完由它自己把 Cookie 交出来。没装浏览器时这些功能会提示找不到浏览器，其余照常。
- **全局快捷键**（Ctrl+Alt+D）是 Windows 独占的 `RegisterHotKey`，Linux 上不生效（启动时只记一行日志，不再弹提示）；临时要解析剪贴板可以用托盘菜单或再启动一次软件。
- **托盘图标**依赖桌面环境的 StatusNotifier 支持；GNOME 需要装 AppIndicator 扩展才能看到。
- 终端里设了 `http_proxy` 的话，B站 这类国内站点会被当成境外流量拒绝（HTTP 412：网络连接失败）；要用代理请在软件 设置 里单独填。
- 上游 v2.8.1 新增的微信视频号、抖音合集 / 短剧、PikPak、录直播、图文选图等功能走的是原有通用链路，Linux 上未逐项做人工验证；遇到问题按普通 Linux 适配问题处理。
- 软件自身的版本更新在 Linux 源码版关闭（官方只发 exe / apk），更新用 `git pull` 和重装依赖；解析内核的在线更新仍按原逻辑可用。

## 跑上游自带的离线测试

测试使用临时数据目录和本机模拟服务器，Linux 上直接跑：

```bash
.venv/bin/python tools/test_core_offline.py     # 解析 / 下载 / 浏览器 / 解析器扩展等核心逻辑
.venv/bin/python tools/test_app_update.py       # 更新检查与安装包逻辑
```

想手动换数据目录（不动本机的设置和历史）：`APPDATA=$(mktemp -d) ./启动.sh`，或设 `XDG_DATA_HOME`。
