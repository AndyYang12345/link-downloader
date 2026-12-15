# 交接文档：link-downloader 插件宿主与 Hanime 插件

最后更新：2026-12-15  
状态：宿主插件系统（含关键路径 GUI 桥接测试）与独立 Hanime 插件包 v0.1.0 已实现并在本地安装验收。

> **本文是插件实现阶段的历史交接快照。** 仓库分支结构已经重组：现在 `main` 是插件版开发主线，`linux-port` 是无插件 Linux 功能复刻分支，`upstream-main` 是只跟随原作者的上游支线。下文中的 `feat/plugin`、合并回 `linux-port` 等旧流程不再适用；当前分支与运行说明以 [README.md](README.md) 和 [LINUX.md](LINUX.md) 为准。

这份文档是交接用的工作记录：目标、当前实现、代码位置、重要设计决定、测试结果、已知缺口和继续顺序。发布/用户文档另见 `docs/plugin-system-design.md` 和插件仓库的 `docs/`。

## 0. 先读这些

1. 本文。
2. 宿主的 `docs/plugin-system-design.md`：插件宿主的总体设计与 H0/H1 记录。**注意它写于实现之前，个别细节已落后于当前代码（见本文“已知缺口”）。**
3. 插件仓库：
   - `/home/harekasa/hanime-plugin/README.md`
   - `/home/harekasa/hanime-plugin/docs/design.md`
   - `/home/harekasa/hanime-plugin/docs/feasibility-report.md`
   - `/home/harekasa/hanime-plugin/tools/hanime_feasibility.py`
4. 原始 get-hanime 参考仓库：`/home/harekasa/get-hanime`。

## 1. 目标与已确认决定

总目标：把 link-downloader 的 Linux fork 升级为通用插件宿主（插件安装/启用管理、稳定的解析/下载/UI/浏览器/存储扩展 API 与文档），并把 get-hanime 改造成独立、可开关、不随 Linux 发行版捆绑的 Hanime 插件包；复用其解析、浏览与观看能力并接入原生下载流程；宿主和插件双线推进并完成回归验证。

已确认或已采用、后续不要轻易改掉的决定：

- 宿主仓库继续保持三条分支的含义：
  - `main`：原作者上游基线，不放本 fork 的功能改动。
  - `linux-port`：Linux 移植维护基线。
  - 插件功能在 `feat/plugin` 开发，完成后再合并回 `linux-port`。
- Hanime 插件放在独立仓库，不进入宿主源码树或宿主 Linux 发行包。
- 用户可在设置里启用/关闭插件；**重启软件后生效**，v1 不做热加载/热卸载。
- 插件由用户手动安装 zip；首版不做远程商店、自动更新或签名。
- 插件是用户信任的本机 Python 代码，在宿主进程内运行，**没有沙箱**。
- 第一版观看用系统默认播放器/浏览器打开，内嵌播放器不在当前范围。
- 插件页面放在侧栏“插件”分组；插件代码通过宿主 API 注册页面。
- Hanime 插件自行 vendor BeautifulSoup（bs4）；宿主 requirements 不加入 bs4。宿主提供 PySide6、yt-dlp（含 yt-dlp-ejs）、curl_cffi 等运行库。
- 插件 API 的兼容版本为 `api_version = 1`。
- 宿主不包含 Hanime 站点常量、选择器或依赖；目前宿主代码中 `grep -ri hanime app tools` 无匹配。
- 浏览器验证必须使用插件自己的、没有调试端口（CDP 关闭）的普通浏览器窗口；验证后的 Cookie/UA 再交给插件自己的 HTTP 客户端。

## 2. 仓库、分支与提交

### 宿主：`/home/harekasa/link-downloader`

当前检出 `feat/plugin`，工作树在创建本文件前是干净的。

| 分支 | 指向 | 含义 |
|---|---|---|
| `main` | `55027f1` | 上游 v2.8.1，跟踪 `origin/main`；本地 `main` 已 fast-forward 到这个基线，未加 fork 功能 |
| `linux-port` | `556a207` | H0：上游 v2.8.1 合并 + Linux 适配；跟踪 `fork/linux-port`，本地领先远端 3 个提交 |
| `feat/plugin` | `47c6fde` | 插件宿主开发，当前检出；共比 `linux-port` 多 4 个提交，未推送 |

`feat/plugin` 上的提交：

- `943ecae docs: 插件宿主设计与上游同步记录`
- `7d39ff7 feat(plugins): 插件运行时、安全存储与提取器注册基础`
- `2445aea feat(plugins): 接入插件页面、宿主桥接与插件管理设置页`
- `47c6fde feat(plugins): 插件网站验证与 Cookie/UA 捕获`
- 本交接文档的提交在 `47c6fde` 之后。

