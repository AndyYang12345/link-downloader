"""传给插件的 Host API v1 上下文。"""
from __future__ import annotations

import logging
import time
from dataclasses import dataclass, field
from typing import Any, Callable

from . import registry
from .manifest import API_VERSION


class PluginError(RuntimeError):
    pass


@dataclass(frozen=True)
class PluginInfo:
    api_version: int
    host_version: str
    plugin_id: str
    plugin_name: str = ''
    plugin_version: str = ''
    platform: str = 'desktop'


@dataclass(frozen=True)
class WebResponse:
    """context.web.fetch 的返回值（移动端/通用宿主网络抓取）。"""
    status: int = 0
    url: str = ''
    text: str = ''
    content: bytes = b''
    headers: dict[str, str] = field(default_factory=dict)
    user_agent: str = ''


@dataclass(frozen=True)
class SiteCapture:
    """context.web.capture_site 的返回值。cookies 每项与浏览器 CDP 的 Cookie 结构一致。"""
    cookies: list[dict] = field(default_factory=list)
    user_agent: str = ''
    browser: str = ''
    profile: str = ''
    captured_at: float = field(default_factory=time.time)


class _Logger:
    def __init__(self, plugin_id: str, plugin_name: str):
        self._log = logging.getLogger(f'app.plugins.{plugin_id}')
        self._tag = plugin_name or plugin_id

    def info(self, text: str) -> None:
        self._log.info('[插件:%s] %s', self._tag, text)

    def warning(self, text: str) -> None:
        self._log.warning('[插件:%s] %s', self._tag, text)

    def error(self, text: str) -> None:
        self._log.error('[插件:%s] %s', self._tag, text)


class _HostService:
    """所有宿主桥接方法都在这里调用；没有 GUI 的测试环境可以传入 None。"""

    def __init__(self, owner: str, host: Any):
        self._owner = owner
        self._host = host

    def _call(self, name: str, *args: Any, required: bool = True, default: Any = None, **kwargs: Any) -> Any:
        fn = getattr(self._host, name, None) if self._host is not None else None
        if not callable(fn):
            if required:
                raise PluginError(f'宿主没有提供 {name}')
            return default
        return fn(*args, **kwargs)


class UiService(_HostService):
    def __init__(self, owner: str, host: Any, page_registrar: Callable[..., Any] | None = None,
                 media_registrar: Callable[..., Any] | None = None):
        super().__init__(owner, host)
        self._page_registrar = page_registrar
        self._media_registrar = media_registrar

    def add_page(self, key: str, title: str, factory: Callable[[], Any], icon: str | None = None) -> None:
        """注册一个桌面页面；宿主在插件加载成功后挂载。factory 返回 QWidget。"""
        if self._page_registrar is None:
            raise PluginError('宿主没有提供页面注册服务')
        self._page_registrar(self._owner, key, title, factory, icon)

    def register_media_source(self, key: str, title: str, provider: Any, *,
                              icon: str | None = None, adult: bool = False) -> None:
        """注册一个跨平台通用媒体源提供器（移动端 Android / 鸿蒙 原生渲染）。"""
        if self._media_registrar is None:
            raise PluginError('宿主没有提供媒体源注册服务')
        self._media_registrar(self._owner, key, title, provider, icon=icon, adult=adult)

    def open_page(self, key: str) -> None:
        self._call('plugin_open_page', self._owner, key)

    def notify(self, text: str, kind: str = 'info') -> None:
        self._call('plugin_notify', self._owner, text, kind, required=False)

    def alert(self, title: str, text: str) -> None:
        self._call('plugin_alert', self._owner, title, text, required=False)

    def confirm(self, title: str, text: str, ok: str = '确定', danger: bool = False) -> bool:
        return bool(self._call('plugin_confirm', self._owner, title, text, ok, danger,
                               required=False, default=False))

    def open_external(self, url: str) -> None:
        self._call('plugin_open_external', self._owner, url)

    def run_on_ui(self, fn: Callable[[], Any]) -> None:
        if getattr(self._host, 'plugin_run_on_ui', None):
            self._call('plugin_run_on_ui', self._owner, fn)
        else:
            fn()

    @property
    def theme(self) -> Any:
        return self._call('plugin_theme', required=False, default={})

    def on_theme_changed(self, fn: Callable[[], Any]) -> None:
        self._call('plugin_on_theme_changed', self._owner, fn, required=False)


