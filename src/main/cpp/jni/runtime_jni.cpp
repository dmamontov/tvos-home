#include <jni.h>
#include <errno.h>
#include <stdlib.h>
#include <unistd.h>
#include "home/home.h"
#include "media/timeline.h"
#include "catalog/catalog.h"
#include "catalog/catalog_writer.h"
#include "catalog/sections.h"
#include "storage/storage.h"
#include "storage/directory.h"
#include "home/wallpapers.h"
#include "system/remote.h"
#include "transfer/receive.h"
#include "transfer/qr_link.h"
#include "presentation/css_layers.h"

#define RUNTIME(result, name) extern "C" JNIEXPORT result JNICALL Java_com_dmamontov_tvoshome_##name

// Each suggestion packs its duplicate group and a six-way relevance / artwork
// rank. The second half of the same small array receives the selected indices.
RUNTIME(jint, CatalogRank_order0)(JNIEnv* env, jclass, jintArray rows, jint count, jint limit) {
    if (!rows || count < 1 || count > 24 || limit <= 0 || env->GetArrayLength(rows) < 2 * count) return -1;
    jint input[24], output[24];
    env->GetIntArrayRegion(rows, 0, count, input);
    if (env->ExceptionCheck()) return -1;
    unsigned used = 0;
    int n = 0;
    for (int rank = 0; rank <= 5 && n < limit; ++rank) {
        for (int i = 0; i < count && n < limit; ++i) {
            if ((input[i] & 15) != rank) continue;
            unsigned group = unsigned(input[i]) >> 4;
            if (group >= unsigned(count)) return -1;
            if (used & (1u << group)) continue;
            used |= 1u << group;
            output[n++] = i;
        }
    }
    env->SetIntArrayRegion(rows, count, n, output);
    return n;
}

RUNTIME(jint, CssLayers_unwrap0)(JNIEnv* env, jclass, jbyteArray bytes, jint length) {
    if (!bytes || length < 0 || length > css::Limit || length > env->GetArrayLength(bytes)) return -1;
    if (!length) return 0;
    auto* data = static_cast<jbyte*>(malloc(size_t(length)));
    if (!data) return -1;
    env->GetByteArrayRegion(bytes, 0, length, data);
    int n = env->ExceptionCheck() ? -1 : css::unwrap(reinterpret_cast<char*>(data), length);
    if (n > 0 && n < length) env->SetByteArrayRegion(bytes, 0, n, data);
    free(data);
    return n;
}

RUNTIME(jboolean, TileMotion_resolve0)(JNIEnv* env, jclass, jintArray data, jint previous,
                                      jint count, jint width, jint height) {
    if (!data || previous < 0 || previous > catalog::Max || count < 0 || count > catalog::Max ||
            env->GetArrayLength(data) < 2 * previous + 3 * count) return false;
    if (!count) return true;
    auto* values = static_cast<jint*>(env->GetPrimitiveArrayCritical(data, nullptr));
    if (!values) return false;
    home::reflow(values, previous, count, width, height);
    env->ReleasePrimitiveArrayCritical(data, values, 0);
    return true;
}

RUNTIME(void, HomeNavigation_navigate)(JNIEnv* env, jclass, jintArray output, jint zone, jint key,
        jint index, jint count, jint columns, jint remembered, jint shelf, jboolean profile, jboolean weather) {
    if (!output || env->GetArrayLength(output) < 3 || shelf < 0) return;
    auto focus = home::navigate(zone, key, index, count, columns, remembered, shelf, profile, weather);
    jint values[] = {focus.zone, focus.index, focus.column};
    env->SetIntArrayRegion(output, 0, 3, values);
}

RUNTIME(void, HomeNavigation_neighbours0)(JNIEnv* env, jclass, jintArray output, jint index,
        jint count, jint columns, jint remembered) {
    if (!output || env->GetArrayLength(output) < 4) return;
    int32_t targets[4];
    home::neighbours(targets, index, count, columns, remembered);
    jint values[] = {targets[0], targets[1], targets[2], targets[3]};
    env->SetIntArrayRegion(output, 0, 4, values);
}

RUNTIME(jint, HomeNavigation_replacements0)(JNIEnv* env, jclass, jintArray plan, jint from,
                                             jint to, jint count, jint columns) {
    if (!plan) return 0;
    jint data[home::MoveSlots];
    int n = home::replacements(data, from, to, count, columns);
    if (!n || env->GetArrayLength(plan) < 1 + 3*n) return 0;
    env->SetIntArrayRegion(plan, 0, 1 + 3*n, data);
    return env->ExceptionCheck() ? 0 : n;
}

RUNTIME(jlong, HomeNavigation_advanceDelay0)(JNIEnv*, jclass, jint seconds, jint count, jboolean news,
        jboolean shown, jboolean resumed, jboolean upNext, jboolean focused, jboolean idle) {
    return home::advanceDelay(seconds, count, news, shown, resumed, upNext, focused, idle);
}

RUNTIME(jint, HomeNavigation_carousel0)(JNIEnv*, jclass, jint index, jint count, jint direction,
                                          jboolean user, jboolean canRemove, jboolean selected) {
    return home::carousel(index, count, direction, user, canRemove, selected);
}

RUNTIME(jint, HomeNavigation_delta)(JNIEnv*, jclass, jint key, jint columns) {
    return home::delta(key, columns > 0 ? columns : 1);
}

RUNTIME(jint, RecentFrames_change)(JNIEnv* env, jclass, jlongArray array, jint op, jint index,
        jlong request, jlong now, jlong ttl) {
    if (!array || env->GetArrayLength(array) != timeline::Length) return -1;
    jlong state[timeline::Length];
    env->GetLongArrayRegion(array, 0, timeline::Length, state);
    int drop = timeline::change(state, op, index, request, now, ttl);
    if (drop >= 0) env->SetLongArrayRegion(array, 0, timeline::Length, state);
    return drop;
}

