# link-downloader Linux 插件宿主设计

状态：已实现（API v1）；H0～H4 与首个插件 Hanime v0.1.0 已完成并通过离线及集成回归  
日期：2026-12-15  
开发分支：`main`（插件版开发主线；无插件 Linux 版在 `linux-port`；上游支线在 `upstream-main`）

相关仓库：[Hanime 插件仓库](</home/harekasa/hanime-plugin>)（插件包代码、[设计](</home/harekasa/hanime-plugin/docs/design.md>)、[可行性报告](</home/harekasa/hanime-plugin/docs/feasibility-report.md>)）

## 0. 分支与仓库策略

- `main`（本分支）：插件版开发主线，包含 Linux 适配和插件宿主；日常功能开发在这里进行。
- `linux-port`：无插件 Linux 功能复刻分支；只保留原版功能和 Linux 平台适配，始终作为原版的 Linux 实现维护。
- `upstream-main`：原作者上游主线的支线；只跟随 `origin/main`，不加入本 fork 的自定义修改。
- 插件版与无插件版分开维护，不把插件改动合并进 `linux-port`；插件功能只在 `main` 提供。
- Hanime 插件在独立的 `hanime-plugin` 仓库开发和发布；宿主仓库不放插件代码、插件依赖或站点专用常量。

## 1. 目标

在 Linux 桌面版中增加一套**通用插件宿主**，让独立的插件包可以按需接入原生能力：

- 插件外部发布，用户自行安装、启用；**不随 Linux 版本发布，不进入基础功能路径**；
- 插件通过稳定的宿主 API 注册网站解析器、添加原生解析/下载任务、提供扩展 UI 页面；
- 插件可复用宿主的浏览器验证/Cookie 读取、加密存储、通知、外部打开等能力；
- 没有插件或插件被关闭时，基础软件行为不变；插件初始化失败不能拖垮宿主；
- Hanime 插件是这个插件系统的第一个使用方，插件本身不写入宿主的站点专用代码。

## 2. 已确认的决策

| 主题 | 决策 |
|---|---|
| 插件仓库 | 新建独立插件仓库；宿主与插件可分别修改、测试、发版 |
| 宿主基线 | 先把 `linux-port` 同步到上游 v2.8.1，再开始插件宿主实现 |
| “观看” | 首版通过系统外部播放器/浏览器打开（沿用 get-hanime 的 xdg-open 行为）；内嵌播放器后续再做 |
| 启用方式 | 宿主设置里开关，重启生效 |
| 发布方式 | 插件包独立发布；Linux 版本不捆绑，宿主依赖也不因 Hanime 增加站点专用库 |
| 插件性质 | 本机安装、用户启用的可信 Python 代码，运行在宿主进程内；首版不做沙箱 |

由上述决策推导出的默认方案（如无异议按此实现）：

- 插件以 zip/目录形式从本机安装；
- 插件页面注册在主窗口侧栏的“插件”分组；
- 插件用 PySide6 构建自己的页面，宿主提供主题令牌、通知、外部打开等公共服务；
- 宿主提供 yt-dlp、PySide6、curl_cffi 等已有运行库；第三方专用依赖随插件包附带；
- 插件数据（配置、Cookie、浏览器配置）放在插件自己的数据目录，不混入宿主站点登录。

## 3. 前置：宿主同步上游 v2.8.1（H0，已完成）

宿主目前是 v2.7.1 加 4 个 Linux 适配提交；上游已发布 v2.8.0 / v2.8.1。两边都没有现成插件系统，因此插件系统需要新增。上游 v2.8 带来微信视频号、抖音合集/短剧、PikPak、录直播、图文选图、失败解释等大量改动，插件宿主必须以同步后的代码为基线。

已知重叠（v2.7.1→两侧都改）的文件：

- `app/app_update.py`、`app/browser.py`、`app/config.py`、`app/core.py`、`app/danmaku.py`、`app/gui.py`、`app/pan.py`、`app/pan_ui.py`、`app/settings_dialog.py`、`app/update_ui.py`；
- `README.md`、`.github/workflows/r2-release.yml`、`tools/sync_release_to_r2.py`。

同步步骤：

