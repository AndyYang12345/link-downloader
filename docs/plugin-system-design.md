# link-downloader 插件宿主：插件接口与设计

状态：Host API v1 已实现；适用于本仓库 `main` 的插件版宿主。  
最后更新：2026-12-15

本文档只规定插件宿主的通用接口、插件包格式和实现方式。具体已支持的插件列表在项目 README 中维护，不在本文档内列出；插件代码和插件依赖也不进入宿主仓库。

## 1. 目标与边界

- 插件由独立仓库维护，用户自行安装和启用，**不随宿主发行包发布**。
- 插件可以注册侧栏页面和 yt-dlp 提取器，接入宿主原生解析卡片与下载队列，使用宿主的浏览器验证、存储、通知和主题能力。
- 没有插件或插件关闭时，宿主保持原始功能不变；某个插件初始化失败不能拖垮宿主。
- 插件是运行在宿主进程内的可信本机 Python 代码；v1 不提供沙箱、远程插件商店或自动更新。
- 安装、启用、关闭和卸载都在重启宿主后生效；v1 不做运行时卸载/热重载。
- 宿主不包含站点专用解析代码、选择器、域名或插件专用依赖。插件自己的第三方依赖由插件包自行携带。

## 2. 分支与文档

- `main`：插件版宿主和开发主线，本文档对应这一分支。
- `linux-port`：无插件 Linux 功能复刻分支；不包含插件宿主。
- `upstream-main`：只跟随原作者上游 `main` 的支线。
- 已支持插件列表只在 README 中维护；本设计文档不依赖任何具体插件仓库。

宿主侧主要实现：

| 文件 | 作用 |
|---|---|
| `app/plugins/manifest.py` | `plugin.json` 校验和宿主/API 版本兼容检查 |
| `app/plugins/store.py` | 插件安装目录、启用状态、zip 安全安装/更新/卸载 |
| `app/plugins/loader.py` | 注入插件 `src`/`vendor` 路径、导入 entry 并调用 `register(context)` |
| `app/plugins/registry.py` | 进程内 yt-dlp 提取器注册表及回滚 |
| `app/plugins/api.py` | 传给插件的 Host API v1 上下文 |
| `app/plugins/manager.py` | 启动加载、页面收集与挂载、错误隔离、回滚 |
| `app/plugins/web_ui.py` | 浏览器站点验证窗口、Cookie/UA 捕获 |
| `app/gui.py`、`app/settings_dialog.py` | 侧栏页面、宿主桥接、插件管理界面 |

## 3. 插件包与安装

### 3.1 zip 结构

插件 zip 的**根目录**必须有 `plugin.json`。推荐结构：

```text
plugin.json
src/<python_package>/__init__.py
vendor/<plugin-specific-dependencies>
LICENSE
NOTICE.md
```

- `entry` 指向的模块必须能从 `src/`（没有 `src/` 时从插件代码根目录）导入。
- 插件需要随包分发的第三方 Python 库放在 `vendor/`；宿主不会替插件安装站点专用依赖。
- 插件可以自带许可证和第三方依赖许可证。插件仓库不包含在宿主发行包里。

安装时宿主会拒绝：

- 绝对路径、包含 `..` 的成员路径、符号链接；
- 根目录没有 `plugin.json` 的 zip；
- 解压后文件数超过 5000 个或总大小超过 200 MB 的插件包。

### 3.2 清单字段（`plugin.json`）

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | 是 | 小写字母、数字、连字符；`^[a-z0-9][a-z0-9-]{0,63}$` |
| `name` | 是 | 显示名称 |
| `version` | 是 | 插件自己的版本号，供用户和设置页显示 |
| `api_version` | 是 | 必须等于宿主支持的 Host API 版本，当前为 `1` |
| `entry` | 是 | `模块路径:函数名`，例如 `my_plugin:register` |
| `description` | 否 | 设置页显示的简介 |
| `author` | 否 | 作者 |
| `license` | 否 | 许可名称 |
| `homepage` | 否 | 项目主页 |
| `min_host_version` | 否 | 最低宿主版本，按数字部分比较（例如 `2.8.1`） |
| `adult` | 否 | 是否成人内容插件，默认 `false`；设置页会给出标记 |

`api_version` 与宿主版本是两套兼容检查：

- `api_version` 必须与当前宿主完全相同；
- `min_host_version` 必须不高于当前宿主版本。

任一检查不通过时，插件在启动时被跳过，错误显示在插件管理页。

### 3.3 数据目录和状态