namespace {
class Chars {
    JNIEnv* env;
    jstring s;
public:
    const jchar* value;
    Chars(JNIEnv* env, jstring s) : env(env), s(s), value(s ? env->GetStringChars(s, nullptr) : nullptr) {}
    ~Chars() { if (value) env->ReleaseStringChars(s, value); }
    Chars(const Chars&) = delete;
    Chars& operator=(const Chars&) = delete;
};
}

// A null app has no key in the catalog. In a usage report it denotes an
// ineligible row. Keep all string access outside critical array sections.
static int addPackage(JNIEnv* env, catalog::Packages& seen, jobjectArray names, int index, int missing) {
    auto s = static_cast<jstring>(env->GetObjectArrayElement(names, index));
    if (!s) return env->ExceptionCheck() ? -1 : missing;
    jchar key[512];
    int n = env->GetStringLength(s);
    if (n > 0 && n <= 512) env->GetStringRegion(s, 0, n, key);
    env->DeleteLocalRef(s);
    if (n > 512 || env->ExceptionCheck()) return -1;
    return seen.add({key, n});
}

RUNTIME(jbooleanArray, CatalogOrder_extraPackages)(JNIEnv* env, jclass, jobjectArray names, jint home) {
    if (!names || home < 0) return nullptr;
    const int count = env->GetArrayLength(names);
    if (home > count || count > catalog::Max) return nullptr;
    catalog::Packages seen;
    jboolean show[catalog::Max];
    for (int i = 0; i < count; ++i) {
        int fresh = addPackage(env, seen, names, i, 1);
        if (fresh < 0) return nullptr;
        if (i >= home) show[i - home] = fresh != 0;
    }
    auto out = env->NewBooleanArray(count - home);
    if (out && count > home) env->SetBooleanArrayRegion(out, 0, count - home, show);
    return out;
}

// UsageStats can include multiple intervals per package. After stable sorting,
// only its most recent eligible row can beat a manual close timestamp.
RUNTIME(jintArray, RecentOrder_rank0)(JNIEnv* env, jclass, jlongArray times, jobjectArray packages,
                                      jobjectArray attempted, jint prefix) {
    if (!times || prefix < 0 || prefix > catalog::Max ||
            (prefix && (!attempted || !packages || prefix > env->GetArrayLength(attempted)))) return nullptr;
    int n = env->GetArrayLength(times);
    if (n > 1024 || (packages && env->GetArrayLength(packages) != n)) return nullptr;
    jlong used[1024];
    jint order[1024], scratch[1024];
    if (n) env->GetLongArrayRegion(times, 0, n, used);
    if (env->ExceptionCheck()) return nullptr;
    int count = sections::usage(used, n, order, scratch);
    if (packages && count) {
        catalog::Packages seen;
        for (int i = 0; i < prefix; ++i)
            if (addPackage(env, seen, attempted, i, 0) < 0) return nullptr;
        int kept = 0;
        for (int i = 0; i < count; ++i) {
            int index = order[i];
            int fresh = addPackage(env, seen, packages, index, 0);
            if (fresh < 0) return nullptr;
            if (fresh) order[kept++] = index;
        }
        count = kept;
    }
    auto out = env->NewIntArray(count);
    if (out && count) env->SetIntArrayRegion(out, 0, count, order);
    return out;
}

static bool bindCatalog(JNIEnv* env, jobjectArray keys, int count, catalog::Order& order) {
    jchar key[512];
    for (int i = 0; i < count; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
        if (!s) return false;
        int n = env->GetStringLength(s);
        if (n > 512) return false;
        env->GetStringRegion(s, 0, n, key);
        env->DeleteLocalRef(s);
        if (env->ExceptionCheck()) return false;
        order.bind(i, {key, n});
    }
    return true;
}

RUNTIME(jintArray, CatalogOrder_sceneOrder)(JNIEnv* env, jclass, jstring keys, jstring saved,
                                           jstring active, jint defaults) {
    if (!keys || !saved) return nullptr;
    int k = env->GetStringLength(keys), n = env->GetStringLength(saved);
    int a = active ? env->GetStringLength(active) : 0;
    if (k > 8192 || n > 65536 || a > 65536) return nullptr;
    Chars names(env,keys);
    if (!names.value) return nullptr;
    Chars raw(env,saved);
    if (!raw.value) return nullptr;
    Chars enabled(env,active);
    if (active && !enabled.value) return nullptr;
    catalog::SceneTable table;
    jint ids[catalog::SceneTable::Limit];
    int size = table.resolve({names.value,k},{raw.value,n},{enabled.value,a},defaults,ids);
    if (size < 0) return nullptr;
    jintArray result = env->NewIntArray(size);
    if (result && size) env->SetIntArrayRegion(result,0,size,ids);
    return result;
}

RUNTIME(jstring, CatalogOrder_moveScene0)(JNIEnv* env, jclass, jstring keys, jstring saved,
        jint defaults, jstring target, jstring fixed, jint delta) {
    if (!keys || !saved || !target || !fixed || defaults < 0) return nullptr;
    int k = env->GetStringLength(keys), n = env->GetStringLength(saved);
    int t = env->GetStringLength(target), p = env->GetStringLength(fixed);
    if (k > 8192 || n > 65536 || t > 512 || p > 512) return nullptr;
    Chars names(env,keys);
    if (!names.value) return nullptr;
    Chars raw(env,saved);
    if (!raw.value) return nullptr;
    Chars key(env,target);
    if (!key.value) return nullptr;
    Chars last(env,fixed);
    if (!last.value) return nullptr;
    catalog::SceneTable table;
    jint ids[catalog::SceneTable::Limit];
    int size = table.resolve({names.value,k},{raw.value,n},{},defaults,ids);
    if (size < 0) return nullptr;
    catalog::Writer out(catalog::Move,{key.value,t},{last.value,p});
    for (int i=0; i<size; ++i) if (!out.add(table.ids[ids[i]])) return nullptr;
    if (!out.finish(delta)) return nullptr;
    return env->NewString(out.data,out.size);
}

