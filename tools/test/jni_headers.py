"""Derive JNI prototypes from actual JVM descriptors, including Kotlin external methods."""
from collections import Counter
from pathlib import Path
import re
import subprocess

PRIMITIVES = dict(zip("VZBCSIJFD", ("void", "jboolean", "jbyte", "jchar", "jshort", "jint",
                                   "jlong", "jfloat", "jdouble")))
OBJECTS = {"Ljava/lang/String;": "jstring", "Ljava/lang/Class;": "jclass",
           "Ljava/lang/Throwable;": "jthrowable"}


def jni_type(token):
    if token.startswith("["):
        return PRIMITIVES[token[1]] + "Array" if len(token) == 2 else "jobjectArray"
    if token.startswith("L"):
        return OBJECTS.get(token, "jobject")
    return PRIMITIVES[token]


def escape(text):
    codes = {"/": "_", "_": "_1", ";": "_2", "[": "_3"}
    return "".join(c if c.isascii() and c.isalnum() else codes.get(c, "_0%04x" % ord(c))
                   for c in text)


def declarations(classes):
    # Short batches keep the command line within platform size limits.
    names = sorted(".".join(p.relative_to(classes).with_suffix("").parts) for p in classes.rglob("*.class"))
    for offset in range(0, len(names), 100):
        listing = subprocess.check_output(["javap", "-s", "-p", "-classpath", classes,
                                           *names[offset:offset + 100]], text=True)
        owner = None
        lines = iter(listing.splitlines())
        for line in lines:
            if line and not line.startswith(" "):
                match = re.search(r"\b(?:class|interface|enum)\s+([\w.$]+)", line)
                owner = match[1].replace(".", "/") if match else None
                continue
            if " native " not in line:
                continue
            name = re.search(r"\b([\w$]+)\(", line)
            desc = re.fullmatch(r"\s*descriptor: \(([^)]*)\)(\S+)", next(lines))
            if not owner or not name or not desc:
                raise ValueError(f"Unrecognized native method in javap output: {line}")
            yield owner, name[1], " static " in line, desc[1], desc[2]


def header(classes: Path, path: Path):
    methods = list(declarations(classes))
    counts = Counter((owner, name) for owner, name, *_ in methods)
    symbols = set()
    lines = ['#include <jni.h>', 'extern "C" {']
    for owner, name, static, params, result in methods:
        symbol = "Java_" + escape(owner) + "_" + escape(name)
        if counts[owner, name] > 1:
            symbol += "__" + escape(params)
        args = re.findall(r"\[*(?:L[^;]+;|[ZBCSIJFD])", params)
        if "".join(args) != params or symbol in symbols:
            raise ValueError(f"Invalid or duplicate JNI signature for {symbol}")
        symbols.add(symbol)
        types = ["JNIEnv *", "jclass" if static else "jobject", *map(jni_type, args)]
        lines.append(f"JNIEXPORT {jni_type(result)} JNICALL {symbol}({', '.join(types)});")
    if not symbols:
        raise ValueError("No JNI methods found in compiled home classes")
    path.write_text("\n".join([*lines, "}", ""]), encoding="utf-8")
    return symbols
