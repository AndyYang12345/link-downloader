"""插件安装目录、启用状态和 zip 安装。"""
from __future__ import annotations

import json
import logging
import os
import shutil
import stat
import time
import uuid
import zipfile
from dataclasses import dataclass
from pathlib import Path, PurePosixPath

from ..config import DATA
from .manifest import PLUGIN_ID_RE, Manifest, ManifestError, load_manifest

log = logging.getLogger('app.plugins')

STATE_FILE = 'installed.json'
MAX_ENTRIES = 5000
MAX_BYTES = 200 * 1024 * 1024


class StoreError(RuntimeError):
    pass


@dataclass(frozen=True)
class InstalledPlugin:
    plugin_id: str
    manifest: Manifest | None
    enabled: bool
    code_dir: Path
    data_dir: Path
    error: str = ''


def _state_default() -> dict:
    return {'schema': 1, 'plugins': {}}


def _member_path(name: str) -> PurePosixPath:
    """zip 成员路径规范化并做安全校验。"""
    if '\x00' in name:
        raise StoreError('压缩包里有非法文件名')
    p = PurePosixPath(name.replace('\\', '/'))
    if not p.parts or p.is_absolute() or any(part == '..' for part in p.parts):
        raise StoreError('压缩包成员路径越界')
    return p


def _is_symlink(info: zipfile.ZipInfo) -> bool:
    return stat.S_ISLNK(info.external_attr >> 16)