RUNTIME(jintArray, CatalogOrder_resolve)(JNIEnv* env, jclass, jobjectArray keys, jstring saved,
        jint defaults, jintArray flags, jint slots) {
    if (!keys || !saved) return nullptr;
    const int count = env->GetArrayLength(keys);
    const int length = env->GetStringLength(saved);
    if (count > catalog::Max || length > 65536 || defaults > count || defaults < -1 ||
        (flags && (env->GetArrayLength(flags) != count || slots < 1))) return nullptr;
    Chars raw(env, saved);
    if (!raw.value) return nullptr;
    catalog::Order order({raw.value, length});
    if (!order.parse(!flags)) return nullptr;
    if (length && !bindCatalog(env, keys, count, order)) return nullptr;
    jint types[catalog::Max], out[catalog::Max];
    if (flags) env->GetIntArrayRegion(flags, 0, count, types);
    int n = order.finish(out, defaults, flags ? types : nullptr, slots);
    if (n < 0) return nullptr;
    jintArray result = env->NewIntArray(n);
    if (result && n) env->SetIntArrayRegion(result, 0, n, out);
    return result;
}

RUNTIME(jstring, CatalogOrder_relocate0)(JNIEnv* env, jclass, jstring saved, jint count,
                                        jint from, jint to) {
    if (!saved) return nullptr;
    int n = env->GetStringLength(saved);
    if (n < 1 || n > catalog::Writer::Capacity) return nullptr;
    catalog::Writer out(catalog::Apps,{},{});
    out.size = n;
    env->GetStringRegion(saved,0,n,out.data);
    if (env->ExceptionCheck() || !out.relocate(count,from,to)) return nullptr;
    return env->NewString(out.data,out.size);
}

RUNTIME(jstring, CatalogOrder_write0)(JNIEnv* env, jclass, jobjectArray names, jint action,
                                     jstring target, jstring fixed, jint delta) {
    if (!names || action < catalog::Save || action > catalog::Move) return nullptr;
    int count = env->GetArrayLength(names);
    if (count > catalog::Max) return nullptr;
    auto read = [&](jstring s, jchar* data, text::View& result) {
        if (!s) return false;
        int length = env->GetStringLength(s);
        if (length > 512) return false;
        if (length > 0) env->GetStringRegion(s,0,length,data);
        result = {data,length};
        return !env->ExceptionCheck();
    };
    jchar key[512], id[512], pinned[512];
    text::View selected{}, last{};
    if (action >= catalog::Enable && !read(target,id,selected)) return nullptr;
    if (action == catalog::Move && !read(fixed,pinned,last)) return nullptr;
    catalog::Writer writer(action,selected,last);
    for (int i=0; i<count; ++i) {
        auto name = static_cast<jstring>(env->GetObjectArrayElement(names,i));
        if (!name) return nullptr;
        text::View value{};
        bool ok = read(name,key,value);
        env->DeleteLocalRef(name);
        if (!ok || !writer.add(value)) return nullptr;
    }
    if (!writer.finish(delta)) return nullptr;
    return env->NewString(writer.data,writer.size);
}