插件安装根目录默认是 `config.DATA/plugins`（Linux 默认在用户数据目录下）。每个插件的布局：

```text
plugins/<id>/code/      插件代码（zip 解压后的内容）
plugins/<id>/data/      插件自己的设置、JSON、加密秘密等
plugins/<id>/browser/   插件网站验证使用的浏览器配置
plugins/installed.json  安装记录和启用状态
```

- `install_zip()` 安装或更新插件：新安装默认**关闭**；更新同一 `id` 时保留原有启用状态、`data/` 和 `browser/`。
- `set_enabled()` 只写状态；需要重启宿主后才加载/移除插件。
- `uninstall(id, remove_data=...)` 删除代码；`remove_data=True` 时一起删除插件的 `data/` 和 `browser/`。
- 启用状态保存在宿主用户数据目录，插件包本身不保存状态。

## 4. 生命周期

```text
zip 安装（默认 disabled）
        │
        ├─ 用户启用 → 重启宿主
        │        │
        │        ▼
        │   PluginManager.load_enabled()
        │        ├─ 校验 manifest 和 API/宿主版本
        │        ├─ 创建 PluginStorage 和 PluginContext
        │        ├─ 加载 entry 模块并调用 register(context)
        │        └─ 成功后挂载页面、启用提取器
        │
        └─ disabled 或初始化失败：不加载该插件
```

- 插件加载成功前会出现一个暂存阶段：页面注册先记在 manager 中，加载失败时一起丢弃。
- 初始化失败时会清理该插件的提取器注册和页面注册，错误写入 `manager.errors[id]`；其他插件和宿主继续运行。
- 页面在用户第一次导航到该页时才调用 factory；factory 抛异常、返回非 `QWidget` 时，宿主在页面位置显示错误页，不影响其他页面。
- 启用/关闭/卸载/更新都需要重启宿主；v1 没有插件卸载回调或热重载。
- 提取器注册在 host 构造 yt-dlp 时参与组装；插件关闭后重启宿主，对应提取器不再注册。

## 5. Host API v1

插件在 `register(context)` 中拿到 `PluginContext`：

```python
def register(context):
    info = context.info
    context.log.info('loaded')
```

| 属性 | 说明 |
|---|---|
| `context.info` | `PluginInfo`：`api_version`、`host_version`、`plugin_id`、`plugin_name`、`plugin_version` |
| `context.log` | `info(text)`、`warning(text)`、`error(text)`；日志会带上插件标签 |
| `context.ui` | 侧栏页面、通知、确认、外部打开、主题 |
| `context.tasks` | 把 URL 交给宿主原生解析卡片/下载队列 |
| `context.extractors` | 注册 yt-dlp 提取器 |
| `context.web` | 人工浏览器站点验证和 Cookie/UA 捕获 |
| `context.storage` | 插件的 JSON 与加密秘密存储 |
| `context.network` | 宿主设置的代理 |

### 5.1 UI：`context.ui`

```python
context.ui.add_page(key, title, factory, icon=None)
context.ui.open_page(key)
context.ui.notify(text, kind='info')       # info / ok / error
context.ui.alert(title, text)
context.ui.confirm(title, text, ok='确定', danger=False) -> bool
context.ui.open_external(url)
context.ui.run_on_ui(fn)
context.ui.theme                           # 属性，返回当前主题字典
context.ui.on_theme_changed(fn)
```

页面规则：

- `key` 在单个插件内唯一；宿主内部页面键是 `plugin:<id>:<key>`。
- `factory` 必须是无参可调用对象，返回 `QWidget`。宿主在用户第一次打开页面时调用它，允许惰性构造界面。
- `icon` 只能使用宿主内置图标名（`app/icons.py` 的图标名，如 `film`、`play_circle`）；不支持插件自定义图标文件，未知图标或空值回退到 `cube`。
- 所有界面/控件操作必须在界面线程执行。后台线程完成网络等耗时任务后，用 `context.ui.run_on_ui(fn)` 把更新交回界面线程。
- `notify` 显示宿主通知条；`alert` 显示宿主提示对话框；`confirm` 返回布尔值；`open_external` 用系统默认程序打开 URL。
- `theme` 是宿主当前颜色令牌字典的副本，包含 **theme.P** 中的颜色角色（如 `bg`、`surface`、`text`、`text2`、`border`、`accent`、`ok`、`err`），以及 `dark`、`font_families`、`font_scale`、`side_scale`。插件应使用这些值绘制与宿主一致的界面。
- `on_theme_changed(fn)` 的回调在宿主切换浅色/深色/OLED 主题后执行；回调中应只做刷新样式和重绘。
- 可选 UI 方法在测试用的无界面 host 上可以缺失；生产宿主会提供全部 UI 桥接方法。