1. 为当前 `linux-port` 建备份分支；
2. 以**合并提交**方式合入 `origin/main`（上游 v2.8.1），不做历史重写；冲突逐文件保留两侧行为；
3. 把新增平台相关代码逐处审计（`.exe` 路径、`winreg`、Job、剪贴板、系统打开方式、进程组等）；
4. 更新 `requirements-linux.txt` 到上游依赖版本（从 v2.8.1 的 `requirements.txt` 去掉只在打包用的项，注意新增的 `zxing-cpp`）；
5. 运行 `tools/test_core_offline.py`、`tools/test_app_update.py` 等离线测试；在 X11 上启动并完成一次解析/下载冒烟；
6. 把影响写入 `LINUX.md`，确认 Linux 原有能力（XDG 数据目录、ffmpeg 路径、浏览器发现、单实例、加密存储、剪贴板等）没有回归。

验收：合并后的 Linux 版本可启动、核心解析与下载可用、离线测试通过，之后才能开始 H1。

**完成记录（2026-12-15）**：

- 备份分支：`backup/linux-port-pre-v2.8.1`；
- 合并提交：`556a207`（`linux-port`，父提交 `57ca91b` 和上游 `55027f1` / v2.8.1）；
- 冲突文件 `README.md`、`app/browser.py`、`app/core.py`、`app/gui.py` 已逐文件合并；Linux 平台改动保留；
- 重新适配了上游新增的 `library_ui.py`（`sysopen` / ffmpeg 路径）和 `gif.py` / `core.py` 的新 ffmpeg 调用；
- `requirements-linux.txt` 已对齐 v2.8.1 依赖（含新增的 `zxing-cpp`）；
- 离线测试：`tools/test_core_offline.py` 261 个用例通过（17 个按平台跳过），`tools/test_app_update.py` 44 个通过；
- 冒烟：`main.py --selftest` 中浏览器/安全存储/内核检查通过；`QT_QPA_PLATFORM=offscreen` 启动 15 秒无异常；
- 浏览器模块在 Linux 上以 Chrome 和 Edge 各做了一次无界面读取测试；
- 之后从 `linux-port` 创建插件开发分支；本次仓库结构调整后，插件版成为 `main`，原上游 `main` 作为 `upstream-main` 支线保留。

## 4. 插件包与生命周期

### 4.1 包格式

插件包是一个带 `plugin.json` 的目录或 zip，示意：

```text
hanime-0.1.0.zip
├── plugin.json
├── src/
│   └── hanime_plugin/
│       ├── __init__.py        # register(context)
│       └── ...
├── vendor/                    # 可选，随插件附带的第三方依赖
├── README.md
└── LICENSE
```

`plugin.json` 草案：

```json
{
  "id": "hanime",
  "name": "Hanime 浏览与下载",
  "version": "0.1.0",
  "api_version": 1,
  "min_host_version": "2.8.1",
  "entry": "hanime_plugin:register",
  "description": "Hanime 浏览、源地址解析与原生下载",
  "author": "Harekasa",
  "license": "GPL-3.0",
  "adult": true
}
```

- `id` 只允许小写字母、数字、连字符；安装路径由它决定；
- `entry` 指向 `模块:函数`，函数接收一个 `PluginContext`；
- `api_version` 与宿主不兼容时，插件列为不兼容，不加载；
- 插件运行所需但宿主未提供的第三方包放在 `vendor/`，随包分发并保留许可证；宿主在加载时只把该插件的 `src/`、`vendor/` 加入导入路径。

### 4.2 安装与数据目录

```text
DATA/plugins/
├── installed.json             # 已安装记录、启用状态、版本、安装时间
└── <plugin_id>/
    ├── code/                  # 插件解包代码（只读语义；更新时整体替换）
    ├── data/                  # 插件配置、加密 Cookie（更新时保留）
    └── browser/               # 该插件专用浏览器配置（更新时保留）
```

实际实现采用 `code/`、`data/`、`browser/` 分离布局，确保插件更新时自动保留配置与浏览器验证数据，且插件间互相隔离。

- 安装：设置 → 插件 → “从文件安装…”，选择 zip；校验 manifest、api_version、路径安全后复制到插件目录；
- 新装插件默认不启用，需要用户在插件列表里启用；启用/关闭后提示重启；
- 卸载删除插件代码；插件数据是否一起删除由确认框说明；
- 宿主启动时扫描 `installed.json`，只导入已启用的插件；
- 插件初始化（import、register）异常时记录错误并在插件列表显示原因，本次运行停用该插件，基础功能照常；
- 插件页面工厂抛异常时在页面位置显示错误提示，不影响其它页面。