RUNTIME(jstring, CacheFiles_smallText0)(JNIEnv* env, jclass, jbyteArray path, jint expected) {
    if (!path || expected < 1 || expected > storage::TextLimit) return nullptr;
    int len = env->GetArrayLength(path);
    if (len < 1 || len >= 4096) return nullptr;
    jchar text[storage::TextLimit];
    // The path can be discarded as soon as open returns.
    char* filename = reinterpret_cast<char*>(text);
    env->GetByteArrayRegion(path, 0, len, reinterpret_cast<jbyte*>(filename));
    if (env->ExceptionCheck() || filename[0] != '/' || memchr(filename, 0, len)) return nullptr;
    filename[len] = 0;
    int fd = open(filename, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return nullptr;
    struct stat file{};
    int n = -1;
    if (!fstat(fd, &file) && S_ISREG(file.st_mode) && file.st_size == expected) {
        n = storage::smallText(text, expected, [fd](char* dest, int size) {
            ssize_t got;
            do { got = read(fd, dest, size_t(size)); } while (got < 0 && errno == EINTR);
            return int(got);
        });
    }
    close(fd);
    return n < 0 ? nullptr : env->NewString(text, n);
}

RUNTIME(jint, FileTree_fileKind)(JNIEnv* env, jclass, jstring name) {
    if (!name) return -1;
    int n = env->GetStringLength(name);
    jchar tail[5];
    int length = n > 5 ? 5 : n;
    env->GetStringRegion(name, n - length, length, tail);
    return storage::kind(tail, length, n == length);
}

static jboolean scanDirectory(JNIEnv* env, jclass clazz, jbyteArray path, jobject reader, int mode,
                              jobjectArray previous = nullptr) {
    if (!path || !reader) return false;
    int length = env->GetArrayLength(path);
    if (length < 1 || length >= 4096) return false;
    char bytes[4096];
    env->GetByteArrayRegion(path, 0, length, reinterpret_cast<jbyte*>(bytes));
    if (env->ExceptionCheck() || bytes[0] != '/' || memchr(bytes, 0, length)) return false;
    bytes[length] = 0;
    jmethodID check = nullptr;
    if (mode == storage::All) {
        check = env->GetStaticMethodID(clazz, "checkListing", "()V");
        if (!check) return false;
    }
    jclass type = env->GetObjectClass(reader);
    if (!type) return false;
    jmethodID prepare = env->GetMethodID(type, "prepare", mode == storage::All ? "(IZ)V" : "(IIZ)V");
    if (!prepare) return false;
    jmethodID add = env->GetMethodID(type, "add", "(Ljava/lang/String;ZJI)V");
    if (!add) return false;
    int oldCount = previous && check ? env->GetArrayLength(previous) : 0;
    if (oldCount > directory::Batch::MaxRows) oldCount = 0;
    jmethodID reuse = nullptr;
    if (oldCount) {
        reuse = env->GetMethodID(type, "reuse", "(IZJI)V");
        if (!reuse) return false;
    }
    directory::Batch batch;
    int folders = 0;
    auto emit = [&] {
        batch.sort(mode != storage::All);
        if (mode == storage::All)
            env->CallVoidMethod(reader,prepare,jint(batch.count),jboolean(batch.ordered));
        else env->CallVoidMethod(reader,prepare,jint(batch.count),jint(folders),jboolean(batch.ordered));
        if (env->ExceptionCheck()) return false;
        directory::Matches matches(batch, oldCount > 0);
        if (matches) {
            jchar text[1024];
            for (int i = 0; i < oldCount; ++i) {
                if ((i & 127) == 0) {
                    env->CallStaticVoidMethod(clazz, check);
                    if (env->ExceptionCheck()) return false;
                }
                auto s = static_cast<jstring>(env->GetObjectArrayElement(previous, i));
                if (!s) return false;
                int n = env->GetStringLength(s);
                if (n > 0 && n <= 1024) env->GetStringRegion(s, 0, n, text);
                env->DeleteLocalRef(s);
                if (env->ExceptionCheck()) return false;
                matches.bind(text, n, i);
            }
        }
        for (int i=0; i<batch.count; ++i) {
            const auto& row = batch.rows[i];
            int prior = matches.previous(i);
            if (prior >= 0) {
                env->CallVoidMethod(reader, reuse, jint(prior), jboolean(row.folder),
                                    jlong(row.bytes), jint(row.kind));
            } else {
                auto name = env->NewString(batch.names+row.offset,row.length);
                if (!name) return false;
                env->CallVoidMethod(reader,add,name,jboolean(row.folder),jlong(row.bytes),jint(row.kind));
                env->DeleteLocalRef(name);
            }
            if (env->ExceptionCheck()) return false;
        }
        return true;
    };
    bool valid = storage::list(bytes, [&](const char* name, bool folder, int64_t size) {
        size_t n = strlen(name);
        if (mode != storage::All && !folder && !storage::pickerFile(name, n, mode)) return true;
        if (n > 1024) return false;
        if (!batch.fits(int(n))) {
            // Never walk the entire previous snapshot again for each batch.
            oldCount = 0;
            batch.ordered = false;
            if (!emit()) return false;
            batch.next();
            folders = 0;
        }
        if (folder) ++folders;
        return batch.add(name,int(n),folder,size);
    }, [&] {
        if (!check) return false;
        env->CallStaticVoidMethod(clazz, check);
        return env->ExceptionCheck() != 0;
    }, mode != storage::All);
    return valid && emit();
}

RUNTIME(jboolean, FileTree_scan0)(JNIEnv* env, jclass clazz, jbyteArray path, jobject reader, jobjectArray previous) {
    return scanDirectory(env, clazz, path, reader, storage::All, previous);
}

RUNTIME(jlong, FileTree_window0)(JNIEnv*, jclass, jint total, jint position, jint span) {
    return directory::window(total,position,span);
}

RUNTIME(jint, FolderHistory_evict0)(JNIEnv* env, jclass, jintArray rows, jint count, jint incoming) {
    if (!rows || count < 0 || count > directory::History || count > env->GetArrayLength(rows)) return -1;
    jint sizes[directory::History];
    if (count) env->GetIntArrayRegion(rows, 0, count, sizes);
    return env->ExceptionCheck() ? -1 : directory::evict(sizes, count, incoming);
}

RUNTIME(jboolean, MediaPicker_scan0)(JNIEnv* env, jclass clazz, jbyteArray path, jobject reader, jint mode) {
    if (mode < storage::Folders || mode > storage::Backups) return false;
    return scanDirectory(env, clazz, path, reader, mode);
}

RUNTIME(jint, FileActions_copyDescriptors)(JNIEnv* env, jclass clazz, jint from, jint to,
        jlong length, jobject progress) {
    jmethodID update = env->GetStaticMethodID(clazz, "copyProgress",
            "(Lcom/dmamontov/tvoshome/FileActions$Progress;I)V");
    if (!update) return storage::Failed;
    return storage::copy(from, to, length, [&](int percent) {
        env->CallStaticVoidMethod(clazz, update, progress, jint(percent));
        return !env->ExceptionCheck();
    });
}

RUNTIME(jbyteArray, QrRaster_modules0)(JNIEnv* env, jclass, jstring text) {
    if (!text) return nullptr;
    int length = env->GetStringLength(text);
    if (length < 7 || length > qr_link::MaxLength) return nullptr;
    jchar input[qr_link::MaxLength];
    env->GetStringRegion(text, 0, length, input);
    if (env->ExceptionCheck()) return nullptr;
    qr_link::Matrix matrix;
    int side = matrix.encode(input, length);
    if (!side) return nullptr;
    jbyteArray result = env->NewByteArray(side*side);
    if (result) env->SetByteArrayRegion(result, 0, side*side, reinterpret_cast<const jbyte*>(matrix.cells));
    return result;
}

RUNTIME(jint, ReceiveInput_header0)(JNIEnv* env, jclass, jbyteArray source, jint count, jintArray spans) {
    if (!source || count < 0 || count > receive::Buffer || env->GetArrayLength(source) < count ||
        !spans || env->GetArrayLength(spans) != receive::Slots) return -1;
    jint v[receive::Slots];
    env->GetIntArrayRegion(spans,0,2,v);
    if (env->ExceptionCheck()) return -1;
    auto bytes = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(source,nullptr));
    if (!bytes) return -1;
    int end = receive::end(bytes,count,v[0],v[1]);
    if (end > 0 && !receive::fields(bytes,end,v)) end = -1;
    env->ReleasePrimitiveArrayCritical(source,bytes,JNI_ABORT);
    if (end >= 0) env->SetIntArrayRegion(spans,0,end ? receive::Slots : 2,v);
    return end;
}

