import ctypes as c
import pathlib
import subprocess
import time

k = c.WinDLL("kernel32", use_last_error=True)
k.FreeConsole()
if not k.AllocConsole():
    raise c.WinError()
with open("CONIN$", "rb") as inp, open("CONOUT$", "wb") as out, open("probe.log", "wb") as err:
    import msvcrt
    handle = c.c_void_p(msvcrt.get_osfhandle(inp.fileno()))
    def mode():
        value = c.c_uint()
        if not k.GetConsoleMode(handle, c.byref(value)):
            raise c.WinError()
        return value.value
    before = mode()
    p = subprocess.Popen(["java", "--enable-native-access=ALL-UNNAMED", "-cp", "target/classes",
                          "com.follarce.app.ConsoleProbe"], stdin=inp, stdout=out, stderr=err)
    try:
        for _ in range(150):
            if pathlib.Path("ready.txt").exists() or p.poll() is not None:
                break
            time.sleep(.1)
        assert pathlib.Path("ready.txt").exists()
        assert mode() & 0x47 == 0
        import struct
        record = struct.pack("<HxxiHHHHI", 1, 1, 1, 81, 16, ord("q"), 0)
        written = c.c_uint()
        assert k.WriteConsoleInputW(handle, record, 1, c.byref(written))
        assert p.wait(10) == 0
        assert pathlib.Path("key.txt").read_text() == "ok"
        assert mode() == before
    finally:
        if p.poll() is None:
            p.kill()
        print(pathlib.Path("probe.log").read_text(errors="replace"))
