"""跨移动端（Android / 鸿蒙）通用的插件 JSON 桥接层。

纯 Python 标准库实现，不依赖 PySide6、Android SDK 或鸿蒙 SDK：
- Android 端由 Chaquopy（PyBridge.kt → android_bridge.py）调用；
- 鸿蒙端由 CPython N-API（PyBridge.ets）直接调用同一份接口。
"""
from __future__ import annotations

import base64
import json
import logging
import os
import threading
import time
from pathlib import Path
from typing import Any

from .. import APP_VERSION
from .api import PluginError, SiteCapture, WebResponse
from .manager import PluginManager
from .store import InstalledPlugin, PluginStore, StoreError

log = logging.getLogger('app.plugins.mobile')

_lock = threading.RLock()
_manager: PluginManager | None = None
_host: MobilePluginHost | None = None
_history_db: str = ''

MEDIA_ACTIONS = frozenset({
    'status',
    'confirm_age',
    'verify',
    'clear_session',
    'home',
    'search',
    'detail',
    'download',
    'downloads_snapshot',
    'download_action',
    'library_snapshot',
    'library_action',
    'queue_build',
})


def safe_subfolder(raw: Any) -> str:
    """清洗插件指定的相对下载子目录（拒绝绝对路径、.. 越界、盘符和非法字符；允许 @app 前缀指向 App 私有库）。"""
    if not isinstance(raw, str):
        return ''
    text = raw.strip().replace('\\', '/')
    if not text or text.startswith('/'):
        return ''
    private_root = False
    if text == '@app':
        return '@app'
    if text.startswith('@app/'):
        private_root = True
        text = text[5:]
    parts: list[str] = []
    for seg in text.split('/'):
        seg = seg.strip()
        if not seg or seg == '.':
            continue
        if seg == '..' or ':' in seg:
            return ''
        clean = ''.join('_' if ch in '<>:"|?*' or ord(ch) < 32 else ch for ch in seg).strip(' ').rstrip('. ')  # 结尾的点和空格 Windows 不允许；开头的点保留（隐藏目录）
        if not clean or clean in ('.', '..') or clean.strip('.') == '':
            return ''
        parts.append(clean[:80])
        if len(parts) >= 3:
            break
    if private_root:
        return '@app/' + '/'.join(parts) if parts else '@app'
    return '/'.join(parts)


