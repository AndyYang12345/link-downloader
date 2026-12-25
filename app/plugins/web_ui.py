"""插件用的网站验证窗口。

插件想要用户在真实浏览器里完成 Cloudflare 验证 / 登录时调用这里：用插件自己的浏览器配置打开一个
没有调试端口的普通窗口，用户验证完成后读出 Cookie 和浏览器标识，交给插件自己的解析器使用。
"""
import os
import re
import signal
import subprocess
import threading
import time
from pathlib import Path
from urllib.parse import urlparse

from PySide6.QtCore import QObject, QTimer, Qt, Signal
from PySide6.QtWidgets import QLabel

from .. import browser, ui
from .api import PluginError, SiteCapture

_PROFILE_NAME = re.compile(r'[A-Za-z0-9_.-]{1,40}')
_capture_lock = threading.Lock()
_NO_WINDOW = getattr(subprocess, 'CREATE_NO_WINDOW', 0)


class _Signals(QObject):
    captured = Signal(object, str)       # (SiteCapture, 错误信息)


def _chrome_proxy(proxy):
    """Chrome 的 --proxy-server 不接受路径或结尾斜杠，且 socks:// 需写成 socks5://。"""
    value = (proxy or '').strip()
    if not value:
        return ''
    if '://' not in value:
        return value.rstrip('/')
    u = urlparse(value)
    if not u.hostname:
        return value.rstrip('/')
    scheme = 'socks5' if u.scheme.lower() == 'socks' else u.scheme
    port = f':{u.port}' if u.port else ''
    return f'{scheme}://{u.hostname}{port}'


def _launch_window(profile_dir, url, browser_name='', user_agent='', proxy=''):
    exe, actual = browser.find_browser(browser_name)
    if not exe:
        raise PluginError('没有找到可用的浏览器（Edge、Chrome、Chromium、Brave 或 Vivaldi）')
    profile_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
    args = [exe, f'--user-data-dir={profile_dir}', '--no-first-run', '--no-default-browser-check',
            '--disable-background-mode']
    if user_agent:
        args.append(f'--user-agent={user_agent}')
    chrome_proxy = _chrome_proxy(proxy)
    if chrome_proxy:
        args.append(f'--proxy-server={chrome_proxy}')
    args.append(url)
    if os.name == 'nt':
        proc = subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL,
                                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    else:
        proc = subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL, start_new_session=True)
    return proc, actual