class TaskService(_HostService):
    @property
    def download_dir(self) -> str:
        value = self._call('plugin_download_dir', required=False, default='')
        return str(value or '')

    def add_url(self, url: str, *, prefer_height: int | None = None, auto_download: bool = False,
                subfolder: str | None = None) -> None:
        kwargs: dict[str, Any] = {'prefer_height': prefer_height, 'auto_download': auto_download}
        if subfolder is not None:
            kwargs['subfolder'] = subfolder
        self._call('plugin_add_url', self._owner, url, **kwargs)

    def add_urls(self, urls: list[str] | tuple[str, ...], *, prefer_height: int | None = None,
                 auto_download: bool = False, subfolder: str | None = None) -> int:
        clean = [str(u).strip() for u in (urls or ()) if isinstance(u, str) and u.strip()]
        if not clean:
            return 0
        kwargs: dict[str, Any] = {'prefer_height': prefer_height, 'auto_download': auto_download}
        if subfolder is not None:
            kwargs['subfolder'] = subfolder
        if callable(getattr(self._host, 'plugin_add_urls', None)):
            return int(self._call('plugin_add_urls', self._owner, clean, **kwargs) or 0)
        for u in clean:
            self.add_url(u, prefer_height=prefer_height, auto_download=auto_download, subfolder=subfolder)
        return len(clean)

    def list_downloads(self, *, platform: str = '', limit: int = 200) -> list[dict[str, Any]]:
        """查询宿主历史库中属于指定平台的已下载记录（返回列表，含 filepath/uri 与 exists）。"""
        res = self._call('plugin_list_downloads', self._owner, str(platform or ''), int(limit or 200),
                         required=False, default=[])
        return list(res) if isinstance(res, list) else []

    def list_tasks(self, *, platform: str = '') -> list[dict[str, Any]]:
        """查询宿主当前下载队列中属于指定平台的任务（进度、速度、状态）。"""
        res = self._call('plugin_list_tasks', self._owner, str(platform or ''),
                         required=False, default=[])
        return list(res) if isinstance(res, list) else []

    def task_action(self, task_id: str, action: str) -> bool:
        """控制宿主下载队列任务：action 支持 pause / resume / cancel / retry / remove。"""
        return bool(self._call('plugin_task_action', self._owner, str(task_id or ''), str(action or ''),
                               required=False, default=False))

    def delete_download(self, record_id: int, *, delete_file: bool = False) -> bool:
        """删除一条宿主下载记录；delete_file=True 时同时尝试删除本地文件。"""
        return bool(self._call('plugin_delete_download', self._owner, int(record_id), bool(delete_file),
                               required=False, default=False))

    def open_local(self, path_or_uri: str, *, reveal: bool = False) -> bool:
        """用系统外部播放器打开本地视频，或 reveal=True 时在文件管理器中定位。"""
        if not path_or_uri:
            return False
        return bool(self._call('plugin_open_local', self._owner, str(path_or_uri), bool(reveal),
                               required=False, default=False))

    def ensure_nomedia(self, subfolder: str, hide: bool) -> dict[str, Any]:
        """在指定相对子目录内写入或移除 .nomedia 隐藏标记（不更改目录名）。"""
        res = self._call('plugin_ensure_nomedia', self._owner, str(subfolder or ''), bool(hide),
                         required=False, default=None)
        if isinstance(res, dict):
            return res
        return {'ok': False, 'mode': 'unsupported', 'message': '当前宿主版本不支持 .nomedia 管理'}


class WebService(_HostService):
    def capture_site(self, url: str, *, profile: str = 'main', title: str = '',
                     message: str = '', browser: str = '', user_agent: str = '') -> SiteCapture | None:
        return self._call('plugin_capture_site', self._owner, url, profile=profile, title=title,
                          message=message, browser=browser, user_agent=user_agent)

    @property
    def supports_fetch(self) -> bool:
        return callable(getattr(self._host, 'plugin_web_fetch', None))

    def fetch(self, url: str, *, method: str = 'GET', headers: dict[str, str] | None = None,
              timeout: float = 20.0, binary: bool = False) -> WebResponse:
        return self._call('plugin_web_fetch', self._owner, url, method=method,
                          headers=headers, timeout=timeout, binary=binary)


class ExtractorService:
    def __init__(self, owner: str):
        self._owner = owner

    def register(self, factory: Callable[[], Any], platform_name: str | None = None) -> str:
        return registry.register_extractor(self._owner, factory, platform_name or '')


class NetworkService(_HostService):
    @property
    def proxy(self) -> str:
        value = self._call('plugin_proxy', required=False, default='')
        return str(value or '')


@dataclass
class PluginContext:
    info: PluginInfo
    log: _Logger
    ui: UiService
    tasks: TaskService
    extractors: ExtractorService
    web: WebService
    storage: Any
    network: NetworkService

    @property
    def platform(self) -> str:
        return self.info.platform


def make_context(*, manifest, storage, host: Any, host_version: str, manager: Any,
                 platform: str = 'desktop') -> PluginContext:
    """创建传给插件 register() 的上下文。

    manager 必须提供 register_page(owner, key, title, factory, icon) 以及可选的
    register_media_source(owner, key, title, provider, icon=..., adult=...)。
    """
    owner = manifest.id
    info = PluginInfo(API_VERSION, host_version, owner, manifest.name, manifest.version, platform=platform)
    media_reg = getattr(manager, 'register_media_source', None)
    ui = UiService(owner, host, page_registrar=manager.register_page, media_registrar=media_reg)
    return PluginContext(
        info=info, log=_Logger(owner, manifest.name), ui=ui,
        tasks=TaskService(owner, host), extractors=ExtractorService(owner),
        web=WebService(owner, host), storage=storage, network=NetworkService(owner, host),
    )
