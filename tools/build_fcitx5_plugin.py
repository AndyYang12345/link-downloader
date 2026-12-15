#!/usr/bin/env python3
"""编译与当前 PySide6 的 Qt 版本匹配的 fcitx5 Qt6 输入法插件。

PySide6 的 wheel 自带 Qt 运行时，但不包含 fcitx/fcitx5 的输入法插件。
Linux 上要把这个插件编到和 wheel 相同的 Qt 小版本，不能直接拿系统自带的
Qt 插件（它通常链接发行版较旧的 Qt，无法加载到 wheel 的 Qt 私有 ABI 中）。

用法：
    .venv/bin/pip install -r requirements-ime-build.txt
    .venv/bin/python tools/build_fcitx5_plugin.py --install

构建需要 cmake、ninja、pkg-config、extra-cmake-modules、gettext、patchelf 和
X11/Wayland/xkbcommon/GL 的 -dev 包（CI 的构建 job 会安装）。aqtinstall 会下载
和 PySide6 相同版本的官方 Qt6 SDK，仅编译插件本身，不编译整个 fcitx5。
"""
from __future__ import annotations

import argparse
import importlib.util
import os
import platform
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FCITX5_QT_REPO = 'https://github.com/fcitx/fcitx5-qt.git'
PLUGIN_FILENAME = 'libfcitx5platforminputcontextplugin.so'
# 固定版本保证同一个宿主构建可以复现；升级 PySide6 后可在这里更新。
DEFAULT_FCITX5_QT_TAG = '5.1.17'
AQT_TARGETS = {
    'x86_64': ('linux', 'linux_gcc_64'),
    'amd64': ('linux', 'linux_gcc_64'),
    'aarch64': ('linux_arm64', 'linux_gcc_arm64'),
    'arm64': ('linux_arm64', 'linux_gcc_arm64'),
}


def _env() -> dict[str, str]:
    env = os.environ.copy()
    script_bin = str(Path(sys.executable).parent)
    env['PATH'] = script_bin + os.pathsep + env.get('PATH', '')
    return env


def _read_pyside6_version() -> str:
    try:
        import PySide6
    except ImportError:
        raise SystemExit('找不到 PySide6：请先安装 requirements-linux.txt')
    return PySide6.__version__


def _check_aqt() -> None:
    if importlib.util.find_spec('aqt') is None:
        raise SystemExit('缺少 aqtinstall：请先运行 .venv/bin/pip install -r requirements-ime-build.txt')


def _copy_licenses(source: Path, output: Path, tag: str, qt_version: str, arch: str) -> None:
    licenses = output / 'licenses'
    licenses.mkdir(parents=True, exist_ok=True)
    for filename in ('LGPL-2.1-or-later.txt', 'BSD-3-Clause.txt'):
        src = source / 'LICENSES' / filename
        if src.is_file():
            shutil.copy2(src, licenses / filename)
    info = output / 'BUILD-INFO.txt'
    info.write_text(
        f'fcitx5-qt tag: {tag}\n'
        f'source: {FCITX5_QT_REPO}\n'
        f'qt version: {qt_version}\n'
        f'arch: {arch}\n'
        f'plugin: {PLUGIN_FILENAME}\n',
        encoding='utf-8',
    )