远端：

- `origin` = `https://github.com/MoyerZhang-Claude/link-downloader.git`（上游）
- `fork` = `git@github.com:AndyYang12345/link-downloader.git`
- `feat/plugin` 没有推送到远端；`linux-port` 比 `fork/linux-port` 领先 3 个提交。合并/推送前先确认远端状态。

历史备份：`backup/linux-port-pre-v2.8.1` = `57ca91b`（H0 同步前）。H0 解决的冲突文件：`README.md`、`app/browser.py`、`app/core.py`、`app/gui.py`。

### 插件：`/home/harekasa/hanime-plugin`

- 当前分支 `main`，提交 `7c2fe3d docs: 建立 Hanime 插件仓库与设计/可行性记录`；没有配置 remote。
- 只有文档和可行性脚本；**还没有** `plugin.json`、`src/`、`vendor/`、构建脚本或测试。
- 许可安排：插件 GPL-3.0；从 get-hanime 移植的代码保留 MIT 署名。

## 3. 宿主插件系统（已实现）

### 3.1 文件与职责

- `app/plugins/manifest.py`
  - `API_VERSION = 1`。
  - `plugin.json` 字段：`id`、`name`、`version`、`api_version`、`entry`、`description`、`author`、`license`、`homepage`、`min_host_version`、`adult`。
  - `id` 必须是 `^[a-z0-9][a-z0-9-]{0,63}$`；`entry` 必须写成 `模块:函数`；`api_version` 正整数；`min_host_version` 可空，按数字部分比较；`adult` 布尔。
  - `compatible(manifest, host_version)` 检查 API 版本和最低宿主版本。
- `app/plugins/store.py`
  - 默认根目录：`config.DATA/plugins`。Linux 默认为 `~/.local/share/VideoDownloader/plugins`（实际还受 `XDG_DATA_HOME`/`APPDATA` 影响）。
  - 每个插件布局：`plugins/<id>/code/`、`plugins/<id>/data/`、`plugins/<id>/browser/`；状态文件 `plugins/installed.json`。
  - `install_zip()`：安全地解压 zip（拒绝 `..` 越界、绝对路径、符号链接；限制文件数和总大小），根目录必须有 `plugin.json`。
  - 新安装默认 **disabled**；更新同一 id 时保留原 enabled 状态、`data/` 与 `browser/`。
  - `set_enabled()`、`uninstall(remove_data=...)`、`installed()`、`enabled_plugins()`。
  - 卸载时浏览器验证产生的 Cookie 会保留在 `browser/`（属于插件数据）。
- `app/plugins/registry.py`
  - 进程内 yt-dlp 提取器注册表；由 `app.extractors.register()` 在构造 YoutubeDL 时实例化注册。
  - 按 owner 回滚；重复提取器 key 会报 `RegistryError`；可选平台显示名。
  - `app/core.py` 的 `platform_name()` 会先查插件平台名映射，再退回内置映射。
- `app/plugins/storage.py`
  - `PluginStorage` 把 JSON 原子写入插件 `data/`；提供 `save_secret()/load_secret()`，走宿主的 `secure_store`。
  - 路径名做越界检查。
- `app/plugins/loader.py`
  - 把 `code/src`（没有 `src` 时 `code` 根）和 `code/vendor` 加入 `sys.path`，导入 `plugin.json` 指定的 entry 模块并调用 `register(context)`。
  - 出错时清理 `sys.path` 并抛 `PluginLoadError`。
- `app/plugins/api.py`
  - `PluginContext` 提供 `info`、`log`、`ui`、`tasks`、`extractors`、`web`、`storage`、`network`。
  - 宿主不存在的可选 UI 方法会按默认值降级；关键方法缺失会抛 `PluginError`。
- `app/plugins/manager.py`
  - `PluginManager(host=..., store=..., host_version=APP_VERSION)`。
  - `load_enabled()`：只加载已安装且 enabled、manifest 合法、兼容当前 API/宿主版本的插件。
  - 插件初始化失败会回滚本 owner 的页面和提取器，错误记在 `manager.errors[id]`；页面在注册阶段先缓冲，加载成功后通过 host 挂载。
  - 页面注册/挂载在插件加载成功后挂到宿主；后续动态添加页面也可挂载（v1 不提供插件卸载时的宿主热清理）。
- `app/plugins/web_ui.py`
  - 网站验证窗口与 Cookie/UA 捕获服务（下面单独说明）。
