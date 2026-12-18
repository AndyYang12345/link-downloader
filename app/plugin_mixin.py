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
