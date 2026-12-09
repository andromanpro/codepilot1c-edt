"""Recover the launched client's active secondary window outside the 1C object tree."""
import ctypes
from ctypes import wintypes
import time
import win32gui
import win32process


class _GUIThreadInfo(ctypes.Structure):
    _fields_ = [('cbSize', wintypes.DWORD), ('flags', wintypes.DWORD),
                ('hwndActive', wintypes.HWND), ('hwndFocus', wintypes.HWND),
                ('hwndCapture', wintypes.HWND), ('hwndMenuOwner', wintypes.HWND),
                ('hwndMoveSize', wintypes.HWND), ('hwndCaret', wintypes.HWND),
                ('rcCaret', wintypes.RECT)]


def active_secondary_window(pid):
    if not pid:
        return None
    get_info = ctypes.windll.user32.GetGUIThreadInfo
    get_info.argtypes = [wintypes.DWORD, ctypes.POINTER(_GUIThreadInfo)]
    get_info.restype = wintypes.BOOL
    found = []
    def inspect(hwnd, _):
        thread, owner = win32process.GetWindowThreadProcessId(hwnd)
        if owner != pid or not win32gui.IsWindowVisible(hwnd):
            return
        cls = win32gui.GetClassName(hwnd)
        # На 8.5 суффикс класса меняется при каждом запуске. Вторичное окно имеет
        # владельца в том же процессе и рамку с заголовком; главное окно владельца не имеет.
        owner_hwnd = win32gui.GetWindow(hwnd, 4)  # GW_OWNER
        style = win32gui.GetWindowLong(hwnd, -16) & 0xffffffff
        is_modern_secondary = (cls.startswith('V8Window0.') and owner_hwnd and
                               win32process.GetWindowThreadProcessId(owner_hwnd)[1] == pid and
                               style & 0x00c00000 == 0x00c00000 and not style & 0x40000000)
        if cls != 'V8TopLevelFrameSDIsec' and not is_modern_secondary:
            return
        info = _GUIThreadInfo(cbSize=ctypes.sizeof(_GUIThreadInfo))
        if get_info(thread, ctypes.byref(info)) and info.hwndActive == hwnd:
            found.append({'hwnd': hwnd, 'pid': pid, 'title': win32gui.GetWindowText(hwnd)})
    try:
        win32gui.EnumWindows(inspect, None)
    except win32gui.error:
        return None
    return found[0] if len(found) == 1 else None


def close_secondary_window(window):
    current = active_secondary_window(window['pid'])
    if current is None or current['hwnd'] != window['hwnd']:
        return False
    try:
        win32gui.PostMessage(current['hwnd'], 0x0010, 0, 0)
        for _ in range(40):
            if not win32gui.IsWindow(current['hwnd']):
                return True
            time.sleep(.05)
    except win32gui.error:
        return False
    return False


def resize_owned_window(pid, width, height):
    """Resize the client's active frame on the helper's inactive owned desktop."""
    if any(type(value) is not int for value in (width, height)) or not (
            640 <= width <= 7680 and 480 <= height <= 4320):
        raise ValueError('Window size must be 640..7680 by 480..4320 physical pixels.')
    user32 = ctypes.WinDLL('user32', use_last_error=True)
    user32.SetProcessDpiAwarenessContext.argtypes = [wintypes.HANDLE]
    user32.SetProcessDpiAwarenessContext(wintypes.HANDLE(-4))
    target = active_secondary_window(pid)
    if target is None:
        candidates = []
        def inspect(hwnd, _):
            if (win32process.GetWindowThreadProcessId(hwnd)[1] == pid
                    and win32gui.IsWindowVisible(hwnd) and not win32gui.GetWindow(hwnd, 4)
                    and win32gui.GetClassName(hwnd).startswith(('V8TopLevelFrame', 'V8Window0.'))):
                candidates.append(hwnd)
        win32gui.EnumWindows(inspect, None)
        if len(candidates) != 1:
            raise ValueError('The isolated client frame is missing or ambiguous.')
        target = {'hwnd': candidates[0], 'pid': pid}
    hwnd = target['hwnd']
    if win32process.GetWindowThreadProcessId(hwnd)[1] != pid:
        raise ValueError('The isolated client frame changed.')
    left, top, _, _ = win32gui.GetWindowRect(hwnd)
    win32gui.ShowWindow(hwnd, 4)  # SW_SHOWNOACTIVATE, including a maximized frame.
    win32gui.SetWindowPos(hwnd, 0, left, top, width, height, 0x0010 | 0x0004 | 0x0200)
    deadline = time.monotonic() + 2
    while True:
        if not win32gui.IsWindow(hwnd) or win32process.GetWindowThreadProcessId(hwnd)[1] != pid:
            raise ValueError('The isolated client frame changed during resize.')
        rect = win32gui.GetWindowRect(hwnd)
        actual = (rect[2] - rect[0], rect[3] - rect[1])
        if actual == (width, height) or time.monotonic() >= deadline:
            break
        time.sleep(.05)
    user32.GetDpiForWindow.argtypes = [wintypes.HWND]
    user32.GetDpiForWindow.restype = wintypes.UINT
    return {'ok': True, 'width': actual[0], 'height': actual[1],
            'requested_width': width, 'requested_height': height,
            'exact_match': actual == (width, height), 'dpi': user32.GetDpiForWindow(hwnd)}
