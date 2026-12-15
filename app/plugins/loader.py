"""导入插件代码并调用 register(context)。"""
from __future__ import annotations

import importlib
import sys
from dataclasses import dataclass
from pathlib import Path
from types import ModuleType

from .manifest import Manifest


class PluginLoadError(RuntimeError):
    pass


@dataclass
class LoadedModule:
    module: ModuleType
    entry: object
    paths: tuple[str, ...] = ()


def _add_paths(code_dir: Path) -> list[str]:
    """把插件的 src/（没有 src 时用包根目录）和 vendor/ 加到导入路径。"""
    src = code_dir / 'src'
    vendor = code_dir / 'vendor'
    paths = []
    if src.is_dir():
        paths.append(src)
    else:
        paths.append(code_dir)
    if vendor.is_dir():
        paths.append(vendor)
    added = []
    for p in paths:
        s = str(p)
        if s not in sys.path:
            sys.path.append(s)
            added.append(s)
    return added


def load_plugin(manifest: Manifest, code_dir: Path, context) -> LoadedModule:
    """导入插件入口并调用 register。成功时保留导入路径（插件运行期间要继续用）。"""
    module_name, sep, func_name = manifest.entry.partition(':')
    if not sep:
        raise PluginLoadError('entry 格式不正确')
    added = _add_paths(code_dir)
    try:
        importlib.invalidate_caches()
        module = importlib.import_module(module_name)
        entry = getattr(module, func_name, None)
        if not callable(entry):
            raise PluginLoadError(f'入口 {manifest.entry} 不存在或不是函数')
        entry(context)
        return LoadedModule(module, entry, tuple(added))
    except PluginLoadError:
        _cleanup_paths(added)
        raise
    except Exception as e:  # noqa: BLE001 - 插件错误不能影响宿主
        _cleanup_paths(added)
        raise PluginLoadError(f'导入或初始化插件 {manifest.name} 失败：{e}') from e


def _cleanup_paths(paths: list[str]) -> None:
    for p in paths:
        try:
            sys.path.remove(p)
        except ValueError:
            pass
