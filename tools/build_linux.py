#!/usr/bin/env python3
"""构建 Linux 插件版可分发包（PyInstaller + tar.gz）。

用法（在仓库根目录、已装好 requirements-build-linux.txt 的虚拟环境里）：
    .venv/bin/python tools/build_linux.py
    .venv/bin/python tools/build_linux.py --label 2.8.1-plugin.1

依赖：
  - pan/bin/pan-engine：按 LINUX.md 在 pan/ 里用 Go 编译好；本脚本不会替你下载 Go。
  - 系统 ffmpeg 和浏览器是运行时依赖，不打进包里。
输出：
  - dist/LinkDownloader-<label>-linux-x86_64.tar.gz
  - 解压后的顶层目录里有 LinkDownloader/LinkDownloader 可执行文件、LICENSE 和说明文件。
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP_VERSION_RE = re.compile(r"APP_VERSION\s*=\s*'([^']+)'")
LABEL_RE = re.compile(r'[A-Za-z0-9][A-Za-z0-9._-]{0,80}')


def app_version() -> str:
    text = (ROOT / 'app' / '__init__.py').read_text(encoding='utf-8')
    m = APP_VERSION_RE.search(text)
    if not m:
        raise SystemExit('读不到 app/__init__.py 里的 APP_VERSION')
    return m.group(1)


def _run_pyinstaller() -> Path:
    pyinstaller = ROOT / '.venv' / 'bin' / 'python'
    if not pyinstaller.is_file():
        raise SystemExit('找不到 .venv/bin/python：先运行 ./安装依赖.sh，并安装 requirements-build-linux.txt')
    cmd = [str(pyinstaller), '-m', 'PyInstaller', 'build-linux.spec', '--noconfirm', '--clean']
    print('运行:', ' '.join(cmd), flush=True)
    result = subprocess.run(cmd, cwd=ROOT)
    if result.returncode:
        raise SystemExit(result.returncode)
    out = ROOT / 'dist' / 'LinkDownloader'
    if not (out / 'LinkDownloader').is_file():
        raise SystemExit(f'PyInstaller 没有生成预期的可执行文件：{out / "LinkDownloader"}')
    return out


def _readme(label: str) -> str:
    return f"""LinkDownloader Linux 插件版（{label}）

这是一个预构建的 Linux 可执行包，不需要安装 Python 环境。

启动
----
解压本压缩包后，运行：

    LinkDownloader/LinkDownloader

如果文件没有执行权限：

    chmod +x LinkDownloader/LinkDownloader

运行环境
--------
- 需要系统里有 ffmpeg（Ubuntu / Debian：sudo apt install ffmpeg）。
  没有 ffmpeg 时，需要合并音视频的高清格式会无法下载。
- 网站登录、网页嗅探和插件的站点验证需要 Chromium 系浏览器
  （Edge、Chrome、Chromium、Brave、Vivaldi）之一。
- YouTube 等站点的 JS 验证会使用系统里的 Node.js / Deno，或由软件自行下载 Deno 组件。
- 本包已包含网盘引擎 pan-engine；Telegram 如果未内置 API 凭据，可在登录窗口填写。

插件
----
本包不包含 Hanime 等站点插件。打开「设置 → 插件 → 安装插件…」安装插件 zip，
启用后重启软件。

数据目录
--------
设置、历史、登录信息、插件和浏览器验证配置默认保存在
~/.local/share/VideoDownloader/（设置 XDG_DATA_HOME 时跟着改变）。

项目
----
源码、问题反馈和更新：https://github.com/AndyYang12345/link-downloader
Linux 适配说明：仓库中的 LINUX.md。
本构建为个人维护的插件版，非原作者官方发行包；使用前请阅读仓库 README 和免责声明。
"""


def make_archive(label: str) -> Path:
    dist_dir = ROOT / 'dist'
    root_name = f'LinkDownloader-{label}-linux-x86_64'
    archive = dist_dir / f'{root_name}.tar.gz'
    source = dist_dir / 'LinkDownloader'
    if not source.is_dir():
        raise SystemExit(f'找不到 PyInstaller 输出目录：{source}')
    tmp_dir = Path(tempfile.mkdtemp(prefix='ld-linux-package-'))
    try:
        root = tmp_dir / root_name
        root.mkdir()
        shutil.copytree(source, root / 'LinkDownloader', symlinks=True)
        shutil.copy2(ROOT / 'LICENSE', root / 'LICENSE')
        (root / 'README-Linux.txt').write_text(_readme(label), encoding='utf-8')
        with tarfile.open(archive, 'w:gz', compresslevel=6) as tf:
            for child in sorted(root.iterdir()):
                tf.add(child, arcname=f'{root_name}/{child.name}')
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)
    return archive


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description='构建 Linux 插件版可分发 tar.gz')
    parser.add_argument('--label', default='',
                        help='产物标签，默认 <APP_VERSION>-plugin；必须由字母、数字、点、下划线、连字符组成')
    parser.add_argument('--skip-build', action='store_true', help='跳过 PyInstaller，只把 dist/LinkDownloader 重新打包')
    args = parser.parse_args(argv)
    label = args.label or f'{app_version()}-plugin'
    if not LABEL_RE.fullmatch(label):
        raise SystemExit('--label 只能包含字母、数字、点、下划线和连字符')
    os.chdir(ROOT)
    if not args.skip_build:
        if not (ROOT / 'pan' / 'bin' / 'pan-engine').is_file():
            raise SystemExit('缺少 pan/bin/pan-engine：请先在 pan/ 里编译网盘引擎（见 LINUX.md）')
        _run_pyinstaller()
    archive = make_archive(label)
    print(f'已生成：{archive}（{archive.stat().st_size / 1048576:.1f} MB）')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
