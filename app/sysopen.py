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


def reveal(path, inside=False):
    """打开所在目录。inside=True 时直接进入目录，路径失效时退回可达的上层目录。"""
    if not path:
        return False
    try:
        if os.path.isfile(path) or (not inside and os.path.exists(path)):
            if os.name == 'nt':
                subprocess.Popen(['explorer', '/select,', os.path.normpath(path)])
                return True
            if sys.platform == 'darwin':
                _spawn(['open', '-R', str(path)])
                return True
            path = os.path.dirname(os.path.abspath(path))
        while not os.path.isdir(path):
            parent = os.path.dirname(path)
            if parent == path:
                return False
            path = parent
        open_path(path)
        return True
    except OSError:
        return False
