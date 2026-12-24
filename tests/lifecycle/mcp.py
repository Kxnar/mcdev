"""A small MCP host: starts `mcdev mcp` and talks to it over stdio."""
import base64, json, os, queue, signal, subprocess, threading

HERE = os.path.dirname(os.path.abspath(__file__))
MCDEV = os.path.abspath(os.environ.get("MCDEV", os.path.join(HERE, "../../dist/bin/mcdev")))


class Refused(Exception):
    def __init__(self, error):
        super().__init__(json.dumps(error)[:3000])
        self.code, self.detail = error["code"], error.get("detail")


class Server:
    def __init__(self, project, **env):
        self.process = subprocess.Popen([MCDEV, "mcp"], cwd=project, env={**os.environ, **env}, stdin=subprocess.PIPE, stdout=subprocess.PIPE, start_new_session=True)
        self.lock, self.waiting, self.next = threading.Lock(), {}, 0
        threading.Thread(target=self._read, daemon=True).start()
        hello = self.request("initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "test", "version": "1"}})
        assert "mc_run" in hello["instructions"]
        self._send({"jsonrpc": "2.0", "method": "notifications/initialized"})

    def _read(self):
        for line in self.process.stdout:
            message = json.loads(line)
            self.waiting.pop(message["id"]).put(message)

    def _send(self, message):
        self.process.stdin.write(json.dumps(message).encode() + b"\n")
        self.process.stdin.flush()

    def request(self, method, params, timeout=300):
        with self.lock:
            self.next += 1
            number, answer = self.next, queue.Queue()
            self.waiting[number] = answer
            self._send({"jsonrpc": "2.0", "id": number, "method": method, "params": params})
        message = answer.get(timeout=timeout)
        assert "error" not in message, message
        return message["result"]

    def content(self, tool, **args):
        result = self.request("tools/call", {"name": tool, "arguments": args})
        if result.get("isError"):
            raise Refused(json.loads(result["content"][0]["text"])["error"])
        return result["content"]

    def call(self, tool, **args):
        return json.loads(self.content(tool, **args)[-1]["text"])

    def picture(self, **args):
        image = self.content("mc_screenshot", **args)[0]
        assert image["type"] == "image" and image["mimeType"] == "image/png", image["type"]
        return base64.b64decode(image["data"])

    def refused(self, code, tool, **args):
        try:
            result = self.call(tool, **args)
        except Refused as e:
            assert e.code == code, f"expected {code}, got {e}"
            return e
        raise AssertionError(f"{tool} {args} was accepted, expected {code}: {result}")

    def disconnect(self):
        self.process.stdin.close()
        self.process.wait(10)

    def kill(self):
        """What a host does to a server that does not leave: its whole process group goes at once."""
        os.killpg(self.process.pid, signal.SIGKILL)
        self.process.wait(10)
