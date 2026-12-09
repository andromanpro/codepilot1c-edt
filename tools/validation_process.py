"""Serialize validation JVMs and save resource measurements without command contents."""

from contextlib import contextmanager
import ctypes
from ctypes import wintypes
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time


JAVA_LIMITS = ["-Xmx1536m", "-XX:ActiveProcessorCount=2"]
JAVAC_LIMITS = ["-J-Xmx1536m", "-J-XX:ActiveProcessorCount=2"]
LOCK_FILE = Path(tempfile.gettempdir()) / "edt-worker-heavy-validation.lock"


def owned_stand_root():
    """Return the workspace parent for native acceptance fixtures."""
    return Path(os.environ.get("CODEPILOT_OWNED_STAND_ROOT", tempfile.gettempdir())).resolve(strict=True)


@contextmanager
def validation_slot():
    """Keep a single heavy validation process across participating driver instances."""
    import msvcrt

    with LOCK_FILE.open("a+b") as stream:
        if stream.seek(0, os.SEEK_END) == 0:
            stream.write(b"0")
            stream.flush()
        deadline = time.monotonic() + 600
        while True:
            stream.seek(0)
            try:
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
                break
            except OSError:
                if time.monotonic() >= deadline:
                    raise TimeoutError("Another heavy validation still holds the workstation slot")
                time.sleep(0.5)
        try:
            yield
        finally:
            stream.seek(0)
            msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)


class MemoryStatus(ctypes.Structure):
    _fields_ = [("length", wintypes.DWORD), ("load", wintypes.DWORD),
                ("total_physical", ctypes.c_ulonglong), ("available_physical", ctypes.c_ulonglong),
                ("total_pagefile", ctypes.c_ulonglong), ("available_pagefile", ctypes.c_ulonglong),
                ("total_virtual", ctypes.c_ulonglong), ("available_virtual", ctypes.c_ulonglong),
                ("available_extended_virtual", ctypes.c_ulonglong)]


class ProcessMemory(ctypes.Structure):
    _fields_ = [("cb", wintypes.DWORD), ("page_faults", wintypes.DWORD),
                ("peak_working_set", ctypes.c_size_t), ("working_set", ctypes.c_size_t),
                ("peak_paged_pool", ctypes.c_size_t), ("paged_pool", ctypes.c_size_t),
                ("peak_nonpaged_pool", ctypes.c_size_t), ("nonpaged_pool", ctypes.c_size_t),
                ("commit", ctypes.c_size_t), ("peak_commit", ctypes.c_size_t),
                ("private_usage", ctypes.c_size_t)]


def sample_process(handle):
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    memory = ProcessMemory(cb=ctypes.sizeof(ProcessMemory))
    kernel.K32GetProcessMemoryInfo.argtypes = [wintypes.HANDLE, ctypes.c_void_p, wintypes.DWORD]
    kernel.K32GetProcessMemoryInfo.restype = wintypes.BOOL
    if not kernel.K32GetProcessMemoryInfo(handle, ctypes.byref(memory), memory.cb):
        raise ctypes.WinError(ctypes.get_last_error())
    return {"peak_working_set_bytes": memory.peak_working_set,
            "peak_commit_bytes": memory.peak_commit,
            "available_physical_bytes": available_physical_bytes()}


def available_physical_bytes():
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    system = MemoryStatus(length=ctypes.sizeof(MemoryStatus))
    if not kernel.GlobalMemoryStatusEx(ctypes.byref(system)):
        raise ctypes.WinError(ctypes.get_last_error())
    return system.available_physical


def wait_for_memory(required_bytes, timeout=120):
    started = time.monotonic()
    while True:
        available = available_physical_bytes()
        if available >= required_bytes:
            return {"required_available_bytes": required_bytes, "available_bytes": available,
                    "wait_ms": (time.monotonic() - started) * 1000}
        if time.monotonic() - started >= timeout:
            raise RuntimeError("Workstation memory reserve unavailable for the selected EDT heap")
        time.sleep(1)


def sample_pid(pid):
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    handle = kernel.OpenProcess(0x0400, False, pid)
    if not handle:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        return sample_process(handle)
    finally:
        kernel.CloseHandle(handle)


def run(command, receipt, *, check=False, timeout=None, **options):
    """Run one owned child below normal priority with persistent sampled peak memory."""
    receipt = Path(receipt)
    started = time.monotonic()
    result = {"status": "waiting_for_slot", "sampling_interval_seconds": 0.5,
              "scope": "direct child process, sampled memory peaks; excludes descendants",
              "peak_working_set_bytes": 0, "peak_commit_bytes": 0, "samples": 0}
    result["jvm_resource_flags"] = [value for value in command if value.startswith(
        ("-Xmx", "-J-Xmx", "-XX:ActiveProcessorCount=", "-J-XX:ActiveProcessorCount="))]
    process = None
    try:
        with validation_slot():
            result["slot_wait_ms"] = (time.monotonic() - started) * 1000
            process = subprocess.Popen(command, creationflags=(subprocess.BELOW_NORMAL_PRIORITY_CLASS
                                                             | subprocess.CREATE_NO_WINDOW), **options)
            result.update(status="running", pid=process.pid, priority="below_normal")
            child_started = time.monotonic()
            kernel = ctypes.WinDLL("kernel32", use_last_error=True)
            kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
            kernel.OpenProcess.restype = wintypes.HANDLE
            kernel.CloseHandle.argtypes = [wintypes.HANDLE]
            handle = kernel.OpenProcess(0x0400, False, process.pid)
            try:
                while True:
                    if timeout is not None and time.monotonic() - child_started >= timeout:
                        raise subprocess.TimeoutExpired(command, timeout)
                    try:
                        sample = sample_process(handle)
                        result["samples"] += 1
                        for name in ["peak_working_set_bytes", "peak_commit_bytes"]:
                            result[name] = max(result[name], sample[name])
                        result["minimum_available_physical_bytes"] = min(
                            result.get("minimum_available_physical_bytes", sample["available_physical_bytes"]),
                            sample["available_physical_bytes"])
                    except OSError as failure:
                        result["last_sampling_error"] = str(failure)
                    try:
                        process.wait(timeout=0.5)
                        break
                    except subprocess.TimeoutExpired:
                        pass
                result.update(status="completed", exit_code=process.returncode)
            except BaseException:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                raise
            finally:
                if handle:
                    kernel.CloseHandle(handle)
    except BaseException as failure:
        result.update(status="failed", error_type=type(failure).__name__)
        if process is not None:
            result["exit_code"] = process.poll()
        raise
    finally:
        result["wall_ms"] = (time.monotonic() - started) * 1000
        receipt.parent.mkdir(parents=True, exist_ok=True)
        temporary = receipt.with_suffix(receipt.suffix + ".tmp")
        temporary.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        os.replace(temporary, receipt)
    completed = subprocess.CompletedProcess(command, process.returncode)
    if check:
        completed.check_returncode()
    return completed
