#!/usr/bin/env python3
"""把 PyInstaller 的 Linux 插件版产物打包成 Debian 包。

前置条件：
  - dist/LinkDownloader 已由 tools/build_linux.py（内部 PyInstaller）生成；
  - 输入法插件已由 tools/build_fcitx5_plugin.py --install 生成并安装；
  - 系统有 dpkg-deb（Ubuntu / Debian 默认自带）。

用法：
    .venv/bin/python tools/build_deb.py
    .venv/bin/python tools/build_deb.py --label 2.8.1-plugin.3
输出：
    dist/link-downloader-plugin_<Debian 版本>_<架构>.deb
"""
from __future__ import annotations

import argparse
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'link-downloader-plugin'
DEFAULT_MAINTAINER = 'Harekasa <2459743667@qq.com>'
LABEL_RE = re.compile(r'[A-Za-z0-9][A-Za-z0-9._-]{0,80}')
APP_VERSION_RE = re.compile(r"APP_VERSION\s*=\s*'([^']+)'")
FCITX_PLUGIN_REL = Path(
    '_internal/PySide6/Qt/plugins/platforminputcontexts/libfcitx5platforminputcontextplugin.so')

# 运行库。PyInstaller 已自带大部分 Qt / Python 库；这里保留桌面环境里常见
# 的 X11 / Wayland / GL / xkb 运行库，避免把 .deb 安装到缺少它们的系统后
# 才发现无法启动。glibc 版本按当前构建产物实际需要的符号版本声明。
DEPENDS = [
    'ffmpeg',
    'libc6 (>= 2.38)',
    'libgcc-s1',
    'libstdc++6',
    'zlib1g',
    'libglib2.0-0t64 | libglib2.0-0',
    'libx11-6',
    'libx11-xcb1',
    'libxcb1',
    'libxcb-cursor0',
    'libxcb-icccm4',
    'libxcb-image0',
    'libxcb-keysyms1',
    'libxcb-randr0',
    'libxcb-render0',
    'libxcb-render-util0',
    'libxcb-shape0',
    'libxcb-shm0',
    'libxcb-sync1',
    'libxcb-xfixes0',
    'libxcb-xinerama0',
    'libxcb-xkb1',
    'libxcb-util1',
    'libxkbcommon0',
    'libxkbcommon-x11-0',
    'libdbus-1-3',
    'libfontconfig1',
    'libfreetype6',
    'libdrm2',
    'libegl1',
    'libgl1',
    'libglvnd0',
    'libglx0',
    'libopengl0',
    'libwayland-client0',
    'libwayland-cursor0',
    'libwayland-egl1',
]

README_DEBTXT = """Link Downloader Linux 插件版（Debian 安装包）

这个包把程序安装到 /usr/lib/link-downloader-plugin/，并提供：

    link-downloader-plugin         命令行启动
    链接解析下载器                应用菜单启动项
    /usr/share/icons/hicolor/...  程序图标

运行环境
--------
- 需要系统 ffmpeg；网站登录、网页嗅探和插件站点验证需要 Chromium 系浏览器。
- 不需要安装 Python；程序运行环境已打包。
- 输入法插件（fcitx / fcitx5 的 Qt6 插件以及 Qt 自带的 ibus/compose 插件）已打包。

数据目录
--------
设置、历史、登录信息、插件和浏览器验证数据默认保存在：
~/.local/share/VideoDownloader/

插件
----
本包不包含站点插件。插件通过软件内「设置 → 插件 → 安装插件…」安装。

许可证
------
主程序许可证见 /usr/share/doc/link-downloader-plugin/LICENSE。
fcitx5-qt 输入法插件的许可证见 THIRD-PARTY-LICENSES/fcitx5-qt/。
"""

COPYRIGHT = """Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: link-downloader
Source: https://github.com/AndyYang12345/link-downloader

Files: *
Copyright: 2026 MoyerZhang-Claude and contributors
License: GPL-3
 This is a personal Linux build of link-downloader. The complete license text
 is included in /usr/share/doc/link-downloader-plugin/LICENSE.

Files: usr/lib/link-downloader-plugin/_internal/PySide6/Qt/plugins/platforminputcontexts/libfcitx5platforminputcontextplugin.so
Copyright: Fcitx5 Qt contributors
License: LGPL-2.1-or-later
 The complete license text is included in
 /usr/share/doc/link-downloader-plugin/THIRD-PARTY-LICENSES/fcitx5-qt/.
"""


def app_version() -> str:
    text = (ROOT / 'app' / '__init__.py').read_text(encoding='utf-8')
    match = APP_VERSION_RE.search(text)
    if not match:
        raise SystemExit('读不到 app/__init__.py 里的 APP_VERSION')
    return match.group(1)


def debian_version(label: str) -> str:
    """把 2.8.1-plugin.3 转成 Debian 版本 2.8.1+plugin.3-1。"""
    version = label.replace('-plugin', '+plugin', 1)
    if not re.fullmatch(r'[0-9][A-Za-z0-9.+~-]*', version):
        raise SystemExit(f'无法从标签 {label!r} 生成 Debian 版本号')
    return f'{version}-1'


def package_arch() -> str:
    try:
        return subprocess.check_output(['dpkg', '--print-architecture'], text=True).strip()
    except (OSError, subprocess.CalledProcessError):
        machine = platform.machine().lower()
        return {'x86_64': 'amd64', 'aarch64': 'arm64', 'arm64': 'arm64'}.get(machine, machine)


def _du_kb(path: Path) -> int:
    out = subprocess.check_output(['du', '-sk', str(path)], text=True)
    return int(out.split()[0])


