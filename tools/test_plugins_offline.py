"""插件宿主的离线测试：不联网、不碰真实数据目录，不加载任何外部插件。"""
import json
import os
import sys
import tempfile
import textwrap
import unittest
import zipfile
from pathlib import Path

_TMP = tempfile.mkdtemp(prefix='vd-plugin-test-')
os.environ['APPDATA'] = _TMP
os.environ['XDG_DATA_HOME'] = _TMP
os.environ['XDG_CONFIG_HOME'] = _TMP
os.environ.setdefault('QT_QPA_PLATFORM', 'offscreen')
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app import core  # noqa: E402
from app.plugins import registry  # noqa: E402
from app.plugins.api import SiteCapture  # noqa: E402
from app.plugins.manager import PluginManager  # noqa: E402
from app.plugins.manifest import ManifestError, compatible, parse_manifest  # noqa: E402
from app.plugins.storage import PluginStorage, StorageError  # noqa: E402
from app.plugins.store import PluginStore, StoreError  # noqa: E402


class FakeHost:
    def __init__(self):
        self.calls = []

    def plugin_add_page(self, plugin_id, key, title, factory, icon):
        self.calls.append(('page', plugin_id, key, title, icon))

    def plugin_notify(self, plugin_id, text, kind):
        self.calls.append(('notify', plugin_id, text, kind))

    def plugin_add_url(self, plugin_id, url, *, prefer_height=None, auto_download=False):
        self.calls.append(('add_url', plugin_id, url, prefer_height, auto_download))

    def plugin_proxy(self):
        self.calls.append(('proxy',))
        return 'http://plugins.invalid:8080'

    def plugin_theme(self):
        self.calls.append(('theme',))
        return {'accent': '#c96442', 'dark': True}

    def plugin_open_external(self, plugin_id, url):
        self.calls.append(('open_external', plugin_id, url))

    def plugin_open_page(self, plugin_id, key):
        self.calls.append(('open_page', plugin_id, key))

    def plugin_alert(self, plugin_id, title, text):
        self.calls.append(('alert', plugin_id, title, text))

    def plugin_confirm(self, plugin_id, title, text, ok, danger):
        self.calls.append(('confirm', plugin_id, title, text, ok, danger))
        return False

    def plugin_run_on_ui(self, plugin_id, fn):
        self.calls.append(('run_on_ui', plugin_id))
        fn()

    def plugin_on_theme_changed(self, plugin_id, fn):
        self.calls.append(('on_theme_changed', plugin_id))


DEMO_CODE = r'''
from yt_dlp.extractor.common import InfoExtractor


class DemoIE(InfoExtractor):
    IE_NAME = 'demo'
    _VALID_URL = r'https?://demo\.invalid/v/(?P<id>[^/?#]+)'

    def _real_extract(self, url):
        return {'id': self._match_id(url), 'title': 'Demo', 'url': 'https://cdn.demo.invalid/v.mp4', 'ext': 'mp4'}


def register(context):
    context.ui.add_page('home', 'Demo 页面', lambda: 'widget')
    context.ui.notify('插件已加载')
    context.extractors.register(DemoIE, platform_name='演示')
    context.tasks.add_url('https://demo.invalid/v/abc', prefer_height=720, auto_download=True)
    _ = context.network.proxy
    _ = context.ui.theme
    context.storage.save_json('state.json', {'ok': True})
    context.storage.save_secret('secret.bin', b'secret-token')
    context.log.info('registered')
'''


def _manifest(plugin_id, module, version='0.1.0', name='Demo'):
    return {
        'id': plugin_id, 'name': name, 'version': version, 'api_version': 1,
        'entry': f'{module}:register', 'description': '测试插件',
        'author': 'test', 'license': 'GPL-3.0',
    }


def _make_zip(root, plugin_id, module, code=DEMO_CODE, version='0.1.0', files=None):
    path = Path(root) / f'{plugin_id}-{version}.zip'
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('plugin.json', json.dumps(_manifest(plugin_id, module, version), ensure_ascii=False))
        z.writestr(f'src/{module}/__init__.py', code)
        for name, content in (files or {}).items():
            z.writestr(name, content)
    return path