class MobilePluginHost:
    """把 PluginManager 的宿主回调转发给原生层（Kotlin / ArkTS）提供的对象。

    native 可选方法（均接收基本类型或 JSON 字符串，返回 JSON 字符串或基本类型）：
      capture_site(plugin_id, url, title, message, profile) -> json str
      web_fetch(plugin_id, url, method, headers_json, timeout_ms, binary) -> json str
      add_urls(plugin_id, urls_json, prefer_height, auto_download, subfolder) -> int | None
      open_external(plugin_id, url) -> None
      notify(plugin_id, text, kind) -> None
      download_dir() -> str
      proxy() -> str
    """

    def __init__(self, native: Any = None):
        self.native = native

    def _fn(self, name: str):
        fn = getattr(self.native, name, None) if self.native is not None else None
        return fn if callable(fn) else None

    def plugin_capture_site(
        self,
        plugin_id: str,
        url: str,
        *,
        profile: str = 'main',
        title: str = '',
        message: str = '',
        browser: str = '',
        user_agent: str = '',
    ) -> SiteCapture | None:
        fn = self._fn('capture_site')
        if fn is None:
            raise PluginError('当前移动端宿主未接入站点验证窗口')
        raw = str(fn(plugin_id, str(url), str(title), str(message), str(profile)) or '')
        if not raw:
            return None
        data = json.loads(raw)
        if not isinstance(data, dict) or data.get('cancelled'):
            return None
        if data.get('error'):
            raise PluginError(str(data['error']))
        cookies = data.get('cookies')
        if not isinstance(cookies, list):
            cookies = []
        return SiteCapture(
            cookies=cookies,
            user_agent=str(data.get('user_agent') or user_agent or ''),
            browser=str(data.get('browser') or browser or 'WebView'),
            profile=str(profile or 'main'),
            captured_at=float(data.get('captured_at') or time.time()),
        )

    def plugin_web_fetch(
        self,
        plugin_id: str,
        url: str,
        *,
        method: str = 'GET',
        headers: dict[str, str] | None = None,
        timeout: float = 20.0,
        binary: bool = False,
    ) -> WebResponse:
        fn = self._fn('web_fetch')
        if fn is None:
            raise PluginError('当前移动端宿主未接入 WebView 网络请求能力')
        timeout_ms = max(1000, int(float(timeout or 20.0) * 1000))
        raw = str(
            fn(
                plugin_id,
                str(url),
                str(method or 'GET').upper(),
                json.dumps(headers or {}, ensure_ascii=False),
                timeout_ms,
                bool(binary),
            )
            or ''
        )
        if not raw:
            raise PluginError('网页组件未返回响应')
        data = json.loads(raw)
        if not isinstance(data, dict):
            raise PluginError('网页组件返回格式异常')
        if data.get('error'):
            raise PluginError(str(data['error']))
        body = b''
        text = str(data.get('text') or '')
        if binary and data.get('body_b64'):
            try:
                body = base64.b64decode(str(data['body_b64']))
            except Exception as e:  # noqa: BLE001
                raise PluginError(f'响应二进制解码失败：{e}') from None
        elif text:
            body = text.encode('utf-8', errors='replace')
        resp_headers = data.get('headers') if isinstance(data.get('headers'), dict) else {}
        return WebResponse(
            status=int(data.get('status') or 0),
            url=str(data.get('url') or url),
            text=text,
            content=body,
            headers={str(k): str(v) for k, v in resp_headers.items()},
            user_agent=str(data.get('user_agent') or ''),
        )

    def plugin_add_url(
        self,
        plugin_id: str,
        url: str,
        *,
        prefer_height: int | None = None,
        auto_download: bool = False,
        subfolder: str | None = None,
    ) -> None:
        self.plugin_add_urls(
            plugin_id,
            [url],
            prefer_height=prefer_height,
            auto_download=auto_download,
            subfolder=subfolder,
        )

    def plugin_add_urls(
        self,
        plugin_id: str,
        urls: list[str],
        *,
        prefer_height: int | None = None,
        auto_download: bool = False,
        subfolder: str | None = None,
    ) -> int:
        fn = self._fn('add_urls')
        if fn is None:
            raise PluginError('当前移动端宿主未接入下载队列')
        clean = [str(u).strip() for u in (urls or ()) if isinstance(u, str) and u.strip()]
        if not clean:
            return 0
        sub = safe_subfolder(subfolder)
        res = fn(
            plugin_id,
            json.dumps(clean, ensure_ascii=False),
            int(prefer_height or 0),
            bool(auto_download),
            sub,
        )
        try:
            return int(res) if res is not None else len(clean)
        except (TypeError, ValueError):
            return len(clean)

    def plugin_open_external(self, plugin_id: str, url: str) -> None:
        fn = self._fn('open_external')
        if fn is not None:
            fn(plugin_id, str(url))

    def plugin_notify(self, plugin_id: str, text: str, kind: str = 'info') -> None:
        fn = self._fn('notify')
        if fn is not None:
            fn(plugin_id, str(text), str(kind or 'info'))

    def plugin_download_dir(self) -> str:
        fn = self._fn('download_dir')
        return str(fn() or '') if fn is not None else ''

    def plugin_proxy(self) -> str:
        fn = self._fn('proxy')
        return str(fn() or '') if fn is not None else ''

    @staticmethod
    def _history():
        from .. import history as _history_mod
        cands: list[str] = []
        if _history_db:
            cands.append(_history_db)
        if _manager is not None:
            # 电脑/测试布局：<data_dir>/history.db；Android 布局：<files_dir>/history.db（高一级目录）
            cands.append(str(_manager.store.root.parent / 'history.db'))
            cands.append(str(_manager.store.root.parent.parent / 'history.db'))
        cands.append(_history_mod.DB_PATH)
        for p in cands:
            if p and os.path.exists(p):
                return _history_mod.History(p)
        if _history_db:
            os.makedirs(os.path.dirname(_history_db) or '.', exist_ok=True)
            return _history_mod.History(_history_db)
        return None

    def plugin_list_downloads(self, plugin_id: str, platform: str = '', limit: int = 200) -> list[dict[str, Any]]:
        hist = self._history()
        if hist is None:
            return []
        try:
            rows = hist.recent(limit=max(1, min(int(limit or 200), 1000)), kind='video')
        finally:
            try:
                hist.conn.close()
            except Exception:  # noqa: BLE001
                pass
        want = str(platform or '').strip().lower()
        filtered = [r for r in rows if not want or str(r.get('platform') or '').strip().lower() == want]
        uris = [str(r.get('filepath') or '') for r in filtered if r.get('filepath')]
        exists_map: dict[str, bool] = {}
        fn = self._fn('check_files')
        if uris and fn is not None:
            try:
                raw = str(fn(plugin_id, json.dumps(uris, ensure_ascii=False)) or '{}')
                parsed = json.loads(raw)
                if isinstance(parsed, dict):
                    exists_map = {str(k): bool(v) for k, v in parsed.items()}
            except Exception:  # noqa: BLE001
                exists_map = {}
        out: list[dict[str, Any]] = []
        for r in filtered:
            fp = str(r.get('filepath') or '')
            if fp in exists_map:
                ok = exists_map[fp]
            elif fp.startswith('file://'):
                from urllib.parse import unquote, urlparse
                ok = os.path.isfile(unquote(urlparse(fp).path))
            elif fp and '://' not in fp:
                ok = os.path.exists(fp)
            else:
                ok = bool(fp)
            out.append({
                'id': int(r.get('id') or 0),
                'title': str(r.get('title') or ''),
                'platform': str(r.get('platform') or ''),
                'url': str(r.get('url') or ''),
                'quality': str(r.get('quality') or ''),
                'filepath': fp,
                'size': int(r.get('size') or 0),
                'ts': float(r.get('ts') or 0.0),
                'exists': bool(ok),
            })
        return out

    def plugin_list_tasks(self, plugin_id: str, platform: str = '') -> list[dict[str, Any]]:
        fn = self._fn('list_tasks')
        if fn is None:
            return []
        try:
            raw = str(fn(plugin_id, str(platform or '')) or '[]')
            data = json.loads(raw)
            return data if isinstance(data, list) else []
        except Exception:  # noqa: BLE001
            return []

    def plugin_task_action(self, plugin_id: str, task_id: str, action: str) -> bool:
        fn = self._fn('task_action')
        if fn is None:
            return False
        try:
            return bool(fn(plugin_id, str(task_id or ''), str(action or '')))
        except Exception:  # noqa: BLE001
            return False

    def plugin_delete_download(self, plugin_id: str, record_id: int, delete_file: bool = False) -> bool:
        hist = self._history()
        if hist is None:
            return False
        try:
            rec = hist.record(int(record_id))
            if rec is None:
                return False
            if delete_file:
                fp = str(rec.get('filepath') or '')
                if fp:
                    fn = self._fn('delete_file')
                    if fn is not None:
                        if not bool(fn(plugin_id, fp)):
                            return False
                    elif os.path.isfile(fp):
                        os.remove(fp)
            hist.delete(int(record_id))
            return True
        except Exception:  # noqa: BLE001
            return False
        finally:
            try:
                hist.conn.close()
            except Exception:  # noqa: BLE001
                pass

    def plugin_open_local(self, plugin_id: str, path_or_uri: str, reveal: bool = False) -> bool:
        fn = self._fn('open_local')
        if fn is None or not path_or_uri:
            return False
        try:
            return bool(fn(plugin_id, str(path_or_uri), 'video/*'))
        except Exception:  # noqa: BLE001
            return False

    def plugin_ensure_nomedia(self, plugin_id: str, subfolder: str, hide: bool) -> dict[str, Any]:
        fn = self._fn('ensure_nomedia')
        if fn is None:
            return {'ok': False, 'mode': 'unsupported', 'message': '当前宿主不支持 .nomedia 管理'}
        try:
            raw = str(fn(plugin_id, safe_subfolder(subfolder), bool(hide)) or '{}')
            data = json.loads(raw)
            if isinstance(data, dict):
                return data
        except Exception as e:  # noqa: BLE001
            return {'ok': False, 'mode': 'error', 'message': str(e)}
        return {'ok': False, 'mode': 'error', 'message': '更新 .nomedia 返回异常'}

    def plugin_purge_missing_downloads(self, plugin_id: str, platform: str = '') -> int:
        rows = self.plugin_list_downloads(plugin_id, platform=platform, limit=1000)
        missing_ids = [int(r['id']) for r in rows if not r.get('exists') and r.get('id')]
        if not missing_ids:
            return 0
        hist = self._history()
        if hist is None:
            return 0
        removed = 0
        try:
            for rid in missing_ids:
                hist.delete(rid)
                removed += 1
        finally:
            try:
                hist.conn.close()
            except Exception:  # noqa: BLE001
                pass
        return removed

    def plugin_local_groups(self, plugin_id: str, root_subfolder: str = '') -> list[dict[str, Any]]:
        fn = self._fn('local_groups')
        if fn is None:
            return []
        try:
            raw = str(fn(plugin_id, safe_subfolder(root_subfolder)) or '[]')
            data = json.loads(raw)
            return data if isinstance(data, list) else []
        except Exception:  # noqa: BLE001
            return []

    def plugin_manage_local_group(
        self,
        plugin_id: str,
        root_subfolder: str,
        action: str,
        name: str,
        new_name: str = '',
        delete_files: bool = False,
    ) -> dict[str, Any]:
        fn = self._fn('manage_local_group')
        if fn is None:
            return {'ok': False, 'message': '当前宿主不支持本地分组管理'}
        try:
            raw = str(
                fn(
                    plugin_id,
                    safe_subfolder(root_subfolder),
                    str(action or ''),
                    str(name or ''),
                    str(new_name or ''),
                    bool(delete_files),
                )
                or '{}'
            )
            data = json.loads(raw)
            if isinstance(data, dict) and data.get('ok'):
                # 同步修正 history.db 里被重命名/移回根目录或删除的文件路径
                moved = data.get('moved_map') if isinstance(data.get('moved_map'), dict) else {}
                deleted = set(data.get('deleted_uris') or ()) if isinstance(data.get('deleted_uris'), list) else set()
                old_prefix = str(data.get('old_prefix') or '')
                new_prefix = str(data.get('new_prefix') or '')
                if moved or deleted or (old_prefix and new_prefix):
                    hist = self._history()
                    if hist is not None:
                        try:
                            for r in hist.recent(limit=1000, kind='video'):
                                fp = str(r.get('filepath') or '')
                                rid = int(r['id'])
                                if fp in deleted:
                                    hist.delete(rid)
                                elif fp in moved:
                                    hist.update_record(rid, filepath=str(moved[fp]))
                                elif old_prefix and new_prefix and fp.startswith(old_prefix):
                                    hist.update_record(rid, filepath=new_prefix + fp[len(old_prefix):])
                        finally:
                            try:
                                hist.conn.close()
                            except Exception:  # noqa: BLE001
                                pass
                return data
            if isinstance(data, dict):
                return data
        except Exception as e:  # noqa: BLE001
            return {'ok': False, 'message': str(e)}
        return {'ok': False, 'message': '分组操作失败'}

    def plugin_move_download(self, plugin_id: str, record_id: int, target_subfolder: str) -> dict[str, Any]:
        fn = self._fn('move_local_file')
        if fn is None:
            return {'ok': False, 'message': '当前宿主不支持移动本地文件'}
        hist = self._history()
        if hist is None:
            return {'ok': False, 'message': '历史记录不可用'}
        try:
            rec = hist.record(int(record_id))
            if rec is None:
                return {'ok': False, 'message': '找不到该下载记录'}
            fp = str(rec.get('filepath') or '')
            if not fp:
                return {'ok': False, 'message': '该记录缺少本地文件路径'}
            raw = str(fn(plugin_id, fp, safe_subfolder(target_subfolder)) or '{}')
            data = json.loads(raw)
            if isinstance(data, dict) and data.get('ok') and data.get('new_uri'):
                hist.update_record(int(record_id), filepath=str(data['new_uri']))
            return data if isinstance(data, dict) else {'ok': False, 'message': '移动失败'}
        except Exception as e:  # noqa: BLE001
            return {'ok': False, 'message': str(e)}
        finally:
            try:
                hist.conn.close()
            except Exception:  # noqa: BLE001
                pass

    def plugin_export_local(self, plugin_id: str, path_or_uri: str, display_name: str = '') -> dict[str, Any]:
        fn = self._fn('export_local_file')
        if fn is None:
            return {'ok': False, 'message': '当前宿主不支持导出本地文件'}
        try:
            raw = str(fn(plugin_id, str(path_or_uri or ''), str(display_name or '')) or '{}')
            data = json.loads(raw)
            return data if isinstance(data, dict) else {'ok': False, 'message': '导出失败'}
        except Exception as e:  # noqa: BLE001
            return {'ok': False, 'message': str(e)}

    def plugin_scan_local_downloads(
        self,
        plugin_id: str,
        subfolders: list[str],
        platform: str = '',
    ) -> dict[str, Any]:
        import hashlib
        from urllib.parse import unquote
        fn = self._fn('scan_local_videos')
        if fn is None:
            return {'ok': False, 'found': 0, 'added': 0, 'message': '当前宿主不支持扫描本地视频'}
        clean_subs = [safe_subfolder(s) for s in (subfolders or ()) if safe_subfolder(s)]
        try:
            raw = str(fn(plugin_id, json.dumps(clean_subs, ensure_ascii=False)) or '[]')
            discovered = json.loads(raw)
        except Exception as e:  # noqa: BLE001
            return {'ok': False, 'found': 0, 'added': 0, 'message': f'扫描本地目录失败：{e}'}
        if not isinstance(discovered, list):
            discovered = []
        hist = self._history()
        if hist is None:
            return {'ok': False, 'found': len(discovered), 'added': 0, 'message': '历史记录不可用'}
        added = 0
        try:
            existing = hist.recent(limit=2000, kind='video')
            known_uris: set[str] = set()
            for r in existing:
                fp = str(r.get('filepath') or '').strip()
                if fp:
                    known_uris.add(fp)
                    known_uris.add(unquote(fp))
            for item in discovered:
                if not isinstance(item, dict):
                    continue
                uri = str(item.get('uri') or '').strip()
                if not uri:
                    continue
                if uri in known_uris or unquote(uri) in known_uris:
                    continue
                title = str(item.get('title') or item.get('name') or '本地视频').strip()
                size = int(item.get('size') or 0)
                vkey = 'local:' + hashlib.sha1(uri.encode('utf-8', errors='ignore')).hexdigest()[:16]
                hist.add_record(vkey, title, str(platform or ''), '', '', '本地', uri, size)
                known_uris.add(uri)
                known_uris.add(unquote(uri))
                added += 1
        finally:
            try:
                hist.conn.close()
            except Exception:  # noqa: BLE001
                pass
        found = len(discovered)
        msg = f'扫描完成：发现 {found} 个本地视频，新导入 {added} 条' if added else (
            f'扫描完成：共 {found} 个本地视频，均已在库中' if found else '未在插件目录中发现新的本地视频'
        )
        return {'ok': True, 'found': found, 'added': added, 'message': msg}