- `app/browser.py`
  - 新增 `Browser.user_agent()`（CDP `Browser.getVersion`）。

### 3.2 宿主侧接线

- `app/gui.py`
  - `MainWindow.__init__` 中创建 `self.plugin_store = PluginStore()` 和 `self.plugins = PluginManager(host=self, store=self.plugin_store)`，在初始化末尾调用 `_load_plugins()`。
  - 侧栏“插件”分组：`_plugin_navs`、`_plugin_page_specs`、`plugin_nav_box`；没有插件页面时整组隐藏；分组展开状态保存在 `settings.extra['plugins_open']`。
  - 插件页面懒构造：导航到 `plugin:<id>:<key>` 时 `_ensure_plugin_page()` 调 factory；factory 抛错或返回非 `QWidget` 时显示错误页，不拖垮主窗口。
  - 实现了 `PluginManager` 文档中列出的宿主桥接方法。当前 `MainWindow` 的方法名：
    - `plugin_add_page(plugin_id, key, title, factory, icon)`
    - `plugin_open_page(plugin_id, key)`
    - `plugin_notify(plugin_id, text, kind)`
    - `plugin_alert(plugin_id, title, text)`
    - `plugin_confirm(plugin_id, title, text, ok, danger)`
    - `plugin_open_external(plugin_id, url)`
    - `plugin_run_on_ui(plugin_id, fn)`
    - `plugin_theme()`
    - `plugin_on_theme_changed(plugin_id, fn)`
    - `plugin_add_url(plugin_id, url, prefer_height=?, auto_download=?)`
    - `plugin_capture_site(plugin_id, url, profile=?, title=?, message=?, browser=?, user_agent=?)`
    - `plugin_proxy()`
  - `plugin_theme()` 返回宿主主题颜色 token（`theme.P` 的副本）加上 `dark`、`font_families`、`font_scale`、`side_scale`。
  - 原生下载接入：`ResultRow.prefer_height`；`_submit_urls(..., prefer_height=...)`；`_select_plugin_height()` 选择精确高度，找不到时选择最高视频档；会覆盖该卡片的“全部仅音频”显示限制。`auto_download=True` 在解析完成后调用原生下载流程。
  - `plugin_add_url()` 不校验 URL 站点；应只由已启用插件传入此插件能解析的 URL。同一 URL 已在解析列表时会跳过并提示。
  - `plugin_capture_site()` 会阻塞在模态对话框中，**必须在界面线程调用**；插件后台线程先用 `context.ui.run_on_ui(...)`。
- `app/settings_dialog.py`
  - 设置新增左侧“插件”页（`PAGES` 中的 `plugins`）。
  - 可安装 zip、打开插件目录、启用/关闭、卸载（保留数据或同时删除数据）；显示 manifest 错误、加载错误、API/宿主版本不兼容、是否运行中/需要重启。
  - 安装、启用、关闭、卸载都只写状态，重启后生效；当前不提供插件内热重载。
  - 新插件默认关闭。更新已启用插件时保留启用状态。插件条目当前会显示作者、许可、仅限成年人标记。
- `app/extractors.py`、`app/core.py`
  - 插件提取器会自动加入宿主 `YoutubeDL`，插件平台名会用于解析结果平台显示。

### 3.3 插件包格式与最小示例

zip 根目录必须有 `plugin.json`。推荐结构：

```
plugin.json
src/<python_package>/__init__.py
vendor/...
```

`plugin.json` 示例：

```json
{
  "id": "demo",
  "name": "Demo",
  "version": "0.1.0",
  "api_version": 1,
  "entry": "demo_plugin:register",
  "min_host_version": "2.8.1",
  "description": "示例插件",
  "author": "test",
  "license": "GPL-3.0",
  "adult": false
}
```

入口示例：

```python
from PySide6.QtWidgets import QLabel
from yt_dlp.extractor.common import InfoExtractor


class DemoIE(InfoExtractor):
    IE_NAME = 'demo'
    _VALID_URL = r'https?://example\.invalid/v/(?P<id>[^/?#]+)'

    def _real_extract(self, url):
        return {'id': self._match_id(url), 'title': 'Demo',
                'url': 'https://cdn.example.invalid/v.mp4', 'ext': 'mp4'}


def register(context):
    context.ui.add_page('home', 'Demo 页面', lambda: QLabel('hello'), icon='play_circle')
    context.extractors.register(DemoIE, platform_name='演示')
    context.storage.save_json('state.json', {'ok': True})
```

