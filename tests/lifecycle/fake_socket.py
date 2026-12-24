"""A listening Unix socket. Python has none on Windows, although Windows does."""
import socket, sys

if sys.platform != "win32":
    def listen(path):
        server = socket.socket(socket.AF_UNIX)
        server.bind(path)
        server.listen()
        return server
else:
    import ctypes

    winsock = ctypes.WinDLL("ws2_32")
    for name in ("socket", "accept"):
        getattr(winsock, name).restype = ctypes.c_size_t
    for name, more in (("bind", [ctypes.c_char_p, ctypes.c_int]), ("listen", [ctypes.c_int]), ("accept", [ctypes.c_void_p, ctypes.c_void_p]),
                       ("recv", [ctypes.c_void_p, ctypes.c_int, ctypes.c_int]), ("send", [ctypes.c_char_p, ctypes.c_int, ctypes.c_int]), ("closesocket", [])):
        getattr(winsock, name).argtypes = [ctypes.c_size_t, *more]

    class Socket:
        def __init__(self, handle):
            assert handle != ctypes.c_size_t(-1).value, winsock.WSAGetLastError()
            self.handle = handle

        def accept(self):
            return Socket(winsock.accept(self.handle, None, None)), None

        def recv(self, size, _flags):
            data = b""
            while len(data) < size:
                part = ctypes.create_string_buffer(size - len(data))
                count = winsock.recv(self.handle, part, len(part), 0)
                if count <= 0:
                    break
                data += part.raw[:count]
            return data

        def sendall(self, data):
            while data:
                count = winsock.send(self.handle, data, len(data), 0)
                if count <= 0:
                    raise ConnectionError(winsock.WSAGetLastError())
                data = data[count:]

        def __enter__(self):
            return self

        def __exit__(self, *_):
            winsock.closesocket(self.handle)

    def listen(path):
        winsock.WSAStartup(0x202, ctypes.create_string_buffer(512))
        server = Socket(winsock.socket(1, 1, 0))
        address = (1).to_bytes(2, "little") + path.encode().ljust(108, b"\0")
        assert winsock.bind(server.handle, address, len(address)) == 0 and winsock.listen(server.handle, 16) == 0, winsock.WSAGetLastError()
        return server