def init(
    data_dir: str | os.PathLike,
    native_host: Any = None,
    *,
    platform: str = 'android',
    host_version: str = APP_VERSION,
    history_db: str | os.PathLike | None = None,
) -> PluginManager:
    """初始化移动端插件管理器并加载已启用插件。"""
    global _manager, _host, _history_db
    with _lock:
        if history_db:
            _history_db = str(history_db)
        if _manager is not None:
            if native_host is not None:
                set_native_host(native_host)
            return _manager
        root = Path(data_dir) / 'plugins'
        _host = MobilePluginHost(native_host)
        store = PluginStore(root)
        _manager = PluginManager(
            host=_host,
            store=store,
            host_version=host_version,
            platform=platform,
        )
        _manager.load_enabled()
        return _manager


def set_native_host(native_host: Any) -> None:
    """更新原生宿主回调对象（例如 Activity/ViewModel 重建后重新绑定）。"""
    with _lock:
        if _host is not None:
            _host.native = native_host
        if _manager is not None and _host is not None:
            _manager.attach_host(_host)


def manager() -> PluginManager | None:
    return _manager


def reset_for_tests() -> None:
    global _manager, _host, _history_db
    with _lock:
        _manager = None
        _host = None
        _history_db = ''


def _dumps(obj: Any) -> str:
    return json.dumps(obj, ensure_ascii=False)


