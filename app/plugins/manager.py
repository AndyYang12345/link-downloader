"""启用插件的加载、页面收集与宿主挂载。"""
from __future__ import annotations

import logging
import time
from dataclasses import dataclass, field
from typing import Any, Callable

from .. import APP_VERSION
from . import registry
from .api import PluginContext, PluginError, make_context
from .loader import LoadedModule, load_plugin
from .manifest import Manifest
from .storage import PluginStorage
from .store import InstalledPlugin, PluginStore, StoreError

log = logging.getLogger('app.plugins')


@dataclass
class PageSpec:
    owner: str
    key: str
    title: str
    factory: Callable[[], Any]
    icon: str | None = None
    mounted: bool = False


@dataclass
class MediaSourceSpec:
    owner: str
    key: str
    title: str
    provider: Any
    icon: str | None = None
    adult: bool = False


@dataclass
class LoadedPlugin:
    manifest: Manifest
    context: PluginContext
    module: LoadedModule
    installed: InstalledPlugin
    loaded_at: float = field(default_factory=time.time)


class PluginManager:
    """管理已启用插件的启动加载。

    宿主（PluginHost，通常是 MainWindow）如果提供下列方法，会被插件 API 调用：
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

    这是桌面 GUI 与插件后端之间的唯一桥接；后端本身不需要 PySide6。
    """

    def __init__(self, host: Any = None, store: PluginStore | None = None,
                 host_version: str = APP_VERSION, platform: str = 'desktop'):
        self.host = host
        self.store = store or PluginStore()
        self.host_version = host_version
        self.platform = platform
        self._loaded: dict[str, LoadedPlugin] = {}
        self._pages: dict[str, list[PageSpec]] = {}
        self._media_sources: dict[str, list[MediaSourceSpec]] = {}
        self._errors: dict[str, str] = {}
        self._loading: set[str] = set()
        self._started = False

    # ------------------------------------------------------------ 查询
    @property
    def errors(self) -> dict[str, str]:
        return dict(self._errors)

    def loaded(self) -> dict[str, LoadedPlugin]:
        return dict(self._loaded)

    def context(self, plugin_id: str) -> PluginContext | None:
        item = self._loaded.get(plugin_id)
        return item.context if item else None

    def pages(self, plugin_id: str | None = None) -> list[PageSpec]:
        if plugin_id is not None:
            return list(self._pages.get(plugin_id, ()))
        return [p for specs in self._pages.values() for p in specs]

    def media_sources(self, plugin_id: str | None = None) -> list[MediaSourceSpec]:
        if plugin_id is not None:
            return list(self._media_sources.get(plugin_id, ()))
        return [s for specs in self._media_sources.values() for s in specs]

    def get_media_source(self, plugin_id: str, key: str) -> MediaSourceSpec | None:
        for spec in self._media_sources.get(plugin_id, ()):
            if spec.key == key:
                return spec
        return None

    def register_media_source(self, owner: str, key: str, title: str, provider: Any, *,
                              icon: str | None = None, adult: bool = False) -> None:
        if not isinstance(owner, str) or not owner:
            raise PluginError('媒体源注册缺少插件 id')
        if not isinstance(key, str) or not key.strip():
            raise PluginError('媒体源 key 不能为空')
        if not isinstance(title, str) or not title.strip():
            raise PluginError('媒体源标题不能为空')
        if provider is None:
            raise PluginError('媒体源 provider 不能为空')
        specs = self._media_sources.setdefault(owner, [])
        if any(s.key == key for s in specs):
            raise PluginError(f'媒体源 key 重复：{key}')
        specs.append(MediaSourceSpec(
            owner=owner, key=key.strip(), title=title.strip(), provider=provider,
            icon=icon if isinstance(icon, str) else None, adult=bool(adult),
        ))

    # ------------------------------------------------------------ 页面
    def register_page(self, owner: str, key: str, title: str, factory: Callable[[], Any],
                      icon: str | None = None) -> None:
        if not isinstance(owner, str) or not owner:
            raise PluginError('页面注册缺少插件 id')
        if not isinstance(key, str) or not key.strip():
            raise PluginError('页面 key 不能为空')
        if not isinstance(title, str) or not title.strip():
            raise PluginError('页面标题不能为空')
        if not callable(factory):
            raise PluginError('页面 factory 必须可调用')
        specs = self._pages.setdefault(owner, [])
        if any(p.key == key for p in specs):
            raise PluginError(f'页面 key 重复：{key}')
        spec = PageSpec(owner=owner, key=key, title=title, factory=factory,
                        icon=icon if isinstance(icon, str) else None)
        specs.append(spec)
        if owner in self._loaded:
            self._mount_page(spec)

    def _mount_page(self, spec: PageSpec) -> None:
        fn = getattr(self.host, 'plugin_add_page', None) if self.host is not None else None
        if not callable(fn):
            return
        try:
            fn(spec.owner, spec.key, spec.title, spec.factory, spec.icon)
            spec.mounted = True
        except Exception as e:  # noqa: BLE001 - 一个页面出错不能让宿主或插件加载中断
            log.error('挂载插件页面失败 %s/%s：%s', spec.owner, spec.key, e)

    def attach_host(self, host: Any) -> None:
        """宿主窗口就绪后调用：把已经加载插件登记的页面挂上去。"""
        self.host = host
        for item in self._loaded.values():
            for svc in (item.context.ui, item.context.tasks, item.context.web, item.context.network):
                svc._host = host
        for specs in self._pages.values():
            for spec in specs:
                if not spec.mounted:
                    self._mount_page(spec)

    # ------------------------------------------------------------ 启动加载
    def load_enabled(self) -> None:
        if self._started:
            return
        self._started = True
        try:
            plugins = self.store.installed()
        except StoreError as e:
            self._errors['*'] = str(e)
            log.error('读取插件安装记录失败：%s', e)
            return
        for installed in plugins:
            if installed.manifest is None:
                if installed.enabled:
                    self._errors[installed.plugin_id] = installed.error or '插件清单不可用'
                    log.error('插件 %s 没有可用清单：%s', installed.plugin_id, installed.error)
                continue
            if not installed.enabled:
                continue
            self._load_one(installed)

    def _load_one(self, installed: InstalledPlugin) -> None:
        manifest = installed.manifest
        if manifest is None:
            self._errors[installed.plugin_id] = installed.error or '插件清单不可用'
            log.error('插件 %s 没有可用清单：%s', installed.plugin_id, installed.error)
            return
        # 这里不直接信任安装记录的 id；实际以清单 id 为准。
        if manifest.id != installed.plugin_id:
            self._errors[installed.plugin_id] = f'清单 id 不一致（{manifest.id}）'
            return
        from .manifest import compatible
        ok, why = compatible(manifest, self.host_version)
        if not ok:
            self._errors[manifest.id] = why
            log.warning('跳过插件 %s：%s', manifest.id, why)
            return
        if manifest.id in self._loaded:
            return
        data_dir = self.store.data_dir(manifest.id)
        storage = PluginStorage(data_dir)
        context = make_context(manifest=manifest, storage=storage, host=self.host,
                               host_version=self.host_version, manager=self, platform=self.platform)
        self._loading.add(manifest.id)
        try:
            loaded_module = load_plugin(manifest, self.store.code_dir(manifest.id), context)
        except Exception as e:  # noqa: BLE001
            registry.unregister_owner(manifest.id)
            self._pages.pop(manifest.id, None)
            self._media_sources.pop(manifest.id, None)
            self._errors[manifest.id] = str(e)
            log.error('插件 %s 加载失败：%s', manifest.id, e)
            return
        finally:
            self._loading.discard(manifest.id)
        item = LoadedPlugin(manifest=manifest, context=context, module=loaded_module, installed=installed)
        self._loaded[manifest.id] = item
        for spec in self._pages.get(manifest.id, ()):
            self._mount_page(spec)
        log.info('已加载插件 %s %s', manifest.name, manifest.version)

    # ------------------------------------------------------------ 状态
    def set_enabled(self, plugin_id: str, enabled: bool) -> None:
        self.store.set_enabled(plugin_id, enabled)

    def shutdown(self) -> None:
        """预留给以后的运行时卸载；首版启用/关闭需要重启。"""
        self.host = None