### 5.2 提取器：`context.extractors`

```python
context.extractors.register(factory, platform_name=None) -> extractor_key
```

- `factory` 必须返回一个 yt-dlp `InfoExtractor` 实例（或符合其接口的对象）。
- 宿主在构造 yt-dlp 时调用 factory，并把实例加入 `YoutubeDL`。`extractor_key` 由 `InfoExtractor.ie_key()` 决定，必须在宿主内唯一。
- `platform_name` 是可选的平台显示名，用于解析结果卡片/历史记录中的平台标记；不提供时宿主使用内置映射或提取器名。
- 解析入口、格式选择、下载、失败重试和下载历史全部沿用宿主原生流程，插件不需要自己维护下载队列。
- 插件初始化失败时，注册表按 owner 回滚该插件注册的全部提取器。

### 5.3 原生任务：`context.tasks`

```python
context.tasks.download_dir                                                    # -> str（宿主当前下载根目录）
context.tasks.add_url(url, prefer_height=None, auto_download=False, subfolder=None)
added = context.tasks.add_urls(urls, prefer_height=None, auto_download=False, subfolder=None)  # -> int
```

- 把 `url`（或批量 `urls`）作为新的解析卡片加入宿主首页，切到解析页并开始解析。`add_urls` 一次批量提交并保持顺序，跳过已在列表中的重复链接，返回实际新增数量。
- `subfolder`（可选）指定宿主下载根目录下的相对子目录（如 `'my-plugin'`、`'my-plugin/收藏'` 或 `.hanime` 这类以点开头的隐藏目录，自动过滤 `..`、绝对路径和非法字符，保留开头的点）；提取器也可在返回的 yt-dlp `info` 字典中设置 `'vd_subfolder'`，使直接粘贴链接也能按插件独立子目录存放。
- `prefer_height` 是期望的视频高度（如 `720`、`1080`）。解析完成后，宿主在清晰度下拉框中选精确匹配的视频档；找不到时选择最高视频档。它不受宿主「全部仅音频」预设的过滤限制。
- `auto_download=True` 时，解析成功且选档后直接进入宿主原生下载流程；`False` 时只生成结果卡片。
- 如果该 URL 已在解析结果里（且不是错误状态），宿主跳过并提示；不会重复建卡。
- 下载进度、暂停、续传、任务完成都显示在宿主原生界面中。v1 不提供查询任务进度或接收任务完成事件的服务。

### 5.4 浏览器验证：`context.web`

```python
capture = context.web.capture_site(
    url,
    profile='main',
    title='站点验证',
    message='请在浏览器里完成验证。',
    browser='',                 # 可选，例如 'Chrome'；留空用宿主当前浏览器
    user_agent='',              # 可选；留空自动读取浏览器 UA
)
# SiteCapture 字段：
#   cookies: list[dict]      当前配置目录里的全部 Cookie（CDP Cookie 结构）
#   user_agent: str
#   browser: str
#   profile: str
#   captured_at: float
# 用户取消 / 关闭对话框时返回 None
```

行为：

- 使用插件自己的配置目录中的普通浏览器窗口打开 URL，**不带调试端口**。配置路径是 `plugins/<id>/browser/<profile>`，因此和宿主登录配置及不同插件互相隔离。
- 用户完成站点自己的验证（如 Cloudflare、登录等）后必须**正常关闭该浏览器窗口**；宿主检测到窗口进程组结束后，用同一配置无界面启动浏览器读取 Cookie 和 UA，再关闭并返回。窗口没有关闭时不能读取配置。
- profile 名只允许字母、数字、点、下划线和连字符，最长 40 个字符。
- 浏览器只支持 Chromium 系（Edge、Chrome、Chromium、Brave、Vivaldi）；`browser` 传给宿主浏览器选择逻辑，不存在时回退到已安装的浏览器。
- `user_agent` 非空时以该 UA 启动验证窗口并原样返回；为空时从无界面读取的实际 UA 中把 `HeadlessChrome` 修正为 `Chrome` 后返回。
- 宿主使用用户在宿主设置中配置的代理传给浏览器；末尾斜杠会被规范化，避免 Chrome 的 `ERR_NO_SUPPORTED_PROXIES`。
- 返回的是该插件配置目录中的全部 Cookie，不做域名过滤；由插件决定保存哪些。
- 一个宿主进程同一时间只允许一个验证窗口。整个调用是模态阻塞的，必须在界面线程调用。
- 宿主不实现自动人机验证/自动登录：验证由用户在浏览器里完成；宿主不提供绕过验证的接口。