def _require_manager() -> PluginManager:
    if _manager is None:
        raise PluginError('插件系统尚未初始化')
    return _manager


def _plugin_entry_dict(mgr: PluginManager, inst: InstalledPlugin) -> dict[str, Any]:
    m = inst.manifest
    loaded = inst.plugin_id in mgr.loaded()
    err = mgr.errors.get(inst.plugin_id) or inst.error or ''
    sources = [
        {
            'key': s.key,
            'title': s.title,
            'icon': s.icon or '',
            'adult': bool(s.adult),
        }
        for s in mgr.media_sources(inst.plugin_id)
    ]
    return {
        'id': inst.plugin_id,
        'name': m.name if m else inst.plugin_id,
        'version': m.version if m else '',
        'description': m.description if m else '',
        'author': m.author if m else '',
        'license': m.license if m else '',
        'homepage': m.homepage if m else '',
        'adult': bool(m.adult) if m else False,
        'enabled': bool(inst.enabled),
        'loaded': loaded,
        'error': err,
        'has_media_source': bool(sources),
        'media_sources': sources,
    }


def list_plugins_json() -> str:
    try:
        mgr = _require_manager()
        items = [_plugin_entry_dict(mgr, inst) for inst in mgr.store.installed()]
        global_err = mgr.errors.get('*', '')
        return _dumps({'ok': True, 'plugins': items, 'error': global_err})
    except Exception as e:  # noqa: BLE001
        return _dumps({'ok': False, 'plugins': [], 'error': str(e)})