- 插件页面 factory 必须返回 `QWidget`；首次导航到该页时才构造。
- 页面 `icon` 目前只接受宿主内置图标名（`app/icons.py` 的 `BODIES` 键）；不认识或传路径会退回 `cube`。设计稿中“插件自带图标路径”尚未实现。
- 插件 API 的 UI 方法（除 `run_on_ui` 外）按界面线程调用设计。`notify`/`alert`/`confirm`/`open_page` 目前没有从后台线程自动封送。
- `context.ui.theme` 是属性，不是方法；`context.network.proxy` 也是属性；其余见 `app/plugins/api.py`。
- `PluginStorage.save_secret/load_secret` 返回/接收 bytes。浏览器 Cookie 由插件自己决定是否存入存储；`capture_site` 不会自动保存。

### 3.4 网站验证 / Cookie 捕获（当前实现）

API：

```python
capture = context.web.capture_site(
    url,
    profile='main',
    title='完成网站验证',
    message='请在浏览器里完成验证。',
    browser='Chrome',       # 可选；不写用宿主当前浏览器
    user_agent='',          # 可选；留空则自动读浏览器 UA
)
# capture.cookies: list[dict]；capture.user_agent；capture.browser；capture.profile；capture.captured_at
# 用户取消时返回 None
```

实现行为：

- 在插件自己的配置目录 `DATA/plugins/<id>/browser/<profile>` 中用普通浏览器窗口打开 URL；**不带调试端口**。
- 同一时间只允许一个网站验证窗口（模块级锁）；profile 名只允许 `[A-Za-z0-9_.-]{1,40}`。
- 使用宿主 `settings.proxy` 时给 Chrome 传 `--proxy-server=<值>`，并去掉结尾斜杠（否则 Chrome 会报 `ERR_NO_SUPPORTED_PROXIES`）。
- 用户必须在浏览器里完成验证并**正常关闭那个窗口**；窗口关闭后宿主会自动无界面启动同配置的 Chrome，通过 CDP 读取 Cookie 和 UA，然后关闭无界面浏览器并返回 `SiteCapture`。
- **当前没有“完成”按钮。** 之前修过一版“完成”按钮，但它为了读取 Cookie 会强制结束浏览器；在 Chrome 还没把 Cookie 批次写回磁盘时，刚验证出的 Cookie 可能丢失。为避免这一点，界面只提供“取消”，完成路径是检测到浏览器进程组消失后自动读取。
- 正常关闭窗口时 Chrome 会把 Cookie 写盘；强制 SIGTERM/在写入批次前强杀可能丢失最近的 Cookie。实现依赖正常窗口关闭。
- UA 处理：如果调用者传了 `user_agent`，验证窗口用这个 UA 启动，并原样返回；如果不传，读到的无界面 UA 中 `HeadlessChrome` 会被替换成 `Chrome` 后返回。这个返回值应与用户看到的普通浏览器 UA 一致（Chrome 已验证；Edge 尚未单独验证）。
- 返回的是该浏览器配置里的全部 Cookie，不做域名过滤；插件需要自己筛。
- 浏览器暂选 `browser.find_browser(browser)`；网站验证是阻塞模态框。`SiteCapture` 在取消时为 `None`，虽然 `WebService.capture_site` 的注解写的是 `SiteCapture`，插件应处理 None。
- 浏览器正常关闭后进程组消失的检测在 Chrome 146 上已验证；Edge/Brave 等其他 Chromium 尚未逐一验证。

## 4. Hanime 插件仓库（已实现 v0.1.0）

仓库路径：`/home/harekasa/hanime-plugin`（`main` 分支，独立于宿主仓库）。

已实现内容：