### 5.5 存储：`context.storage`

- 存储根目录是 `plugins/<id>/data/`；POSIX 下目录权限为 `0700`。
- `load_json(name, default=None)` / `save_json(name, data)`：读取/原子写入 JSON（临时文件 + `os.replace`）。
- `load_secret(name) -> bytes | None` / `save_secret(name, bytes)`：走宿主的 `secure_store` 加密存储；用于 Cookie、token 等秘密。
- 文件名不能是绝对路径或包含 `..`；插件应自己管理文件名；宿主不清空插件数据，除非用户在卸载时选择同时删除数据。
- 也可以使用 `context.storage.data_dir` 指向的数据目录，但应保证内容都是插件自己的数据。

### 5.6 网络：`context.network`

- `context.network.proxy` 返回宿主设置里的代理字符串（可能为空）。
- 插件自己的 HTTP 客户端应使用该代理；宿主的浏览器验证也使用同一设置。
- v1 不提供默认请求头、Cookie 同步或站点登录服务；需要浏览器态信息的插件应使用 `context.web`。
- 插件自己的网络请求在自己的线程中执行；不要在界面线程做阻塞网络操作。

## 6. 宿主集成接口

宿主窗口（目前是 `MainWindow`）需要实现以下桥接方法；`PluginManager` 将它们传给插件的 UI/任务/网络服务：

```text
plugin_add_page(plugin_id, key, title, factory, icon)
plugin_open_page(plugin_id, key)
plugin_notify(plugin_id, text, kind)
plugin_alert(plugin_id, title, text)
plugin_confirm(plugin_id, title, text, ok, danger) -> bool
plugin_open_external(plugin_id, url)
plugin_run_on_ui(plugin_id, fn)
plugin_theme() -> mapping
plugin_on_theme_changed(plugin_id, fn)
plugin_add_url(plugin_id, url, prefer_height=?, auto_download=?)
plugin_capture_site(plugin_id, url, profile=?, title=?, message=?, browser=?, user_agent=?)
plugin_proxy() -> str
```

- 插件宿主核心不需要 PySide6；`PluginManager(host=None)` 也可用于离线测试。可选桥接方法缺失时按默认值降级；必需桥接方法缺失时抛 `PluginError`。
- `plugin_add_page` 负责把页面加入侧栏“插件”分组和 `QStackedWidget`；页面工厂在第一次导航时调用。
- 页面、通知、确认、外部打开和主题方法在界面线程调用；后台线程使用 `plugin_run_on_ui`。
- 插件页面加入侧栏分组后，没有插件页面时整个分组隐藏；分组展开状态属于宿主的设置数据。
- 设置页「插件」提供安装 zip、启用/关闭、卸载（保留或删除数据）、显示清单/加载错误及兼容性信息。安装和启停都提示重启后生效。

## 7. 安全与信任模型

- 插件运行在宿主进程内，拥有宿主用户的文件和网络权限；v1 **没有沙箱**，不要安装来源不明的插件。
- 插件 zip 只做路径、符号链接、大小和数量校验；这不是安全沙箱。
- 新插件默认关闭；安装不等于激活；需要用户手动启用并重启。
- 没有远程商店、插件签名或自动更新；只允许用户手动安装 zip。
- 宿主不自动加载插件专用依赖；插件 `vendor/` 中的库由插件自行负责许可与安全。
- 插件不得依赖宿主的私有内部模块，应只使用本设计文档列出的 Host API；宿主内部实现变化不保证兼容未公开接口。

## 8. 版本与兼容

- 当前 Host API 版本：`api_version = 1`。
- 宿主版本当前为 `2.8.1`；插件可用 `min_host_version` 声明最低宿主版本。
- 宿主和插件各自独立升级：插件更新自己的 `version`，宿主或 API 变化时通过清单兼容检查阻止不匹配插件加载。
- 破坏性 Host API 变更必须提升 `api_version`；新能力应优先以向后兼容的方式加入。
- 版本检查失败不会阻止其他插件加载；设置页展示失败原因。

## 9. 开发一个插件（通用示例）

最小插件：

