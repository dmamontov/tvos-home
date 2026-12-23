#include <jni.h>
#include "system/profiles.h"
#include "catalog/viewers.h"
#include "catalog/families.h"
#include "catalog/sections.h"
#include "system/display.h"
#include "media/watch_writer.h"
#include "home/scene.h"
#include "catalog/content.h"
#include "media/captions.h"
#include "catalog/shelf.h"
#include "catalog/feeds.h"
#include "weather/forecast.h"
#include "weather/weather_feed.h"
#include "weather/places.h"
#include "storage/cache_writer.h"
#include "storage/settings_archive.h"
#include "storage/card_writer.h"
#include "presentation/slides.h"
#include "presentation/presentation_wire.h"
#include "presentation/presentation_parts.h"
#include "presentation/page_scroll.h"
#include "catalog/cloud.h"
#include "storage/metadata_writer.h"
#include "system/remote.h"
#include "catalog/stremio.h"

#define LOGIC(result, name) extern "C" JNIEXPORT result JNICALL Java_com_dmamontov_tvoshome_##name

namespace {
using text::View;

// The VM owns the input, never share a pointer between calls or retain JNI handles.
struct Input {
    JNIEnv* env;
    jstring ref;
    View view{};
    Input(JNIEnv* env, jstring s, int max) : env(env), ref(s) {
        if (!s || env->ExceptionCheck()) return;
        int n = env->GetStringLength(s);
        if (n <= max) view = {env->GetStringChars(s, nullptr), n};
    }
    explicit operator bool() const { return view.data != nullptr; }
    ~Input() { if (view.data) env->ReleaseStringChars(ref, view.data); }
    Input(const Input&) = delete;
    Input& operator=(const Input&) = delete;
};

// The pool lives only during one load of the TV model index. Verify collisions
// by the entire package identifier. A full bucket never changes a package name.
jstring packageName(JNIEnv* env, jobjectArray pool, View field) {
    unsigned start = profiles::slot(field);
    for (unsigned i = 0; i < 64; ++i) {
        unsigned pos = (start + i) % profiles::Pool;
        auto prev = static_cast<jstring>(env->GetObjectArrayElement(pool, pos));
        if (env->ExceptionCheck()) return nullptr;
        if (!prev) {
            jstring name = env->NewString(field.data, field.size);
            if (name) env->SetObjectArrayElement(pool, pos, name);
            return name;
        }
        if (env->GetStringLength(prev) == field.size) {
            jchar chars[256];
            env->GetStringRegion(prev, 0, field.size, chars);
            if (env->ExceptionCheck()) return nullptr;
            if (field.at(0, {chars, field.size})) return prev;
        }
        env->DeleteLocalRef(prev);
    }
    return env->NewString(field.data, field.size);
}
}

LOGIC(jobjectArray, Profiles_read0)(JNIEnv* env, jclass, jstring json, jstring current,
                                   jstring palette, jintArray info) {
    if (!info || env->GetArrayLength(info) < 2 + viewers::Limit) return nullptr;
    Input data(env, json, 8192), wanted(env, current, 8192), symbols(env, palette, 128);
    if (!data || !wanted || !symbols) return nullptr;
    viewers::Directory dir(data.view);
    if (!dir.read(wanted.view, symbols.view)) return nullptr;
    auto type = env->GetObjectClass(json);
    if (!type) return nullptr;
    auto result = env->NewObjectArray(3 * dir.count, type, nullptr);
    if (!result) return nullptr;
    jint metadata[2 + viewers::Limit] = {dir.selected, dir.fixed};
    for (int i = 0; i < dir.count; ++i) {
        const auto& p = dir.people[i];
        metadata[i + 2] = p.color;
        const View fields[] = {p.id, p.name, p.emoji};
        for (int j = 0; j < 3; ++j) {
            jstring value = env->NewString(fields[j].data, fields[j].size);
            if (!value) return nullptr;
            env->SetObjectArrayElement(result, 3*i+j, value);
            env->DeleteLocalRef(value);
            if (env->ExceptionCheck()) return nullptr;
        }
    }
    env->SetIntArrayRegion(info, 0, dir.count + 2, metadata);
    return result;
}

LOGIC(jstring, Profiles_initials0)(JNIEnv* env, jclass, jstring name) {
    Input text(env, name, 8192);
    if (!text) return nullptr;
    jchar letters[3];
    int n = viewers::initials(text.view, letters);
    return n > 0 ? env->NewString(letters, n) : nullptr;
}

// Low 32 bits select rows, high 32 bits defer unresolved rows to Android.
// Compare complete fields in place. Don't keep references across batches.
LOGIC(jlong, ModelIndex_filter0)(JNIEnv* env, jclass, jobjectArray fields, jint count,
                                 jint columns, jstring query) {
    constexpr jlong retry = -4294967296LL;
    if (!fields || count < 0 || count > 32 || (columns != 2 && columns != 3)
            || count * columns > env->GetArrayLength(fields)) return retry;
    Input needle(env, query, text::kQuery);
    if (!needle) return retry;
    uint64_t result = 0;
    jchar data[1024];
    for (int i = 0; i < count; ++i) {
        bool unknown = false;
        for (int j = 0; j < columns; ++j) {
            auto s = static_cast<jstring>(env->GetObjectArrayElement(fields, i*columns+j));
            if (!s) return retry;
            int n = env->GetStringLength(s);
            if (n > 0 && n <= 1024) env->GetStringRegion(s, 0, n, data);
            env->DeleteLocalRef(s);
            if (env->ExceptionCheck()) return retry;
            int match = n > 1024 ? -1 : profiles::filter(data, n, needle.view);
            if (match > 0) {
                result |= uint64_t(1) << i;
                unknown = false;
                break;
            }
            if (match < 0) unknown = true;
        }
        if (unknown) result |= uint64_t(1) << (32+i);
    }
    return jlong(result);
}

