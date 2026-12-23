"""Build tvOS Home and local checks with the receiver's Kotlin compiler."""
from collections import defaultdict
import os
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET

if __package__:
    from .airplay import compiler, ROOT
else:
    from airplay import compiler, ROOT


def kotlin(sources, cp, out, module, friends=()):
    command, _ = compiler()
    args = ['-no-stdlib', '-no-reflect', '-jvm-target', '11', '-Xjvm-default=all',
            '-Xstring-concat=inline', '-Xbackend-threads=4', '-module-name', module, '-classpath', cp, '-d', str(out)]
    if friends:
        args.append('-Xfriend-paths=' + os.pathsep.join(map(str, friends)))
    # The full home needs more than kotlinc's default 256 MB heap.
    if command[0] == 'java':
        command.insert(1, '-Xmx4g')
    else:
        command.append('-J-Xmx4g')
    subprocess.run([*command, *args, *map(str, sources)], check=True)


def resources(symbols, target):
    """Keep the exact IDs assigned by aapt2 during the manifest link."""
    package = ET.parse(ROOT / 'src/main/AndroidManifest.xml').getroot().attrib['package']
    groups = defaultdict(list)
    for line in symbols.read_text(encoding='utf-8').splitlines():
        kind, group, name, value = line.split(maxsplit=3)
        if kind == 'int':
            field = f'const val `{name}`: Int = {value}'
        elif kind == 'int[]' and value.startswith('{') and value.endswith('}'):
            field = f'@JvmField val `{name}` = intArrayOf({value[1:-1]})'
        else:
            raise ValueError(f'Unsupported resource symbol: {line}')
        groups[group].append('        ' + field)
    lines = [f'package {package}', '', 'object R {']
    for group, fields in groups.items():
        lines.extend([f'    object `{group}` {{', *fields, '    }'])
    lines.append('}')
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text('\n'.join(lines) + '\n', encoding='utf-8')


def compile_home(android):
    build = ROOT / 'build'
    gen = build / 'gen' / 'R.kt'
    resources(build / 'R.txt', gen)
    out = build / 'classes'
    out.mkdir(exist_ok=True, parents=True)
    jars = (android, build / 'airplay/engine.jar', build / 'airplay/stdlib.jar')
    kotlin([ROOT / 'src/main/kotlin', gen], os.pathsep.join(map(str, jars)), out, 'home')


if __name__ == '__main__':
    compile_home(Path(sys.argv[1]))