class PluginHostTest(unittest.TestCase):
    def setUp(self):
        registry.reset()
        self.tmp = Path(tempfile.mkdtemp(prefix='case-', dir=_TMP))
        self.root = self.tmp / 'plugins'
        self.store = PluginStore(self.root)
        self.module = f'demo_plugin_{self._testMethodName}'.replace('.', '_')

    def tearDown(self):
        registry.reset()

    # ------------------------------------------------------------ 清单
    def test_manifest_validation_and_compatibility(self):
        m = parse_manifest(_manifest('demo', 'demo_plugin'))
        self.assertEqual(m.id, 'demo')
        self.assertTrue(compatible(m, '2.8.1')[0])
        m_min = parse_manifest(dict(_manifest('demo', 'demo_plugin'), min_host_version='2.8.1'))
        self.assertTrue(compatible(m_min, '2.8.1')[0])
        self.assertFalse(compatible(m_min, '2.8.0')[0])
        bad = _manifest('Bad ID', 'demo_plugin')
        with self.assertRaises(ManifestError):
            parse_manifest(bad)
        wrong_api = dict(_manifest('demo', 'demo_plugin'), api_version=2)
        self.assertFalse(compatible(parse_manifest(wrong_api), '2.8.1')[0])

    # ------------------------------------------------------------ 安装
    def test_install_update_preserves_data_and_enabled_state(self):
        z1 = _make_zip(self.tmp, 'demo', self.module, version='0.1.0')
        m = self.store.install_zip(z1)
        self.assertEqual((m.id, m.version), ('demo', '0.1.0'))
        installed = self.store.installed()
        self.assertEqual(len(installed), 1)
        self.assertFalse(installed[0].enabled)
        self.assertEqual(installed[0].error, '')
        self.assertTrue((self.store.code_dir('demo') / 'plugin.json').is_file())
        self.store.set_enabled('demo', True)
        (self.store.data_dir('demo') / 'keep.txt').write_text('data', encoding='utf-8')
        z2 = _make_zip(self.tmp, 'demo', self.module, version='0.2.0')
        self.store.install_zip(z2)
        installed = self.store.installed()[0]
        self.assertTrue(installed.enabled)
        self.assertEqual(installed.manifest.version, '0.2.0')
        self.assertEqual((self.store.data_dir('demo') / 'keep.txt').read_text(encoding='utf-8'), 'data')
        self.assertTrue((self.store.code_dir('demo') / 'src' / self.module / '__init__.py').is_file())

    def test_zip_traversal_is_rejected(self):
        path = Path(self.tmp) / 'evil.zip'
        with zipfile.ZipFile(path, 'w') as z:
            z.writestr('plugin.json', json.dumps(_manifest('demo', 'demo_plugin')))
            z.writestr('../evil.txt', 'x')
        with self.assertRaises(StoreError):
            self.store.install_zip(path)

    # ------------------------------------------------------------ 加载
    def test_load_enabled_plugin_services_and_extractor_registration(self):
        z = _make_zip(self.tmp, 'demo', self.module)
        self.store.install_zip(z)
        self.store.set_enabled('demo', True)
        host = FakeHost()
        manager = PluginManager(host=host, store=self.store)
        manager.load_enabled()
        self.assertIn('demo', manager.loaded())
        self.assertEqual(manager.context('demo').info.api_version, 1)
        pages = manager.pages('demo')
        self.assertEqual([(p.key, p.title, p.mounted) for p in pages], [('home', 'Demo 页面', True)])
        self.assertIn(('page', 'demo', 'home', 'Demo 页面', None), host.calls)
        self.assertIn(('notify', 'demo', '插件已加载', 'info'), host.calls)
        self.assertIn(('add_url', 'demo', 'https://demo.invalid/v/abc', 720, True), host.calls)
        self.assertIn(('proxy',), host.calls)
        self.assertIn(('theme',), host.calls)
        self.assertTrue((self.store.data_dir('demo') / 'state.json').is_file())
        storage = PluginStorage(self.store.data_dir('demo'))
        self.assertEqual(storage.load_json('state.json'), {'ok': True})
        self.assertEqual(storage.load_secret('secret.bin'), b'secret-token')
        specs = registry.extractor_specs()
        self.assertEqual([s.key for s in specs], ['Demo'])
        self.assertEqual(registry.platform_names(), {'Demo': '演示'})
        self.assertEqual(core.platform_name({'extractor_key': 'Demo'}), '演示')
        y = core.yt()
        ydl = y.YoutubeDL({'quiet': True}, auto_init=False)
        y.extractors.register(ydl)
        self.assertIn('Demo', ydl._ies)

    def test_failed_registration_rolls_back_pages_and_extractors(self):
        code = r'''
class BadIE:
    def ie_key(self):
        return 'Bad'

def register(context):
    context.extractors.register(BadIE, platform_name='坏')
    context.ui.add_page('home', 'Broken', lambda: None)
    raise RuntimeError('boom')
'''
        module = f'bad_plugin_{self._testMethodName}'.replace('.', '_')
        self.store.install_zip(_make_zip(self.tmp, 'broken', module, code=code))
        self.store.set_enabled('broken', True)
        host = FakeHost()
        manager = PluginManager(host=host, store=self.store)
        manager.load_enabled()
        self.assertNotIn('broken', manager.loaded())
        self.assertIn('broken', manager.errors)
        self.assertIn('boom', manager.errors['broken'])
        self.assertEqual(registry.extractor_specs(), [])
        self.assertEqual(manager.pages('broken'), [])
        self.assertNotIn(('page', 'broken', 'home', 'Broken', None), host.calls)

    def test_disabled_plugin_is_not_loaded(self):
        self.store.install_zip(_make_zip(self.tmp, 'demo', self.module))
        manager = PluginManager(host=FakeHost(), store=self.store)
        manager.load_enabled()
        self.assertEqual(manager.loaded(), {})
        self.assertEqual(registry.extractor_specs(), [])

    def test_storage_rejects_path_escape(self):
        storage = PluginStorage(self.tmp / 'data')
        with self.assertRaises(StorageError):
            storage.save_json('../outside.json', {})
        with self.assertRaises(StorageError):
            storage.load_secret('/absolute')


