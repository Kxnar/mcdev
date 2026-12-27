"""Finds processes by a variable in their environment, on Linux and on Windows."""
import os, signal, struct, subprocess, sys

WINDOWS = sys.platform == "win32"

if WINDOWS:
    import ctypes
    from ctypes import wintypes

    kernel, ntdll, shell = ctypes.WinDLL("kernel32"), ctypes.WinDLL("ntdll"), ctypes.WinDLL("shell32")
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    kernel.ReadProcessMemory.argtypes = [wintypes.HANDLE, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_size_t, ctypes.c_void_p]
    kernel.K32EnumProcesses.argtypes = [ctypes.c_void_p, wintypes.DWORD, ctypes.c_void_p]
    kernel.GetProcessTimes.argtypes = [wintypes.HANDLE, *[ctypes.c_void_p] * 4]
    ntdll.NtQueryInformationProcess.argtypes = [wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, ctypes.c_ulong, ctypes.c_void_p]
    shell.CommandLineToArgvW.restype = ctypes.POINTER(wintypes.LPWSTR)
    shell.CommandLineToArgvW.argtypes = [wintypes.LPCWSTR, ctypes.c_void_p]
    SYNCHRONIZE, QUERY_AND_READ = 0x100000, 0x410

    def pids():
        ids, size = (wintypes.DWORD * 8192)(), wintypes.DWORD()
        assert kernel.K32EnumProcesses(ids, ctypes.sizeof(ids), ctypes.byref(size))
        return ids[:size.value // 4]

    def alive(pid):
        process = kernel.OpenProcess(SYNCHRONIZE, False, pid)
        if not process:
            return False
        try:
            return kernel.WaitForSingleObject(process, 0) != 0
        finally:
            kernel.CloseHandle(process)

    def seconds_used(pid):
        """Of processor time."""
        process, times = kernel.OpenProcess(0x1000, False, pid), (ctypes.c_uint64 * 4)()
        try:
            assert kernel.GetProcessTimes(process, *(ctypes.byref(times, 8 * n) for n in range(4))), f"cannot measure {pid}"
            return (times[2] + times[3]) / 1e7
        finally:
            kernel.CloseHandle(process)

    def about(pid):
        """Its environment and command line, from its own memory. The offsets are those of 64-bit Windows."""
        process = kernel.OpenProcess(QUERY_AND_READ, False, pid)
        if not process:
            raise OSError(f"cannot open {pid}")
        try:
            def read(address, size):
                data = ctypes.create_string_buffer(size)
                if not kernel.ReadProcessMemory(process, address, data, size, None):
                    raise OSError(f"cannot read {pid}")
                return data.raw

            def number(address, size=8):
                return int.from_bytes(read(address, size), "little")

            basic = (ctypes.c_uint64 * 6)()
            if ntdll.NtQueryInformationProcess(process, 0, basic, ctypes.sizeof(basic), None):
                raise OSError(f"cannot query {pid}")
            parameters = number(basic[1] + 0x20)
            line = read(number(parameters + 0x78), number(parameters + 0x70, 2)).decode("utf-16-le", "replace")
            environment = read(number(parameters + 0x80), number(parameters + 0x3F0)).decode("utf-16-le", "replace")
            count = ctypes.c_int()
            words = shell.CommandLineToArgvW(line, ctypes.byref(count))
            return environment.split("\0"), words[:count.value]
        finally:
            kernel.CloseHandle(process)
else:
    seconds_used = None

    def pids():
        return [int(pid) for pid in os.listdir("/proc") if pid.isdigit()]

    def alive(pid):
        try:
            return open(f"/proc/{pid}/stat").read().rsplit(")", 1)[1].split()[0] != "Z"
        except FileNotFoundError:
            return False

    def about(pid):
        return tuple(open(f"/proc/{pid}/{name}", "rb").read().decode(errors="replace").split("\0") for name in ("environ", "cmdline"))


def hold(file):
    """Locks an open file for as long as this process lives, the way Java does."""
    if WINDOWS:
        import msvcrt
        msvcrt.locking(file.fileno(), msvcrt.LK_NBLCK, 1)
    else:
        import fcntl
        fcntl.lockf(file, fcntl.LOCK_EX | fcntl.LOCK_NB)


def held(path):
    """Whether another process locks this file. Looks without taking the lock, which could keep someone else from it."""
    try:
        with open(path, "r+b", 0) as file:
            if WINDOWS:
                file.read(1)
                return False
            import fcntl
            found = fcntl.fcntl(file, fcntl.F_GETLK, struct.pack("hhqqi4x", fcntl.F_WRLCK, 0, 0, 0, 0))
            return struct.unpack("hhqqi4x", found)[0] != fcntl.F_UNLCK
    except FileNotFoundError:
        return False
    except PermissionError:
        return True


def find(name, value):
    """The environment and command line of every process with this variable, except this one, MCP servers and consoles."""
    found = {}
    for pid in pids():
        try:
            environment, command = about(pid)
        except OSError:
            continue
        if f"{name}={value}" in environment and pid != os.getpid() and "mcp" not in command and "conhost.exe" not in command[0].lower() and alive(pid):
            found[pid] = environment, command
    return found


def kill(pid):
    try:
        os.kill(pid, signal.SIGTERM if WINDOWS else signal.SIGKILL)
    except OSError:
        pass


def kill_server(process):
    """What a host does to a server that does not leave: everything that belongs to it goes at once."""
    if WINDOWS:
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(process.pid)], check=True, capture_output=True)
    else:
        os.killpg(process.pid, signal.SIGKILL)
    process.wait(10)
