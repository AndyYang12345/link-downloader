"""插件清单（plugin.json）解析与版本兼容检查。"""
from __future__ import annotations

import json
import re
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import Any

API_VERSION = 1

PLUGIN_ID_RE = re.compile(r'^[a-z0-9][a-z0-9-]{0,63}$')
ENTRY_RE = re.compile(r'^[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*:[A-Za-z_]\w*$')


class ManifestError(ValueError):
    """plugin.json 不合法或无法读取。"""


@dataclass(frozen=True)
class Manifest:
    id: str
    name: str
    version: str
    api_version: int
    entry: str
    description: str = ''
    author: str = ''
    license: str = ''
    homepage: str = ''
    min_host_version: str = ''
    adult: bool = False


def _text(raw: Mapping[str, Any], key: str, default: str = '') -> str:
    value = raw.get(key, default)
    if not isinstance(value, str):
        raise ManifestError(f'字段 {key} 必须是字符串')
    return value.strip()


def parse_manifest(raw: Mapping[str, Any]) -> Manifest:
    if not isinstance(raw, Mapping):
        raise ManifestError('plugin.json 顶层必须是对象')
    plugin_id = _text(raw, 'id')
    if not PLUGIN_ID_RE.match(plugin_id):
        raise ManifestError('id 只能用小写字母、数字和连字符，且必须以字母或数字开头')
    name = _text(raw, 'name')
    version = _text(raw, 'version')
    if not name:
        raise ManifestError('缺少 name')
    if not version:
        raise ManifestError('缺少 version')
    api_version = raw.get('api_version')
    if isinstance(api_version, bool) or not isinstance(api_version, int) or api_version < 1:
        raise ManifestError('api_version 必须是正整数')
    entry = _text(raw, 'entry')
    if not ENTRY_RE.match(entry):
        raise ManifestError('entry 必须写成 模块路径:函数名')
    min_host = _text(raw, 'min_host_version')
    if min_host and not version_tuple(min_host):
        raise ManifestError('min_host_version 格式不正确')
    adult = raw.get('adult', False)
    if not isinstance(adult, bool):
        raise ManifestError('adult 必须是 true 或 false')
    return Manifest(
        id=plugin_id, name=name, version=version, api_version=api_version, entry=entry,
        description=_text(raw, 'description'), author=_text(raw, 'author'),
        license=_text(raw, 'license'), homepage=_text(raw, 'homepage'),
        min_host_version=min_host, adult=adult,
    )


def load_manifest(plugin_dir: str | Path) -> Manifest:
    path = Path(plugin_dir) / 'plugin.json'
    try:
        with open(path, encoding='utf-8') as f:
            raw = json.load(f)
    except OSError as e:
        raise ManifestError(f'读不到 plugin.json：{e}') from None
    except ValueError as e:
        raise ManifestError(f'plugin.json 不是合法 JSON：{e}') from None
    return parse_manifest(raw)


def version_tuple(value: str) -> tuple[int, ...]:
    """从 2.8.1 / 2.8.1-linux.1 这类版本里取出数字部分；认不出返回空元组。"""
    m = re.match(r'\s*(\d+(?:\.\d+)*)', value or '')
    return tuple(int(x) for x in m.group(1).split('.')) if m else ()


def compatible(manifest: Manifest, host_version: str) -> tuple[bool, str]:
    """检查插件 API 和最低宿主版本。返回 (是否可用, 不兼容时的原因)。"""
    if manifest.api_version != API_VERSION:
        return False, f'需要插件 API {manifest.api_version}，当前宿主是 {API_VERSION}'
    if manifest.min_host_version:
        have = version_tuple(host_version)
        need = version_tuple(manifest.min_host_version)
        width = max(len(have), len(need))
        if not have or tuple(have) + (0,) * (width - len(have)) < tuple(need) + (0,) * (width - len(need)):
            return False, f'需要宿主版本 {manifest.min_host_version} 或更新（当前 {host_version}）'
    return True, ''