### 4.3 信任与安全

首版明确假设：**插件是用户主动安装的可信代码**，与宿主同进程运行，Python 无法提供真正的权限隔离。manifest 的 `adult` 等标记用于提示，不构成沙箱。实现仍要做：

- zip 解包禁止绝对路径、`..`、符号链接和超大条目，防止安装过程越界写文件；
- 不在安装时执行任何脚本；
- 明确告知用户插件可读写本机数据、访问网络，安装前需要信任来源；
- 插件默认关闭，不自动下载、不自动更新；首版不做签名/目录市场；
- 插件日志带插件 id 前缀，默认不输出 Cookie 和页面正文。

## 5. 宿主 API v1

插件入口：

```python
def register(context):
    ...
```

`context` 是宿主注入的稳定服务对象。插件不导入宿主内部模块；需要的宿主能力都经 `context` 获取。API 用整数 `API_VERSION = 1` 标识。首版只做下面这些扩展点，新增方法是兼容的，破坏性变化才升 API 版本。

### 5.1 `context.info` 与日志

- `context.info.api_version`、`context.info.host_version`、`context.info.plugin_id`；
- `context.log.info/warning/error(text)`：写入宿主日志并带插件名字；
- 插件线程调用 UI 相关服务需要遵守各服务的线程约定。

### 5.2 UI 扩展：`context.ui`

| 能力 | 说明 |
|---|---|
| `add_page(key, title, factory, icon=None)` | 在侧栏“插件”分组注册一个页面；`factory()` 返回 `QWidget`，页面惰性创建；key 在插件内唯一、宿主全局带插件 id 命名空间；`icon` 接受宿主内置图标名（`app/icons.py` 的 `BODIES` 键，未知值回退为 `cube`） |
| `open_page(key)` | 让主窗口切换到该插件的页面（可选，给快捷入口用） |
| `notify(text, kind='info')` | 复用宿主通知/提示条 |
| `alert(title, text)` / `confirm(title, text, ...)` | 宿主风格模态确认框 |
| `open_external(url)` | 用系统默认播放器/浏览器打开地址，用于“观看” |
| `run_on_ui(fn)` | 把回调安全地投递到界面线程；插件后台线程更新页面前使用 |
| `theme` / `on_theme_changed(fn)` | 提供语义颜色、字体缩放、深色标记；宿主切换主题时通知插件刷新 |

约束：

- 页面内部布局、图片加载和交互由插件自己用 PySide6 实现；宿主首版不把内部控件类作为公共 API 暴露；
- 插件页面必须使用宿主主题令牌/字体设置，不能写死颜色；
- 插件不能直接改主窗口的侧栏、结果列表、设置面板内部；需要原生结果卡片时用 `tasks.add_url`；
- 插件页面的创建和销毁由宿主管理；禁用/卸载插件要求重启，因此首版不做运行时卸载。

### 5.3 解析器扩展：`context.extractors`

- `register(factory, platform_name=None)`：
  - `factory()` 返回一个 yt-dlp `InfoExtractor` 实例（宿主每次创建 `YoutubeDL` 时调用），插件可以给它注入自己的客户端；
  - 宿主把这些实例注册进解析、下载和 `Parser._reparse` 使用的 yt-dlp 中；
  - `platform_name` 用于解析卡片和历史记录中的平台显示名；
  - 同一 extractor key 冲突时宿主报告冲突并跳过后注册者。
- 插件应在 `register(context)` 阶段完成注册；宿主解析开始时按当前启用的插件组装提取器；
- 没有插件时，相关链接仍在 yt-dlp 通用解析/嗅探路径中按基础能力处理。

### 5.4 原生任务：`context.tasks`

- `add_url(url, *, prefer_height=None, auto_download=False)`：
  - 在主窗口“解析结果”里创建普通结果卡片，走宿主的 `Parser` 与 `DownloadManager`；
  - 若给出 `prefer_height`，解析完成后自动选中高度匹配的清晰度（找不到时按宿主默认最高画质）；`auto_download=True` 时立即开始下载；
  - 可以从插件页面的界面回调调用，宿主负责切回解析页并保证线程安全；
  - 是否重复解析、历史记录、续传、暂停等全部沿用宿主逻辑。
