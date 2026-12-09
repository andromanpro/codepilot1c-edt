"""Independent Windows source-file metadata reader for checkpoint validation."""

import ctypes
from ctypes import wintypes
from functools import lru_cache
from pathlib import Path


class FileTime(ctypes.Structure):
    _fields_ = [("low", wintypes.DWORD), ("high", wintypes.DWORD)]


class FileInformation(ctypes.Structure):
    _fields_ = [
        ("attributes", wintypes.DWORD),
        ("created", FileTime),
        ("accessed", FileTime),
        ("written", FileTime),
        ("volume", wintypes.DWORD),
        ("size_high", wintypes.DWORD),
        ("size_low", wintypes.DWORD),
        ("links", wintypes.DWORD),
        ("index_high", wintypes.DWORD),
        ("index_low", wintypes.DWORD),
    ]


class BasicInformation(ctypes.Structure):
    _fields_ = [
        ("created", ctypes.c_longlong),
        ("accessed", ctypes.c_longlong),
        ("written", ctypes.c_longlong),
        ("changed", ctypes.c_longlong),
        ("attributes", wintypes.DWORD),
    ]


@lru_cache(maxsize=1)
def kernel():
    library = ctypes.WinDLL("kernel32", use_last_error=True)
    library.CreateFileW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD,
        wintypes.LPVOID, wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
    library.CreateFileW.restype = wintypes.HANDLE
    library.GetFileInformationByHandle.argtypes = [wintypes.HANDLE, ctypes.POINTER(FileInformation)]
    library.GetFileInformationByHandle.restype = wintypes.BOOL
    library.GetFileInformationByHandleEx.argtypes = [wintypes.HANDLE, ctypes.c_int,
        wintypes.LPVOID, wintypes.DWORD]
    library.GetFileInformationByHandleEx.restype = wintypes.BOOL
    library.CloseHandle.argtypes = [wintypes.HANDLE]
    library.CloseHandle.restype = wintypes.BOOL
    return library


def file_state(path, *, deny_writes=True):
    library = kernel()
    share = 1 | 4 if deny_writes else 1 | 2 | 4
    handle = library.CreateFileW(str(Path(path).absolute()), 0x80000000, share, None, 3, 0x00200000, None)
    if handle == wintypes.HANDLE(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        basic = BasicInformation()
        information = FileInformation()
        if not library.GetFileInformationByHandleEx(handle, 0, ctypes.byref(basic), ctypes.sizeof(basic)):
            raise ctypes.WinError(ctypes.get_last_error())
        if not library.GetFileInformationByHandle(handle, ctypes.byref(information)):
            raise ctypes.WinError(ctypes.get_last_error())
        if information.attributes & (0x400 | 0x10):
            raise ValueError("A regular source file without reparse indirection is required")
        return {
            "volume": information.volume,
            "file_id": (information.index_high << 32) | information.index_low,
            "size": (information.size_high << 32) | information.size_low,
            "modified": basic.written,
            "changed": basic.changed,
            "links": information.links,
        }
    finally:
        library.CloseHandle(handle)