- `plugin.json`：`id=hanime`、`version=0.1.0`、`api_version=1`、`min_host_version=2.8.1`、`adult=true`、`entry=hanime_plugin:register`。
- `src/hanime_plugin/parse.py`：纯 HTML 解析，覆盖首页横幅/分类行/类型入口、旧卡片与新卡片（`.home-rows-videos-wrapper > a[href*="/watch"]`）双搜索布局、分页、无 `<h1>` 的详情主标题 `h3.video-details-wrapper#shareBtn-title` 及 `<title>`/`og:title` 回退、`.video-tags-wrapper` 标签范围、`<source size>` 按整数高度降序排序、广告过滤、Cloudflare 挑战/无结果/站点改版错误区分。
- `src/hanime_plugin/client.py`：`HanimeClient`（`curl_cffi`），按捕获 UA 主版本自动选 `chromeN` 指纹、显式 `Sec-Ch-Ua-Platform`、读取 `context.network.proxy`（为空时自动跟随环境/系统代理并规范化 `socks://` → `socks5://`）、`context.web.capture_site` 人工验证、`context.storage.save_secret/load_secret` 加密保存（仅保留 `hanime1.me` 相关 Cookie）、内存 TTL 缓存与有界缩略图内存缓存、错误日志脱敏。
- `src/hanime_plugin/extractor.py`：`HanimeIE`（`yt-dlp` `InfoExtractor`），在 `register(context)` 注册为平台 `Hanime`，粘贴或由插件页发起 `hanime1.me/watch?v=...` 可直接进入宿主原生解析卡片与 `prefer_height` 选档。
- `src/hanime_plugin/ui.py`：`HanimePage`（PySide6），支持 18+ 首次确认、未验证/挑战失效引导、首页/搜索（含翻页）/详情视图、外部观看（`open_external`）、一键下载与加入解析（`tasks.add_url`）、全后台请求 + `run_on_ui` + 代次防竞态、宿主浅色/深色/OLED 主题同步。
- `vendor/`：附带纯 Python `beautifulsoup4` 4.15.0、`soupsieve` 4.1.5、`typing_extensions` 4.16.0 及 `vendor/LICENSES/`，宿主不依赖 bs4。
- `build.py`：打包生成 `dist/hanime-0.1.0.zip`（约 239 KB，不含缓存与测试文件）。
- `tests/`：`test_core.py`（11 用例）、`test_ui.py`（3 用例）、`test_host_integration.py`（zip 打包→宿主安装→默认禁用→启用加载→原生解析卡片 `prefer_height=720`→禁用重启全生命周期）。

保留的原站点事实参考（细节见 `docs/feasibility-report.md`）：

- Hanime 站点为 `hanime1.me`；无 Cookie 时 cloudscraper、curl_cffi、无头 Chrome 都会遇到 Cloudflare 挑战。
- 人工在独立 Chrome 窗口完成 Cloudflare 后，保存 Cookie、匹配 UA、同代理的 curl_cffi 可以访问首页/搜索/详情。
- Chrome 146 验证链：`curl_cffi` 使用 `impersonate='chrome146'`，UA 为
  `Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36`，请求需带 `Sec-Ch-Ua-Platform: "Linux"`。
- Chrome 的 `--proxy-server` 不能带结尾斜杠，代理需要规范化为 `scheme://host:port`。
- 首页用旧卡片 `.video-item-container`；关键词搜索 `/search?query=...&type=` 仍用旧布局；tags[] / genre 搜索改用新布局：
  `.home-rows-videos-wrapper > a[href*="/watch"]` > `.home-rows-videos-div.search-videos` > `.video-card-inner` > `img` + `.home-rows-videos-title`，并要过滤广告/erolabs。
- 详情页没有 `<h1>`；标题主选择器是 `h3.video-details-wrapper#shareBtn-title`，`<title>`/`og:title` 清理后可作回退。
- 详情标签在 `.video-tags-wrapper` 中（当时为 11 个 `tags[]` 链接）；导航 genre 和相关推荐的 query 不能当本页标签。
- 详情页源 `<video#player><source size="...">` 的顺序是 720/480/1080，需要按整数高度排序；媒体 host 是 `vdownload.hembed.com`。
- 媒体和缩略图不需要 Cookie/Referer，支持 Range（1080p 返回 206，约 110 MB 的测试文件）。
- 页面 `document.readyState` 可能仍是 `interactive`，但 DOM 已完成。
- `cf_clearance` 约 1 年有效；`hanime1_session`/`XSRF-TOKEN` 约 8 小时。

建议的插件实现（设计文档中的 D1/D2 方向）：

1. `plugin.json`，id 用 `hanime`，`api_version: 1`，`min_host_version` 至少 `2.8.1`，entry 指向插件注册函数。
2. `src/hanime_plugin/parse.py`：纯 HTML → 数据对象解析；旧卡片、搜索新卡片、详情页、标签、源高度排序；用合成 HTML 做离线测试。
3. `src/hanime_plugin/client.py`：curl_cffi 客户端；从宿主 `context.network.proxy` 读取代理；通过 `context.web.capture_site` 获取 Cookie/UA；用 `context.storage.save_secret/load_secret` 保存 Cookie；可能保存捕获时的 UA；按 UA 主版本选择 curl_cffi impersonate，而不是永远假设 Chrome 146。
4. `src/hanime_plugin/extractor.py`：继承 yt-dlp `InfoExtractor`，在 `register(context)` 里通过 `context.extractors.register(...)` 注册，使粘贴 Hanime 链接可进入宿主原生解析卡片和 `prefer_height` 下载。
5. `src/hanime_plugin/ui.py`：首页/搜索/详情页面，页面工厂通过 `context.ui.add_page` 注册；网络请求放后台线程，完成后用 `context.ui.run_on_ui` 切回界面线程；观看时用 `context.ui.open_external` 打开源地址；下载时用 `context.tasks.add_url(..., prefer_height=720/1080, auto_download=False)` 创建原生卡片。
6. `vendor/`：BeautifulSoup 等依赖，带许可证；不依赖宿主安装 bs4。
7. 构建脚本把 `plugin.json`、`src/`、`vendor/` 打成 zip；安装到宿主后需在设置里启用并重启。

