"""Disposable Windows runner only. No game keys or automatic gameplay."""
import hashlib
import os
from pathlib import Path
import secrets
import socket
import subprocess as sp
import tempfile
import time

if os.environ.get("GITHUB_ACTIONS") != "true" or os.name != "nt":
    raise SystemExit("Requires a disposable Windows Actions runner")
work = Path(tempfile.mkdtemp(dir=os.environ["RUNNER_TEMP"]))
image = work / "test.vhdx"
drive = Path("R:/")
if drive.exists():
    raise SystemExit("R: occupied")
data = drive / "cilexec-data"
marker = drive / "identity.txt"
identity = secrets.token_hex(16)
password = secrets.token_hex(12).encode()
jar = Path("target/cilexec-app.jar").resolve()
package = hashlib.sha256(Path("src/main/resources/bundled-packages/freedoom.db").read_bytes()).hexdigest()

def disk(commands, mounted):
    script = work / "disk.txt"
    script.write_text(commands + "\nexit\n", encoding="ascii")
    sp.run(["diskpart", "/s", str(script)], check=True, timeout=90)
    for _ in range(80):
        if drive.exists() == mounted:
            return
        time.sleep(.25)
    raise RuntimeError("Unexpected mount state")

def start(label):
    global proc, conn, pending
    begin = time.monotonic()
    log = work / (label + ".log")
    with log.open("wb") as out:
        proc = sp.Popen(["java", "--enable-native-access=ALL-UNNAMED",
                         "-Dcilexec.data=" + str(data), "-jar", str(jar)],
                        stdin=sp.DEVNULL, stdout=out, stderr=sp.STDOUT)
    while b"CilExec terminal ready" not in log.read_bytes():
        if proc.poll() is not None or time.monotonic() - begin > 100:
            print(log.read_text(errors="replace")[-4500:])
            raise RuntimeError(label + " startup failed")
        time.sleep(.2)
    print(label, "ready seconds", round(time.monotonic()-begin, 2))
    conn = socket.create_connection(("127.0.0.1", 8022), timeout=35)
    pending = b""
    conn.sendall(b"\0M INTERACTIVE\n")

def until(token):
    global pending
    deadline = time.monotonic()+40
    while token not in pending:
        if time.monotonic() > deadline or len(pending)>8000000:
            raise RuntimeError("Missing " + repr(token))
        block = conn.recv(65536)
        if not block:
            raise EOFError("Terminal disconnected")
        pending += block
    part, pending = pending.split(token, 1)
    return part

def line(prompt, text):
    until(prompt)
    conn.sendall(text+b"\n")

def login():
    line(b"access> ", b"login")
    line(b"username> ", b"local")
    line(b"password> ", password)
    until(b"authenticated as local")
    print("Login confirmed")

def frame():
    until(b"\x1bP+CILPX;")
    packet = until(b"\x1b\\")
    if b"E1M1" not in packet:
        raise RuntimeError("Missing E1M1 HUD")
    print("E1M1 frame",len(packet),hashlib.sha256(packet).hexdigest(),packet[-190:])
    return packet

def stop():
    if proc.poll() is None:
        sp.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"], check=False)
        proc.wait(timeout=20)
    conn.close()

select = f'select vdisk file="{image}"\n'
disk(f'create vdisk file="{image}" maximum=2048 type=expandable\n'+select+
     'attach vdisk\ncreate partition primary\nformat fs=ntfs quick label=CILTEST\nassign letter=R', True)
marker.write_text(identity)
start("first")
line(b"characters)> ", password)
line(b"Confirm password> ", password)
login()
line(b"$ ", f'import "{package}" as "doom"'.encode())
line(b"$ ", b"doom.play()")
first = frame()
frame()
assert (data/"postgres/PG_VERSION").exists()
assert proc.poll() is None and marker.read_text()==identity
print("Detaching while game is open")
disk(select+"detach vdisk", False)
print("Drive absent", not drive.exists())
time.sleep(6)
print("JVM after detach",proc.poll())
stop()
time.sleep(3)
disk(select+"attach vdisk", True)
assert marker.read_text()==identity and (data/"postgres/PG_VERSION").exists()
print("Original volume and database confirmed")
start("second")
login()
restored = frame()
again = frame()
print("Same HUD",first[-190:]==restored[-190:])
assert first[-190:]==restored[-190:] and again[-190:]==restored[-190:]
print("PASS: passive recovery only. No movement, input or smoothness verdict.")
stop()
