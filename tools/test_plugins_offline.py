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
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app import core  # noqa: E402
from app.plugins import registry  # noqa: E402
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


if __name__ == '__main__':
    unittest.main()