## 5. 测试记录

所有命令都用宿主仓库的 `.venv/bin/python`；测试使用临时数据目录，不触碰用户目录。最后一次代码基线是 `47c6fde`，与本文提交只差本文件。

### 5.1 自动测试和启动烟测（最新回归：2026-12-15）

| 命令 | 结果 |
|---|---|
| `.venv/bin/python -m compileall -q app tools main.py` | 退出码 0 |
| `.venv/bin/python tools/test_plugins_offline.py -v` | 10 个测试通过（含 `MainWindow` 桥接测试：`add_url`、`prefer_height` 覆盖仅音频预设与回退最高档、`auto_download`、`capture_site` 透传与取消返回 `None`、`_chrome_proxy` 规范化） |
| `.venv/bin/python tools/test_core_offline.py` | 261 个测试通过，17 个跳过（98.8s） |
| `.venv/bin/python tools/test_app_update.py` | 44 个测试通过（26.0s） |
| `XDG_DATA_HOME="$tmp" APPDATA="$tmp" .venv/bin/python main.py --selftest "$tmp/out"` | 退出码 0；ffmpeg / node / browser / secure store / yt-dlp 均正常 |
| `QT_QPA_PLATFORM=offscreen timeout 8 .venv/bin/python main.py` | 退出码 124（预期），stdout/stderr 为空 |
| `.venv/bin/python /home/harekasa/hanime-plugin/tests/test_core.py -v` | 11 个测试通过（0.079s） |
| `.venv/bin/python /home/harekasa/hanime-plugin/tests/test_ui.py -v` | 3 个测试通过（0.230s） |
| `.venv/bin/python /home/harekasa/hanime-plugin/tests/test_host_integration.py -v` | 1 个完整 zip 打包→安装→启用→原生解析卡片→禁用集成测试通过（0.328s） |
| `grep -ri hanime app tools`（宿主仓库） | 无匹配；`requirements-linux.txt` 不含 bs4 |

`--selftest` 的结果写入文件而不是标准输出。测试期间 `.venv` 里额外装过 bs4 供可行性脚本使用，但 `requirements-linux.txt` 没有它；不要把 bs4 加进宿主依赖。

### 5.2 手工界面测试（临时脚本，不在仓库里）

临时脚本 `/tmp/test_plugin_gui.py`：

- 在临时 XDG 数据目录里安装并启用一个 zip 测试插件（`demo`），插件调用 `context.ui.add_page('home', ...)` 注册页面。
- 在 `QT_QPA_PLATFORM=offscreen` 下构造 `MainWindow`，验证了：
  - `win.plugins.loaded()` 含 `demo`，错误为空；
  - 侧栏插件导航有 `plugin:demo:home`；
  - `win._go('plugin:demo:home')` 后页面 factory 被调用，页面对象为 `QLabel`，内容为 `plugin-page-ok`；
  - 构造 `SettingsPanel` 并切换到插件页成功，插件列表非空。
- 输出记录（摘要）：

```
installed demo 0.1.0 enabled True
loaded ['demo']
plugin_navs ['plugin:demo:home']
errors {}
page_type QLabel
page_text plugin-page-ok
current plugin:demo:home
settings_page_exists True
plugin_list_rows 2
DONE
```

临时脚本 `/tmp/test_plugin_web.py`：

- 启动本地 HTTP 服务，返回设置持久 Cookie 的页面；在 Qt offscreen 下构造 `CaptureDialog`，用真实 Chrome 146 打开窗口，模拟用户用窗口管理器 `Alt+F4` 正常关闭。
- 结果：`dialog_result ok`；`SiteCapture` 里出现 `plugin_test_cookie`；UA 为
  `Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36`；browser=`Chrome`，profile=`main`。
- 该测试验证的是通用验证窗口/Cookie 读取流程，不是 Hanime 实际 Cloudflare 流程。