- 这是插件把解析结果交给原生下载链路的**唯一**入口；不在插件里复制下载队列。

### 5.5 浏览器验证：`context.web`

首版只提供已验证必要的一项能力：**人工完成站点验证并取回 Cookie/UA**。

```python
capture = context.web.capture_site(
    "https://example.com/",
    profile="main",
    title="登录 / 验证站点",
    message="在打开的窗口中完成验证，看到正常页面后关闭它。",
    browser="",                  # 可选：优先浏览器
    user_agent="",               # 可选：验证窗口与直连共用的 UA
)
# 返回 SiteCapture，用户取消时返回 None
# capture.cookies: [{name, value, domain, path, expires, secure, httpOnly, ...}, ...]
# capture.user_agent / capture.browser / capture.profile / capture.captured_at
```

- 宿主用独立配置目录以普通窗口（不带调试端口）打开 URL，对话框仅提供「取消」按钮（避免提前强杀浏览器导致 Chrome 尚未落盘 Cookie）；用户验证/登录后正常关闭浏览器窗口，宿主检测到进程组退出后自动以无界面方式读取 Cookie 和 UA；
- `capture_site` 会阻塞在宿主模态对话框中，**必须在界面线程调用**（后台线程请先通过 `context.ui.run_on_ui` 切回界面线程）；用户取消时返回 `None`；
- profile 由插件指定，实际目录在插件 `browser/` 下，不能与宿主登录配置目录混用；
- 宿主使用与主软件相同的代理设置；传给 Chrome 的 `--proxy-server` 会自动规范化为 `scheme://host:port`（去掉路径与结尾斜杠，并将 `socks://` 转为 `socks5://`，避免 `ERR_NO_SUPPORTED_PROXIES`）；
- 返回的 Cookie 为该浏览器配置中的全部 Cookie，插件需自行按域名过滤并决定是否加密保存；
- 调用方在界面线程触发时使用宿主自己的忙碌状态/对话框，不阻塞其他插件；
- 可行性阶段已验证：无 Cookie 时直连/cloudscraper 都被 Cloudflare 挑战，人工验证后直连可用；浏览器验证窗口与直连 UA 必须一致；
- 这个服务只解决“浏览器人工过验证 + Cookie 读取”，不承诺自动过 Cloudflare。后续如确需无界面 DOM 兜底，再作为 API v1 的增量能力加入；首版 Hanime 插件直接走 HTTP 直连。

### 5.6 数据存储：`context.storage`

- `data_dir`：该插件独立数据目录，首版按用户私有权限创建；
- `load_json(name)` / `save_json(name, data)`：配置和状态；
- `save_secret(name, bytes)` / `load_secret(name)`：调用宿主的 `secure_store` 加密落盘，用于 Cookie 等敏感数据；
- 文件名限制在插件目录内，禁止路径穿越；插件间不可互相读取对方的 storage API 数据（但 Python 同进程本质上不设防，见信任模型）。

### 5.7 网络与宿主环境

- `context.network.proxy`：宿主当前代理设置（可为空），插件直连请求应与它一致；
- 宿主提供并保证可导入的运行库：`PySide6`、`yt_dlp`、`curl_cffi`（以及 Python 标准库）；插件专用依赖随插件包附带；
- 首版不提供通用的宿主 HTTP 客户端服务；插件可用 curl_cffi 自己实现站点客户端，以保持站点逻辑独立。

## 6. 宿主集成点（实现 H1/H2 时改动）

- 新增 `app/plugins/`：manifest、manager、loader、context/service 实现、数据/状态管理；
- `app/gui.py`：初始化插件管理器、在侧栏“插件”分组挂载页面、提供 `tasks.add_url` 的界面桥接；
- `app/settings_dialog.py`（或同步 v2.8.1 后的设置面板）：新增“插件”管理区；
- `app/core.py` / `app/extractors.py`：让每个 yt-dlp 会话包含已启用插件的提取器；
- `app/browser.py`：提供独立 profile、额外参数（UA/代理）、无界面读取 Cookie；Linux 适配；代理 URL 规范化；
- 插件 UI 主题/通知/外部打开的桥接；
- 不改 Android 的 `syncPythonCore` 列表；插件宿主仅桌面端生效。普通 Windows 上游也不应被此功能影响（代码尽量放独立模块）。