def _normalize_permissions(root: Path) -> None:
    """让打包目录中的文件权限不受当前 umask/复制方式影响。"""
    root.chmod(0o755)
    for path in sorted(root.rglob('*')):
        if path.is_symlink():
            continue
        if path.is_dir():
            path.chmod(0o755)
        elif path.stat().st_mode & 0o111:
            path.chmod(0o755)
        else:
            path.chmod(0o644)


def _control(version: str, arch: str, installed_kb: int, maintainer: str) -> str:
    return (
        f'Package: {PACKAGE}\n'
        f'Version: {version}\n'
        f'Architecture: {arch}\n'
        f'Maintainer: {maintainer}\n'
        f'Installed-Size: {installed_kb}\n'
        f'Depends: {", ".join(DEPENDS)}\n'
        'Section: video\n'
        'Priority: optional\n'
        'Homepage: https://github.com/AndyYang12345/link-downloader\n'
        'Description: Linux plugin-host build of Link Downloader\n'
        ' A personal Linux fork of Link Downloader with Linux desktop integration\n'
        ' and a plugin host. It supports the original parsing, downloads, history\n'
        ' and login features; site plugins are installed separately.\n'
        ' .\n'
        ' This package contains a PyInstaller-frozen application with the fcitx5\n'
        ' Qt6 input method plugin. It is not an official upstream release.\n'
    )


def _write_docs(doc_dir: Path, label: str, version: str) -> None:
    doc_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ROOT / 'LICENSE', doc_dir / 'LICENSE')
    shutil.copy2(ROOT / 'README.md', doc_dir / 'README.md')
    (doc_dir / 'README-Debian.txt').write_text(README_DEBTXT, encoding='utf-8')
    (doc_dir / 'copyright').write_text(COPYRIGHT, encoding='utf-8')

    fcitx_build = ROOT / 'build' / 'fcitx5-plugin'
    licenses = fcitx_build / 'licenses'
    if licenses.is_dir():
        shutil.copytree(licenses, doc_dir / 'THIRD-PARTY-LICENSES' / 'fcitx5-qt')
        info = fcitx_build / 'BUILD-INFO.txt'
        if info.is_file():
            shutil.copy2(info, doc_dir / 'THIRD-PARTY-LICENSES' / 'fcitx5-qt' / 'BUILD-INFO.txt')
    notes = ROOT / '发布说明' / f'{label}.md'
    if notes.is_file():
        shutil.copy2(notes, doc_dir / 'RELEASE-NOTES.md')


def build(label: str, maintainer: str, output_dir: Path) -> Path:
    dist_dir = ROOT / 'dist' / 'LinkDownloader'
    if not (dist_dir / 'LinkDownloader').is_file():
        raise SystemExit('找不到 dist/LinkDownloader：先运行 tools/build_linux.py')
    if not (dist_dir / FCITX_PLUGIN_REL).is_file():
        raise SystemExit(
            'dist 里没有 fcitx5 输入法插件：先运行 '
            'tools/build_fcitx5_plugin.py --install 并重新构建 dist')
    licenses = ROOT / 'build' / 'fcitx5-plugin' / 'licenses'
    if not licenses.is_dir():
        raise SystemExit('缺少 build/fcitx5-plugin/licenses：先运行 tools/build_fcitx5_plugin.py')

    version = debian_version(label)
    arch = package_arch()
    output_dir.mkdir(parents=True, exist_ok=True)
    output = output_dir / f'{PACKAGE}_{version}_{arch}.deb'
    if output.exists():
        output.unlink()

    with tempfile.TemporaryDirectory(prefix='link-downloader-deb-') as temporary:
        root = Path(temporary)
        app_dir = root / 'usr' / 'lib' / PACKAGE
        shutil.copytree(dist_dir, app_dir, symlinks=True)

        bin_dir = root / 'usr' / 'bin'
        bin_dir.mkdir(parents=True, exist_ok=True)
        os.symlink(f'../lib/{PACKAGE}/LinkDownloader', bin_dir / PACKAGE)

        applications = root / 'usr' / 'share' / 'applications'
        applications.mkdir(parents=True, exist_ok=True)
        shutil.copy2(
            ROOT / 'packaging' / 'linux' / f'{PACKAGE}.desktop',
            applications / f'{PACKAGE}.desktop',
        )
        shutil.copytree(
            ROOT / 'packaging' / 'icons' / 'hicolor',
            root / 'usr' / 'share' / 'icons' / 'hicolor',
        )
        _write_docs(root / 'usr' / 'share' / 'doc' / PACKAGE, label, version)

        _normalize_permissions(root)
        installed_kb = _du_kb(root)
        debian = root / 'DEBIAN'
        debian.mkdir()
        (debian / 'control').write_text(
            _control(version, arch, installed_kb, maintainer), encoding='utf-8')

        result = subprocess.run(
            ['dpkg-deb', '--root-owner-group', '--build', str(root), str(output)])
        if result.returncode:
            raise SystemExit(result.returncode)
    print(f'已生成：{output}')
    return output


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description='构建 Linux 插件版 Debian 安装包')
    parser.add_argument('--label', default='', help='版本标签，默认 <APP_VERSION>-plugin')
    parser.add_argument('--maintainer', default=DEFAULT_MAINTAINER, help='Debian 包维护者')
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'dist', help='输出目录')
    args = parser.parse_args(argv)
    label = args.label or f'{app_version()}-plugin'
    if not LABEL_RE.fullmatch(label):
        raise SystemExit('--label 只能包含字母、数字、点、下划线和连字符')
    build(label, args.maintainer, args.output_dir)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
