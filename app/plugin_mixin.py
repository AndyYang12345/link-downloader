"""桌面版主窗口的插件宿主桥接（Mixin，与具体插件解耦）。"""
import logging
import os

from PySide6.QtWidgets import QLabel, QVBoxLayout, QWidget

from . import icons, sysopen, theme, ui
from .ui import NavItem

log = logging.getLogger('app')


class PluginHostMixin:
    """为 MainWindow 提供插件加载、侧栏挂载、站点验证与下载子目录桥接。"""

    def _load_plugins(self):
        try:
            self.plugins.load_enabled()
        except Exception as e:  # noqa: BLE001 - 插件系统不能拖垮主窗口
            self._append_log('error', f'加载插件失败：{e}')

    def _plugin_nav_toggled(self, on):
        self.settings.extra['plugins_open'] = bool(on)
        self._save_settings()
        self._refresh_plugin_nav_visibility()

    def _refresh_plugin_nav_visibility(self):
        if not hasattr(self, 'plugin_nav_box'):
            return
        has = bool(self._plugin_navs)
        collapsed = bool(self.settings.sidebar_collapsed)
        opened = bool(self.settings.extra.get('plugins_open', True))
        self.plugin_nav_box.setVisible(has)
        if not has:
            return
        self.plugin_nav_header.setVisible(not collapsed)
        self.plugin_nav_items.setVisible(collapsed or opened)

    def _plugin_error_page(self, plugin_id, title, error):
        """插件页面构造失败时的占位页：显示错误，不拖垮主窗口。"""
        page = QWidget()
        lay = QVBoxLayout(page)
        lay.setContentsMargins(40, 40, 40, 40)
        lay.setSpacing(12)
        head = QLabel(f'插件页面「{title}」打不开')
        head.setObjectName('headTitle')
        lay.addWidget(head)
        detail = QLabel(f'{type(error).__name__}: {error}')
        detail.setObjectName('metaError')
        detail.setWordWrap(True)
        lay.addWidget(detail)
        lay.addStretch(1)
        return page

    def _ensure_plugin_page(self, page):
        """插件页面惰性构造；构造错误留在页面位置，下一次不用重新失败。"""
        if page in self.pages:
            return
        spec = self._plugin_page_specs.get(page)
        if spec is None:
            return
        plugin_id, key, title, factory = spec
        try:
            widget = factory()
            if not isinstance(widget, QWidget):
                raise TypeError('页面 factory 没有返回 QWidget')
        except Exception as e:  # noqa: BLE001
            self._append_log('error', f'插件页面 {plugin_id}/{key} 构造失败：{e}')
            widget = self._plugin_error_page(plugin_id, title, e)
        self.pages[page] = widget
        self.stack.addWidget(widget)

    def plugin_add_page(self, plugin_id, key, title, factory, icon=None):
        page = f'plugin:{plugin_id}:{key}'
        if page in self._plugin_page_specs or page in self.pages:
            self._append_log('warning', f'插件页面重复：{page}')
            return
        icon_name = icon if isinstance(icon, str) and icon in icons.BODIES else 'cube'
        nav = NavItem(title, icon_name)
        nav.clicked.connect(lambda _=False, p=page: self._go(p))
        self.navs[page] = nav
        self._plugin_navs[page] = nav
        self._plugin_page_specs[page] = (plugin_id, key, title, factory)
        self.plugin_nav_items_layout.addWidget(nav)
        nav.set_collapsed(self.settings.sidebar_collapsed)
        self._refresh_plugin_nav_visibility()

    def plugin_open_page(self, plugin_id, key):
        page = f'plugin:{plugin_id}:{key}'
        if page not in self._plugin_page_specs:
            self._append_log('warning', f'插件页面不存在：{page}')
            return
        self._go(page)

    def plugin_notify(self, plugin_id, text, kind='info'):
        self.notify(text, kind if kind in ('info', 'ok', 'error') else 'info')

    def plugin_alert(self, plugin_id, title, text):
        ui.alert(self, title, text)

    def plugin_confirm(self, plugin_id, title, text, ok='确定', danger=False):
        return ui.confirm(self, title, text, ok=ok, danger=bool(danger))

    def plugin_open_external(self, plugin_id, url):
        try:
            sysopen.open_path(url)
        except OSError as e:
            self._append_log('warning', f'插件打开地址失败：{e}')

    def plugin_run_on_ui(self, plugin_id, fn):
        self.bridge.ui_call.emit(fn)

    def plugin_theme(self):
        out = dict(theme.P)
        out.update({'dark': theme.is_dark(), 'font_families': list(theme.ui_families()),
                    'font_scale': theme.font_factor('main'), 'side_scale': theme.font_factor('side')})
        return out

    def plugin_on_theme_changed(self, plugin_id, fn):
        self._plugin_theme_callbacks.append(fn)

    def plugin_proxy(self):
        return self.settings.proxy

    def plugin_capture_site(self, plugin_id, url, *, profile='main', title='', message='', browser='',
                            user_agent=''):
        from .plugins.web_ui import capture_site
        return capture_site(self.central, self.plugin_store.browser_dir(plugin_id), url,
                            profile=profile, title=title, message=message, browser_name=browser,
                            user_agent=user_agent, proxy=self.settings.proxy)

    def plugin_download_dir(self):
        return self.settings.download_dir

    @staticmethod
    def _safe_subfolder(raw):
        """清洗插件传入的相对子目录：拒绝绝对路径、.. 越界和非法文件名字符。"""
        if not isinstance(raw, str):
            return ''
        text = raw.strip().replace('\\', '/')
        if text == '@app':
            return ''
        if text.startswith('@app/'):
            text = text[5:]
        if not text or text.startswith('/'):
            return ''
        parts = []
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
        return os.path.join(*parts) if parts else ''

    def _row_download_dir(self, row):
        base = self.settings.download_dir
        sub = getattr(row, 'subfolder', '') or (
            PluginHostMixin._safe_subfolder((row.video.info or {}).get('vd_subfolder'))
            if row.video and isinstance(row.video.info, dict) else ''
        )
        if not sub:
            return base
        dest = os.path.join(base, sub)
        try:
            os.makedirs(dest, exist_ok=True)
        except OSError:
            return base
        return dest

    def plugin_add_url(self, plugin_id, url, *, prefer_height=None, auto_download=False, subfolder=None):
        n = self._submit_urls([url], auto_download=bool(auto_download), prefer_height=prefer_height,
                              subfolder=subfolder)
        if not n:
            self.notify('这个链接已经在解析结果里了')

    def plugin_add_urls(self, plugin_id, urls, *, prefer_height=None, auto_download=False, subfolder=None):
        clean = [u.strip() for u in (urls or ()) if isinstance(u, str) and u.strip()]
        if not clean:
            return 0
        n = self._submit_urls(clean, auto_download=bool(auto_download), prefer_height=prefer_height,
                              subfolder=subfolder)
        if not n:
            self.notify('这些链接已经在解析结果里了')
        elif n < len(clean):
            self.notify(f'已加入 {n} 个链接，跳过 {len(clean) - n} 个重复链接')
        return n

    def _select_plugin_height(self, row, height):
        """插件要求按指定高度下载：有对应视频档就选它，没有就选最高的视频档。"""
        combo = row.combo
        if combo is None:
            return
        try:
            want = int(height)
        except (TypeError, ValueError):
            return
        videos = []
        for i in range(combo.count()):
            opt = combo.itemData(i)
            if opt is not None and opt.kind == 'video' and opt.res:
                videos.append((i, opt))
        if not videos:
            return
        fit = next(((i, opt) for i, opt in videos if opt.res == want), None)
        if fit is None:
            fit = max(videos, key=lambda x: x[1].res)
        i, opt = fit
        combo.setCurrentIndex(i)
        row.picked = opt.format

    def plugin_list_downloads(self, plugin_id, platform='', limit=200):
        hist = getattr(self, 'history', None)
        if hist is None:
            return []
        want = (platform or '').strip().lower()
        rows = hist.recent(limit=max(1, min(int(limit or 200), 1000)), kind='video')
        out = []
        for r in rows:
            if want and str(r.get('platform') or '').strip().lower() != want:
                continue
            fp = str(r.get('filepath') or '')
            out.append({
                'id': int(r.get('id') or 0),
                'title': str(r.get('title') or ''),
                'platform': str(r.get('platform') or ''),
                'url': str(r.get('url') or ''),
                'quality': str(r.get('quality') or ''),
                'filepath': fp,
                'size': int(r.get('size') or 0),
                'ts': float(r.get('ts') or 0.0),
                'exists': bool(fp and os.path.exists(fp)),
            })
        return out

    def plugin_list_tasks(self, plugin_id, platform=''):
        mgr = getattr(self, 'manager', None)
        if mgr is None:
            return []
        want = (platform or '').strip().lower()
        out = []
        for t in list(mgr.tasks):
            v = getattr(t, 'video', None)
            plat = str(getattr(v, 'platform', '') or '')
            if want and plat.strip().lower() != want:
                continue
            info = getattr(v, 'info', None) if v is not None else None
            url = (info.get('webpage_url') if isinstance(info, dict) else '') or str(getattr(v, 'url', '') or '')
            out.append({
                'id': str(getattr(t, 'id', '')),
                'title': str(getattr(v, 'title', '') or ''),
                'platform': plat,
                'url': str(url or ''),
                'quality': str(getattr(t, 'tag', '') or ''),
                'status': str(getattr(t, 'status', '') or ''),
                'progress': float(getattr(t, 'progress', 0.0) or 0.0),
                'speed': int(getattr(t, 'speed', 0) or 0),
                'done': int(getattr(t, 'downloaded', 0) or 0),
                'total': int(getattr(t, 'total', 0) or 0),
                'stage': str(getattr(t, 'stage', '') or ''),
                'error': str(getattr(t, 'error', '') or ''),
                'saved_uri': str(getattr(t, 'filepath', '') or ''),
                'saved_where': str(getattr(t, 'out_dir', '') or ''),
            })
        return out

    def plugin_task_action(self, plugin_id, task_id, action):
        mgr = getattr(self, 'manager', None)
        if mgr is None:
            return False
        target = next((t for t in list(mgr.tasks) if str(getattr(t, 'id', '')) == str(task_id)), None)
        if target is None:
            return False
        act = str(action or '').strip().lower()
        if act == 'pause':
            mgr.pause(target)
        elif act in ('resume', 'retry'):
            mgr.resume(target)
        elif act == 'cancel':
            mgr.cancel(target)
        elif act == 'remove':
            if not mgr.remove(target):
                mgr.cancel(target)
                mgr.remove(target)
        else:
            return False
        if hasattr(self, '_save_tasks'):
            try:
                self._save_tasks()
            except Exception:  # noqa: BLE001
                pass
        return True

    def plugin_delete_download(self, plugin_id, record_id, delete_file=False):
        hist = getattr(self, 'history', None)
        if hist is None:
            return False
        rec = hist.record(int(record_id))
        if rec is None:
            return False
        if delete_file:
            fp = str(rec.get('filepath') or '')
            if fp and os.path.isfile(fp):
                try:
                    os.remove(fp)
                except OSError as e:
                    self._append_log('warning', f'删除本地视频文件失败：{e}')
                    return False
        hist.delete(int(record_id))
        if hasattr(self, '_refresh_sidebar'):
            try:
                self._refresh_sidebar()
            except Exception:  # noqa: BLE001
                pass
        return True

    def plugin_open_local(self, plugin_id, path_or_uri, reveal=False):
        path = str(path_or_uri or '').strip()
        if not path:
            return False
        if path.startswith('file://'):
            from urllib.parse import unquote, urlparse
            path = unquote(urlparse(path).path)
        if not os.path.exists(path):
            return False
        try:
            if reveal:
                sysopen.reveal(path)
            else:
                sysopen.open_path(path)
            return True
        except OSError as e:
            self._append_log('warning', f'打开本地文件失败：{e}')
            return False

    def plugin_ensure_nomedia(self, plugin_id, subfolder, hide):
        sub = self._safe_subfolder(subfolder)
        target = os.path.join(self.settings.download_dir, sub) if sub else self.settings.download_dir
        marker = os.path.join(target, '.nomedia')
        try:
            if hide:
                os.makedirs(target, exist_ok=True)
                if not os.path.exists(marker):
                    with open(marker, 'wb'):
                        pass
                return {'ok': True, 'mode': 'filesystem', 'message': f'已在 {target} 写入 .nomedia'}
            if os.path.isfile(marker):
                os.remove(marker)
            return {'ok': True, 'mode': 'filesystem', 'message': f'已移除 {target} 中的 .nomedia'}
        except OSError as e:
            return {'ok': False, 'mode': 'filesystem', 'message': f'更新 .nomedia 失败：{e}'}

    def plugin_purge_missing_downloads(self, plugin_id, platform=''):
        hist = getattr(self, 'history', None)
        if hist is None:
            return 0
        want = (platform or '').strip().lower()
        rows = hist.recent(limit=1000, kind='video')
        removed = 0
        for r in rows:
            if want and str(r.get('platform') or '').strip().lower() != want:
                continue
            fp = str(r.get('filepath') or '')
            if not fp or not os.path.exists(fp):
                hist.delete(int(r['id']))
                removed += 1
        if removed and hasattr(self, '_refresh_sidebar'):
            try:
                self._refresh_sidebar()
            except Exception:  # noqa: BLE001
                pass
        return removed

    def _resolve_local_root(self, root_subfolder):
        sub = self._safe_subfolder(root_subfolder)
        return os.path.join(self.settings.download_dir, sub) if sub else self.settings.download_dir

    def plugin_local_groups(self, plugin_id, root_subfolder=''):
        root = self._resolve_local_root(root_subfolder)
        if not os.path.isdir(root):
            return []
        video_exts = {'.mp4', '.mkv', '.webm', '.mov', '.ts', '.m4v', '.avi', '.flv'}
        groups = []
        try:
            for entry in sorted(os.scandir(root), key=lambda e: e.name.lower()):
                if not entry.is_dir() or entry.name.startswith('.'):
                    continue
                cnt, sz = 0, 0
                try:
                    for child in os.scandir(entry.path):
                        if child.is_file() and os.path.splitext(child.name)[1].lower() in video_exts:
                            cnt += 1
                            sz += child.stat().st_size
                except OSError:
                    pass
                groups.append({'name': entry.name, 'count': cnt, 'size': sz, 'path': entry.path})
        except OSError:
            return []
        return groups

    def plugin_manage_local_group(self, plugin_id, root_subfolder, action, name, new_name='', delete_files=False):
        import shutil
        root = self._resolve_local_root(root_subfolder)
        clean_name = self._safe_subfolder(name).replace(os.sep, '_')
        if not clean_name:
            return {'ok': False, 'message': '分组名称无效'}
        target = os.path.join(root, clean_name)
        act = str(action or '').strip().lower()
        hist = getattr(self, 'history', None)
        try:
            if act == 'create':
                os.makedirs(target, exist_ok=True)
                return {'ok': True, 'name': clean_name, 'message': f'已创建分组「{clean_name}」'}
            if act == 'rename':
                clean_new = self._safe_subfolder(new_name).replace(os.sep, '_')
                if not clean_new:
                    return {'ok': False, 'message': '新分组名称无效'}
                dst = os.path.join(root, clean_new)
                if not os.path.isdir(target):
                    return {'ok': False, 'message': f'分组「{clean_name}」不存在'}
                if os.path.exists(dst):
                    return {'ok': False, 'message': f'分组「{clean_new}」已存在'}
                os.rename(target, dst)
                if hist is not None:
                    old_prefix = target + os.sep
                    for r in hist.recent(limit=1000, kind='video'):
                        fp = str(r.get('filepath') or '')
                        if fp.startswith(old_prefix):
                            hist.update_record(int(r['id']), filepath=dst + os.sep + fp[len(old_prefix):])
                return {'ok': True, 'name': clean_new, 'message': f'已重命名为「{clean_new}」'}
            if act == 'delete':
                if not os.path.isdir(target):
                    return {'ok': True, 'message': '分组已不存在'}
                old_prefix = target + os.sep
                if delete_files:
                    shutil.rmtree(target)
                    if hist is not None:
                        for r in hist.recent(limit=1000, kind='video'):
                            if str(r.get('filepath') or '').startswith(old_prefix):
                                hist.delete(int(r['id']))
                else:
                    os.makedirs(root, exist_ok=True)
                    for child in list(os.scandir(target)):
                        if child.is_file() and child.name != '.nomedia':
                            dst_file = os.path.join(root, child.name)
                            if os.path.exists(dst_file):
                                stem, ext = os.path.splitext(child.name)
                                dst_file = os.path.join(root, f'{stem} (1){ext}')
                            shutil.move(child.path, dst_file)
                            if hist is not None:
                                for r in hist.recent(limit=1000, kind='video'):
                                    if str(r.get('filepath') or '') == child.path:
                                        hist.update_record(int(r['id']), filepath=dst_file)
                    shutil.rmtree(target, ignore_errors=True)
                return {'ok': True, 'message': f'已删除分组「{clean_name}」'}
        except OSError as e:
            return {'ok': False, 'message': f'操作分组失败：{e}'}
        return {'ok': False, 'message': f'不支持的分组操作：{act}'}

    def plugin_move_download(self, plugin_id, record_id, target_subfolder):
        import shutil
        hist = getattr(self, 'history', None)
        if hist is None:
            return {'ok': False, 'message': '历史记录不可用'}
        rec = hist.record(int(record_id))
        if rec is None:
            return {'ok': False, 'message': '找不到该下载记录'}
        src = str(rec.get('filepath') or '')
        if not src or not os.path.isfile(src):
            return {'ok': False, 'message': '本地文件已丢失，无法移动'}
        dst_dir = self._resolve_local_root(target_subfolder)
        try:
            os.makedirs(dst_dir, exist_ok=True)
            base = os.path.basename(src)
            dst = os.path.join(dst_dir, base)
            if os.path.abspath(src) == os.path.abspath(dst):
                return {'ok': True, 'new_uri': dst, 'message': '文件已在目标分组中'}
            if os.path.exists(dst):
                stem, ext = os.path.splitext(base)
                idx = 1
                while os.path.exists(dst) and idx < 200:
                    dst = os.path.join(dst_dir, f'{stem} ({idx}){ext}')
                    idx += 1
            shutil.move(src, dst)
            hist.update_record(int(record_id), filepath=dst)
            return {'ok': True, 'new_uri': dst, 'message': '已移动到目标分组'}
        except OSError as e:
            return {'ok': False, 'message': f'移动文件失败：{e}'}

    def plugin_export_local(self, plugin_id, path_or_uri, display_name=''):
        return {'ok': True, 'uri': str(path_or_uri or ''), 'message': '桌面版文件已位于本地下载目录'}

    def plugin_scan_local_downloads(self, plugin_id, subfolders, platform=''):
        import hashlib
        hist = getattr(self, 'history', None)
        if hist is None:
            return {'ok': False, 'found': 0, 'added': 0, 'message': '历史记录不可用'}
        video_exts = {'.mp4', '.mkv', '.webm', '.mov', '.ts', '.m4v', '.avi', '.flv'}
        existing = hist.recent(limit=2000, kind='video')
        known_paths = {os.path.abspath(str(r.get('filepath') or '')) for r in existing if r.get('filepath')}
        found = 0
        added = 0
        seen_dirs: set[str] = set()
        for raw_sub in (subfolders or ()):
            if isinstance(raw_sub, str) and os.path.isabs(raw_sub) and os.path.isdir(raw_sub):
                root = raw_sub
            else:
                root = self._resolve_local_root(raw_sub)
            abs_root = os.path.abspath(root)
            if abs_root in seen_dirs or not os.path.isdir(abs_root):
                continue
            seen_dirs.add(abs_root)
            dirs_to_scan = [abs_root]
            try:
                for entry in os.scandir(abs_root):
                    if entry.is_dir() and not entry.name.startswith('.'):
                        dirs_to_scan.append(entry.path)
            except OSError:
                pass
            for d in dirs_to_scan:
                try:
                    entries = list(os.scandir(d))
                except OSError:
                    continue
                for f in entries:
                    if not f.is_file():
                        continue
                    stem, ext = os.path.splitext(f.name)
                    if ext.lower() not in video_exts:
                        continue
                    fp = os.path.abspath(f.path)
                    found += 1
                    if fp in known_paths:
                        continue
                    try:
                        sz = int(f.stat().st_size)
                    except OSError:
                        sz = 0
                    vkey = 'local:' + hashlib.sha1(fp.encode('utf-8', errors='ignore')).hexdigest()[:16]
                    hist.add_record(vkey, stem or f.name, str(platform or ''), '', '', '本地', fp, sz)
                    known_paths.add(fp)
                    added += 1
        msg = f'扫描完成：发现 {found} 个本地视频，新导入 {added} 条' if added else (
            f'扫描完成：共 {found} 个本地视频，均已在库中' if found else '未在插件下载目录中发现新的本地视频'
        )
        return {'ok': True, 'found': found, 'added': added, 'message': msg}
