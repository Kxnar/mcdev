"""Stands in for Minecraft with the bridge: holds the run's lock and answers the few requests a launch needs."""
import fcntl, json, os, signal, socket, struct, sys, time

run, mode = sys.argv[1:]
if mode == "hung":
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
os.makedirs(run, mode=0o700, exist_ok=True)
lock = open(os.path.join(run, "lock"), "w")
fcntl.lockf(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
path = os.path.join(run, "sock")
if os.path.exists(path):
    os.unlink(path)
server = socket.socket(socket.AF_UNIX)
server.bind(path)
server.listen()
logs = os.path.join(run, "client/logs")
os.makedirs(logs, exist_ok=True)
with open(os.path.join(logs, "latest.log"), "w") as log:
    log.write("[12:00:00] [main/INFO] (Minecraft) hello\n[12:00:03] [mcdev request/INFO] (mcdev) Java reload replaced a.B, a.C\n[12:00:05] [Server thread/ERROR] (Minecraft) Encountered an unexpected exception\n")


def answer(connection, message):
    body = json.dumps(message).encode()
    connection.sendall(struct.pack(">I", len(body)) + b"J" + body)


while True:
    connection, _ = server.accept()
    with connection:
        head = connection.recv(4, socket.MSG_WAITALL)
        if len(head) < 4:
            continue
        request = json.loads(connection.recv(struct.unpack(">I", head)[0], socket.MSG_WAITALL))
        if request["tool"] == "mc_wait":
            if mode == "crash":
                sys.exit(3)
            time.sleep(0.3)
            answer(connection, {"result": {"ready": True}})
        elif request["tool"] == "mc_state":
            answer(connection, {"result": {"kind": "client", "client": {"ready": True}, "pid": os.getpid()}})
        elif request["tool"] == "mc_act":
            reports = os.path.join(run, "client/crash-reports")
            os.makedirs(reports, exist_ok=True)
            with open(os.path.join(reports, "crash.txt"), "w") as report:
                report.write("---- Minecraft Crash Report ----\n// Oops.\n\nTime: now\nDescription: Ticking entity\n\njava.lang.NullPointerException: because it is null\n\tat a.B.tick(B.java:1)\n\nA detailed walkthrough of the error")
            sys.exit(1)
        elif request["args"].get("action") == "stop" and mode != "hung":
            open(os.path.join(run, "saved"), "w").close()
            answer(connection, {"result": {"saved": True}})
            sys.exit(0)