GUI_PLUGIN_CODE = r'''
from PySide6.QtWidgets import QLabel
from yt_dlp.extractor.common import InfoExtractor


class BridgeDemoIE(InfoExtractor):
    IE_NAME = 'bridge_demo'
    _VALID_URL = r'https?://bridge\.invalid/v/(?P<id>[^/?#]+)'

    def _real_extract(self, url):
        vid = self._match_id(url)
        return {
            'id': vid,
            'title': f'Bridge Video {vid}',
            'webpage_url': url,
            'formats': [
                {'format_id': '1080p', 'url': f'https://cdn.bridge.invalid/{vid}-1080.mp4',
                 'ext': 'mp4', 'height': 1080},
                {'format_id': '720p', 'url': f'https://cdn.bridge.invalid/{vid}-720.mp4',
                 'ext': 'mp4', 'height': 720},
                {'format_id': '480p', 'url': f'https://cdn.bridge.invalid/{vid}-480.mp4',
                 'ext': 'mp4', 'height': 480},
                {'format_id': 'm4a', 'url': f'https://cdn.bridge.invalid/{vid}.m4a',
                 'ext': 'm4a', 'vcodec': 'none', 'acodec': 'mp4a.40.2', 'abr': 128},
            ],
        }


def register(context):
    context.ui.add_page('home', 'Bridge 页面', lambda: QLabel('bridge-page-ready'), icon='play_circle')
    context.extractors.register(BridgeDemoIE, platform_name='桥接演示')
'''


class PluginGuiBridgeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from PySide6.QtWidgets import QApplication
        cls.app = QApplication.instance() or QApplication([])

    def setUp(self):
        from unittest import mock
        from app import gui
        from app.plugins import store as plugin_store_mod, web_ui

        registry.reset()
        self.gui = gui
        self.web_ui = web_ui
        self.tmp = Path(tempfile.mkdtemp(prefix='gui-case-', dir=_TMP))
        self.module = f'bridge_plugin_{self._testMethodName}'.replace('.', '_')

        store = PluginStore(self.tmp / 'plugins')
        store.install_zip(_make_zip(self.tmp, 'bridge', self.module, code=GUI_PLUGIN_CODE))
        store.set_enabled('bridge', True)

        def _fake_tray(win):
            win.tray = None

        self._patches = [
            mock.patch.object(plugin_store_mod, 'DATA', str(self.tmp)),
            mock.patch.object(gui.MainWindow, '_check_app_update', lambda self, *a, **kw: None),
            mock.patch.object(gui.MainWindow, '_check_bili', lambda self, *a, **kw: None),
            mock.patch.object(gui.MainWindow, '_bili_recheck_soon', lambda self, *a, **kw: None),
            mock.patch.object(gui.MainWindow, '_setup_tray', _fake_tray),
            mock.patch.object(gui.MainWindow, '_restore_tasks', lambda self, *a, **kw: None),
            mock.patch.object(gui.MainWindow, '_resume_retry', lambda self, *a, **kw: None),
            mock.patch.object(gui.MainWindow, '_secure_cookies', lambda self, *a, **kw: None),
        ]
        for p in self._patches:
            p.start()
        self.win = gui.MainWindow()
        self.win._really_quit = True
        self.win.thumbs.request = lambda *a, **kw: None
        self.ctx = self.win.plugins.context('bridge')

    def tearDown(self):
        for timer in (self.win._bili_timer, self.win._tick_timer, self.win._tasks_save_timer,
                      self.win._render_timer):
            timer.stop()
        self.win.close()
        self.win.deleteLater()
        self.app.processEvents()
        for p in reversed(self._patches):
            p.stop()
        registry.reset()

    def _make_parsed_video(self, url):
        y = core.yt()
        ydl = y.YoutubeDL({'quiet': True, 'no_warnings': True}, auto_init=False)
        y.extractors.register(ydl)
        info = ydl.extract_info(url, download=False)
        options = core.build_options(info)
        return core.ParsedVideo(
            url=url, info=info, title=info['title'], uploader='',
            duration=None, platform=core.platform_name(info),
            options=options,
        )

    def _run_add_url(self, url, *, prefer_height=None, auto_download=False):
        submitted = []
        self.win.parser.submit = lambda u, on_ok, on_err, on_exp, **kw: submitted.append((u, on_ok))
        self.ctx.tasks.add_url(url, prefer_height=prefer_height, auto_download=auto_download)
        self.app.processEvents()
        for u, on_ok in submitted:
            on_ok(u, self._make_parsed_video(u))
        self.app.processEvents()
        return submitted

    def test_plugin_page_and_add_url_prefer_height(self):
        self.assertIn('bridge', self.win.plugins.loaded())
        self.assertIn('plugin:bridge:home', self.win._plugin_navs)
        self.ctx.ui.open_page('home')
        self.app.processEvents()
        self.assertEqual(self.win.page, 'plugin:bridge:home')
        self.assertEqual(self.win.pages['plugin:bridge:home'].text(), 'bridge-page-ready')

        url = 'https://bridge.invalid/v/100'
        downloaded = []
        self.win._download_row = lambda tok, quiet=False: downloaded.append((tok, quiet)) or True

        submitted = self._run_add_url(url, prefer_height=720, auto_download=False)
        self.assertEqual(len(submitted), 1)
        self.assertEqual(self.win.page, 'parse')
        self.assertEqual(downloaded, [])
        row = next(r for r in self.win.rows.values() if r.url == url)
        self.assertEqual(row.state, 'ok')
        self.assertEqual(row.video.platform, '桥接演示')
        self.assertEqual(row.combo.currentData().res, 720)
        self.assertEqual(row.picked, '720p')

        # 同一 URL 已在解析结果中：跳过重复添加
        submitted_again = self._run_add_url(url, prefer_height=1080, auto_download=False)
        self.assertEqual(submitted_again, [])
        self.assertEqual(len(self.win.rows), 1)

    def test_plugin_add_urls_batch_submission(self):
        urls = ['https://bridge.invalid/v/301', 'https://bridge.invalid/v/302', 'https://bridge.invalid/v/301']
        submitted = []
        self.win.parser.submit = lambda u, on_ok, on_err, on_exp, **kw: submitted.append((u, on_ok))
        added = self.ctx.tasks.add_urls(urls, prefer_height=720, auto_download=False)
        self.app.processEvents()
        self.assertEqual(added, 2)
        self.assertEqual([u for u, _ in submitted], ['https://bridge.invalid/v/301', 'https://bridge.invalid/v/302'])
        for u, on_ok in submitted:
            on_ok(u, self._make_parsed_video(u))
        self.app.processEvents()
        for u in ('https://bridge.invalid/v/301', 'https://bridge.invalid/v/302'):
            row = next(r for r in self.win.rows.values() if r.url == u)
            self.assertEqual(row.combo.currentData().res, 720)
        # 全部重复时返回 0
        self.assertEqual(self.ctx.tasks.add_urls(['https://bridge.invalid/v/301']), 0)

    def test_plugin_download_subfolder_and_safety(self):
        self.win.settings.download_dir = str(self.tmp / 'dl')
        self.assertEqual(self.ctx.tasks.download_dir, str(self.tmp / 'dl'))

        # 显式 subfolder 与路径越界过滤
        self.assertEqual(self.gui.MainWindow._safe_subfolder('demo/fav'), os.path.join('demo', 'fav'))
        self.assertEqual(self.gui.MainWindow._safe_subfolder('../escape'), '')
        self.assertEqual(self.gui.MainWindow._safe_subfolder('/abs/path'), '')
        self.assertEqual(self.gui.MainWindow._safe_subfolder('C:/win'), '')
        # 隐藏目录（点开头）要保留，供插件的「私密保存」使用
        self.assertEqual(self.gui.MainWindow._safe_subfolder('.private'), '.private')
        self.assertEqual(self.gui.MainWindow._safe_subfolder('.private/精选v2'), os.path.join('.private', '精选v2'))
        self.assertEqual(self.gui.MainWindow._safe_subfolder('...'), '')

        url = 'https://bridge.invalid/v/401'
        submitted = []
        self.win.parser.submit = lambda u, on_ok, on_err, on_exp, **kw: submitted.append((u, on_ok))
        self.ctx.tasks.add_url(url, prefer_height=720, auto_download=False, subfolder='demo/sub')
        self.app.processEvents()
        submitted[0][1](url, self._make_parsed_video(url))
        self.app.processEvents()
        row = next(r for r in self.win.rows.values() if r.url == url)
        dest = self.win._row_download_dir(row)
        self.assertEqual(dest, os.path.join(str(self.tmp / 'dl'), 'demo', 'sub'))
        self.assertTrue(Path(dest).is_dir())

        # 提取器返回的 vd_subfolder 自动生效（例如用户直接粘贴链接）
        url2 = 'https://bridge.invalid/v/402'
        v2 = self._make_parsed_video(url2)
        v2.info['vd_subfolder'] = 'demo-auto'
        self.win.parser.submit = lambda u, on_ok, on_err, on_exp, **kw: on_ok(u, v2)
        self.ctx.tasks.add_url(url2, auto_download=False)
        self.app.processEvents()
        row2 = next(r for r in self.win.rows.values() if r.url == url2)
        self.assertEqual(self.win._row_download_dir(row2), os.path.join(str(self.tmp / 'dl'), 'demo-auto'))

    def test_prefer_height_overrides_audio_preset_and_falls_back_to_highest(self):
        self.win.settings.preset = 'audio'
        url1 = 'https://bridge.invalid/v/200'
        self._run_add_url(url1, prefer_height=720, auto_download=False)
        row1 = next(r for r in self.win.rows.values() if r.url == url1)
        self.assertEqual(row1.combo.currentData().kind, 'video')
        self.assertEqual(row1.combo.currentData().res, 720)

        # 找不到 1440p 时回退到最高视频档 1080p，且 auto_download=True 会触发下载
        downloaded = []
        self.win._download_row = lambda tok, quiet=False: downloaded.append(
            (tok, quiet, self.win.rows[tok].combo.currentData().res)
        ) or True
        url2 = 'https://bridge.invalid/v/201'
        self._run_add_url(url2, prefer_height=1440, auto_download=True)
        row2 = next(r for r in self.win.rows.values() if r.url == url2)
        self.assertEqual(row2.combo.currentData().res, 1080)
        self.assertEqual(len(downloaded), 1)
        self.assertEqual(downloaded[0][1:], (True, 1080))

    def test_plugin_capture_site_returns_capture_and_none_on_cancel(self):
        from unittest import mock

        self.win.settings.proxy = 'http://127.0.0.1:7897/'
        seen = []

        def fake_capture(parent, browser_root, url, **kwargs):
            seen.append((parent, Path(browser_root), url, kwargs))
            if 'cancel' in url:
                return None
            return SiteCapture(
                cookies=[{'name': 'cf_clearance', 'value': 'tok', 'domain': '.bridge.invalid'}],
                user_agent='Mozilla/5.0 Chrome/146.0.0.0 Safari/537.36',
                browser='Chrome',
                profile=kwargs['profile'],
            )

        with mock.patch.object(self.web_ui, 'capture_site', side_effect=fake_capture):
            cap = self.ctx.web.capture_site(
                'https://bridge.invalid/', profile='main', title='验证', message='请验证', browser='Chrome'
            )
            cancelled = self.ctx.web.capture_site('https://bridge.invalid/cancel', profile='main')

        self.assertIsInstance(cap, SiteCapture)
        self.assertEqual(cap.browser, 'Chrome')
        self.assertEqual(cap.cookies[0]['name'], 'cf_clearance')
        self.assertIsNone(cancelled)
        self.assertEqual(seen[0][1], self.win.plugin_store.browser_dir('bridge'))
        self.assertEqual(seen[0][3]['proxy'], 'http://127.0.0.1:7897/')
        self.assertEqual(seen[0][3]['browser_name'], 'Chrome')
        self.assertEqual(self.web_ui._chrome_proxy('http://127.0.0.1:7897/'), 'http://127.0.0.1:7897')
        self.assertEqual(self.web_ui._chrome_proxy('socks://127.0.0.1:7897/'), 'socks5://127.0.0.1:7897')