临时诊断脚本仍在 `/tmp`：`test_web_cookie_persist.py`、`test_web_cookie_diag.py`、`test_web_close_diag.py`、`test_web_close_altf4.py`、`test_web_default_store.py`、`test_web_group_close.py`。它们不是正式测试，/tmp 内容可能被清理。

### 5.3 重要测试结论

- Chrome 的 Cookie 写入磁盘有批次延迟：测试中持久 Cookie 在窗口打开约 35 秒后才出现在 SQLite 文件里；在 8 秒时强杀进程，Cookie 没有写盘。
- 正常关闭 Chrome 窗口（窗口管理器发送关闭）会让 Chrome 把 Cookie 写盘，进程组约 1 秒后消失，随后无界面读取成功；不用 `--password-store=basic` 也能在当前环境正常读写。
- 因此网站验证窗口设计成“关窗自动读”，而不是点完成时强杀 Chrome。若用户取消，宿主会关闭浏览器，不需要保留 Cookie。
- 无界面浏览器的默认 UA 含 `HeadlessChrome/146...`，所以捕获结果里替换为 `Chrome/146...`，与本机普通 Chrome 的 UA 一致。
- 进程组检测（`os.killpg(pid, 0)`）在 Chrome 正常关窗后能正确判断结束；取消时用同一进程组清理浏览器。
- `.venv` 的 curl_cffi/yt-dlp 具备验证链需要的版本；`.venv` 里的 Chrome 验证曾成功直连 Hanime（见可行性报告）。
- 在测试环境里，真实 Chrome 无头窗口的 `Browser.getVersion` 返回 Chrome/146.0.7680.177（UA 主版本 146.0.0.0）；Edge 为 151.0.4129.59。

## 6. 已知缺口、风险与容易踩的坑

1. **Hanime 插件还没写**。宿主能不能让 Hanime 完整工作还没有端到端验证；这是下一阶段的主体工作。
2. 通用 `capture_site` 已经在本地页面和真实 Chrome 上跑通，但还没有用真实 Hanime Cloudflare 挑战验证宿主验证窗口 + curl_cffi 全链路。可行性报告是独立脚本验证的。重点检查：
   - 验证窗口默认 UA 与 curl_cffi 的 impersonate/UA 是否完全匹配；
   - 浏览器使用的代理是否等于 `context.network.proxy`；
   - `cf_clearance` 等 Cookie 是否在用户正常关窗后被完整读取；
   - 浏览器/Chrome 大版本变化时 `impersonate` 的选择。
3. MainWindow 的新宿主桥接方法没有全部被自动化测试覆盖：
   - `plugin_add_url` + `prefer_height` + 自动下载的原生卡片流程未经自动测试；
   - `plugin_capture_site` 只通过临时 `CaptureDialog` 测试，没有从实际插件 `context.web.capture_site` 调用到；
   - 设置页的安装/启用/卸载按钮点击流程没有自动点击测试（底层 store 已测，界面构造已测）。
4. 当前没有插件下载进度/状态 API。插件只能调用 `context.tasks.add_url()` 创建原生卡片；之后由宿主负责下载。若 Hanime 页面需要显示下载进度或任务状态，需要扩展 API。
5. 页面图标仅支持宿主内置图标名；插件自带图标资源的加载没有实现。
6. 网站验证窗口是模态阻塞的；不能从后台线程直接调用。浏览器关闭检测依赖进程组，目前只在 Chrome 上验证过。若验证窗口失败或浏览器无法退出，用户只能取消。
7. `SiteCapture` 取消时返回 `None`，静态类型仍标 `SiteCapture`；插件调用处要处理 None。
8. 插件没有隔离/权限模型；zip 安装后即本机 Python 代码，只应在原生界面提示“只装可信来源”，不要加入自动下载或远程商店。
9. 插件启用/关闭不会热更新：设置页只改状态；要重启宿主。卸载当前已加载插件后，设置页会提示状态有变更，但已加载的页面/提取器仍在当前进程里，直到重启。
10. 插件的 Cookie 由浏览器的独立配置保存，`PluginStorage` 只保存插件自己决定保存的内容；不要假定 `capture_site` 自动持久化。
11. `docs/plugin-system-design.md` 及插件仓库 README 的状态描述落后于实现（例如：页面图标、验证窗口没有完成按钮、当前接口细节）。以本文和代码为准，收尾时需同步更新。
12. `/tmp/hanime-feas-profile` 是可行性验证留下的 Chrome 配置（权限 700），里面有 Hanime 验证 Cookie；可用于继续调试，但交付前应删除，不要把该目录复制进仓库。
13. 若在 Linux 下用其他 Chromium（Edge/Brave/Vivaldi）做验证窗口，进程组/关窗检测还没有系统验证；建议首选 Chrome，或至少先手工测试。
14. 网络代理在宿主里只用 `settings.proxy` 传给 Chrome 和 `context.network.proxy` 给插件。环境代理/系统代理与插件 curl_cffi 的代理是否一致需要在实际环境确认。Chrome 的代理参数必须去掉结尾斜杠。
15. 调试时不要用 `pkill -f '--user-data-dir=/tmp/...'` 之类的宽匹配命令，命令行自身也可能匹配到并杀死当前 shell。清理测试浏览器要按 Chrome 可执行文件/进程名和精确 profile 路径筛选。此坑在本轮测试中实际发生过。
16. 宿主浏览器模块只支持 Chromium 系浏览器（Edge、Chrome、Chromium、Brave、Vivaldi），不支持 Firefox；网站验证和登录 Cookie 都依赖这个前提。