def _window_open(proc):
    """这个普通浏览器窗口还开着吗。POSIX 上浏览器启动在独立进程组里，整个组没了才算关了。"""
    if os.name == 'nt':
        return proc.poll() is None
    proc.poll()
    try:
        os.killpg(proc.pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


def _close_window(proc, timeout=8):
    """正常关闭浏览器（让 Cookie 写回磁盘），关不掉再强制结束。"""
    if os.name == 'nt':
        for force in (False, True):
            if proc.poll() is not None:
                break
            args = ['taskkill', '/T', '/PID', str(proc.pid)]
            if force:
                args.insert(1, '/F')
            subprocess.run(args, capture_output=True, creationflags=_NO_WINDOW)
            deadline = time.monotonic() + (4 if not force else 2)
            while proc.poll() is None and time.monotonic() < deadline:
                time.sleep(0.2)
        return
    if not _window_open(proc):
        return
    try:
        os.killpg(proc.pid, signal.SIGTERM)
    except OSError:
        pass
    deadline = time.monotonic() + timeout
    while _window_open(proc) and time.monotonic() < deadline:
        time.sleep(0.2)
    if _window_open(proc):
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except OSError:
            pass
        if proc.poll() is None:
            proc.kill()
    try:
        proc.wait(timeout=2)
    except (subprocess.TimeoutExpired, OSError):
        pass


def _read_profile(profile_dir, browser_name, profile_name, user_agent=''):
    last = None
    b = None
    for _attempt in range(4):
        try:
            b = browser.Browser(headless=True, name=browser_name, profile=str(profile_dir))
            break
        except Exception as e:  # noqa: BLE001 - 配置目录刚关闭可能还要释放锁
            last = e
            time.sleep(0.6)
    if b is None:
        raise PluginError(f'读取浏览器 Cookie 失败：{last}')
    try:
        cookies = b.cookies()
        ua = user_agent or b.user_agent().replace('HeadlessChrome', 'Chrome')
    finally:
        b.close(wait=3)
    if not ua:
        raise PluginError('没读到浏览器标识（User-Agent）')
    return SiteCapture(cookies=cookies, user_agent=ua, browser=browser_name, profile=profile_name)


class CaptureDialog(ui.Dialog):
    """等待用户验证并关闭浏览器；窗口关了（或点「完成」）后读取那一个配置目录里的 Cookie。"""

    scrim_closes = False

    def __init__(self, host, proc, profile_dir, profile_name, browser_name, user_agent, title, message, url):
        super().__init__(host, title or '完成网站验证', width=540)
        self.proc, self.profile_dir = proc, profile_dir
        self.profile_name, self.browser_name = profile_name, browser_name
        self.user_agent, self.capture, self.captured_at = user_agent, None, time.time()
        self._saving = self._ended = self._completed = False
        text = (message or '').strip() or '请在这个窗口里完成网站验证。'
        self.set_text(f'{text}\n\n已经用 {browser_name} 打开了 {url}。验证通过后关掉那个 {browser_name} 窗口；'
                      f'软件会读取这个窗口的 Cookie 和浏览器标识，只交给本插件使用。')
        self.status = QLabel('等待完成验证…（关闭浏览器窗口后会自动读取）')
        self.status.setObjectName('dialogSub')
        self.status.setWordWrap(True)
        self.body.addSpacing(6)
        self.body.addWidget(self.status)
        note = QLabel('这个窗口使用本插件的独立浏览器配置，和你平时用的浏览器互不影响。')
        note.setObjectName('dialogSub')
        note.setWordWrap(True)
        self.body.addWidget(note)
        self.cancel_btn = self.add_button('取消')
        self.cancel_btn.clicked.disconnect()
        self.cancel_btn.clicked.connect(self._cancel)
        self.sig = _Signals()
        self.sig.captured.connect(self._on_captured)
        self._timer = QTimer(self)
        self._timer.setInterval(2000)
        self._timer.timeout.connect(self._poll)
        self.closed.connect(self._on_closed)
        QTimer.singleShot(4000, self, self._timer.start)       # 浏览器刚启动可能还在交接进程，等一会儿再看它在不在

    def _poll(self):
        if not self._saving and not self._ended and not _window_open(self.proc):
            self._save()

    def _save(self):
        if self._saving or self._ended:
            return
        self._saving = True
        self._timer.stop()
        self.cancel_btn.setEnabled(False)
        self.status.setText('正在关闭浏览器、读取 Cookie…')
        threading.Thread(target=self._save_work, daemon=True).start()

    def _save_work(self):
        try:
            if _window_open(self.proc):
                _close_window(self.proc)
            capture = _read_profile(self.profile_dir, self.browser_name, self.profile_name, self.user_agent)
            self.sig.captured.emit(capture, '')
        except Exception as e:  # noqa: BLE001
            self.sig.captured.emit(None, str(e) or type(e).__name__)

    def _on_captured(self, capture, error):
        if self._ended:
            return
        if error:
            self._saving = False
            self.cancel_btn.setEnabled(True)
            self.cancel_btn.setText('关闭')
            self.status.setText(f'读取 Cookie 失败：{error}')
            return
        self.capture = capture
        self._completed = True
        self.finish('ok')

    def _cancel(self):
        self.finish(None)

    def _on_closed(self):
        self._ended = True
        self._timer.stop()
        if not self._completed and not self._saving and _window_open(self.proc):
            threading.Thread(target=_close_window, args=(self.proc,), daemon=True).start()

    def keyPressEvent(self, e):
        if self._saving and e.key() == Qt.Key_Escape:
            return
        super().keyPressEvent(e)


def capture_site(parent, browser_root, url, *, profile='main', title='', message='',
                 browser_name='', user_agent='', proxy=''):
    """打开普通浏览器窗口让用户完成验证；返回 SiteCapture，取消时返回 None。

    必须在界面线程调用（会显示模态对话框）。同一个浏览器配置目录同一时间只允许一个验证窗口。
    """
    if not isinstance(url, str) or not url.lower().startswith(('http://', 'https://')):
        raise PluginError('网站验证只支持 http / https 地址')
    profile = profile or 'main'
    if not isinstance(profile, str) or not _PROFILE_NAME.fullmatch(profile):
        raise PluginError('浏览器配置名只能用字母、数字、-、_、.，最长 40 个字符')
    if not _capture_lock.acquire(blocking=False):
        raise PluginError('已经有一个网站验证窗口在等待完成')
    try:
        profile_dir = Path(browser_root) / profile
        try:
            profile_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
        except OSError as e:
            raise PluginError(f'创建插件浏览器配置目录失败：{e}') from e
        proc, actual = _launch_window(profile_dir, url, browser_name, user_agent, proxy)
        try:
            dlg = CaptureDialog(parent, proc, profile_dir, profile, actual, user_agent, title, message, url)
        except Exception:
            _close_window(proc)
            raise
        result = dlg.exec()
        return dlg.capture if result == 'ok' else None
    finally:
        _capture_lock.release()