class PluginStore:
    def __init__(self, root: str | os.PathLike | None = None):
        self.root = Path(root) if root is not None else Path(DATA) / 'plugins'

    # ------------------------------------------------------------ 路径
    @property
    def state_path(self) -> Path:
        return self.root / STATE_FILE

    def plugin_dir(self, plugin_id: str) -> Path:
        if not PLUGIN_ID_RE.match(plugin_id or ''):
            raise StoreError('插件 id 不合法')
        return self.root / plugin_id

    def code_dir(self, plugin_id: str) -> Path:
        return self.plugin_dir(plugin_id) / 'code'

    def data_dir(self, plugin_id: str) -> Path:
        return self.plugin_dir(plugin_id) / 'data'

    def browser_dir(self, plugin_id: str) -> Path:
        return self.plugin_dir(plugin_id) / 'browser'

    # ------------------------------------------------------------ 状态
    def _read_state(self) -> dict:
        try:
            with open(self.state_path, encoding='utf-8') as f:
                state = json.load(f)
        except FileNotFoundError:
            return _state_default()
        except (OSError, ValueError) as e:
            raise StoreError(f'插件安装记录读取失败：{e}') from None
        if not isinstance(state, dict) or not isinstance(state.get('plugins'), dict):
            raise StoreError('插件安装记录已损坏')
        state.setdefault('schema', 1)
        return state

    def _write_state(self, state: dict) -> None:
        self.root.mkdir(parents=True, exist_ok=True)
        tmp = self.state_path.with_name(self.state_path.name + '.tmp')
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump(state, f, ensure_ascii=False, indent=2)
        os.replace(tmp, self.state_path)

    def _entry(self, state: dict, plugin_id: str) -> dict | None:
        entry = state['plugins'].get(plugin_id)
        if isinstance(entry, dict):
            return entry
        return None

    # ------------------------------------------------------------ 查询
    def installed(self) -> list[InstalledPlugin]:
        try:
            state = self._read_state()
        except StoreError as e:
            log.warning('%s', e)
            return []
        out = []
        for plugin_id, entry in sorted(state['plugins'].items()):
            if not PLUGIN_ID_RE.match(plugin_id or ''):
                log.warning('忽略安装记录里不合法的插件 id：%r', plugin_id)
                continue
            manifest, error = None, ''
            try:
                manifest = load_manifest(self.code_dir(plugin_id))
            except (ManifestError, OSError) as e:
                error = str(e)
            out.append(InstalledPlugin(
                plugin_id=plugin_id, manifest=manifest,
                enabled=bool(entry.get('enabled')), code_dir=self.code_dir(plugin_id),
                data_dir=self.data_dir(plugin_id), error=error,
            ))
        return out

    def enabled_plugins(self) -> list[InstalledPlugin]:
        return [p for p in self.installed() if p.enabled and p.manifest is not None]

    def is_installed(self, plugin_id: str) -> bool:
        try:
            return self._entry(self._read_state(), plugin_id) is not None
        except StoreError:
            return False

    # ------------------------------------------------------------ 启用 / 安装 / 卸载
    def set_enabled(self, plugin_id: str, enabled: bool) -> None:
        state = self._read_state()
        entry = self._entry(state, plugin_id)
        if entry is None:
            raise StoreError('插件没有安装')
        entry['enabled'] = bool(enabled)
        self._write_state(state)

    def install_zip(self, path: str | os.PathLike) -> Manifest:
        """安装或更新插件包（zip 根目录必须有 plugin.json）。

        新安装的插件默认关闭；更新代码时保留原来的启用状态和插件数据。
        """
        path = Path(path)
        try:
            zf = zipfile.ZipFile(path)
        except (OSError, zipfile.BadZipFile) as e:
            raise StoreError(f'不是可用的插件包：{e}') from None
        with zf:
            infos = zf.infolist()
            if len(infos) > MAX_ENTRIES:
                raise StoreError('插件包里的文件太多')
            total = sum(i.file_size for i in infos if not i.is_dir())
            if total > MAX_BYTES:
                raise StoreError('插件包解压后太大')
            names = []
            for info in infos:
                p = _member_path(info.filename)
                if _is_symlink(info):
                    raise StoreError('插件包不能包含符号链接')
                names.append(p)
            if not any(p.as_posix() == 'plugin.json' for p in names):
                raise StoreError('插件包根目录缺少 plugin.json')

            self.root.mkdir(parents=True, exist_ok=True)
            tmp = self.root / f'.install-{uuid.uuid4().hex}'
            try:
                tmp.mkdir()
                for info, p in zip(infos, names):
                    if info.is_dir():
                        continue
                    dest = tmp / p
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    with zf.open(info) as src, open(dest, 'wb') as dst:
                        written = 0
                        while True:
                            chunk = src.read(256 * 1024)
                            if not chunk:
                                break
                            written += len(chunk)
                            if written > MAX_BYTES:
                                raise StoreError('插件包解压后太大')
                            dst.write(chunk)
                manifest = load_manifest(tmp)
                self._install_dir(tmp, manifest)
                return manifest
            except Exception:
                shutil.rmtree(tmp, ignore_errors=True)
                raise

    def _install_dir(self, new_code: Path, manifest: Manifest) -> None:
        plugin_dir = self.plugin_dir(manifest.id)
        code = self.code_dir(manifest.id)
        data = self.data_dir(manifest.id)
        plugin_dir.mkdir(parents=True, exist_ok=True)
        data.mkdir(parents=True, exist_ok=True)
        if os.name != 'nt':
            try:
                os.chmod(plugin_dir, 0o700)
                os.chmod(data, 0o700)
            except OSError:
                pass
        backup = plugin_dir / f'.old-code-{uuid.uuid4().hex}'
        moved_old = False
        if code.exists():
            os.replace(code, backup)
            moved_old = True
        try:
            os.replace(new_code, code)
        except Exception:
            if moved_old and backup.exists():
                os.replace(backup, code)
            raise
        if moved_old:
            shutil.rmtree(backup, ignore_errors=True)
        state = self._read_state()
        old = self._entry(state, manifest.id)
        state['plugins'][manifest.id] = {
            'enabled': bool(old.get('enabled')) if old else False,
            'installed_at': (old or {}).get('installed_at') or time.time(),
        }
        self._write_state(state)

    def uninstall(self, plugin_id: str, remove_data: bool = False) -> None:
        state = self._read_state()
        if self._entry(state, plugin_id) is None:
            raise StoreError('插件没有安装')
        del state['plugins'][plugin_id]
        self._write_state(state)
        if remove_data:
            shutil.rmtree(self.plugin_dir(plugin_id), ignore_errors=True)
        else:
            shutil.rmtree(self.code_dir(plugin_id), ignore_errors=True)