def install_zip_json(zip_path: str) -> str:
    try:
        mgr = _require_manager()
        manifest = mgr.store.install_zip(zip_path)
        inst = next((p for p in mgr.store.installed() if p.plugin_id == manifest.id), None)
        if inst is None:
            return _dumps({'ok': False, 'error': '插件安装后未找到安装记录'})
        return _dumps({
            'ok': True,
            'plugin': _plugin_entry_dict(mgr, inst),
            'restart_required': bool(inst.enabled),
        })
    except (StoreError, PluginError, OSError) as e:
        return _dumps({'ok': False, 'error': str(e)})
    except Exception as e:  # noqa: BLE001
        return _dumps({'ok': False, 'error': str(e)})


def set_enabled_json(plugin_id: str, enabled: bool) -> str:
    try:
        mgr = _require_manager()
        mgr.set_enabled(str(plugin_id), bool(enabled))
        return _dumps({'ok': True, 'restart_required': True})
    except Exception as e:  # noqa: BLE001
        return _dumps({'ok': False, 'error': str(e)})


def uninstall_json(plugin_id: str, remove_data: bool = False) -> str:
    try:
        mgr = _require_manager()
        mgr.store.uninstall(str(plugin_id), remove_data=bool(remove_data))
        return _dumps({'ok': True, 'restart_required': True})
    except Exception as e:  # noqa: BLE001
        return _dumps({'ok': False, 'error': str(e)})