RUNTIME(jint, ReceiveInput_decode0)(JNIEnv* env, jclass, jbyteArray array, jint offset,
                                   jint length, jlongArray state) {
    if (!array || offset < 0 || length < 0 || length > receive::Block ||
        offset > env->GetArrayLength(array)-length || !state || env->GetArrayLength(state) != 3) return -1;
    jlong values[3];
    env->GetLongArrayRegion(state,0,3,values);
    if (env->ExceptionCheck()) return -1;
    receive::Chunks parser{values[0],values[1],values[2]};
    auto data = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(array,nullptr));
    if (!data) return -1;
    int written = parser.decode(data+offset,length);
    env->ReleasePrimitiveArrayCritical(array,data,0);
    if (written >= 0) {
        jlong result[] = {parser.phase,parser.left,parser.column};
        env->SetLongArrayRegion(state,0,3,result);
    }
    return written;
}

RUNTIME(jstring, ReceiveServer_offerName0)(JNIEnv* env, jclass, jstring item, jstring ext) {
    if (!item) return nullptr;
    int n = env->GetStringLength(item), extra = ext ? env->GetStringLength(ext) : 0;
    if (n > receive::EncodedName || extra > receive::EncodedName) return nullptr;
    jchar raw[2*receive::EncodedName], name[receive::NameBytes];
    env->GetStringRegion(item, 0, n, raw);
    if (env->ExceptionCheck()) return nullptr;
    if (extra) {
        env->GetStringRegion(ext, 0, extra, raw+n);
        if (env->ExceptionCheck()) return nullptr;
    }
    int length = receive::offerName(raw, n, raw+n, extra, name);
    return length < 0 ? nullptr : env->NewString(name, length);
}

RUNTIME(jlong, ReceiveServer_parseLength)(JNIEnv* env, jclass, jstring value, jboolean chunk) {
    if (!value) return -1;
    int length = env->GetStringLength(value);
    jchar chars[19];
    // Any accepted prefix must end by the 16th character for chunked data.
    if (length > 19) length = 19;
    env->GetStringRegion(value, 0, length, chars);
    return storage::number(chars, length, chunk);
}

RUNTIME(jlong, UploadFile_find0)(JNIEnv* env, jclass, jint fd, jbyteArray boundary,
                                  jlong start, jlong end) {
    if (!boundary) return -2;
    int n = env->GetArrayLength(boundary);
    if (n < 1 || n > storage::MaxBoundary) return -2;
    jbyte bytes[storage::MaxBoundary];
    env->GetByteArrayRegion(boundary, 0, n, bytes);
    if (env->ExceptionCheck()) return -2;
    return storage::find(fd, start, end, reinterpret_cast<const uint8_t*>(bytes), n);
}

RUNTIME(jboolean, UploadFile_extract0)(JNIEnv*, jclass, jint input, jint output, jlong start, jlong end) {
    return storage::extract(input, output, start, end);
}

// WindowManager repeats the same log tail every 45-60 ms. Reuse only complete
// ASCII matches. Android remains responsible for decoding arbitrary UTF-8.
static bool sameLine(JNIEnv* env, jstring old, const jbyte* line, int n) {
    if (!old || n > 512 || env->GetStringLength(old) != n) return false;
    jchar text[512];
    env->GetStringRegion(old, 0, n, text);
    if (env->ExceptionCheck()) return false;
    for (int i = 0; i < n; ++i)
        if (uint8_t(line[i]) >= 128 || uint8_t(line[i]) != text[i]) return false;
    return true;
}

RUNTIME(jlong, VolumeKeys_events0)(JNIEnv* env, jclass, jbyteArray block, jint length,
                                  jbyteArray pending, jint used) {
    if (!block || !pending || length < 0 || length > remote::KeyBlock ||
        used < 0 || used > remote::KeyLine || env->GetArrayLength(block) < length ||
        env->GetArrayLength(pending) != remote::KeyLine) return -1;
    jbyte bytes[remote::KeyBlock], line[remote::KeyLine];
    if (used) env->GetByteArrayRegion(pending,0,used,line);
    if (env->ExceptionCheck()) return -1;
    env->GetByteArrayRegion(block,0,length,bytes);
    if (env->ExceptionCheck()) return -1;
    auto result = remote::keyEvents(reinterpret_cast<uint8_t*>(bytes),length,
                                    reinterpret_cast<uint8_t*>(line),used);
    if (result >= 0) {
        int tail = int(result & 1023);
        if (tail < used) memset(line+tail,0,used-tail);
        if (used || tail) env->SetByteArrayRegion(pending,0,tail > used ? tail : used,line);
    }
    return result;
}

// The descriptor is borrowed for just this call. ParcelFileDescriptor stays
// alive in VolumeDump and closes the read end, including on early return.
RUNTIME(jint, VolumeReader_pipe0)(JNIEnv* env, jclass, jint fd, jboolean keys,
                                 jstring older, jstring newer, jobjectArray out) {
    if (fd < 0 || !out || env->GetArrayLength(out) != 3) return -2;
    remote::Dump dump;
    int result = dump.read(keys,[fd](uint8_t* data,int length) {
        ssize_t n;
        do { n = read(fd,data,size_t(length)); } while (n < 0 && errno == EINTR);
        return int(n);
    });
    if (result == -2) return -2;
    if (!keys) for (int i=0; i<2; ++i) {
        auto& match = dump.lines[dump.next ^ i];
        if (!match.length) continue;
        jstring first = i ? newer : older, second = i ? older : newer;
        jstring value;
        auto bytes = reinterpret_cast<const jbyte*>(match.bytes);
        if (sameLine(env,first,bytes,match.length)) value = first;
        else if (sameLine(env,second,bytes,match.length)) value = second;
        else {
            jchar chars[remote::Dump::Limit];
            for (int k=0; k<match.length; ++k) chars[k] = match.bytes[k];
            value = env->NewString(chars,match.length);
            if (!value) return -2;
        }
        env->SetObjectArrayElement(out,i,value);
        if (env->ExceptionCheck()) return -2;
    }
    if (dump.prefix) {
        jbyteArray prefix = env->NewByteArray(dump.prefix);
        if (!prefix) return -2;
        env->SetByteArrayRegion(prefix,0,dump.prefix,reinterpret_cast<const jbyte*>(dump.data));
        if (env->ExceptionCheck()) return -2;
        env->SetObjectArrayElement(out,2,prefix);
    }
    return result;
}