LOGIC(jobjectArray, ModelIndex_parse)(JNIEnv* env, jclass, jstring line, jobjectArray pool, jobjectArray header) {
    if (!pool || env->GetArrayLength(pool) != profiles::Pool ||
            !header || env->GetArrayLength(header) != 3) return nullptr;
    Input input(env, line, 16384);
    profiles::Row row;
    if (!input || !row.parse(input.view)) return nullptr;
    auto stringType = env->GetObjectClass(line);
    if (!stringType) return nullptr;
    auto result = env->NewObjectArray(row.count - 3, stringType, nullptr);
    if (!result) return nullptr;
    for (int i = 0; i < row.count; ++i) {
        View field = row.fields[i];
        jstring value = i < 3 ? env->NewString(field.data, field.size) : packageName(env, pool, field);
        if (!value || env->ExceptionCheck()) return nullptr;
        if (i < 3) env->SetObjectArrayElement(header, i, value);
        else env->SetObjectArrayElement(result, i - 3, value);
        env->DeleteLocalRef(value);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}

LOGIC(jobjectArray, ModelIndex_prepare0)(JNIEnv* env, jclass, jstring full, jstring name, jstring brands) {
    Input a(env, full, 512), b(env, name, 512), c(env, brands, 512);
    if (!a || !b || !c) return nullptr;
    auto type = env->GetObjectClass(full);
    if (!type) return nullptr;
    auto out = env->NewObjectArray(4, type, nullptr);
    if (!out) return nullptr;
    View parts[] = {a.view, b.view, c.view, b.view};
    jchar text[512];
    for (int i = 0; i < 4; ++i) {
        int count = profiles::prepare(parts[i], i < 2, i == 2, text);
        auto value = env->NewString(text, count);
        if (!value) return nullptr;
        env->SetObjectArrayElement(out, i, value);
        env->DeleteLocalRef(value);
        if (env->ExceptionCheck()) return nullptr;
    }
    return out;
}

namespace {
// Keep both the individual fields and their joined form for the two matchers.
struct ModelText {
    jchar text[1536];
    int length = 0;
    View fields[3];
    bool read(JNIEnv* env, jstring slug, jstring title, jstring meta) {
        jstring parts[] = {slug, title, meta};
        for (int i = 0; i < 3; ++i) {
            if (!parts[i]) return false;
            int size = env->GetStringLength(parts[i]);
            if (i) {
                if (length == 1536) return false;
                text[length++] = ' ';
            }
            if (size > 1536 - length) return false;
            env->GetStringRegion(parts[i], 0, size, text + length);
            if (env->ExceptionCheck()) return false;
            fields[i] = {text + length, size};
            length += size;
        }
        for (int i = 0; i < length; ++i) {
            if (text[i] > 127) return false;
            if (text[i] >= 'A' && text[i] <= 'Z') text[i] += 'a' - 'A';
        }
        return true;
    }
};
}

LOGIC(jint, ModelIndex_hardware)(JNIEnv* env, jclass, jstring slug, jstring title, jstring meta,
        jstring full, jstring model, jstring quoted, jstring parens, jstring product, jstring device,
        jstring brands, jstring tokens) {
    ModelText t;
    if (!t.read(env, slug, title, meta)) return -1;
    Input d(env, full, 512), e(env, model, 512), f(env, quoted, 512), g(env, parens, 512);
    Input h(env, product, 512), i(env, device, 512), j(env, brands, 512), k(env, tokens, 512);
    if (!d || !e || !f || !g || !h || !i || !j || !k) return -1;
    return profiles::hardware(t.fields[0],t.fields[1],t.fields[2],d.view,e.view,f.view,g.view,h.view,i.view,j.view,k.view);
}

LOGIC(jint, ModelIndex_similarity)(JNIEnv*, jclass, jint matched, jint total, jint oem, jint model,
                                  jboolean family, jint hits) {
    if (total <= 0 || total > 1000000 || matched < 0 || matched > total ||
            oem < 0 || oem > model || model > total) return INT32_MIN;
    return profiles::similarity(matched,total,oem,model,family,hits);
}

LOGIC(jboolean, PackageProfiles_types0)(JNIEnv* env, jclass, jobjectArray names, jint n, jbyteArray codes) {
    if (!names || !codes || n < 0 || n > families::Batch || n > env->GetArrayLength(names) ||
        n > env->GetArrayLength(codes)) return false;
    jbyte result[families::Batch];
    for (int i = 0; i < n; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        if (env->ExceptionCheck()) return false;
        if (!s) { result[i] = families::Generic; continue; }
        jchar data[256];
        int length = env->GetStringLength(s);
        if (length <= 256) env->GetStringRegion(s, 0, length, data);
        env->DeleteLocalRef(s);
        if (env->ExceptionCheck()) return false;
        result[i] = jbyte(length <= 256 ? families::classify({data, length}) : -1);
    }
    env->SetByteArrayRegion(codes, 0, n, result);
    return !env->ExceptionCheck();
}

LOGIC(jint, PackageProfiles_aliases0)(JNIEnv* env, jclass, jstring text, jboolean hardware) {
    Input s(env, text, 8192);
    return s ? families::aliases(s.view, hardware) : -1;
}

LOGIC(jboolean, PackageProfiles_row0)(JNIEnv* env, jclass, jbyteArray codes, jint n, jint tv,
        jstring slug, jstring title, jstring meta, jstring model, jstring device, jstring product,
        jintArray rows, jint offset) {
    if (!codes || !rows || offset < 0 || offset > env->GetArrayLength(rows) - families::Fields ||
        n < 0 || n > families::Batch || n > env->GetArrayLength(codes)) return false;
    jbyte flags[families::Batch];
    env->GetByteArrayRegion(codes, 0, n, flags);
    if (env->ExceptionCheck()) return false;
    ModelText t;
    if (!t.read(env, slug, title, meta)) return false;
    Input m(env,model,512), d(env,device,512), p(env,product,512);
    jint result[families::Fields];
    if (!m || !d || !p || !families::row(flags,n,tv,{t.text,t.length},m.view,d.view,p.view,result)) return false;
    env->SetIntArrayRegion(rows, offset, families::Fields, result);
    return !env->ExceptionCheck();
}

LOGIC(jintArray, PackageProfiles_best0)(JNIEnv* env, jclass, jintArray scores, jboolean hardware) {
    if (!scores) return nullptr;
    int n = env->GetArrayLength(scores);
    if (n > families::MaxRows) return nullptr;
    jint input[families::MaxRows], order[families::MaxRows];
    env->GetIntArrayRegion(scores, 0, n, input);
    if (env->ExceptionCheck()) return nullptr;
    int count = families::best(input,n,hardware,order);
    auto result = env->NewIntArray(count);
    if (result && count) env->SetIntArrayRegion(result,0,count,order);
    return result;
}

LOGIC(jint, Inputs_classify)(JNIEnv* env, jclass, jint type, jboolean usb, jstring id, jstring label) {
    Input a(env,id,1024), b(env,label,1024);
    return a && b ? sections::input(type,usb,a.view,b.view) : -1;
}

// The caller already trimmed the port name. Android's regex engine decides
// which non-ASCII digits and line endings match the original expression.
LOGIC(jstring, Inputs_port0)(JNIEnv* env, jclass, jstring label) {
    if (!label) return nullptr;
    int n = env->GetStringLength(label);
    if (n < 2) return label;
    if (n > 256) return nullptr;
    jchar data[257];
    env->GetStringRegion(label, 0, n, data);
    if (env->ExceptionCheck()) return nullptr;
    int split = 0;
    while (split < n && ((data[split] >= 'a' && data[split] <= 'z') ||
                         (data[split] >= 'A' && data[split] <= 'Z'))) ++split;
    if (!split || split == n) return label;
    for (int i = split; i < n; ++i) {
        if (data[i] > 127 || data[i] == '\r' || data[i] == '\n') return nullptr;
        if (!content::digit(data[i])) return label;
    }
    memmove(data + split + 1, data + split, (n - split) * sizeof(jchar));
    data[split] = ' ';
    return env->NewString(data, n + 1);
}

LOGIC(jobjectArray, PackageLists_parse0)(JNIEnv* env, jclass, jstring raw, jint mode) {
    Input input(env, raw, 65535);
    sections::PackageList list;
    if (!input || !list.parse(input.view, mode)) return nullptr;
    auto type = env->GetObjectClass(raw);
    if (!type) return nullptr;
    auto result = env->NewObjectArray(list.count, type, nullptr);
    if (!result) return nullptr;
    for (int i = 0; i < list.count; ++i) {
        auto span = list.spans[i];
        if (!span.length) continue;
        if (span.length == input.view.size) {
            env->SetObjectArrayElement(result, i, raw);
        } else {
            auto pkg = env->NewString(input.view.data + span.start, span.length);
            if (!pkg) return nullptr;
            env->SetObjectArrayElement(result, i, pkg);
            env->DeleteLocalRef(pkg);
        }
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}

LOGIC(jobjectArray, RecentOrder_merge)(JNIEnv* env, jclass, jstring recent, jstring clean, jstring own) {
    Input first(env,recent,8192), second(env,clean,8192), self(env,own,512);
    sections::Saved list;
    if (!first || !second || !self || !list.append(first.view,self.view)) return nullptr;
    int boundary = list.count;
    if (!list.append(second.view,self.view)) return nullptr;
    auto type = env->GetObjectClass(recent);
    if (!type) return nullptr;
    auto result = env->NewObjectArray(list.count+1, type, nullptr);
    if (!result) return nullptr;
    for (int i = 0; i < list.count; ++i) {
        auto item = list.items[i];
        auto pkg = env->NewString(item.data,item.size);
        if (!pkg) return nullptr;
        env->SetObjectArrayElement(result, i >= boundary ? i+1 : i, pkg);
        env->DeleteLocalRef(pkg);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}

LOGIC(jstring, News_slug0)(JNIEnv* env, jclass, jstring lower, jboolean express) {
    Input city(env, lower, content::CityLimit);
    if (!city) return nullptr;
    jchar out[content::CityLimit];
    int n = content::citySlug(city.view, express, out);
    if (n < 0) return nullptr;
    if (n == city.view.size && city.view.at(0, View{out, n})) return lower;
    return env->NewString(out, n);
}

LOGIC(jstring, News_paragraph)(JNIEnv* env, jclass, jstring source) {
    Input s(env,source,65536);
    if (!s) return nullptr;
    jchar out[260];
    int n = sections::paragraph(s.view,out);
    if (n < 0) return nullptr;
    if (s.view.size == n && s.view.at(0,{out,n})) return source;
    return env->NewString(out,n);
}

LOGIC(jlong, News_imageRange)(JNIEnv* env, jclass, jstring source) {
    Input s(env,source,65536);
    return s ? sections::image(s.view) : -1;
}

LOGIC(jint, DisplayRules_sample0)(JNIEnv*, jclass, jint w, jint h, jint tw, jint th) {
    return display::sample(w,h,tw,th);
}
LOGIC(void, DisplayRules_photo0)(JNIEnv* env, jclass, jfloatArray out, jint tag,
                                jint left, jint top, jint right, jint bottom) {
    if (!out || env->GetArrayLength(out) < 9) return;
    jfloat matrix[9];
    display::photo(matrix, tag, left, top, right, bottom);
    env->SetFloatArrayRegion(out, 0, 9, matrix);
}
LOGIC(jlong, DisplayRules_videoFit0)(JNIEnv*, jclass, jint w, jint h, jint fw, jint fh, jboolean cover) {
    return display::videoFit(w, h, fw, fh, cover);
}
LOGIC(jlong, DisplayRules_coverChoice0)(JNIEnv*, jclass, jlong art, jlong album, jlong icon) {
    return display::coverChoice(art, album, icon);
}
LOGIC(jlong, DisplayRules_typography0)(JNIEnv*, jclass, jfloat units, jint variant) {
    return display::typography(units, variant);
}
LOGIC(jint, DisplayRules_preview0)(JNIEnv*, jclass, jint w, jint h, jboolean capture) {
    if (w < 1 || h < 1 || w > 65536 || h > 65536) return 0;
    return display::preview(w,h,capture);
}
LOGIC(jint, DisplayRules_glint0)(JNIEnv* env, jclass, jfloatArray out, jint w, jint h,
                                jfloat rx, jfloat ry, jfloat fromX, jfloat fromY) {
    if (!out || env->GetArrayLength(out) < 6 || !isfinite(rx) || !isfinite(ry)
            || fabsf(rx) > 360 || fabsf(ry) > 360) return -2;
    float values[6];
    int alpha = display::glint(values, w, h, rx, ry, fromX, fromY);
    env->SetFloatArrayRegion(out, 0, alpha < 0 ? 2 : 6, values);
    return alpha;
}
LOGIC(jint, DisplayRules_shape0)(JNIEnv*, jclass, jint code) {
    return display::weatherShape(code);
}
LOGIC(jint, AudioDevices_first0)(JNIEnv*, jclass, jint first, jint focus, jint count, jint capacity) {
    if (count < 0 || capacity < 1 || focus < 0) return -1;
    return display::firstVisible(first,focus,count,capacity);
}
LOGIC(jint, AudioDevices_capacity0)(JNIEnv*, jclass, jint span, jint gaps, jint tile, jint space) {
    return display::audioCapacity(span, gaps, tile, space);
}
LOGIC(jboolean, AudioDevices_positions0)(JNIEnv* env, jclass, jintArray result, jint count,
                                        jint section, jint step) {
    if (!result || count < 0 || count > display::AudioRows || section < 0 || section > 1000000 ||
        step < 0 || step > 1000000 || env->GetArrayLength(result) < count + 4) return false;
    jint rows[4 + display::AudioRows];
    env->GetIntArrayRegion(result, 4, count, rows + 4);
    if (env->ExceptionCheck()) return false;
    display::audioRows(rows, count, section, step);
    env->SetIntArrayRegion(result, 0, count + 4, rows);
    return !env->ExceptionCheck();
}
LOGIC(jstring, DisplayRules_line0)(JNIEnv* env, jclass, jstring label, jint mode) {
    if (!label || mode < 0 || mode > 2) return nullptr;
    int n = env->GetStringLength(label);
    if (!n) return label;
    if (n > 512) return nullptr;
    jchar data[512];
    env->GetStringRegion(label, 0, n, data);
    if (env->ExceptionCheck()) return nullptr;
    bool changed;
    int length = display::line(data, n, mode, changed);
    if (length < 0) return nullptr;
    return changed ? env->NewString(data, length) : label;
}
LOGIC(jboolean, DisplayRules_stack0)(JNIEnv*, jclass, jint space, jfloat label, jfloat value,
                                    jint gap, jint compact, jint maximum) {
    return display::stack(space,label,value,gap,compact,maximum);
}
LOGIC(jlong, DisplayRules_player0)(JNIEnv*, jclass, jint w, jint h, jint bw, jint bh) {
    return display::player(w,h,bw,bh);
}
LOGIC(jlong, DisplayRules_glass0)(JNIEnv* env, jclass, jintArray colors, jboolean panel,
                                 jboolean menu, jint minBlack) {
    if (!colors || env->GetArrayLength(colors) < 16) return -1;
    jint px[16];
    env->GetIntArrayRegion(colors,0,16,px);
    if (env->ExceptionCheck()) return -1;
    return display::glass(px,panel,menu,minBlack);
}
LOGIC(jint, Weather_condition0)(JNIEnv*, jclass, jint code, jboolean day) {
    return display::weather(code,day);
}
LOGIC(jboolean, ForecastLayout_graph0)(JNIEnv* env, jclass, jintArray graph, jint hours, jint days, jboolean f) {
    if (!graph || env->GetArrayLength(graph) != 30 || hours < 0 || hours > 6 || days < 0 || days > 5) return false;
    jint data[30];
    env->GetIntArrayRegion(graph,0,30,data);
    if (env->ExceptionCheck()) return false;
    display::forecast(data,hours,days,f);
    env->SetIntArrayRegion(graph,0,30,data);
    return !env->ExceptionCheck();
}

static int watchRows(JNIEnv* env, jstring raw, jstring key, jstring pkg, jstring alias,
                     jlong cutoff, jintArray directory, int32_t* rows) {
    if (!raw || env->GetStringLength(raw) > (1 << 20)) return -1;
    Input target(env, pkg, 1024), alternate(env, alias, 1024);
    if ((pkg && !target) || (alias && !alternate)) return -1;
    jint spans[watch::DirectorySize];
    if (directory) {
        if (key || env->GetArrayLength(directory) != watch::DirectorySize) return -1;
        env->GetIntArrayRegion(directory, 0, watch::DirectorySize, spans);
        if (env->ExceptionCheck()) return -1;
        if (spans[0] >= 0) {
            // The batch binds this immutable directory to the exact string.
            jchar token[watch::RowLimit];
            return watch::Reader::selectSpans(env->GetStringLength(raw), cutoff, rows, spans,
                [&](int start, int length) {
                    if (length > watch::RowLimit) return -1;
                    env->GetStringRegion(raw, start, length, token);
                    if (env->ExceptionCheck()) return -1;
                    return watch::Reader::packageMatch({token, length}, target.view, alternate.view);
                });
        }
    }
    Input source(env, raw, 1 << 20), match(env, key, 65536);
    if (!source || (key && !match)) return -1;
    watch::Reader reader{source.view};
    int len = reader.scan(match.view, target.view, alternate.view, cutoff, rows, directory ? spans : nullptr);
    if (directory && len >= 0) {
        env->SetIntArrayRegion(directory, 0, 1 + 2 * len, spans);
        if (env->ExceptionCheck()) return -1;
    }
    return len;
}

LOGIC(jlong, WatchRules_selection0)(JNIEnv* env, jclass, jstring raw, jstring pkg,
                                    jstring alias, jlong cutoff, jintArray directory) {
    if (!directory) return -1;
    int32_t rows[watch::MaxRows * 3];
    int length = watchRows(env, raw, nullptr, pkg, alias, cutoff, directory, rows);
    return watch::selection(rows, length);
}

LOGIC(jintArray, WatchRules_index0)(JNIEnv* env, jclass, jstring raw, jstring key,
                                    jstring pkg, jstring alias, jlong cutoff, jintArray directory) {
    int32_t rows[watch::MaxRows * 3];
    int len = watchRows(env, raw, key, pkg, alias, cutoff, directory, rows);
    if (len < 0) return nullptr;
    jintArray out = env->NewIntArray(len);
    if (out && len) env->SetIntArrayRegion(out, 0, len, rows);
    return out;
}

LOGIC(jbyteArray, WatchHistory_encode0)(JNIEnv* env, jclass, jstring raw, jintArray index,
        jint exclude, jstring key, jstring pkg, jstring title, jstring sub, jstring art,
        jlong pos, jlong dur, jlong ts, jstring link) {
    if (!raw || !index) return nullptr;
    jint rows[watch::MaxRows*3];
    int len = env->GetArrayLength(index);
    if (len > watch::MaxRows*3 || len%3) return nullptr;
    if (len) env->GetIntArrayRegion(index,0,len,rows);
    Input source(env,raw,watch::Bytes::Limit);
    if (!source) return nullptr;
    cache::Writer w;
    View head{}, replacement{};
    if (key) {
        jstring fields[] = {key,pkg,title,sub,art,link};
        auto quote = [&](cache::Writer& out, int i) {
            Input field(env,fields[i],cache::Capacity);
            if (!field) return false;
            out.quote(field.view);
            return out.ok();
        };
        if (!watch::record(w,quote,pos,dur,ts)) return nullptr;
        head = {w.data,w.size};
    } else if (link) {
        Input value(env,link,cache::Capacity);
        if (!value) return nullptr;
        w.quote(value.view);
        if (!w.ok()) return nullptr;
        replacement = {w.data,w.size};
    }
    watch::Bytes bytes;
    if (!bytes.edit(source.view,rows,len,exclude,head,replacement)) return nullptr;
    jbyteArray result = env->NewByteArray(bytes.size);
    if (result) env->SetByteArrayRegion(result,0,bytes.size,reinterpret_cast<const jbyte*>(bytes.data));
    return result;
}

LOGIC(jobject, WatchHistory_row0)(JNIEnv* env, jclass cls, jstring raw, jint start,
                                  jint end, jboolean resume) {
    if (!raw || start < 0 || end <= start || end > env->GetStringLength(raw) ||
        end - start > watch::RowLimit) return nullptr;
    jchar buffer[watch::RowLimit];
    env->GetStringRegion(raw, start, end - start, buffer);
    if (env->ExceptionCheck()) return nullptr;
    watch::Reader reader{{buffer, end - start}};
    watch::Row row;
    if (reader.row({}, {}, {}, 0, nullptr, buffer, &row) < 0 || reader.pos != end - start) return nullptr;
    jmethodID make = env->GetStaticMethodID(cls, "makeRow",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
            "Ljava/lang/String;Ljava/lang/String;JJJ)Lcom/dmamontov/tvoshome/WatchHistory$Row;");
    if (!make) return nullptr;
    jvalue args[9]{};
    for (int i = resume ? 3 : 0; i < 6; ++i) {
        View field = row.strings[i];
        if (!field.size) continue;
        args[i].l = env->NewString(field.data, field.size);
        if (!args[i].l) return nullptr;
    }
    args[6].j = row.position;
    args[7].j = row.duration;
    if (!resume) args[8].j = jlong(watch::progress(row.position, row.duration, true));
    return env->CallStaticObjectMethodA(cls, make, args);
}

LOGIC(jint, WatchRules_session0)(JNIEnv* env, jclass, jlongArray out, jlong previous,
        jlong oldDuration, jlong reported, jlong duration, jint state, jlong elapsed, jfloat speed) {
    if (!out || env->GetArrayLength(out) < 2) return -1;
    jlong values[2];
    int result = watch::session(values, previous, oldDuration, reported, duration, state, elapsed, speed);
    if (result >= 0) env->SetLongArrayRegion(out, 0, 2, values);
    return result;
}

LOGIC(jlong, WatchRules_progress0)(JNIEnv*, jclass, jlong pos, jlong duration, jboolean allowZero) {
    return jlong(watch::progress(pos, duration, allowZero));
}

LOGIC(jstring, WatchRules_caption0)(JNIEnv* env, jclass, jstring prefix, jint season, jint episode,
                                   jlong minutes, jstring suffix) {
    constexpr int maxPrefix = 1024, maxSuffix = 128;
    int n = prefix ? env->GetStringLength(prefix) : 0;
    int tail = suffix ? env->GetStringLength(suffix) : 0;
    if (n > maxPrefix || tail > maxSuffix) return nullptr;
    jchar out[maxPrefix + watch::CaptionExtra + maxSuffix];
    if (n) {
        env->GetStringRegion(prefix, 0, n, out);
        if (env->ExceptionCheck()) return nullptr;
    }
    n = watch::caption(out, n, season, episode, minutes, suffix != nullptr);
    if (tail) {
        env->GetStringRegion(suffix, 0, tail, out + n);
        if (env->ExceptionCheck()) return nullptr;
    }
    return env->NewString(out, n + tail);
}

LOGIC(jint, WatchRules_priority0)(JNIEnv* env, jclass, jstring lower) {
    Input value(env, lower, 8192);
    return value ? int(watch::priority(value.view)) : -1;
}

LOGIC(jint, SceneGeometry_fade0)(JNIEnv*, jclass, jfloat progress, jint before, jboolean covered) {
    return scene::fade(progress, before, covered);
}

LOGIC(jlong, SceneGeometry_slide0)(JNIEnv*, jclass, jfloat start, jfloat end, jfloat fraction,
        jfloat before, jboolean single, jboolean art, jboolean ambient, jint photos, jint grids) {
    return scene::slide(start, end, fraction, before, single, art, ambient, photos, grids);
}

LOGIC(jboolean, SceneGeometry_fadePlan0)(JNIEnv* env, jclass, jintArray dest,
        jint photos, jint grids) {
    if (!dest || photos < 3 || grids < 2 || photos > scene::MaxLevels || grids > scene::MaxLevels
            || env->GetArrayLength(dest) < 3 * photos + grids) return false;
    jint plan[4 * scene::MaxLevels];
    scene::fadePlan(plan, photos, grids);
    env->SetIntArrayRegion(dest, 0, 3 * photos + grids, plan);
    return !env->ExceptionCheck();
}

LOGIC(jboolean, SceneGeometry_wallpaper0)(JNIEnv* env, jclass, jfloatArray dest,
        jint sw, jint sh, jint w, jint h, jboolean cover) {
    if (!dest || env->GetArrayLength(dest) < 4 || sw <= 0 || sh <= 0 || w <= 0 || h <= 0)
        return false;
    float bounds[4];
    scene::wallpaper(bounds, sw, sh, w, h, cover);
    env->SetFloatArrayRegion(dest, 0, 4, bounds);
    return true;
}

LOGIC(jint, IconEdit_move0)(JNIEnv* env, jclass, jfloatArray state, jint action,
        jint colors, jboolean rounded, jint sw, jint sh, jint w, jint h) {
    if (!state || env->GetArrayLength(state) < 8) return -1;
    float frame[8];
    env->GetFloatArrayRegion(state, 0, 4, frame);
    if (env->ExceptionCheck()) return -1;
    int changed = scene::editIcon(frame, action, colors, rounded, sw, sh, w, h);
    if (changed > 0) env->SetFloatArrayRegion(state, 0, 8, frame);
    return changed;
}

LOGIC(jlong, SceneGeometry_crop0)(JNIEnv*, jclass, jint bw, jint bh, jint w, jint h) {
    if (bw <= 0 || bh <= 0 || bw > 65535 || bh > 65535 || w <= 0 || h <= 0) return 0;
    return jlong(scene::crop(bw, bh, w, h));
}

LOGIC(void, SceneGeometry_clock0)(JNIEnv* env, jclass, jfloatArray dest, jint width, jfloat u,
        jint mode, jboolean customRight, jfloat dateTop, jfloat clockTop, jfloat dateLeft,
        jfloat clockLeft, jfloat pixels, jint digitTop, jfloat advance, jint digits,
        jint style, jfloat greeting, jfloat date) {
    const int count = dest ? env->GetArrayLength(dest) : 0;
    if (count < 10) return;
    float out[scene::ClockFields];
    scene::clock(out, width, u, mode, customRight, dateTop, clockTop, dateLeft, clockLeft,
                 pixels, digitTop, advance, digits, style, greeting, date);
    env->SetFloatArrayRegion(dest, 0, count < scene::ClockFields ? 10 : scene::ClockFields, out);
}

LOGIC(jlong, SceneClock_key0)(JNIEnv*, jclass, jlong now, jint offset) {
    return scene::clockKey(now, offset);
}

LOGIC(jstring, SceneGeometry_time0)(JNIEnv* env, jclass, jint hour, jint minute, jboolean full) {
    if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return nullptr;
    if (!full) hour = (hour + 11) % 12 + 1;
    jchar chars[5] = {jchar('0' + hour / 10), jchar('0' + hour % 10), ':',
                      jchar('0' + minute / 10), jchar('0' + minute % 10)};
    int first = !full && hour < 10 ? 1 : 0;
    return env->NewString(chars + first, 5 - first);
}

LOGIC(jint, WeatherFeed_places0)(JNIEnv* env, jclass, jstring json, jobjectArray labels,
                                jdoubleArray coordinates) {
    if (!labels || !coordinates || env->GetArrayLength(labels) < places::Limit * 2 ||
            env->GetArrayLength(coordinates) < places::Limit * 2) return -1;
    Input text(env, json, places::MaxChars);
    if (!text) return -1;
    places::Reader reader(text.view);
    if (!reader.read()) return -1;
    jchar tmp[places::Detail];
    for (int i = 0; i < reader.count * 2; ++i) {
        View part = (i & 1) ? reader.detail(i / 2, tmp) : reader.labels[i / 2][0];
        if (!part.size) continue;
        auto value = env->NewString(part.data, part.size);
        if (!value) return -1;
        env->SetObjectArrayElement(labels, i, value);
        env->DeleteLocalRef(value);
        if (env->ExceptionCheck()) return -1;
    }
    if (reader.count) env->SetDoubleArrayRegion(coordinates, 0, 2 * reader.count, reader.values);
    return reader.count;
}

LOGIC(jlongArray, WeatherFeed_read0)(JNIEnv* env, jclass, jstring json, jint source, jboolean f,
                                      jlong now, jobjectArray labels) {
    if (!labels || env->GetArrayLength(labels) < weather::MaxDays + 1) return nullptr;
    Input text(env, json, weather::MaxChars);
    if (!text) return nullptr;
    weather::Reader reader(text.view, f, now);
    if (!reader.read(source)) return nullptr;
    const int hours = int(reader.values[weather::Hours]);
    const int days = int(reader.values[weather::Days]);
    const int samples = int(reader.values[weather::Samples]);
    for (int i = 0; i <= days; ++i) {
        View s = reader.labels[i];
        if (!s.data) continue;
        jstring str = env->NewString(s.data, s.size);
        if (!str) return nullptr;
        env->SetObjectArrayElement(labels, i, str);
        env->DeleteLocalRef(str);
        if (env->ExceptionCheck()) return nullptr;
    }
    // MET samples first for direct reuse by ForecastDays, then hours, days
    // and a fixed-size trailer. Only bounded copies while the array is pinned.
    static_assert(sizeof(jlong) == sizeof(int64_t));
    int start = 3*samples, daily = start + 4*hours, trailer = daily + 4*days;
    jlongArray out = env->NewLongArray(trailer + weather::HeaderSize);
    if (!out) return nullptr;
    auto* data = static_cast<jlong*>(env->GetPrimitiveArrayCritical(out,nullptr));
    if (!data) return nullptr;
    if (samples) memcpy(data,reader.samples,start*sizeof(jlong));
    memcpy(data+start,reader.values+weather::HeaderSize,4*hours*sizeof(jlong));
    memcpy(data+daily,reader.values+weather::HeaderSize+4*weather::MaxHours,4*days*sizeof(jlong));
    memcpy(data+trailer,reader.values,weather::HeaderSize*sizeof(jlong));
    env->ReleasePrimitiveArrayCritical(out,data,0);
    return out;
}

LOGIC(jint, ForecastDays_group0)(JNIEnv* env, jclass, jlongArray rows, jint count, jintArray result) {
    if (!rows || !result || count <= 0 || count > forecast::MaxSamples ||
            env->GetArrayLength(rows) < 3 * count) return -1;
    jint output[4 * forecast::MaxGroups];
    auto* input = static_cast<jlong*>(env->GetPrimitiveArrayCritical(rows,nullptr));
    if (!input) return -1;
    int n = forecast::group(input, count, output);
    env->ReleasePrimitiveArrayCritical(rows,input,JNI_ABORT);
    if (n < 0 || env->GetArrayLength(result) < n * 4) return -1;
    env->SetIntArrayRegion(result, 0, n * 4, output);
    return n;
}

LOGIC(jstring, ForecastCache_encode0)(JNIEnv* env, jclass, jlongArray values, jobjectArray labels) {
    if (!values || !labels) return nullptr;
    int count = env->GetArrayLength(values);
    if (count < forecast::HeaderSize || count > cache::MaxValues) return nullptr;
    jlong v[cache::MaxValues];
    env->GetLongArrayRegion(values,0,count,v);
    if (env->ExceptionCheck()) return nullptr;
    cache::Writer writer;
    bool ok = cache::forecastJson(writer,v,count,env->GetArrayLength(labels),[&](cache::Writer& out,int i) {
        auto str = static_cast<jstring>(env->GetObjectArrayElement(labels,i));
        if (!str) return false;
        {
            Input label(env,str,1024);
            if (!label) return false;
            out.quote(label.view);
        }
        env->DeleteLocalRef(str);
        return out.ok();
    });
    return ok ? env->NewString(writer.data,writer.size) : nullptr;
}

LOGIC(jlong, QueryHistory_lengths0)(JNIEnv* env, jclass, jstring json) {
    Input src(env,json,cache::Capacity);
    return src ? jlong(cache::Queries::lengths(src.view)) : -1;
}

LOGIC(jstring, QueryHistory_prepend0)(JNIEnv* env, jclass, jstring json, jstring query) {
    Input src(env,json,cache::Capacity), q(env,query,cache::Capacity);
    if (!src || !q) return nullptr;
    cache::Queries list(src.view);
    cache::Writer writer;
    return list.read() && list.prepend(q.view,writer) ? env->NewString(writer.data,writer.size) : nullptr;
}

LOGIC(jboolean, ForecastCache_decode0)(JNIEnv* env, jclass, jstring json, jlong since,
        jstring today, jlongArray values, jobjectArray labels) {
    if (!values || !labels || env->GetArrayLength(values) != forecast::Values ||
            env->GetArrayLength(labels) != forecast::Labels) return false;
    Input raw(env, json, forecast::MaxChars);
    Input day(env, today, 16);
    if (!raw || !day) return false;
    forecast::Reader reader(raw.view);
    if (!reader.read(since, day.view)) return false;
    for (int i = 0; i < 3 + reader.data[forecast::DayCount]; ++i) {
        View v = reader.labels[i];
        jstring str = env->NewString(v.data, v.size);
        if (!str) return false;
        env->SetObjectArrayElement(labels, i, str);
        env->DeleteLocalRef(str);
        if (env->ExceptionCheck()) return false;
    }
    jlong output[forecast::Values];
    static_assert(sizeof(output) == sizeof(reader.data));
    memcpy(output, reader.data, sizeof(output));
    env->SetLongArrayRegion(values, 0, forecast::Values, output);
    return !env->ExceptionCheck();
}

namespace {
// Row callbacks have primitive arguments followed by strings. Each string
// is copied while the input and this row's unescape buffer are still live.
template<size_t M, size_t N>
bool feedRow(JNIEnv* env, jobject sink, jmethodID method, jvalue (&args)[M], const View (&fields)[N]) {
    static_assert(M >= N);
    if (env->PushLocalFrame(N) < 0) return false;
    for (size_t i = 0; i < N; ++i) {
        View field = fields[i];
        if (!field.data) continue;
        args[M-N+i].l = env->NewString(field.data,field.size);
        if (!args[M-N+i].l) {
            env->PopLocalFrame(nullptr);
            return false;
        }
    }
    env->CallVoidMethodA(sink, method, args);
    bool ok = !env->ExceptionCheck();
    env->PopLocalFrame(nullptr);
    return ok;
}
}

LOGIC(jboolean, SearchRows_read0)(JNIEnv* env, jobject sink, jstring json, jboolean catalog, jboolean series) {
    Input src(env,json,feeds::MaxChars);
    if (!src) return false;
    jclass cls = env->GetObjectClass(sink);
    if (!cls) return false;
    jmethodID title = env->GetMethodID(cls,"title",
            "(ZDLjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
            "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (!title) return false;
    jmethodID offer = env->GetMethodID(cls,"offer",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
            "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (!offer) return false;
    return feeds::Reader(src.view).titles(catalog,series,[&](const feeds::Card& row,bool tv) {
        jvalue args[2+feeds::FieldCount]{};
        args[0].z = tv;
        args[1].d = row.rating;
        return feedRow(env,sink,title,args,row.fields);
    },[&](const feeds::Offer& entry) {
        jvalue args[feeds::OfferFields]{};
        return feedRow(env,sink,offer,args,entry.fields);
    });
}

LOGIC(jint, FeedRows_read0)(JNIEnv* env, jobject sink, jstring json, jint source, jboolean tv,
        jstring service, jintArray genres, jintArray sizes, jint pools, jlong seed) {
    if (!sizes || pools < 0 || pools >= shelf::MaxSources || env->GetArrayLength(sizes) < pools)
        return -1;
    int n = genres ? env->GetArrayLength(genres) : 0;
    if (n > feeds::MaxGenres) return -1;
    jint ids[feeds::MaxGenres], previous[shelf::MaxSources];
    if (n) env->GetIntArrayRegion(genres, 0, n, ids);
    if (pools) env->GetIntArrayRegion(sizes, 0, pools, previous);
    if (env->ExceptionCheck()) return -1;
    Input src(env, json, feeds::MaxChars), wanted(env, service, 128);
    if (!src || !wanted) return -1;
    jclass cls = env->GetObjectClass(sink);
    if (!cls) return -1;
    jmethodID add = env->GetMethodID(cls, "append",
            "(IIDIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
            "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (!add) return -1;
    feeds::SourceInfo info{source, tv != 0, wanted.view, ids, n};
    return feeds::Reader(src.view).read(info, previous, pools, seed, [&](int slot, const feeds::Card& row) {
        jvalue args[5 + feeds::FieldCount]{};
        args[0].i = slot;
        args[1].i = row.id;
        args[2].d = row.rating;
        args[3].i = row.genres[0];
        args[4].i = row.genres[1];
        return feedRow(env,sink,add,args,row.fields);
    });
}

LOGIC(jobject, FeedRows_genres0)(JNIEnv* env, jclass, jstring json) {
    Input src(env, json, feeds::GenreChars);
    if (!src) return nullptr;
    feeds::Genres table(src.view);
    if (!table.read()) return nullptr;
    jclass type = env->FindClass("com/dmamontov/tvoshome/FeedRows$Genres");
    if (!type) return nullptr;
    jmethodID ctor = env->GetMethodID(type, "<init>", "([I[Ljava/lang/String;)V");
    if (!ctor) return nullptr;
    jintArray ids = env->NewIntArray(table.count);
    if (!ids) return nullptr;
    if (table.count) env->SetIntArrayRegion(ids, 0, table.count, table.ids);
    if (env->ExceptionCheck()) return nullptr;
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;
    jobjectArray names = env->NewObjectArray(table.count, stringClass, nullptr);
    if (!names) return nullptr;
    uint16_t scratch[feeds::GenreName];
    for (int i = 0; i < table.count; ++i) {
        View label = table.label(i, scratch);
        jstring name = env->NewString(label.data, label.size);
        if (!name) return nullptr;
        env->SetObjectArrayElement(names, i, name);
        env->DeleteLocalRef(name);
        if (env->ExceptionCheck()) return nullptr;
    }
    return env->NewObject(type, ctor, ids, names);
}

LOGIC(jstring, FeedRows_logo0)(JNIEnv* env, jclass, jstring json) {
    Input src(env, json, feeds::MaxChars);
    if (!src) return nullptr;
    feeds::Reader reader(src.view);
    View logo{};
    if (!reader.logo(logo)) return nullptr;
    return env->NewString(logo.data, logo.size);
}

namespace {
struct CardStrings {
    JNIEnv* env;
    jobjectArray fields;

    template<class Use>
    bool operator()(int i,Use use) const {
        auto str = static_cast<jstring>(env->GetObjectArrayElement(fields,i));
        if (!str) return !env->ExceptionCheck() && use(View{});
        bool ok;
        {
            Input text(env,str,cache::Capacity);
            ok = text && use(text.view);
        }
        env->DeleteLocalRef(str);
        return ok;
    }
};

template<int Numbers, int Strings>
int cardValues(JNIEnv* env,jlongArray source,jobjectArray strings,jlong* dest) {
    if (!source || !strings) return -1;
    int n = env->GetArrayLength(source);
    if (n > Numbers*cards::MaxRows || n%Numbers ||
        env->GetArrayLength(strings) != n/Numbers*Strings) return -1;
    if (n) env->GetLongArrayRegion(source,0,n,dest);
    return env->ExceptionCheck() ? -1 : n/Numbers;
}
}

LOGIC(jbyteArray, CardWriter_shelf0)(JNIEnv* env, jclass, jlongArray source, jobjectArray fields) {
    jlong values[cards::MaxRows*cards::ShelfNumbers];
    int count = cardValues<cards::ShelfNumbers,cards::ShelfStrings>(env,source,fields,values);
    cards::File file;
    if (count < 0 || !file.shelf(values,count,CardStrings{env,fields})) return nullptr;
    jbyteArray result = env->NewByteArray(file.size);
    if (result) env->SetByteArrayRegion(result,0,file.size,reinterpret_cast<const jbyte*>(file.data));
    return result;
}

LOGIC(jstring, CardWriter_cloud0)(JNIEnv* env, jclass, jlongArray source, jobjectArray fields) {
    jlong values[cards::MaxRows*cards::CloudNumbers];
    int count = cardValues<cards::CloudNumbers,cards::CloudStrings>(env,source,fields,values);
    cache::Writer out;
    if (count < 0 || !cards::cloud(out,values,count,CardStrings{env,fields})) return nullptr;
    return env->NewString(out.data,out.size);
}

LOGIC(jstring, SettingsArchive_write0)(JNIEnv* env, jclass, jlongArray rows, jint count,
                                      jobjectArray labels, jint used) {
    if (!rows || !labels || count < 1 || count > settings_archive::MaxRows ||
        used < count || used > settings_archive::MaxLabels ||
        env->GetArrayLength(rows) < count * 2 || env->GetArrayLength(labels) < used) return nullptr;
    jlong values[2 * settings_archive::MaxRows];
    env->GetLongArrayRegion(rows, 0, count * 2, values);
    cache::Writer out;
    if (env->ExceptionCheck() ||
        !settings_archive::write(out, values, count, used, CardStrings{env, labels})) return nullptr;
    return env->NewString(out.data, out.size);
}

LOGIC(jboolean, SettingsArchive_read0)(JNIEnv* env, jobject sink, jstring json) {
    Input src(env, json, settings_archive::MaxChars);
    if (!src) return false;
    auto type = env->GetObjectClass(sink);
    if (!type) return false;
    auto method = env->GetMethodID(type, "accept", "(ILjava/lang/String;JLjava/lang/String;)Z");
    if (!method) return false;
    return settings_archive::Reader(src.view).read([&](settings_archive::Type tag, View key,
                                                       int64_t number, View label) {
        auto name = key.data ? env->NewString(key.data, key.size) : nullptr;
        if (key.data && !name) return false;
        auto text = label.data ? env->NewString(label.data, label.size) : nullptr;
        if (label.data && !text) {
            if (name) env->DeleteLocalRef(name);
            return false;
        }
        jboolean ok = env->CallBooleanMethod(sink, method, jint(tag), name, jlong(number), text);
        bool failed = env->ExceptionCheck();
        if (text) env->DeleteLocalRef(text);
        if (name) env->DeleteLocalRef(name);
        return !failed && ok;
    });
}

LOGIC(jboolean, present_SlideCodec_read0)(JNIEnv* env, jobject sink, jstring json) {
    Input text(env, json, slides::MaxChars);
    if (!text) return false;
    jclass cls = env->GetObjectClass(sink);
    if (!cls) return false;
    jmethodID method = env->GetMethodID(cls, "append",
            "(IIIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (!method) return false;
    return slides::Reader(text.view).read([&](const slides::Slide& slide) {
        jvalue args[slides::Numbers + slides::Labels]{};
        for (int i = 0; i < slides::Numbers; ++i) args[i].i = slide.values[i];
        return feedRow(env, sink, method, args, slide.labels);
    });
}

namespace {
int slideValues(JNIEnv* env, jintArray input, jobjectArray labels, jint* values) {
    if (!input || !labels) return -1;
    int n = env->GetArrayLength(input);
    if (n > slides::Limit * slides::Numbers || n % slides::Numbers ||
            env->GetArrayLength(labels) != n / slides::Numbers * slides::Labels) return -1;
    if (n) env->GetIntArrayRegion(input, 0, n, values);
    return env->ExceptionCheck() ? -1 : n / slides::Numbers;
}

jbyteArray responseBytes(JNIEnv* env, const cards::File& bytes) {
    auto result = env->NewByteArray(bytes.size);
    if (result) env->SetByteArrayRegion(result, 0, bytes.size, reinterpret_cast<const jbyte*>(bytes.data));
    return result;
}
}

LOGIC(jstring, present_SlideCodec_write0)(JNIEnv* env, jclass, jintArray input, jobjectArray labels) {
    jint values[slides::Limit * slides::Numbers];
    int count = slideValues(env, input, labels, values);
    cache::Writer out;
    if (count < 0 || !slides::write(out, values, count, CardStrings{env, labels})) return nullptr;
    return env->NewString(out.data, out.size);
}

LOGIC(jlong, present_PresentationWire_fields0)(JNIEnv* env, jclass, jstring headers) {
    Input data(env, headers, presentation::Disposition::Limit);
    return data ? presentation::Disposition::fields(data.view) : -1;
}

LOGIC(jobjectArray, present_PresentationWire_name0)(JNIEnv* env, jclass, jstring id,
                                                   jstring original, jstring mime) {
    Input key(env, id, 64), src(env, original, presentation::UploadName::Limit);
    presentation::UploadName name;
    if (!key || !src || !name.make(key.view, src.view)) return nullptr;
    jclass type = env->GetObjectClass(id);
    if (!type) return nullptr;
    auto out = env->NewObjectArray(3, type, nullptr);
    if (!out) return nullptr;
    // All generated strings are ASCII. A supplied MIME type stays untouched.
    const char* parts[] = {name.display, name.stored, name.type};
    for (int i = 0; i < 3; ++i) {
        auto part = i == 2 && mime ? mime : env->NewStringUTF(parts[i]);
        if (!part) return nullptr;
        env->SetObjectArrayElement(out, i, part);
        if (env->ExceptionCheck()) return nullptr;
    }
    return out;
}

LOGIC(jlong, present_PageScroll_step0)(JNIEnv* env, jclass, jdoubleArray state,
                                      jstring result, jint seconds, jint pause) {
    using namespace page_scroll;
    if (!state || !result || env->GetArrayLength(state) < Size) return Fallback;
    int n = env->GetStringLength(result);
    if (n < 2 || n > MaxChars) return Fallback;
    jchar chars[MaxChars];
    env->GetStringRegion(result, 0, n, chars);
    if (env->ExceptionCheck()) return Fallback;
    jdouble data[Size];
    env->GetDoubleArrayRegion(state, 0, Size, data);
    if (env->ExceptionCheck()) return Fallback;
    int64_t action = Reply({chars, n}).step(data, seconds, pause);
    if (action != Fallback) env->SetDoubleArrayRegion(state, 0, Size, data);
    return action;
}

LOGIC(jboolean, present_SlideCodec_validate0)(JNIEnv* env, jclass, jintArray input, jobjectArray labels) {
    jint values[slides::Limit * slides::Numbers];
    int count = slideValues(env, input, labels, values);
    if (count < 0 || !slides::validate(values, count, CardStrings{env, labels})) return false;
    if (count) env->SetIntArrayRegion(input, 0, count, values);
    return !env->ExceptionCheck();
}

LOGIC(jbyteArray, present_PresentationWire_playback0)(JNIEnv* env, jclass, jboolean available,
                                                      jint index, jint total, jobjectArray labels) {
    if (!labels || env->GetArrayLength(labels) != presentation::StatusLabels) return nullptr;
    cards::File bytes;
    if (!presentation::playback(bytes, available, index, total, CardStrings{env, labels})) return nullptr;
    return responseBytes(env, bytes);
}

LOGIC(jbyteArray, present_PresentationWire_media0)(JNIEnv* env, jclass, jlongArray input,
                                                  jobjectArray labels, jint count, jboolean comma) {
    if (!input || !labels || count < 1 || count > presentation::MediaLimit ||
        env->GetArrayLength(input) < 2 * count ||
        env->GetArrayLength(labels) < presentation::MediaLabels * count) return nullptr;
    jlong numbers[2 * presentation::MediaLimit];
    env->GetLongArrayRegion(input, 0, 2 * count, numbers);
    cards::File bytes;
    if (env->ExceptionCheck() ||
        !presentation::media(bytes, numbers, count, comma, CardStrings{env, labels})) return nullptr;
    return responseBytes(env, bytes);
}

LOGIC(jbyteArray, present_PresentationWire_playlist0)(JNIEnv* env, jclass, jintArray input,
        jobjectArray labels, jstring id, jstring name, jlong created, jlong updated,
        jboolean active, jboolean plural) {
    jint values[slides::Limit * slides::Numbers];
    int count = slideValues(env, input, labels, values);
    if (count < 0) return nullptr;
    Input key(env, id, cache::Capacity), title(env, name, cache::Capacity);
    cards::File bytes;
    if ((id && !key) || (name && !title) ||
        !presentation::playlist(bytes, values, count, CardStrings{env, labels}, key.view,
                                title.view, created, updated, active, plural)) return nullptr;
    return responseBytes(env, bytes);
}

LOGIC(jstring, Profiles_write0)(JNIEnv* env, jclass, jobjectArray fields, jintArray colors) {
    if (!fields || !colors) return nullptr;
    int count = env->GetArrayLength(colors);
    if (count > viewers::Limit || env->GetArrayLength(fields) != 3*count) return nullptr;
    jint values[viewers::Limit];
    if (count) env->GetIntArrayRegion(colors, 0, count, values);
    if (env->ExceptionCheck()) return nullptr;
    cache::Writer out;
    if (!cards::profiles(out,values,count,CardStrings{env,fields})) return nullptr;
    return env->NewString(out.data,out.size);
}

LOGIC(jlong, RemoteKeys_targetCode0)(JNIEnv* env, jclass, jstring target, jint offset) {
    if (!target || offset < 0) return INT64_MIN;
    int n = env->GetStringLength(target) - offset;
    jchar data[64];
    if (n < 1 || n > 64) return INT64_MIN;
    env->GetStringRegion(target, offset, n, data);
    return env->ExceptionCheck() ? INT64_MIN : remote::targetCode({data, n});
}

LOGIC(jstring, RemoteKeys_edit0)(JNIEnv* env, jclass, jintArray codes, jint code, jint edit) {
    if (!codes) return nullptr;
    int count = env->GetArrayLength(codes);
    if (count > remote::KeyOrder::Limit) return nullptr;
    jint values[remote::KeyOrder::Limit];
    if (count) env->GetIntArrayRegion(codes, 0, count, values);
    if (env->ExceptionCheck()) return nullptr;
    cache::Writer out;
    return remote::writeOrder(out, values, count, code, edit) ? env->NewString(out.data,out.size) : nullptr;
}

LOGIC(jboolean, ShelfArt_story0)(JNIEnv* env, jclass, jfloatArray dest, jint screenW,
        jint screenH, jint width, jint height) {
    float plan[shelf::StoryFields];
    if (!dest || env->GetArrayLength(dest) < shelf::StoryFields ||
            !shelf::story(plan, screenW, screenH, width, height)) return false;
    env->SetFloatArrayRegion(dest, 0, shelf::StoryFields, plan);
    return !env->ExceptionCheck();
}

LOGIC(jint, ShelfCache_candidates0)(JNIEnv* env, jclass, jintArray plan, jint count,
                                   jint rounds, jlong seed) {
    if (!plan || count < 1 || count > shelf::MaxSources || rounds < 1 || rounds > shelf::MaxRounds
            || env->GetArrayLength(plan) < count * rounds) return -1;
    jint sizes[shelf::MaxSources], result[shelf::MaxSources * shelf::MaxRounds];
    env->GetIntArrayRegion(plan, 0, count, sizes);
    if (env->ExceptionCheck()) return -1;
    int n = shelf::candidates(sizes, count, rounds, uint64_t(seed), result);
    if (n > 0) env->SetIntArrayRegion(plan, 0, n, result);
    return n;
}

LOGIC(jlong, ShelfCache_mix0)(JNIEnv*, jclass, jint first, jint second, jboolean alternate) {
    return shelf::mix(first, second, alternate);
}

LOGIC(jobjectArray, ShelfCache_trends0)(JNIEnv* env, jclass, jstring json) {
    Input src(env, json, shelf::MaxChars);
    shelf::Trends result;
    if (!src || !result.read(src.view)) return nullptr;
    jclass type = env->GetObjectClass(json);
    if (!type) return nullptr;
    auto out = env->NewObjectArray(result.count, type, nullptr);
    if (!out) return nullptr;
    for (int i = 0; i < result.count; ++i) {
        View s = result.titles[i];
        jstring title = env->NewString(s.data, s.size);
        if (!title) return nullptr;
        env->SetObjectArrayElement(out, i, title);
        env->DeleteLocalRef(title);
        if (env->ExceptionCheck()) return nullptr;
    }
    return out;
}

LOGIC(jboolean, ShelfCache_read0)(JNIEnv* env, jobject sink, jstring json) {
    Input src(env, json, shelf::MaxChars);
    if (!src) return false;
    jclass cls = env->GetObjectClass(sink);
    if (!cls) return false;
    jmethodID add = env->GetMethodID(cls, "append",
            "(IIJDLjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
            "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (!add) return false;
    return shelf::Reader(src.view).read([&](const shelf::Item& row) {
        if (env->PushLocalFrame(shelf::Id) < 0) return false;
        jvalue args[4 + shelf::Id]{};
        args[0].i = row.id;
        args[1].i = row.provider;
        args[2].j = row.published;
        args[3].d = row.rating;
        for (int i = 0; i < shelf::Id; ++i) {
            View s = row.fields[i];
            if (s.size == 0) continue;
            args[4 + i].l = env->NewString(s.data, s.size);
            if (!args[4 + i].l) {
                env->PopLocalFrame(nullptr);
                return false;
            }
        }
        env->CallVoidMethodA(sink, add, args);
        bool ok = !env->ExceptionCheck();
        env->PopLocalFrame(nullptr);
        return ok;
    });
}

LOGIC(jstring, CloudProfiles_read0)(JNIEnv* env, jobject sink, jstring json, jboolean saved) {
    Input src(env, json, 65536);
    if (!src) return nullptr;
    jclass cls = env->GetObjectClass(sink);
    if (!cls) return nullptr;
    jmethodID add = env->GetMethodID(cls, "append", "(ILjava/lang/String;)V");
    if (!add) return nullptr;
    cache::Writer writer;
    auto append = [&](int index, View name) {
        jstring label = name.size ? env->NewString(name.data, name.size) : nullptr;
        if (name.size && !label) return false;
        env->CallVoidMethod(sink, add, jint(index), label);
        if (label) env->DeleteLocalRef(label);
        return !env->ExceptionCheck();
    };
    if (!cloud::Profiles(src.view).read(saved, writer, append)) return nullptr;
    return saved ? json : env->NewString(writer.data, writer.size);
}

LOGIC(jboolean, CloudRows_items0)(JNIEnv* env, jobject sink, jstring json, jint source,
                                  jint limit, jlong minimum, jdouble completed) {
    Input src(env, json, cloud::MaxChars);
    if (!src) return false;
    jclass cls = env->GetObjectClass(sink);
    if (!cls) return false;
    jmethodID append = env->GetMethodID(cls, "append",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
            "Ljava/lang/String;IIJJJZ)V");
    if (!append) return false;
    auto emit = [&](const cloud::Row& row) {
        if (env->PushLocalFrame(5) < 0) return false;
        jvalue args[11]{};
        for (int i = 0; i < 5; ++i) {
            View s = row.text[i];
            if (!s.data) continue;
            args[i].l = env->NewString(s.data, s.size);
            if (!args[i].l) {
                env->PopLocalFrame(nullptr);
                return false;
            }
        }
        args[5].i = row.season;
        args[6].i = row.episode;
        args[7].j = row.position;
        args[8].j = row.duration;
        args[9].j = row.watched;
        args[10].z = row.next;
        env->CallVoidMethodA(sink, append, args);
        bool ok = !env->ExceptionCheck();
        env->PopLocalFrame(nullptr);
        return ok;
    };
    switch (source) {
        case 0: return cloud::Reader(src.view).progress(limit, minimum, completed, emit);
        case 1: return cloud::Reader(src.view).cached(emit);
        case 2: return stremio::Reader(src.view).items(limit, emit);
        default: return false;
    }
}

LOGIC(jint, CloudRows_latest0)(JNIEnv* env, jclass, jstring json, jobjectArray ids) {
    if (!ids) return -1;
    Input src(env, json, cloud::MaxChars);
    if (!src) return -1;
    return stremio::Reader(src.view).latest(env->GetArrayLength(ids), [&](int i, View id) {
        jstring s = env->NewString(id.data, id.size);
        if (!s) return false;
        env->SetObjectArrayElement(ids, i, s);
        env->DeleteLocalRef(s);
        return !env->ExceptionCheck();
    });
}

static bool cloudKeys(JNIEnv* env, jobjectArray ids, int count, int stride, jchar* buffer, View* keys) {
    int used = 0;
    for (int i = 0; i < count; ++i) {
        auto id = static_cast<jstring>(env->GetObjectArrayElement(ids, i * stride));
        if (!id) return false;
        int size = env->GetStringLength(id);
        bool fits = size <= cloud::KeyChars - used;
        if (fits && size) env->GetStringRegion(id, 0, size, buffer + used);
        env->DeleteLocalRef(id);
        if (!fits || env->ExceptionCheck()) return false;
        keys[i] = {buffer + used, size};
        used += size;
    }
    return true;
}

LOGIC(jstring, CloudRows_merge0)(JNIEnv* env, jclass, jstring json, jobjectArray edits, jint count) {
    if (!edits || count < 1 || count > cloud::Limit || env->GetArrayLength(edits) < count * 3) return nullptr;
    jchar buffer[cloud::KeyChars];
    View keys[cloud::Limit];
    if (!cloudKeys(env, edits, count, 3, buffer, keys)) return nullptr;
    Input src(env, json, cloud::MaxChars);
    jstring result = nullptr;
    if (src) cloud::merge(src.view, keys, count, CardStrings{env, edits}, [&](View text) {
        result = env->NewString(text.data, text.size);
        return result != nullptr;
    });
    return result;
}

LOGIC(jboolean, CloudRows_titles0)(JNIEnv* env, jclass, jstring json, jobjectArray ids,
                                    jobjectArray result, jboolean metadata) {
    if (!ids || !result) return false;
    int count = env->GetArrayLength(ids);
    if (count < 1 || count > cloud::Limit || env->GetArrayLength(result) != count * 2) return false;
    jchar buffer[cloud::KeyChars];
    View keys[cloud::Limit];
    if (!cloudKeys(env, ids, count, 1, buffer, keys)) return false;
    Input src(env, json, cloud::MaxChars);
    if (!src) return false;
    auto put = [&](int i, View value) {
        // A present empty value differs from an absent title in the map.
        jstring s = env->NewString(value.data ? value.data : buffer, value.size);
        if (!s) return false;
        env->SetObjectArrayElement(result, i, s);
        env->DeleteLocalRef(s);
        return !env->ExceptionCheck();
    };
    return cloud::Reader(src.view).titles(metadata, keys, count, [&](int i, View title, View poster) {
        return put(2 * i, title) && put(2 * i + 1, poster);
    });
}

namespace {
bool captionText(JNIEnv* env, captions::Line& line, jstring input, bool gapBefore = false) {
    if (!input) return false;
    int n = env->GetStringLength(input);
    if (n && gapBefore) line.gap();
    if (n > captions::Line::Capacity - line.size) return false;
    if (n) env->GetStringRegion(input, 0, n, line.data + line.size);
    line.size += n;
    return !env->ExceptionCheck();
}
}

LOGIC(jstring, ModelIndex_caption0)(JNIEnv* env, jclass, jstring slug, jint count, jstring unit) {
    captions::Line line;
    line.put('[');
    if (count < 0 || !captionText(env, line, slug)) return nullptr;
    line.add(u"]  •  ");
    line.number(uint64_t(count));
    line.put(' ');
    return captionText(env, line, unit) ? env->NewString(line.data,line.size) : nullptr;
}

LOGIC(jstring, RemoteKeys_summary0)(JNIEnv* env, jclass, jstring one, jstring two, jstring three) {
    captions::Line line;
    const jstring labels[] = {one, two, three};
    for (int i = 0; i < 3; ++i) if (labels[i]) {
        if (line.size) line.add(u"  ·  ");
        line.put(uint16_t('1' + i));
        line.add(u"x: ");
        if (!captionText(env, line, labels[i])) return nullptr;
    }
    return env->NewString(line.data,line.size);
}

LOGIC(jstring, MediaPicker_label0)(JNIEnv* env, jclass, jstring name, jboolean folder,
                                  jboolean backup, jlong value, jstring suffix) {
    captions::Line line;
    if (folder) line.add(u"📁  ");
    else if (backup) line.add(u"📄  ");
    else line.add(u"🖼️  ");
    if (!captionText(env,line,name) || value < 0) return nullptr;
    if (!folder || value > 0) {
        line.add(u"  (");
        if (!folder || !backup) line.number(uint64_t(value));
        if (folder) {
            if (!backup) line.put(' ');
            if (!captionText(env,line,suffix)) return nullptr;
        } else line.add(u" KB");
        line.put(')');
    }
    return line.ok() ? env->NewString(line.data,line.size) : nullptr;
}

LOGIC(jstring, Captions_movie0)(JNIEnv* env, jclass, jstring year, jstring type, jstring genres,
                              jdouble rating, jboolean imdb) {
    captions::Line line;
    if (!captionText(env, line, year)) return nullptr;
    if (line.size) line.gap();
    if (!captionText(env, line, type) || !captionText(env, line, genres, true) ||
        !line.rating(rating, imdb)) return nullptr;
    return env->NewString(line.data, line.size);
}

LOGIC(jstring, Captions_remaining0)(JNIEnv* env, jclass, jstring app, jint minutes) {
    captions::Line line;
    if (!captionText(env, line, app) || !line.remaining(minutes)) return nullptr;
    return env->NewString(line.data, line.size);
}

LOGIC(jstring, Captions_news0)(JNIEnv* env, jclass, jstring source, jlong now, jlong published) {
    captions::Line line;
    if (!captionText(env, line, source) || !line.news(now, published)) return nullptr;
    return env->NewString(line.data, line.size);
}

LOGIC(jstring, Captions_ram0)(JNIEnv* env, jclass, jint language, jlong used, jlong total) {
    captions::Line line;
    if (!line.ram(language, used, total)) return nullptr;
    return env->NewString(line.data, line.size);
}

LOGIC(jboolean, ContentRules_newest0)(JNIEnv* env, jclass, jlongArray times, jintArray rows,
                                     jint count, jint limit) {
    if (!times || !rows || count < 1 || count > content::Batch || limit < 1 || limit > count ||
        env->GetArrayLength(times) < count || env->GetArrayLength(rows) < count) return false;
    jlong t[content::Batch];
    jint r[content::Batch];
    env->GetLongArrayRegion(times, 0, count, t);
    env->GetIntArrayRegion(rows, 0, count, r);
    content::newest(t, r, count, limit);
    env->SetLongArrayRegion(times, 0, limit, t);
    env->SetIntArrayRegion(rows, 0, limit, r);
    return true;
}

LOGIC(jlong, ContentRules_time0)(JNIEnv* env, jclass, jstring value, jint source) {
    if (source < content::Library || source > content::News) return content::Fallback;
    Input s(env, value, 64);
    return s ? content::timestamp(s.view, source) : content::Fallback;
}

LOGIC(jlong, ContentRules_episode0)(JNIEnv* env, jclass, jstring id, jstring video) {
    Input a(env, id, 1024), b(env, video, 2048);
    return a && b ? content::episode(a.view, b.view) : content::Fallback;
}

LOGIC(jstring, ContentRules_key0)(JNIEnv* env, jclass, jstring raw) {
    Input input(env, raw, 512);
    if (!input) return nullptr;
    View s = input.view;
    jchar cleaned[512];
    bool changed = false;
    for (int i = 0; i < s.size; ++i) {
        int c = s.data[i];
        if (c >= 0xd800 && c <= 0xdfff) return nullptr;
        cleaned[i] = content::safe(c) ? c : '_';
        changed |= c != cleaned[i];
    }
    return changed ? env->NewString(cleaned, s.size) : raw;
}

LOGIC(jstring, ContentRules_picture0)(JNIEnv* env, jclass, jstring url) {
    Input input(env, url, 2048);
    if (!input) return nullptr;
    View s = input.view;
    for (int i = 0; i < s.size; ++i) if (s.data[i] > 127) return nullptr;
    constexpr char marker[] = "toiimg.com/photo/msid-";
    jchar out[2304];
    int n = 0;
    auto add = [&](const char* p) { while (*p) out[n++] = *p++; };
    for (int i = 0; i < s.size; ++i) {
        if (!s.at(i, marker)) continue;
        int start = i + int(sizeof(marker)) - 1;
        if (start == s.size || !content::digit(s.data[start])) continue;
        add("https://static.toiimg.com/thumb/msid-");
        while (start < s.size && content::digit(s.data[start])) out[n++] = s.data[start++];
        add(",width-1280,height-720,resizemode-4/photo.jpg");
        return env->NewString(out, n);
    }
    // Replace non-overlapping /LANDSCAPE_<digits>/ fragments, as replaceAll does.
    constexpr char prefix[] = "/LANDSCAPE_";
    bool changed = false;
    for (int i = 0; i < s.size;) {
        if (n > int(sizeof(out) / sizeof(out[0])) - 16) return nullptr;
        if (s.at(i, prefix)) {
            int start = i + int(sizeof(prefix)) - 1, end = start;
            while (end < s.size && content::digit(s.data[end])) ++end;
            if (end > start && end < s.size && s.data[end] == '/') {
                add("/LANDSCAPE_1200/");
                changed = true;
                i = end + 1;
                continue;
            }
        }
        out[n++] = s.data[i++];
    }
    return changed ? env->NewString(out, n) : url;
}

#include "optimizer/optimization.h"
LOGIC(jint, OptimizerPolicy_confidence)(JNIEnv*,jclass,jboolean model,jboolean brand,jboolean board,
    jboolean product,jboolean firmware,jboolean os,jboolean ambiguous,jint present,jint total,jboolean reviewed) {
    return optimization::confidence(model,brand,board,product,firmware,os,ambiguous,present,total,reviewed);
}
LOGIC(jint, OptimizerPolicy_group)(JNIEnv* e,jclass,jstring name) {
    if (!name || e->GetStringLength(name)>255) return optimization::Protected;
    const char* value=e->GetStringUTFChars(name,nullptr);
    if (!value) return optimization::Protected;
    auto result=optimization::group(value);
    e->ReleaseStringUTFChars(name,value);
    return result;
}
LOGIC(jint, OptimizerPolicy_decide)(JNIEnv*,jclass,jint phase,jboolean readable,jboolean before,
                                    jboolean after,jboolean owned,jboolean allowed) {
    return optimization::decide(phase,readable,before,after,owned,allowed);
}
LOGIC(jint, OptimizerPolicy_capability)(JNIEnv*,jclass,jboolean supported,jboolean authorized,
                                    jboolean partial,jboolean blocked) {
    return optimization::capability(supported,authorized,partial,blocked);
}
