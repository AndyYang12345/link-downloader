"""插件自己的数据目录（配置 JSON、加密秘密）。"""
from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

from .. import secure_store


class StorageError(ValueError):
    pass


def _safe_name(name: str) -> str:
    if not isinstance(name, str) or not name.strip():
        raise StorageError('文件名不能为空')
    p = Path(name)
    if p.is_absolute() or any(part in ('..', '') for part in p.parts):
        raise StorageError('文件名不能越出插件数据目录')
    return str(p)


class PluginStorage:
    """插件数据目录。配置 JSON 不强制加密；Cookie 等用 save_secret / load_secret。"""

    def __init__(self, data_dir: str | os.PathLike):
        self._dir = Path(data_dir)
        self._dir.mkdir(parents=True, exist_ok=True)
        if os.name != 'nt':
            try:
                os.chmod(self._dir, 0o700)
            except OSError:
                pass

    @property
    def data_dir(self) -> Path:
        return self._dir

    def _path(self, name: str) -> Path:
        return self._dir / _safe_name(name)

    def load_json(self, name: str, default: Any = None) -> Any:
        path = self._path(name)
        try:
            with open(path, encoding='utf-8') as f:
                return json.load(f)
        except (OSError, ValueError):
            return default

    def save_json(self, name: str, data: Any) -> None:
        path = self._path(name)
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_name(path.name + '.tmp')
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        os.replace(tmp, path)

    def load_secret(self, name: str) -> bytes | None:
        return secure_store.read(str(self._path(name)))

    def save_secret(self, name: str, data: bytes) -> None:
        if not isinstance(data, (bytes, bytearray)):
            raise TypeError('秘密数据必须是 bytes')
        path = self._path(name)
        path.parent.mkdir(parents=True, exist_ok=True)
        secure_store.write(str(path), bytes(data))
