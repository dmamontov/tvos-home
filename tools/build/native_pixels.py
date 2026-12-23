"""Build tvOS Home core and pixel kernels for every packaged ABI."""
import os
from pathlib import Path
import subprocess
import sys
import zipfile

if __package__:
    from .compile_home import kotlin
else:
    from compile_home import kotlin

ROOT = Path(__file__).resolve().parents[2]
CPP = ROOT / "src/main/cpp"
TARGETS = {
    "armeabi-v7a": "armv7a-linux-androideabi",
    "arm64-v8a": "aarch64-linux-android",
    "x86_64": "x86_64-linux-android",
}
LIB = "libhome_pixels.so"
JNI_SOURCES = tuple(CPP / "jni" / (name + "_jni.cpp")
                    for name in ("pixels", "core", "runtime", "logic"))


def dictionaries(sdk):
    # Generate from the compiled fallback. No second, independently maintained translation source.
    directory = ROOT / "build" / "words"
    directory.mkdir(parents=True, exist_ok=True)
    cp = os.pathsep.join(str(p) for p in (
        directory, ROOT / "build" / "classes", ROOT / "build/airplay/stdlib.jar",
        sdk / "platforms/android-34/android.jar"))
    kotlin([ROOT / "tools/build/PackTranslations.kt"], cp, directory, "pack_words")
    subprocess.run(["java", "-cp", cp, "com.dmamontov.tvoshome.PackTranslations",
                    str(directory)], check=True)
    return sorted(directory.glob("*.bin"))


def ndk_compiler(sdk):
    override = os.environ.get("ANDROID_NDK_HOME") or os.environ.get("ANDROID_NDK_ROOT")
    ndk = Path(override) if override else sdk / "ndk" / "27.2.12479018"
    if not override and not ndk.exists():
        return None
    name = "clang++.exe" if os.name == "nt" else "clang++"
    clang = next((ndk / "toolchains/llvm/prebuilt").glob("*/bin/" + name), None)
    if not clang:
        raise SystemExit(f"Missing NDK compiler in {ndk}")
    return clang


def build(sdk):
    clang = ndk_compiler(sdk)
    if clang is None:
        print("NDK r27c absent, using Kotlin pixels. Set ANDROID_NDK_HOME for another NDK.")
        return []
    outputs = []
    for abi, triple in TARGETS.items():
        output = ROOT / "build" / "pixels" / abi / LIB
        output.parent.mkdir(parents=True, exist_ok=True)
        obj = output.with_name("lz4.o")
        subprocess.run([str(clang), "--target=" + triple + "24", "-x", "c", "-std=c99", "-O3",
                        "-fvisibility=hidden", "-DLZ4LIB_VISIBILITY=", "-DLZ4_FORCE_MEMORY_ACCESS=0",
                        "-ffunction-sections", "-fdata-sections", "-fPIC", "-c",
                        str(CPP / "third_party/lz4/lz4.c"), "-o", str(obj)], check=True)
        # ThinLTO shares helpers across the four JNI translation units. Keep
        # Java float rounding at each step on both ARM ABIs.
        subprocess.run([str(clang), "--target=" + triple + "24", "-std=c++17", "-I", str(CPP),
                        "-O3", "-flto=thin", "-Wall", "-Wextra", "-Werror", "-fPIC", "-fvisibility=hidden",
                        "-ffp-contract=off",
                        "-fno-exceptions", "-fno-rtti", "-nostdlib++", "-shared",
                        "-Wl,-soname," + LIB, "-Wl,-z,defs,-z,max-page-size=16384,--gc-sections,-s", str(obj),
                        *JNI_SOURCES,
                        "-ljnigraphics", "-lGLESv2", "-lm", "-o", str(output)], check=True)
        outputs.append(output)
        print(f"Native pixels {abi}: {output.stat().st_size} bytes")
    return outputs


if __name__ == "__main__":
    libs = build(Path(sys.argv[1]))
    if libs and sys.argv[2:] != ["--compile-only"]:
        tables = dictionaries(Path(sys.argv[1]))
        with zipfile.ZipFile(ROOT / "build/unsigned.apk", "a", compression=zipfile.ZIP_DEFLATED) as apk:
            abis = {s.split("/")[1] for s in apk.namelist() if s.startswith("lib/") and s.endswith(".so")}
            if abis != set(TARGETS):
                raise SystemExit(f"Home ABI list changed: {abis}")
            for lib in libs:
                apk.write(lib, f"lib/{lib.parent.name}/{LIB}")
            for table in tables:
                apk.write(table, f"assets/words/{table.name}", compress_type=zipfile.ZIP_STORED)
