"""用系统默认程序打开文件 / 文件夹，以及在文件管理器里定位文件。

os.startfile 是 Windows 才有的；Windows 下照旧用它（带参数时行为完全一样），
macOS 用 open，Linux 用 xdg-open（没有就退回 gio open）。
"""
import os
import shutil
import subprocess
import sys


def _spawn(cmd):
    subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def open_path(path, *args):
    """os.startfile 的跨平台版：用默认程序打开文件、文件夹或网址。"""
    if not path:
        return
    if os.name == 'nt':
        os.startfile(path, *args)
    elif sys.platform == 'darwin':
        _spawn(['open', str(path)])
    else:
        if shutil.which('xdg-open'):
            _spawn(['xdg-open', str(path)])
        elif shutil.which('gio'):
            _spawn(['gio', 'open', str(path)])
        else:
            raise OSError('找不到 xdg-open / gio，打不开文件')


def reveal(path):
    """在文件管理器里显示文件（尽量选中它）；文件夹就直接打开。"""
    if not path:
        return
    if not os.path.exists(path):
        # 文件被移走了 / 改名前留在历史里的路径：退到第一个还存在的上级目录
        parent = path
        while parent and not os.path.isdir(parent) and os.path.dirname(parent) != parent:
            parent = os.path.dirname(parent)
        if parent and os.path.isdir(parent):
            open_path(parent)
        return
    if os.name == 'nt':
        subprocess.Popen(['explorer', '/select,', os.path.normpath(path)])
    elif sys.platform == 'darwin':
        _spawn(['open', '-R', str(path)])
    else:
        open_path(path if os.path.isdir(path) else os.path.dirname(path))