```json
{
  "id": "demo",
  "name": "Demo",
  "version": "0.1.0",
  "api_version": 1,
  "entry": "demo_plugin:register",
  "min_host_version": "2.8.1",
  "description": "示例插件",
  "author": "example",
  "license": "GPL-3.0",
  "adult": false
}
```

`src/demo_plugin/__init__.py`：

```python
from PySide6.QtWidgets import QLabel


def register(context):
    context.ui.add_page('home', 'Demo', lambda: QLabel('Hello from demo'), icon='cube')
    context.log.info('demo loaded')
```

- 页面 key 在同一插件内不能重复；需要新页面时调用多次 `add_page`。
- 如果插件提供提取器，用 `context.extractors.register(...)` 注册 `InfoExtractor` 子类的 factory。
- 如果需要在页面里打开站点验证，使用 `context.web.capture_site(...)`；不要自行启动带调试端口的浏览器。
- 需要下载时使用 `context.tasks.add_url(...)`，不要自己维护下载队列。
- 打包时将 `plugin.json`、`src/`、`vendor/` 和所需许可证打成 zip；用户通过设置页安装。

## 10. 测试与验证

宿主离线测试覆盖：

- manifest 校验、API/宿主版本兼容、zip 安装/更新/安全路径；
- 加载成功/失败回滚、提取器注册与平台名、页面挂载；
- Host API 的 tasks / web / UI / storage / network 桥接；
- 插件初始化失败时宿主继续运行。

常用测试命令（在宿主仓库根目录）：

```bash
.venv/bin/python tools/test_plugins_offline.py
.venv/bin/python tools/test_core_offline.py
.venv/bin/python tools/test_app_update.py
```

插件自己的解析、界面和宿主集成测试应放在插件仓库；跨仓库集成测试建议使用临时数据目录、合成 HTML 和假 HTTP 响应，不依赖真实站点。GitHub Actions 的「插件版检查」工作流运行宿主测试并构建 Linux 分发包。

## 11. 当前限制

- 不提供运行时卸载或热重载；插件更新、启停、卸载后需重启。
- `tasks.add_url()` 只负责创建宿主原生任务，v1 没有下载进度回调、任务查询或取消 API。
- 页面 `icon` 只能使用宿主图标名，不支持插件自带图标资源。
- 浏览器验证必须由用户手动完成并正常关闭窗口；不提供自动验证绕过。
- 插件没有隔离/权限限制；恶意插件和宿主同权限。
- 不支持远程插件市场、签名校验或自动更新。
- 插件页面使用 Qt 控件，需遵守界面线程规则；长耗时操作必须放到后台线程再用 `run_on_ui` 更新界面。

## 12. 跨移动端插件协议（Android 与鸿蒙通用）

为了在没有 PySide6 / Qt 的移动端（Android Jetpack Compose + Chaquopy、后续鸿蒙 ArkTS + CPython N-API）运行**同一份插件 zip 包**，且保持宿主零站点代码，Host API v1 补充了以下跨平台可选能力：

- `context.platform`：`desktop` / `android` / `harmony`。插件在 `desktop` 上照常注册 Qt 页面；在移动端（或全平台）注册纯 Python 媒体源。
- `context.web.supports_fetch` 与 `context.web.fetch(url, method='GET', headers=None, timeout=20.0, binary=False) -> WebResponse`：通过移动端原生浏览器内核（Android WebView / 鸿蒙 ArkWeb，与验证窗口共享 `CookieManager` 与真实浏览器 TLS/UA 指纹）发起请求，无需在移动端交叉编译 `curl_cffi`。
- `context.ui.register_media_source(key, title, provider, *, icon=None, adult=False)`：注册通用媒体源提供器，由原生端渲染首页、搜索/筛选/分页、长按多选批量下载、详情页、内置播放器（Media3 / AVPlayer）、观看列表、自定义多收藏夹、随机播放、历史与管理页。
- 统一 JSON 桥接层 `app/plugins/mobile_bridge.py`：纯 Python 标准库实现，向原生层暴露 `init` / `list_plugins_json` / `install_zip_json` / `set_enabled_json` / `uninstall_json` / `media_sources_json` / `media_call_json` / `media_image_bytes`；原生端只需注入 7 个回调（`capture_site`、`web_fetch`、`add_urls`、`open_external`、`notify`、`download_dir`、`proxy`），Android 与鸿蒙完全复用同一份桥接协议。
- Android 插件版使用独立包名 `com.videodl.plugin`（与原作者 `com.videodl.app` 并存，可在鸿蒙卓易通中直接共存安装）。