class MobilePluginBridgeTest(unittest.TestCase):
    """验证跨移动端（Android / 鸿蒙）通用的 JSON 插件桥接层（零 Qt 依赖）。"""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix='vd-mobile-plugin-test-'))
        registry.reset()
        from app.plugins import mobile_bridge
        self.mb = mobile_bridge
        self.mb.reset_for_tests()

    def tearDown(self):
        import shutil
        self.mb.reset_for_tests()
        registry.reset()
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_mobile_install_load_media_source_and_web_fetch(self):
        import base64
        import types

        plugin_code = """
class VerificationRequiredError(RuntimeError):
    pass

class DemoProvider:
    def __init__(self, ctx):
        self.ctx = ctx
        self.verified = False

    def status(self):
        return {'verified': self.verified, 'platform': self.ctx.platform, 'can_fetch': self.ctx.web.supports_fetch}

    def verify(self):
        cap = self.ctx.web.capture_site('https://m.invalid/', title='验证', message='请完成验证')
        if cap is None:
            return {'verified': False, 'cancelled': True}
        self.verified = True
        return {'verified': True, 'cookies': len(cap.cookies), 'ua': cap.user_agent}

    def home(self, force=False):
        if not self.verified:
            raise VerificationRequiredError('需要先完成验证')
        resp = self.ctx.web.fetch('https://m.invalid/home', headers={'Referer': 'https://m.invalid/'})
        return {'status': resp.status, 'html': resp.text, 'force': force}

    def image(self, url):
        resp = self.ctx.web.fetch(url, binary=True)
        return resp.content

    def download(self, items, prefer_height=None, subfolder=None, auto_download=True):
        urls = [it['url'] for it in items]
        n = self.ctx.tasks.add_urls(urls, prefer_height=prefer_height, auto_download=auto_download, subfolder=subfolder)
        return {'submitted': n}

def register(ctx):
    ctx.ui.register_media_source('main', '移动演示', DemoProvider(ctx), icon='globe', adult=True)
"""
        z = _make_zip(self.tmp, 'mob-demo', 'mob_demo', code=plugin_code, version='1.0.0')

        captured_downloads = []

        native = types.SimpleNamespace(
            capture_site=lambda pid, url, title, msg, profile: json.dumps({
                'cancelled': False,
                'cookies': [{'name': 'cf_clearance', 'value': 'ok', 'domain': '.m.invalid'}],
                'user_agent': 'AndroidWebView/136',
                'browser': 'AndroidWebView',
            }),
            web_fetch=lambda pid, url, method, headers_json, timeout_ms, binary: json.dumps(
                {'status': 200, 'url': url, 'body_b64': base64.b64encode(b'\x89PNG').decode('ascii')}
                if binary else
                {'status': 200, 'url': url, 'text': '<html>ok</html>', 'user_agent': 'AndroidWebView/136'}
            ),
            add_urls=lambda pid, urls_json, prefer_height, auto_download, subfolder: (
                captured_downloads.append((pid, json.loads(urls_json), prefer_height, auto_download, subfolder))
                or len(json.loads(urls_json))
            ),
            download_dir=lambda: '下载/链接解析下载器',
            notify=lambda pid, text, kind: None,
            open_external=lambda pid, url: None,
        )

        data_dir = self.tmp / 'data'
        self.mb.init(data_dir, native, platform='android')
        res = json.loads(self.mb.install_zip_json(str(z)))
        self.assertTrue(res['ok'])
        self.assertFalse(res['plugin']['enabled'])

        en = json.loads(self.mb.set_enabled_json('mob-demo', True))
        self.assertTrue(en['ok'])
        self.assertTrue(en['restart_required'])

        # 模拟重启后重新 init
        self.mb.reset_for_tests()
        self.mb.init(data_dir, native, platform='android')

        listing = json.loads(self.mb.list_plugins_json())
        self.assertEqual(len(listing['plugins']), 1)
        self.assertTrue(listing['plugins'][0]['loaded'])
        self.assertTrue(listing['plugins'][0]['has_media_source'])

        sources = json.loads(self.mb.media_sources_json())
        self.assertEqual(len(sources['sources']), 1)
        self.assertEqual(sources['sources'][0]['plugin_id'], 'mob-demo')
        self.assertTrue(sources['sources'][0]['adult'])

        # 未验证时 home 返回 verification_required 错误码
        r_unverified = json.loads(self.mb.media_call_json('mob-demo', 'main', 'home', '{}'))
        self.assertFalse(r_unverified['ok'])
        self.assertEqual(r_unverified['code'], 'verification_required')

        # 触发验证并再次请求 home + 图片 + 批量下载（带子目录）
        r_ver = json.loads(self.mb.media_call_json('mob-demo', 'main', 'verify', '{}'))
        self.assertTrue(r_ver['ok'])
        self.assertTrue(r_ver['data']['verified'])

        r_home = json.loads(self.mb.media_call_json('mob-demo', 'main', 'home', json.dumps({'force': True})))
        self.assertTrue(r_home['ok'])
        self.assertEqual(r_home['data']['html'], '<html>ok</html>')

        img = self.mb.media_image_bytes('mob-demo', 'main', 'https://m.invalid/c.png')
        self.assertEqual(img, b'\x89PNG')

        r_dl = json.loads(self.mb.media_call_json('mob-demo', 'main', 'download', json.dumps({
            'items': [{'url': 'https://m.invalid/v/1'}, {'url': 'https://m.invalid/v/2'}],
            'prefer_height': 720,
            'subfolder': 'demo/sub',
        })))
        self.assertTrue(r_dl['ok'])
        self.assertEqual(r_dl['data']['submitted'], 2)
        self.assertEqual(captured_downloads[0], ('mob-demo', ['https://m.invalid/v/1', 'https://m.invalid/v/2'], 720, True, 'demo/sub'))

        # 子目录安全清洗
        self.assertEqual(self.mb.safe_subfolder('a/b'), 'a/b')
        self.assertEqual(self.mb.safe_subfolder('../bad'), '')
        self.assertEqual(self.mb.safe_subfolder('/abs'), '')
        self.assertEqual(self.mb.safe_subfolder('.private'), '.private')
        self.assertEqual(self.mb.safe_subfolder('.private/精选'), '.private/精选')


if __name__ == '__main__':
    unittest.main()