def build(qt_version: str, tag: str, arch: str, output_dir: Path) -> Path:
    _check_aqt()
    target = AQT_TARGETS.get(arch.lower())
    if target is None:
        raise SystemExit(f'不支持的架构：{arch}')
    host, aqt_target = target
    output_dir = output_dir.resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    env = _env()

    with tempfile.TemporaryDirectory(prefix='link-downloader-fcitx5-qt-') as temporary:
        work = Path(temporary)
        qt_root = work / 'qt'
        source = work / 'fcitx5-qt'
        build_dir = work / 'build'

        print(f'下载 Qt {qt_version} SDK（仅 qtbase / qtwayland / icu）...', flush=True)
        subprocess.run(
            [
                sys.executable, '-m', 'aqt', 'install-qt',
                host, 'desktop', qt_version, aqt_target,
                '--archives', 'qtbase', 'qtwayland', 'icu',
                '-O', str(qt_root),
            ],
            check=True, env=env,
        )
        version_dir = qt_root / qt_version
        candidates = [p for p in version_dir.iterdir() if (p / 'lib' / 'cmake' / 'Qt6').is_dir()]
        if not candidates:
            raise SystemExit(f'找不到 Qt6 CMake 目录：{version_dir}')
        qt_prefix = sorted(candidates)[0]

        print(f'下载 fcitx5-qt {tag} 源码...', flush=True)
        subprocess.run(
            ['git', 'clone', '--depth', '1', '--branch', tag, FCITX5_QT_REPO, str(source)],
            check=True, env=env,
        )

        prefixes = [str(qt_prefix)]
        existing_prefix = env.get('CMAKE_PREFIX_PATH')
        if existing_prefix:
            prefixes.extend(existing_prefix.split(os.pathsep))
        print('配置 fcitx5-qt 插件...', flush=True)
        subprocess.run(
            [
                'cmake', '-S', str(source), '-B', str(build_dir), '-G', 'Ninja',
                '-DCMAKE_BUILD_TYPE=Release',
                f"-DCMAKE_PREFIX_PATH={';'.join(prefixes)}",
                '-DBUILD_ONLY_PLUGIN=ON',
                '-DENABLE_QT4=OFF',
                '-DENABLE_QT5=OFF',
                '-DENABLE_QT6=ON',
                '-DENABLE_X11=ON',
                '-DWITH_FCITX_PLUGIN_NAME=ON',
                '-DENABLE_QT6_WAYLAND_WORKAROUND=ON',
            ],
            check=True, env=env,
        )
        print('编译插件...', flush=True)
        subprocess.run(
            [
                'cmake', '--build', str(build_dir),
                '--target', 'fcitx5platforminputcontextplugin-qt6',
                f'-j{os.cpu_count() or 2}',
            ],
            check=True, env=env,
        )

        built = build_dir / 'qt6' / 'platforminputcontext' / PLUGIN_FILENAME
        if not built.is_file():
            raise SystemExit(f'没有生成插件：{built}')
        plugin = output_dir / PLUGIN_FILENAME
        shutil.copy2(built, plugin)
        patchelf = shutil.which('patchelf', path=env.get('PATH'))
        if not patchelf:
            raise SystemExit('需要 patchelf（Ubuntu / Debian：sudo apt install patchelf）')
        subprocess.run(
            [patchelf, '--set-rpath', '$ORIGIN/../../lib', str(plugin)],
            check=True, env=env,
        )
        _copy_licenses(source, output_dir, tag, qt_version, arch)
        print(f'已生成：{plugin}')
        return plugin


def install_to_pyside6(plugin: Path) -> Path:
    import PySide6

    destination = Path(PySide6.__file__).parent / 'Qt' / 'plugins' / 'platforminputcontexts'
    destination.mkdir(parents=True, exist_ok=True)
    target = destination / plugin.name
    shutil.copy2(plugin, target)
    return target


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description='编译与 PySide6 匹配的 fcitx5 Qt6 输入法插件')
    parser.add_argument('--qt-version', default=None, help='Qt 版本，默认取当前 PySide6 版本')
    parser.add_argument('--tag', default=DEFAULT_FCITX5_QT_TAG, help='fcitx5-qt 标签')
    parser.add_argument('--arch', default=platform.machine(), help='目标架构（x86_64 / aarch64）')
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'build' / 'fcitx5-plugin',
                        help='输出目录')
    parser.add_argument('--install', action='store_true', help='同时安装到当前 Python 的 PySide6')
    parser.add_argument('--print-tag', action='store_true', help='打印默认 fcitx5-qt 标签后退出')
    args = parser.parse_args(argv)

    if args.print_tag:
        print(DEFAULT_FCITX5_QT_TAG)
        return 0
    qt_version = args.qt_version or _read_pyside6_version()
    plugin = build(qt_version, args.tag, args.arch, args.output_dir)
    if args.install:
        installed = install_to_pyside6(plugin)
        print(f'已安装输入法插件：{installed}')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
