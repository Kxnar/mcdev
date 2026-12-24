#!/usr/bin/env python3
"""Runs a command on Windows away from the signed-in user's desktop: tests/off_desktop.py COMMAND [ARGUMENT...]

Services get such a desktop too. It is hidden, and nothing on it is ever put on a screen. No administrator is needed.
Start Gradle with --no-daemon, since a daemon that already runs would start the game on its own desktop.
"""
import ctypes, os, shutil, subprocess, sys
from ctypes import wintypes as w

user = ctypes.WinDLL("user32", use_last_error=True)
kernel = ctypes.WinDLL("kernel32", use_last_error=True)
STATION_ALL, DESKTOP_ALL, NAME, NO_WINDOW, FOREVER = 0x37F, 0x1FF, 2, 0x08000000, 0xFFFFFFFF


class Startup(ctypes.Structure):
    _fields_ = [("size", w.DWORD), ("reserved", w.LPWSTR), ("desktop", w.LPWSTR), ("title", w.LPWSTR)] \
        + [(name, w.DWORD) for name in ("x", "y", "width", "height", "columns", "rows", "fill", "flags")] \
        + [("show", w.WORD), ("extra", w.WORD), ("more", ctypes.c_void_p), ("input", w.HANDLE), ("output", w.HANDLE), ("error", w.HANDLE)]


class Process(ctypes.Structure):
    _fields_ = [("handle", w.HANDLE), ("thread", w.HANDLE), ("pid", w.DWORD), ("tid", w.DWORD)]


def function(library, name, result, *arguments):
    call = getattr(library, name)
    call.restype, call.argtypes = result, arguments

    def checked(*values):
        done = call(*values)
        if not done:
            raise ctypes.WinError(ctypes.get_last_error())
        return done
    return checked


create_station = function(user, "CreateWindowStationW", w.HANDLE, w.LPCWSTR, w.DWORD, w.DWORD, ctypes.c_void_p)
use_station = function(user, "SetProcessWindowStation", w.BOOL, w.HANDLE)
create_desktop = function(user, "CreateDesktopW", w.HANDLE, w.LPCWSTR, w.LPCWSTR, ctypes.c_void_p, w.DWORD, w.DWORD, ctypes.c_void_p)
describe = function(user, "GetUserObjectInformationW", w.BOOL, w.HANDLE, ctypes.c_int, ctypes.c_void_p, w.DWORD, ctypes.c_void_p)
create_process = function(kernel, "CreateProcessW", w.BOOL, w.LPCWSTR, w.LPWSTR, ctypes.c_void_p, ctypes.c_void_p, w.BOOL, w.DWORD, ctypes.c_void_p, w.LPCWSTR, ctypes.c_void_p, ctypes.c_void_p)
set_inherited = function(kernel, "SetHandleInformation", w.BOOL, w.HANDLE, w.DWORD, w.DWORD)
exit_code = function(kernel, "GetExitCodeProcess", w.BOOL, w.HANDLE, ctypes.c_void_p)
kernel.GetStdHandle.restype, kernel.WaitForSingleObject.argtypes = w.HANDLE, (w.HANDLE, w.DWORD)


def run(command):
    # Without a name it gets the one Windows gives to the services of this user.
    station = create_station(None, 0, STATION_ALL, None)
    use_station(station)
    create_desktop("Default", None, None, 0, DESKTOP_ALL, None)
    name = ctypes.create_unicode_buffer(256)
    describe(station, NAME, name, ctypes.sizeof(name), None)
    startup = Startup(size=ctypes.sizeof(Startup), desktop=name.value + "\\Default", flags=0x100)
    for field, number in (("input", -10), ("output", -11), ("error", -12)):
        handle = kernel.GetStdHandle(number)
        set_inherited(handle, 1, 1)
        setattr(startup, field, handle)
    process = Process()
    program = os.path.abspath(shutil.which(command[0]) or command[0])
    line = ctypes.create_unicode_buffer(subprocess.list2cmdline([program, *command[1:]]))
    create_process(None, line, None, None, True, NO_WINDOW, None, None, ctypes.byref(startup), ctypes.byref(process))
    # Ctrl+C does not reach the command, which has no console in common with this one.
    print(f"off_desktop: process {process.pid} on {startup.desktop}", file=sys.stderr, flush=True)
    kernel.WaitForSingleObject(process.handle, FOREVER)
    code = w.DWORD()
    exit_code(process.handle, ctypes.byref(code))
    return code.value


if __name__ == "__main__":
    if os.name != "nt" or len(sys.argv) < 2:
        sys.exit(__doc__.strip())
    sys.exit(run(sys.argv[1:]))