RUNTIME(jint, VolumeReader_scan0)(JNIEnv* env, jclass, jbyteArray block, jint length,
        jboolean eof, jboolean keys, jintArray state, jstring previous, jstring last) {
    if (!block || !state || length < 0 || length > 8192 ||
            env->GetArrayLength(block) < length || env->GetArrayLength(state) < 5) return -2;
    int32_t result[5];
    env->GetIntArrayRegion(state, 0, 1, result);
    if (env->ExceptionCheck()) return -2;
    jbyte bytes[8192];
    env->GetByteArrayRegion(block, 0, length, bytes);
    if (env->ExceptionCheck()) return -2;
    int consumed = remote::scan(reinterpret_cast<uint8_t*>(bytes), length, eof, keys, result);
    if (!keys && consumed != -2 && result[3] >= 0) {
        for (int i = 1; i <= 3; i += 2) {
            if (result[i] < 0) continue;
            int size = result[i + 1] - result[i];
            const jbyte* data = bytes + result[i];
            if (sameLine(env, i == 1 ? previous : last, data, size))
                result[i + 1] = i == 1 ? -1 : -2;
            else if (sameLine(env, i == 1 ? last : previous, data, size))
                result[i + 1] = i == 1 ? -2 : -1;
        }
    }
    env->SetIntArrayRegion(state, 0, 5, result);
    return consumed;
}

RUNTIME(jint, VolumePoll_update)(JNIEnv* env, jclass, jlongArray history, jboolean standard,
        jint dir, jint physical, jboolean single, jlong now, jboolean keysOnly) {
    if (!history || env->GetArrayLength(history) < remote::PollFields) return -1;
    jlong s[remote::PollFields];
    env->GetLongArrayRegion(history, 0, remote::PollFields, s);
    if (env->ExceptionCheck()) return -1;
    int command = remote::poll(s, standard, dir, physical, single, now, keysOnly);
    if (command >= 0) env->SetLongArrayRegion(history, 0, remote::PollFields, s);
    return command;
}

RUNTIME(jint, VolumeSequence_transition)(JNIEnv* env, jclass, jlongArray history, jint source,
        jint direction, jboolean down, jboolean repeat, jlong now) {
    if (!history || env->GetArrayLength(history) < remote::VolumeFields) return -1;
    jlong s[remote::VolumeFields];
    env->GetLongArrayRegion(history, 0, remote::VolumeFields, s);
    if (env->ExceptionCheck()) return -1;
    int command = remote::volume(s, source, direction, down, repeat, now);
    if (command >= 0) env->SetLongArrayRegion(history, 0, remote::VolumeFields, s);
    return command;
}

RUNTIME(jint, VolumeReader_event0)(JNIEnv*, jclass, jboolean standard, jboolean held,
        jboolean single, jint direction, jint physical) {
    return remote::event(standard, held, single, direction, physical);
}

RUNTIME(jintArray, RemoteKeys_order0)(JNIEnv* env, jclass, jobjectArray names, jint used,
                                      jint emptyStart, jstring order) {
    if (!order || !names || used < 0 || emptyStart < used) return nullptr;
    int n = env->GetArrayLength(names);
    int length = env->GetStringLength(order);
    if (n > remote::KeyOrder::Limit || emptyStart > n || length > 8192) return nullptr;
    remote::KeyOrder keys;
    for (int i = 0; i < n; ++i) {
        if (i >= used && i < emptyStart) continue;
        auto name = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        if (!name || env->ExceptionCheck()) return nullptr;
        int len = env->GetStringLength(name);
        jchar text[16]; // key_ + up to ten digits + _1
        if (len > 16) return nullptr;
        env->GetStringRegion(name, 0, len, text);
        env->DeleteLocalRef(name);
        if (env->ExceptionCheck() || !keys.add({text, len}, i >= emptyStart)) return nullptr;
    }
    const jchar* raw = env->GetStringChars(order, nullptr);
    if (!raw) return nullptr;
    jint codes[remote::KeyOrder::Limit];
    int count = keys.resolve({raw, length}, codes);
    env->ReleaseStringChars(order, raw);
    if (count < 0) return nullptr;
    auto result = env->NewIntArray(count);
    if (result && count) env->SetIntArrayRegion(result, 0, count, codes);
    return result;
}

RUNTIME(jint, RemoteTaps_mappingKey0)(JNIEnv*, jclass, jint key, jboolean ownMapping) {
    return remote::mappingKey(key, ownMapping);
}

RUNTIME(jboolean, RemoteTaps_assistantTap0)(JNIEnv*, jclass, jint source, jint previous, jlong elapsed) {
    return remote::assistantTap(source, previous, elapsed);
}
RUNTIME(jint, RemoteTaps_assistStep0)(JNIEnv*, jclass, jint focus, jlong elapsed, jint attempts,
                                      jboolean returned, jlong quiet, jboolean recording) {
    return remote::assistStep(focus, elapsed, attempts, returned, quiet, recording);
}

RUNTIME(jint, RemoteTaps_tap0)(JNIEnv*, jclass, jint mask, jint count, jboolean timeout) {
    return mask >= 0 && mask < 8 && count > 0 && count <= 3 ? remote::tap(mask, count, timeout) : 0;
}

RUNTIME(jint, RemoteTaps_back0)(JNIEnv*, jclass, jint mask, jint count, jboolean timeout, jboolean held) {
    return remote::backTap(mask, count, timeout, held);
}

static bool wallpaperPath(JNIEnv* env, jbyteArray root, char* path) {
    if (!root) return false;
    int n = env->GetArrayLength(root);
    if (n < 1 || n >= 4096) return false;
    env->GetByteArrayRegion(root, 0, n, reinterpret_cast<jbyte*>(path));
    if (env->ExceptionCheck() || path[0] != '/' || memchr(path, 0, n)) return false;
    path[n] = 0;
    return true;
}

RUNTIME(jint, WallpaperFiles_count0)(JNIEnv* env, jclass, jbyteArray root, jboolean first) {
    char path[4096];
    if (!wallpaperPath(env, root, path)) return -1;
    return storage::wallpapers(path, first, [](const char*, const char*) { return true; });
}

