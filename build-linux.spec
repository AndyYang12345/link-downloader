# PyInstaller 打包配置（Linux 插件版）：
#   .venv/bin/python -m PyInstaller build-linux.spec --noconfirm --clean
from PyInstaller.utils.hooks import collect_data_files, collect_submodules

hiddenimports = collect_submodules('yt_dlp_ejs') + ['curl_cffi', 'zxingcpp']
# app/fonts：界面英文字体 VDSans / VDSerif（Hanken Grotesk、Source Serif 4 子集，OFL 授权）；界面图标用 QtSvg 渲染
datas = [('app/icon.ico', 'app'), ('app/xunlei_web.js', 'app'), ('app/fonts', 'app/fonts')] + collect_data_files('yt_dlp_ejs')
datas += collect_data_files('curl_cffi')
datas += [('notices/common.txt', 'notices'), ('notices/windows.txt', 'notices')]

# 记下自带的 yt-dlp 版本：在线更新过的内核只有比它新时才用（app/core_update.py）
import json  # noqa: E402
import os  # noqa: E402
from importlib import metadata as _md  # noqa: E402
import yt_dlp.version as _ytv  # noqa: E402

os.makedirs('build', exist_ok=True)
with open('build/ytdlp_version.txt', 'w', encoding='utf-8') as _f:
    _f.write(_ytv.__version__)
datas.append(('build/ytdlp_version.txt', '.'))

# 记下自带的依赖库版本：在线更新内核前核对新内核的要求，对不上就不装（app/core_update.py 的 dep_conflicts）
_deps = {}
for _name in ('curl-cffi', 'websockets', 'requests', 'urllib3', 'certifi', 'brotli', 'mutagen', 'pycryptodomex'):
    try:
        _deps[_name] = _md.version(_name)
    except _md.PackageNotFoundError:
        pass
with open('build/bundled_deps.json', 'w', encoding='utf-8') as _f:
    json.dump(_deps, _f)
datas.append(('build/bundled_deps.json', '.'))

# 网盘解析下载引擎（Go 编写，源码在 pan/；先编译成 pan/bin/pan-engine）
if not os.path.isfile('pan/bin/pan-engine'):
    raise SystemExit('缺少 pan/bin/pan-engine：先在 pan/ 里执行 go build -trimpath -ldflags "-s -w" -o bin/pan-engine ./cmd/pan-engine')
binaries = [('pan/bin/pan-engine', '.')]

excludes = ['tkinter', 'unittest', 'pydoc', 'PySide6.QtNetwork', 'PySide6.QtQml', 'PySide6.QtQuick',
            'PySide6.QtSql', 'PySide6.QtTest', 'PySide6.QtXml', 'PySide6.QtPdf', 'PySide6.QtPrintSupport']

a = Analysis(['main.py'], pathex=['.'], hiddenimports=hiddenimports, datas=datas, binaries=binaries, excludes=excludes)
pyz = PYZ(a.pure)
exe = EXE(pyz, a.scripts, [], exclude_binaries=True, name='LinkDownloader',
          console=False, upx=False)
coll = COLLECT(exe, a.binaries, a.datas, name='LinkDownloader', upx=False)