宿主本身不包含任何 Hanime 站点常量、选择器、域名或 UI 文案。

## 7. 双线开发计划

### 宿主线（H）

1. **H0**：同步上游 v2.8.1（见第 3 节）。
2. **H1**：插件 manifest / 安装 / 状态 / loader / 失败隔离。
3. **H2**：插件管理界面、侧栏页面注册、主题/通知/外部打开。
4. **H3**：解析器注册、`tasks.add_url`、`web.capture_site`、storage、network.proxy。
5. **H4**：SDK 文档、示例/测试插件、回归测试、确认发布包不包含插件。

### Hanime 插件线（P）

1. **P0**：独立插件仓库骨架、manifest、fake host 测试夹具、依赖打包（BeautifulSoup）；
2. **P1**：移植解析、客户端、浏览器验证调用、加密 Cookie 与提取器；
3. **P2**：插件页面（首页/搜索/详情）、标签跳转、外部打开；
4. **P3**：接入原生解析/下载、安装包、集成测试与发布说明。

依赖顺序：

```text
H0 同步 v2.8.1
    │
    ├─ H1 → H2 → H3 ─┐
    │                 ├─ 集成验证（安装→启用→解析→下载）
    └─ API v1 契约 ─┼─ P0 → P1 → P2 → P3
```

P0 的纯解析可以在 fake host 上先行，P1 需要宿主 `web`/`storage`/`extractors`/`tasks` 的最终签名；因此 API v1 契约要在 H1 开始前冻结。

## 8. 测试与验收

- 宿主：mock 测试插件（不随发行包发布）验证加载、启用、页面注册、解析器注册、任务入口、失败隔离；没有插件时启动、解析、下载全部保持原样；损坏 manifest、API 不兼容、zip 越界、插件初始化异常都不能让宿主崩溃；
- 插件：fake host 测解析器/客户端/页面；真实宿主做端到端安装、启用、Hanime 首页/搜索/详情/外部打开、点击清晰度生成原生卡片并下载；
- 发布：宿主发布目录/源码包的构建清单确认不含插件；插件包独立 zip 含 manifest、许可证与依赖；
- 安全：日志不出现 Cookie/视频地址；插件数据目录权限正确；卸载确认；无自动联网安装。

## 9. 风险与待定

| 风险 | 应对 |
|---|---|
| 上游 v2.8.1 同步冲突、Linux 适配回归 | H0 单独验收，先备份分支，逐文件保留两侧改动；等基线稳定后再加插件钩子 |
| 插件 API 随宿主升级破坏兼容 | API 版本化、H0 后冻结 v1、插件清单声明兼容范围、在宿主测试中跑示例插件 |
| 插件是进程内可信代码，无法沙箱 | 明确信任提示、默认关闭、手动安装、无自动升级；后续再评估隔离 |
| 插件 UI 与宿主风格漂移/主题切换失效 | 提供主题令牌与刷新通知，页面工厂由宿主统一挂载；不暴露内部控件类 |
| 插件专用依赖污染宿主 | 依赖随插件包附带；宿主只提供通用运行库；Hanime 不加入宿主 requirements |
| Edge/Chrome 的 UA、代理与验证窗口不一致 | 验证服务由宿主统一启动并返回 UA；代理和 UA 与直连保持一致；首版优先 Chrome |
| 无界面 DOM 兜底暂不暴露 | 直连已实测可用；若后续站点强制要求浏览器渲染，再增量扩展 `web` 服务 |
| 启用后需重启 | 设置中明确提示；首版不做运行时卸载，后续另设计 dispose/热切换 |

待确认（开始实现前）：

1. 独立插件仓库的名称、路径和远端；建议 `hanime-plugin`（宿主 API 文档留在宿主仓库）；
2. 是否接受“本机可信插件、无沙箱、zip 手动安装”的信任模型；
3. 首版插件页面放在侧栏“插件”分组是否合适；
4. 是否接受插件专用第三方依赖随插件 zip 附带（Hanime 的 BeautifulSoup），而不是加入宿主 requirements。
