"""Build only the JNI adapter. Link the matching unmodified receiver from the pinned APK."""
import re
import subprocess
import tarfile
import zipfile
from pathlib import Path

UX = 'df67c212a433cf6dda3676dd40c097900d24e645'
UX_HASH = '168de53ed688f87c4022d79357ce91f9608ad5c53236bff95134d19b88efeb3f'
LIB = 'libairplay_paired.so'


def once(text, old, new):
    if text.count(old) != 1:
        raise ValueError('Verify the pinned AirPlay adapter: ' + old[:60])
    return text.replace(old, new)


def headers(ux, upstream, prefix, out):
    # Use the exact declarations and header patches from this Android release.
    with tarfile.open(ux) as archive:
        for m in archive:
            if re.fullmatch('UxPlay-' + UX + r'/lib/[A-Za-z0-9_]+\.h', m.name):
                (out / Path(m.name).name).write_bytes(archive.extractfile(m).read())
    for patch in sorted(upstream.getnames()):
        if not patch.startswith(prefix + 'patches/UxPlay/') or not patch.endswith('.patch'):
            continue
        for part in upstream.extractfile(patch).read().decode().split('diff --git ')[1:]:
            match = re.match(r'a/lib/(raop\.h|airplay_video\.h) ', part)
            if not match:
                continue
            path = out / match[1]
            text = path.read_text()
            for hunk in re.split(r'^@@ .*?@@[^\n]*\n', part, flags=re.M)[1:]:
                lines = hunk.splitlines(keepends=True)
                before, after = [], []
                for line in lines:
                    if line.startswith('-- ') or line[0] not in ' +-':
                        break
                    if line[0] in ' -':
                        before.append(line[1:])
                    if line[0] in ' +':
                        after.append(line[1:])
                text = once(text, ''.join(before), ''.join(after))
            path.write_text(text)


def build(clang, targets, apk, upstream, prefix, out, native, pinned):
    ux = pinned('uxplay.tar.gz', 'https://codeload.github.com/FDH2/UxPlay/tar.gz/' + UX, UX_HASH)
    headers(ux, upstream, prefix, out)
    for f in ('android_raop_callbacks.h', 'android_dnssd_shim.h', 'audio_engine.h', 'log_sink.h'):
        (out / f).write_bytes(upstream.extractfile(prefix + f).read())
    code = upstream.extractfile(prefix + 'native_bridge.cpp').read().decode()
    code = code.replace('airplay_bridge_NativeBridge_', 'airplay_bridge_PairedBridge_')
    code = once(code, '/* Holds all native state', '#include "airplay/airplay_peer_callbacks.h"\n\n/* Holds all native state')
    code = once(code, 'android_callback_ctx_t cb_ctx;', 'PairedContext cb_ctx;')
    code = once(code, 'ctx->raop = raop_init(&ctx->callbacks);', '''if (!ctx->callbacks.report_client_request) {
        jclass type = env->GetObjectClass(callback);
        ctx->cb_ctx.onDisplayKind = env->GetMethodID(type, "onDisplayKind", "(I)V");
        env->DeleteLocalRef(type);
        ctx->callbacks.report_client_request = PairedContext::displayKind;
    }
    if (requirePin) {
        ctx->callbacks.register_client = PairedContext::remember;
        ctx->callbacks.check_register = PairedContext::known;
    }
    ctx->raop = raop_init(&ctx->callbacks);''')
    code = once(code, 'int ret = raop_init2(', '''ctx->cb_ctx.peers.init(keyfile_c);
    int ret = raop_init2(''')
    # A failure generating the challenge must never select a predictable PIN.
    code = once(code, 'pin = 1234;', '''env->ReleaseStringUTFChars(keyFile, keyfile_c);
            env->ReleaseStringUTFChars(name, name_c);
            raop_destroy(ctx->raop);
            android_callbacks_destroy(&ctx->cb_ctx, env);
            delete ctx;
            return 0;''')
    cpp = out / 'paired_bridge.cpp'
    cpp.write_text(code)
    with zipfile.ZipFile(apk) as z:
        for abi, triple in targets.items():
            dest = out / abi
            dest.mkdir(exist_ok=True)
            for lib in ('libairplay_native.so', 'libc++_shared.so'):
                (dest / lib).write_bytes(z.read('lib/' + abi + '/' + lib))
            subprocess.run([str(clang), '--target=' + triple + '24', '-std=c++17', '-O2',
                            '-DANDROID', '-DPLIST_210', '-DTARGET_RT_LITTLE_ENDIAN=1',
                            '-fPIC', '-shared', '-fvisibility=hidden', '-fno-exceptions',
                            '-fno-rtti', '-nostdlib++', '-I' + str(native), str(cpp),
                            '-L' + str(dest), '-lairplay_native', '-lc++_shared', '-llog',
                            '-Wl,-z,defs,-z,max-page-size=16384,-s,-soname,' + LIB,
                            '-o', str(dest / LIB)], check=True)
