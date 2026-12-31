"""Check packaged ARM64 debug/release APKs for incomplete incremental output."""
from pathlib import Path
import argparse
import struct
import zipfile

REQUIRED = {
    "AndroidManifest.xml",
    "resources.arsc",
    "classes.dex",
    "lib/arm64-v8a/libllama-android.so",
    "lib/arm64-v8a/libtinyasr-jni.so",
    "assets/licenses/tinyasr-APACHE-2.0.txt",
    "assets/licenses/tinyasr-NOTICE.txt",
    "lib/arm64-v8a/libimage_processing_util_jni.so",
    "lib/arm64-v8a/libmlkit_google_ocr_pipeline.so",
    "lib/arm64-v8a/libc++_shared.so",
}


def verify_arm64(name: str, data: bytes) -> None:
    # ELF64 little-endian program headers. Only PT_LOAD is mapped at runtime.
    if data[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", data, 18)[0] != 183:
        raise SystemExit("Invalid arm64 ELF: " + name)
    offset = struct.unpack_from("<Q", data, 32)[0]
    stride, count = struct.unpack_from("<HH", data, 54)
    if stride < 56 or offset + stride * count > len(data):
        raise SystemExit("Invalid program header table: " + name)
    loads = []
    for i in range(count):
        kind, _, file_off, addr, _, _, _, align = struct.unpack_from("<IIQQQQQQ", data, offset + stride * i)
        if kind == 1:
            if align < 16384 or (addr - file_off) % 16384 != 0:
                raise SystemExit(f"{name}: LOAD {i} is not 16 KB aligned (p_align={align})")
            loads.append(align)
    if not loads:
        raise SystemExit("No load segments: " + name)
    print(f"{name}: {len(loads)} LOAD segments, minimum alignment {min(loads)}")


def verify(path: Path) -> None:
    with zipfile.ZipFile(path) as apk:
        names = set(apk.namelist())
        missing = REQUIRED - names
        if missing:
            raise SystemExit("Incomplete APK: " + ", ".join(sorted(missing)))
        for name in sorted(names):
            if name.endswith((".tzf", ".tzf.gz", "silero_vad.onnx", "silero_vad.onnx.gz")):
                raise SystemExit("TinyASR models must be downloaded on demand: " + name)
            if name.startswith("lib/arm64-v8a/") and name.endswith(".so"):
                verify_arm64(name, apk.read(name))
        bad = apk.testzip()
        if bad:
            raise SystemExit("Invalid CRC: " + bad)
        for entry in REQUIRED:
            if apk.getinfo(entry).file_size == 0:
                raise SystemExit("Empty entry: " + entry)
        print(f"{path.name}: {len(names)} entries, required files and CRC verified")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    verify(parser.parse_args().apk)