RUNTIME(jobject, WallpaperDeck_collect)(JNIEnv* env, jclass clazz, jobject dir, jbyteArray root) {
    char path[4096];
    if (!dir || !wallpaperPath(env, root, path)) return nullptr;
    walls::Deck deck;
    int n = storage::wallpapers(path, false, [&](const char* album, const char* leaf) {
        return deck.add(album, leaf);
    });
    if (n < 0 || n != deck.count) return nullptr;
    jmethodID ctor = env->GetMethodID(clazz, "<init>", "(Ljava/io/File;[B[I)V");
    if (!ctor) return nullptr;
    auto data = env->NewByteArray(deck.size);
    if (!data) return nullptr;
    auto order = env->NewIntArray(n);
    if (!order) return nullptr;
    if (n) {
        env->SetByteArrayRegion(data, 0, deck.size, reinterpret_cast<const jbyte*>(deck.data));
        if (env->ExceptionCheck()) return nullptr;
        env->SetIntArrayRegion(order, 0, n, deck.order);
        if (env->ExceptionCheck()) return nullptr;
    }
    return env->NewObject(clazz, ctor, dir, data, order);
}

RUNTIME(jboolean, WallpaperDeck_shuffle0)(JNIEnv* env, jclass, jintArray order, jlong seed, jint last) {
    if (!order) return false;
    int n = env->GetArrayLength(order);
    if (n < 2) return true;
    if (n > walls::Deck::MaxImages) return false;
    auto indices = env->GetIntArrayElements(order, nullptr);
    if (!indices) return false;
    walls::shuffle(indices, n, uint64_t(seed), last);
    env->ReleaseIntArrayElements(order, indices, 0);
    return true;
}

#include "system/monitor.h"
RUNTIME(void, ResourceReader_sample)(JNIEnv* env, jclass, jlongArray state, jlong rx, jlong tx,
        jlong available, jlong ram, jlong freeDisk, jlong disk) {
    if (!state || env->GetArrayLength(state) < monitor::Count) return;
    jlong a[monitor::Count];
    env->GetLongArrayRegion(state,0,monitor::Count,a);
    if (env->ExceptionCheck()) return;
    char stat[512]{};
    monitor::load("/proc/stat",stat,sizeof(stat));
    monitor::sample(a,monitor::millis(CLOCK_MONOTONIC),monitor::millis(CLOCK_PROCESS_CPUTIME_ID),
                    int(sysconf(_SC_NPROCESSORS_ONLN)),stat,rx,tx,available,ram,freeDisk,disk);
    int64_t zone = a[monitor::Zone];
    a[monitor::Temperature] = monitor::temperature(zone);
    a[monitor::Zone] = zone;
    env->SetLongArrayRegion(state,0,monitor::Count,a);
}

RUNTIME(jint, ResourceReader_tasks)(JNIEnv* env, jclass, jbyteArray dump, jint size,
        jobjectArray names, jintArray percent) {
    if (!dump || !names || !percent || env->GetArrayLength(names)<3 || env->GetArrayLength(percent)<3 ||
        size<1 || size>65536 || size>env->GetArrayLength(dump)) return -1;
    auto data = static_cast<char*>(malloc(size_t(size)+1));
    if (!data) return -1;
    env->GetByteArrayRegion(dump,0,size,reinterpret_cast<jbyte*>(data));
    if (env->ExceptionCheck()) { free(data); return -1; }
    data[size] = 0;
    monitor::Tasks t;
    t.parse(data);
    free(data);
    for (int i=0; i<3; ++i) {
        jchar chars[96];
        int n = filenames::decode(t.name[i],int(strlen(t.name[i])),chars);
        jstring s = n>0 ? env->NewString(chars,n) : nullptr;
        if (env->ExceptionCheck()) return -1;
        env->SetObjectArrayElement(names,i,s);
        if (s) env->DeleteLocalRef(s);
        if (env->ExceptionCheck()) return -1;
    }
    env->SetIntArrayRegion(percent,0,3,t.percent);
    return t.total;
}

#include "storage/inspection.h"

RUNTIME(jboolean, StorageReport_scan0)(JNIEnv* env, jobject receiver, jbyteArray path,
        jboolean junk, jlong now, jlongArray stats) {
    using namespace inspection;
    constexpr int fields = 2*Groups+2;
    if (!path || !stats || env->GetArrayLength(stats)<fields) return false;
    int n=env->GetArrayLength(path);
    if (n<2 || n>=Path) return false;
    char root[Path];
    env->GetByteArrayRegion(path,0,n,reinterpret_cast<jbyte*>(root));
    if (env->ExceptionCheck() || memchr(root,0,n)) return false;
    root[n]=0;
    jclass type=env->GetObjectClass(receiver);
    if (!type) return false;
    jmethodID cancel=env->GetMethodID(type,"stopped","()Z");
    if (!cancel) return false;
    jmethodID absent=env->GetMethodID(type,"absent","(Ljava/lang/String;)Z");
    if (!absent) return false;
    jmethodID emit=env->GetMethodID(type,"entry","(ILjava/lang/String;JLjava/lang/String;)V");
    if (!emit) return false;
    auto stop = [&]() {
        if (env->ExceptionCheck()) return true;
        bool interrupted=env->CallBooleanMethod(receiver,cancel);
        return env->ExceptionCheck() || interrupted;
    };
    jchar chars[Path];
    auto str = [&](const char* value)->jstring {
        if (!value) return nullptr;
        int len=filenames::decode(value,int(strlen(value)),chars);
        return len>0 ? env->NewString(chars,len) : nullptr;
    };
    auto missing = [&](const char* name) {
        if (env->ExceptionCheck()) return false;
        jstring s=str(name);
        if (!s) return false;
        bool result=env->CallBooleanMethod(receiver,absent,s);
        bool failed=env->ExceptionCheck();
        env->DeleteLocalRef(s);
        return result && !failed;
    };
    Scan scan(junk,now);
    if (!scan.run(root,stop,missing)) return false;
    jlong counters[fields]{};
    for (int k=0; k<Apps; ++k) {
        const Bucket& b=scan.group[k];
        counters[k]=b.bytes;
        counters[Groups+k]=b.count;
        for (int i=0; i<b.kept; ++i) {
            if (stop()) return false;
            const Match& row=b.rows[i];
            jstring file=str(row.file);
            if (!file) return false;
            jstring other=str(row.original);
            if (env->ExceptionCheck()) return false;
            env->CallVoidMethod(receiver,emit,k,file,jlong(row.size),other);
            bool failed=env->ExceptionCheck();
            env->DeleteLocalRef(file);
            if (other) env->DeleteLocalRef(other);
            if (failed) return false;
        }
    }
    counters[2*Groups]=scan.skipped;
    counters[2*Groups+1]=scan.copies && scan.copies->limited;
    env->SetLongArrayRegion(stats,0,fields,counters);
    return !env->ExceptionCheck();
}