def media_sources_json() -> str:
    try:
        mgr = _require_manager()
        out = []
        loaded = mgr.loaded()
        for spec in mgr.media_sources():
            lp = loaded.get(spec.owner)
            out.append({
                'plugin_id': spec.owner,
                'plugin_name': lp.manifest.name if lp else spec.owner,
                'key': spec.key,
                'title': spec.title,
                'icon': spec.icon or '',
                'adult': bool(spec.adult or (lp.manifest.adult if lp else False)),
            })
        return _dumps({'ok': True, 'sources': out})
    except Exception as e:  # noqa: BLE001
        return _dumps({'ok': False, 'sources': [], 'error': str(e)})


def _classify_error(exc: BaseException) -> str:
    code = getattr(exc, 'error_code', None) or getattr(exc, 'code', None)
    if isinstance(code, str) and code:
        return code
    name = type(exc).__name__.lower()
    if 'verification' in name or 'challenge' in name:
        return 'verification_required'
    if 'age' in name:
        return 'age_required'
    return 'error'


def media_call_json(plugin_id: str, source_key: str, action: str, args_json: str = '{}') -> str:
    """统一 RPC 入口：原生 UI 通过 JSON 调用插件媒体源方法。"""
    try:
        mgr = _require_manager()
        act = str(action or '').strip()
        if act not in MEDIA_ACTIONS:
            return _dumps({'ok': False, 'code': 'unsupported_action', 'error': f'不支持的媒体源操作：{act}'})
        spec = mgr.get_media_source(str(plugin_id), str(source_key))
        if spec is None:
            return _dumps({'ok': False, 'code': 'not_found', 'error': f'找不到媒体源 {plugin_id}/{source_key}'})
        fn = getattr(spec.provider, act, None)
        if not callable(fn):
            return _dumps({'ok': False, 'code': 'unsupported_action', 'error': f'该插件未实现 {act}'})
        kwargs = json.loads(args_json) if args_json else {}
        if not isinstance(kwargs, dict):
            return _dumps({'ok': False, 'code': 'invalid_args', 'error': '参数必须是 JSON 对象'})
        result = fn(**kwargs)
        return _dumps({'ok': True, 'data': result})
    except Exception as e:  # noqa: BLE001
        log.warning('media_call %s/%s.%s 失败：%s', plugin_id, source_key, action, e)
        return _dumps({'ok': False, 'code': _classify_error(e), 'error': str(e)})


def media_image_bytes(plugin_id: str, source_key: str, url: str) -> bytes:
    """拉取需要插件会话/Referer 的封面或缩略图二进制数据。"""
    try:
        mgr = _require_manager()
        spec = mgr.get_media_source(str(plugin_id), str(source_key))
        if spec is None:
            return b''
        fn = getattr(spec.provider, 'image', None)
        if not callable(fn):
            return b''
        data = fn(str(url))
        return bytes(data) if data else b''
    except Exception as e:  # noqa: BLE001
        log.debug('media_image %s/%s 失败：%s', plugin_id, source_key, e)
        return b''
