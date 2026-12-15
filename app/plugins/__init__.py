"""桌面版插件宿主（Host API v1）。

插件包是单独发布的 Python 目录/zip，不随宿主发行。这个包只放宿主侧的通用能力：
清单解析、安装与启用状态、加载器、安全存储和插件 API 上下文。
"""
from .manifest import API_VERSION

__all__ = ['API_VERSION']
