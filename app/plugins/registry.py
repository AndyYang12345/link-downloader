"""插件对解析器的注册（全进程范围，仅在插件启用并加载时存在）。

宿主只通过这个轻量模块取插件提供的 yt-dlp 提取器和平台显示名。它不导入 GUI/核心，
所以 `core.platform_name()` 和 `extractors.register()` 可以在运行时安全地查询。
"""
from __future__ import annotations

import threading
from dataclasses import dataclass
from typing import Any, Callable


class RegistryError(ValueError):
    pass


@dataclass(frozen=True)
class ExtractorSpec:
    owner: str
    factory: Callable[[], Any]
    key: str
    platform_name: str = ''


_lock = threading.RLock()
_specs: list[ExtractorSpec] = []
_platform_names: dict[str, str] = {}


def _extractor_key(ie: Any) -> str:
    key = ''
    try:
        key = ie.ie_key() if hasattr(ie, 'ie_key') else ''
    except Exception:  # noqa: BLE001
        key = ''
    if not key:
        key = str(getattr(ie, 'IE_NAME', '') or '')
    return key


def register_extractor(owner: str, factory: Callable[[], Any], platform_name: str = '') -> str:
    """注册一个提取器工厂，返回提取器 key。

    先调用一次工厂确认 key（并检查重名）；之后每个 YoutubeDL 会再调用工厂。
    工厂不应在构造时做联网等重活。
    """
    if not callable(factory):
        raise RegistryError('提取器 factory 必须可调用')
    try:
        key = _extractor_key(factory())
    except Exception as e:  # noqa: BLE001
        raise RegistryError(f'提取器 factory 调用失败：{e}') from e
    if not key:
        raise RegistryError('提取器没有 IE_NAME / ie_key')
    with _lock:
        if any(s.key == key for s in _specs):
            raise RegistryError(f'提取器 {key} 已被其它插件注册')
        _specs.append(ExtractorSpec(owner, factory, key, platform_name.strip()))
        if platform_name.strip():
            _platform_names[key] = platform_name.strip()
    return key


def unregister_owner(owner: str) -> None:
    with _lock:
        _specs[:] = [s for s in _specs if s.owner != owner]
        _platform_names.clear()
        _platform_names.update({s.key: s.platform_name for s in _specs if s.platform_name})


def extractor_specs() -> list[ExtractorSpec]:
    with _lock:
        return list(_specs)


def platform_names() -> dict[str, str]:
    with _lock:
        return dict(_platform_names)


def reset() -> None:
    """测试用：清空所有插件注册。"""
    with _lock:
        _specs.clear()
        _platform_names.clear()
