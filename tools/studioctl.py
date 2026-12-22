"""StudioLab helpers. No shell, no device discovery and no mailbox."""
import os
from pathlib import Path
import shutil
import zlib


def find_adb(explicit):
    if explicit:
        return explicit
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.getenv(var):
            path = Path(os.environ[var]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
            if path.is_file():
                return str(path)
    return shutil.which("adb") or "adb"


def save_png(path, data):
    # Check the PNG structure so an adb diagnostic or a truncated stream cannot pass.
    if not data.startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValueError(f"Not a PNG: {path.name}")
    offset, image = 8, False
    while offset + 12 <= len(data):
        end = offset + 8 + int.from_bytes(data[offset:offset + 4], "big")
        kind = data[offset + 4:offset + 8]
        if offset == 8 and kind != b"IHDR":
            break
        if end + 4 > len(data) or zlib.crc32(data[offset + 4:end]) != int.from_bytes(data[end:end + 4], "big"):
            break
        image |= kind == b"IDAT"
        if kind == b"IEND" and image and end + 4 == len(data):
            path.write_bytes(data)
            return
        offset = end + 4
    raise ValueError(f"Invalid or truncated PNG: {path.name}")