## 7. 建议的继续顺序

1. **先验收现状**：确认在 `feat/plugin`，运行 §5.1 的命令。若需要，先在设置里安装一个简单插件验证阶段。
2. **补齐宿主关键路径测试**（小型即可）：
   - 用临时测试插件调用 `context.tasks.add_url(..., prefer_height=720, auto_download=False)`，检查原生解析卡片从插件页进入；
   - 验证 `prefer_height` 在非视频预设、找不到指定高度时的行为；
   - 通过真实插件 context 调 `context.web.capture_site`，确认返回值/取消 None。
3. **实现 Hanime 插件骨架**：`plugin.json`、`parse.py`、客户端/存储、`extractor.py`、离线解析测试。先不写 UI，验出粘贴 `hanime1.me/watch?v=...` 能进入宿主解析卡片。
4. **实现 Hanime UI**：Home / Search / Detail；全部请求后台，UI 更新用 `run_on_ui`；外部观看用 `open_external`；下载用 `tasks.add_url`。
5. **实际站点联调**：用 Chrome 验证窗口 + curl_cffi 走完整链路。持续对比可行性报告的 Cookie/UA/代理要求。
6. **打包与安装测试**：生成 zip，通过宿主设置页安装、启用、重启；验证关闭插件后宿主没有 Hanime 页面和提取器。再检查宿主发布包不包含插件代码、bs4 或站点选择器。
7. **文档和回归**：更新宿主插件 API 文档与插件 README；补充宿主/插件测试；运行 §5.1 命令和插件完整回归；必要时提交和推送 `feat/plugin`。
8. 目标完成后才把 `feat/plugin` 合并回 `linux-port`。`main` 继续保持上游基线。插件仓库独立发布；不要合入宿主仓库。

## 8. 环境与命令速查

- 宿主 Python：`/home/harekasa/link-downloader/.venv/bin/python`，Python 3.12.3。
- 宿主 app 版本：`2.8.1`。
- Linux 数据目录：`~/.local/share/VideoDownloader`；默认设置/插件根：`~/.local/share/VideoDownloader/plugins`。
- 宿主执行：`cd /home/harekasa/link-downloader && .venv/bin/python main.py`。
- 宿主 offscreen 启动测试：见 §5.1。
- 主要测试：`tools/test_plugins_offline.py`、`tools/test_core_offline.py`、`tools/test_app_update.py`。
- 本机浏览器：Chrome `/usr/bin/google-chrome` 146.0.7680.177，Edge `/usr/bin/microsoft-edge` 151.0.4129.59。ffmpeg 在 `/usr/bin`；JS runtime 为 node；yt-dlp 2026.12.12；curl_cffi 0.16.3；PySide6 6.12.0。
- 插件仓库：`cd /home/harekasa/hanime-plugin`（`main` 分支）。
- 原始参考：`/home/harekasa/get-hanime`。
- 当前没有 `.venv` 外的额外运行服务；测试若报错先检查 XDG/APPDATA 临时目录与 `QT_QPA_PLATFORM=offscreen`。

## 9. 一句话交接

宿主插件基础设施与独立的 Hanime 插件包 v0.1.0（含打包 `dist/hanime-0.1.0.zip` 与全量离线/集成测试）已全部完成并回归通过；下一步由用户在真实桌面环境安装 zip、人工通过一次 Cloudflare 验证并完成浏览/外部播放/下载实机验收，删除临时 `/tmp/hanime-feas-profile`，确认无误后把 `feat/plugin` 合并回 `linux-port`。