RUNTIME(void, StorageReport_review0)(JNIEnv* env, jobject, jstring pkg, jboolean disabledUpdate,
                                     jlong apk, jlong data, jlong cache, jlongArray out) {
    constexpr int count = inspection::Groups - inspection::AppCache;
    if (!pkg || !out || env->GetArrayLength(out) != count) return;
    const char* name = env->GetStringUTFChars(pkg, nullptr);
    if (!name) return;
    jlong sizes[count]{};
    inspection::review(name, disabledUpdate, apk, data, cache, sizes);
    env->ReleaseStringUTFChars(pkg, name);
    env->SetLongArrayRegion(out, 0, count, sizes);
}

RUNTIME(jlong, StorageReport_chart0)(JNIEnv* env, jobject, jlongArray stats, jboolean junk,
        jlong total, jlong available, jfloatArray arcs) {
    constexpr int N = inspection::Groups;
    if (!stats || env->GetArrayLength(stats)<N || !arcs || env->GetArrayLength(arcs)<N+1) return 0;
    jlong values[N];
    jfloat degrees[N+1];
    env->GetLongArrayRegion(stats,0,N,values);
    if (env->ExceptionCheck()) return 0;
    int64_t display = inspection::chart(values, junk, total, available, degrees);
    env->SetFloatArrayRegion(arcs,0,N+1,degrees);
    return display;
}

#include "home/home_features.h"
#include "graphics/glass_lens.h"

RUNTIME(jboolean, GlassLens_render0)(JNIEnv* env, jclass, jintArray buffer, jint sw, jint sh,
        jint tw, jint th, jint screenW, jint screenH, jint left, jint top, jint width, jint height,
        jfloat radius, jfloat lens) {
    if (!buffer) return false;
    int length = env->GetArrayLength(buffer);
    auto* pixels = static_cast<jint*>(env->GetPrimitiveArrayCritical(buffer, nullptr));
    if (!pixels) return false;
    bool ok = glass::render(pixels, length, sw, sh, tw, th, screenW, screenH, left, top,
                            width, height, radius, lens);
    env->ReleasePrimitiveArrayCritical(buffer, pixels, 0);
    return ok;
}

RUNTIME(jint, HomePlan_signals0)(JNIEnv*, jclass, jint previous, jboolean apps, jboolean hdmi) {
    return tiles::signals(previous, apps, hdmi);
}

RUNTIME(jint, HomePlan_indicator0)(JNIEnv*, jclass, jint importance, jint playback) {
    return tiles::indicator(importance, playback);
}

RUNTIME(jint, HomePlan_hdmi0)(JNIEnv*, jclass, jint state) {
    return tiles::hdmi(state);
}

RUNTIME(jintArray, HomePlan_layout0)(JNIEnv* env, jclass, jint op, jint size, jint anchor, jint item, jint children) {
    jint indices[tiles::Max * 2];
    int n = tiles::layout(indices, op, size, anchor, item, children);
    if (!n) return nullptr;
    auto result = env->NewIntArray(n);
    if (result) env->SetIntArrayRegion(result, 0, n, indices);
    return result;
}

RUNTIME(jint, HomePlan_next0)(JNIEnv*, jclass, jint i, jint n, jint key) {
    return tiles::next(i, n, key);
}

RUNTIME(jbooleanArray, HomePlan_running0)(JNIEnv* env, jclass, jstring list, jobjectArray names) {
    if (!list || !names) return nullptr;
    int size = env->GetStringLength(list), count = env->GetArrayLength(names);
    if (size > 131072 || count > tiles::Max) return nullptr;
    Chars lines(env, list);
    if (!lines.value) return nullptr;
    jboolean found[tiles::Max] = {};
    for (int i = 0; i < count; ++i) {
        auto name = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        if (env->ExceptionCheck()) return nullptr;
        if (!name) continue;
        {
            Chars key(env, name);
            if (!key.value) return nullptr;
            found[i] = tiles::running(lines.value, size, key.value, env->GetStringLength(name));
        }
        env->DeleteLocalRef(name);
    }
    auto result = env->NewBooleanArray(count);
    if (result && count) env->SetBooleanArrayRegion(result, 0, count, found);
    return result;
}

RUNTIME(void, HomePlan_frame0)(JNIEnv* env, jclass, jfloatArray dest, jfloat t, jfloat x, jfloat y,
                                jfloat w, jfloat h, jfloat width, jfloat height) {
    if (!dest || env->GetArrayLength(dest) < 6) return;
    jfloat out[6];
    tiles::frame(out, t, x, y, w, h, width, height);
    env->SetFloatArrayRegion(dest, 0, 6, out);
}

RUNTIME(jint, HomePlan_extract0)(JNIEnv* env, jclass, jbyteArray data, jint length, jint user) {
    if (!data || length < 1 || length > 65536 || user < 0 || length > env->GetArrayLength(data)) return 0;
    auto* buf = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(data, nullptr));
    if (!buf) return 0;
    int n = tiles::extract(buf, length, user);
    env->ReleasePrimitiveArrayCritical(data, buf, 0);
    return n;
}
