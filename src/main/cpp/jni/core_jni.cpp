#include <jni.h>
#include "optimizer/policy.h"
#include "airplay/airplay_clock.h"
#include "airplay/airplay_keepalive.h"
#include "media/media.h"
#include "graphics/pixels.h"
#include "graphics/icon.h"
#include "common/words.h"
#include "home/overlay.h"
#include "home/menu.h"
#include "catalog/offers.h"
#include "optimizer/checklist.h"

#define CORE(type, name) extern "C" JNIEXPORT type JNICALL Java_com_dmamontov_tvoshome_NativeCore_##name

namespace {
// GetStringRegion avoids allocating a second copy for long-lived ART strings.
// Each operation has a small, explicit upper bound and a Java fallback.
template<int Max>
struct Input {
    jchar chars[Max];
    int length = 0;
    bool read(JNIEnv* env, jstring s) {
        if (!s) return false;
        length = env->GetStringLength(s);
        if (length > Max) return false;
        if (length) env->GetStringRegion(s, 0, length, chars);
        return !env->ExceptionCheck();
    }
    text::View view() const { return {chars, length}; }
};
}

extern "C" JNIEXPORT jobject JNICALL Java_com_dmamontov_tvoshome_TvGrid_layout(
        JNIEnv* env, jclass clazz, jint screen, jfloat unit, jfloat scale, jint count) {
    if (screen < 1 || screen > 65536 || !(unit > 0 && unit <= 128) || screen < 200 * unit ||
        !(scale >= .1f && scale <= 10) || (count && (count < 4 || count > 12))) return nullptr;
    auto row = layout::grid(screen, unit, scale, count);
    auto ctor = env->GetMethodID(clazz, "<init>", "(IIIII)V");
    return ctor ? env->NewObject(clazz, ctor, row.columns, row.width, row.tile, row.padX, row.padY) : nullptr;
}

CORE(jint, move)(JNIEnv* env, jclass, jintArray data, jint n, jint index, jint key, jint min) {
    if (!data || n < 1 || n > 64 || env->GetArrayLength(data) < 4 * n || index < 0 || index >= n) return -1;
    jint cells[4 * 64];
    env->GetIntArrayRegion(data, 0, 4 * n, cells);
    return layout::move(cells, n, index, key, min);
}

CORE(jboolean, dockRow)(JNIEnv* env, jclass, jintArray out, jint cols, jint width,
                        jint tile, jint px, jint py, jfloat unit) {
    if (!out || cols < 1 || cols > overlay::RowLimit ||
        env->GetArrayLength(out) < overlay::RowHeader + cols ||
        width < 1 || width > 65536 || tile < 1 || tile > 65536 ||
        px < 0 || px > 65536 || py < 0 || py > 65536 || !(unit > 0 && unit <= 128)) return false;
    jint data[overlay::RowHeader + overlay::RowLimit];
    overlay::row(data, cols, width, tile, px, py, unit);
    env->SetIntArrayRegion(out, 0, overlay::RowHeader + cols, data);
    return true;
}

CORE(jboolean, dockPosition)(JNIEnv* env, jclass, jintArray out, jboolean expanded, jfloat unit,
                            jint viewport, jint tray, jint top, jint bottom, jint height, jint scroll,
                            jint label, jint padding, jfloat translation, jint duration) {
    if (!out || env->GetArrayLength(out) < 4 || !(unit > 0 && unit <= 128) ||
        viewport < 0 || viewport > 65536 || tray < 0 || tray > 65536 ||
        top < -65536 || top > 65536 || bottom < 0 || bottom > 1000000 ||
        height < 0 || height > 65536 || scroll < -1000000 || scroll > 1000000 ||
        label < 0 || label > 65536 || padding < 0 || padding > 65536 || duration < 0) return false;
    jint values[4];
    overlay::position(values, expanded, unit, viewport, tray, top, bottom, height,
                      scroll, label, padding, translation, duration);
    env->SetIntArrayRegion(out, 0, 4, values);
    return !env->ExceptionCheck();
}

CORE(jboolean, dock)(JNIEnv* env, jclass, jfloatArray out, jint w, jint h, jint sw, jint sh,
                     jint mw, jint mh, jint l, jint t, jint r, jint b) {
    if (!out || env->GetArrayLength(out) < overlay::DockFloats ||
        w <= 0 || w > 32768 || h <= 0 || h > 32768 ||
        sw <= 0 || sw > 32768 || sh <= 0 || sh > 32768 ||
        mw <= 0 || mh <= 0 || l < 0 || t < 0 || l > r || t > b || r > mw || b > mh) return false;
    float data[overlay::DockFloats];
    overlay::dock(data, w, h, sw, sh, mw, mh, l, t, r, b);
    env->SetFloatArrayRegion(out, 0, overlay::DockFloats, data);
    return true;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_FileMenu_choices0(JNIEnv*, jclass, jboolean installed, jint flags) {
    return installed ? menu::installedActions(flags) : menu::fileActions(flags);
}

// Android's bitmap path rejects premultiplied translucent data. getPixels()
// has already expanded these channels, so the same kernel can run on ARGB ints.
CORE(jboolean, blurArgb)(JNIEnv* env, jclass, jintArray array, jint w, jint h, jint radius, jint passes) {
    if (!array || w <= 0 || h <= 0 || w > 16384 || h > 16384 || radius < 2 || radius > 5 ||
            passes < 1 || passes > 8 || w * h != env->GetArrayLength(array)) return false;
#if __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
    // The three colour channels are independent. The high byte holds alpha.
    // Avoid a critical region across a full multi-pass filter.
    auto* data = env->GetIntArrayElements(array, nullptr);
    if (!data) return false;
    bool done = pixels::blur(reinterpret_cast<uint8_t*>(data), w, h, uint32_t(w) * 4, radius, passes, false);
    env->ReleaseIntArrayElements(array, data, done ? 0 : JNI_ABORT);
    return done;
#else
    return false;
#endif
}

CORE(jintArray, appMenu)(JNIEnv* env, jclass, jint flags) {
    if (flags < 0 || flags > 255) return nullptr;
    jint plan[menu::Capacity];
    int n = menu::apps(plan, flags);
    jintArray result = env->NewIntArray(n);
    if (result) env->SetIntArrayRegion(result, 0, n, plan);
    return result;
}

CORE(jboolean, menuBounds)(JNIEnv* env, jclass, jintArray data, jfloat aw, jfloat ah, jint width,
                            jint measured, jint gap, jint edge, jint sw, jint sh, jboolean compact) {
    if (!data || env->GetArrayLength(data) < 5 || !(aw >= 0 && aw <= 65536) ||
        !(ah >= 0 && ah <= 65536) || width <= 0 || width > 65536 || measured < 0 ||
        gap < 0 || gap > 65536 || sw < 1 || sw > 65536 || sh < 1 || sh > 65536 ||
        edge < 0 || edge > sh / 2) return false;
    jint pos[5];
    env->GetIntArrayRegion(data, 0, 2, pos);
    if (env->ExceptionCheck() || pos[0] < -65536 || pos[0] > 65536 ||
        pos[1] < -65536 || pos[1] > 65536) return false;
    menu::place(pos, aw, ah, width, measured, gap, edge, sw, sh, compact);
    env->SetIntArrayRegion(data, 0, 5, pos);
    return !env->ExceptionCheck();
}

CORE(jboolean, panel)(JNIEnv* env, jclass, jintArray data, jfloat unit, jint mask, jboolean empty) {
    if (!data || !(unit > 0 && unit <= 128) || mask < 0 || mask > 127 ||
        env->GetArrayLength(data) < layout::PanelSize) return false;
    jint values[layout::PanelSize + 1];
    layout::Controls(unit).panel(mask, empty, values);
    int count = layout::PanelSize;
    if (env->GetArrayLength(data) > count) {
        values[count++] = overlay::separated(values, unit);
    }
    env->SetIntArrayRegion(data, 0, count, values);
    return true;
}

CORE(jboolean, tabs)(JNIEnv* env, jclass, jintArray result, jfloat unit, jboolean memory,
                     jboolean bluetooth, jint profiles, jboolean monitor) {
    if (!result || !(unit > 0 && unit <= 128) || profiles < 0 || profiles > overlay::MaxProfiles ||
        env->GetArrayLength(result) < overlay::Header + 2 * profiles) return false;
    jint values[overlay::Header + 2 * overlay::MaxProfiles];
    overlay::tabs(values, unit, memory, bluetooth, profiles, monitor);
    env->SetIntArrayRegion(result, 0, overlay::Header + 2 * profiles, values);
    return true;
}

CORE(jboolean, profileFrame)(JNIEnv* env, jclass, jfloatArray buffer, jint count, jfloat p) {
    if (!buffer || count < 0 || count > overlay::MaxProfiles || !(p >= -1 && p <= 1) ||
        env->GetArrayLength(buffer) < 15 + 2 * count) return false;
    jfloat data[15 + 2 * overlay::MaxProfiles];
    env->GetFloatArrayRegion(buffer, 0, 15 + 2 * count, data);
    if (env->ExceptionCheck()) return false;
    overlay::profileFrame(data, count, p);
    env->SetFloatArrayRegion(buffer, 10, 5 + count, data + 10);
    return !env->ExceptionCheck();
}

CORE(jboolean, switcher)(JNIEnv* env, jclass, jintArray result, jint w, jint h, jfloat unit) {
    if (!result || !(unit > 0 && unit <= 128) || w <= 0 || h <= 0 || w > 65536 || h > 65536 ||
        env->GetArrayLength(result) < overlay::DeckSize) return false;
    jint values[overlay::DeckSize];
    overlay::deck(values, w, h, unit);
    env->SetIntArrayRegion(result, 0, overlay::DeckSize, values);
    return true;
}

CORE(jlong, markBounds)(JNIEnv*, jclass, jint w, jint h, jint iw, jint ih, jboolean symbol) {
    return overlay::logo(w, h, iw, ih, symbol);
}

CORE(jlong, playhead)(JNIEnv*, jclass, jlong pos, jlong duration, jlong delta, jfloat speed, jint w) {
    return overlay::progress(pos, duration, delta, speed, w);
}

CORE(jboolean, picker)(JNIEnv* env, jclass, jintArray data, jfloat unit, jint screen, jint rows, jint columns) {
    if (!data || !(unit > 0 && unit <= 128) || rows < 1 || rows > 128 || columns < 1 || columns > 2 ||
        screen < 1 || screen > 65536 || env->GetArrayLength(data) < rows + 4) return false;
    jint values[128 + 4];
    layout::Controls(unit).picker(unit, screen, rows, columns, values);
    env->SetIntArrayRegion(data, 0, rows + 4, values);
    return true;
}

CORE(jboolean, lean)(JNIEnv* env, jclass, jfloatArray data, jint dx, jint dy, jfloat scale, jfloat x, jfloat y) {
    if (!data || !isfinite(scale) || env->GetArrayLength(data) < 4) return false;
    float values[4];
    layout::lean(values, dx, dy, scale, x, y);
    env->SetFloatArrayRegion(data, 0, 4, values);
    return true;
}

CORE(jboolean, bannerTransform)(JNIEnv* env, jclass, jfloatArray result,
                               jint iw, jint ih, jint w, jint h) {
    if (!result || env->GetArrayLength(result) < 3 ||
        iw <= 0 || ih <= 0 || w <= 0 || h <= 0) return false;
    float values[3];
    layout::bannerTransform(values, iw, ih, w, h);
    env->SetFloatArrayRegion(result, 0, 3, values);
    return !env->ExceptionCheck();
}

CORE(jboolean, mirrorFill)(JNIEnv*, jclass, jint iw, jint ih, jint w, jint h, jint kind, jint choice) {
    return layout::mirrorFill(iw, ih, w, h, kind, choice);
}
CORE(jlong, scaledSize)(JNIEnv*, jclass, jint iw, jint ih, jint w, jint h, jboolean cover) {
    return layout::scaledSize(iw, ih, w, h, cover);
}

CORE(jint, deck)(JNIEnv* env, jclass, jfloatArray data, jint n, jint focus, jint screen, jint width,
                 jboolean close, jfloat unit, jint button, jint viewport, jint left) {
    if (!data || n < 1 || n > 64 || env->GetArrayLength(data) < 4 * n || focus < 0 || focus >= n ||
        screen < 1 || screen > 65536 || width < 1 || width > 65536 || !(unit > 0 && unit <= 128) ||
        button < 0 || button > 65536 || viewport < 0 || viewport > 196608 || left < 0 || left > 65536) return -1;
    float values[4 * 64];
    int target = layout::deck(values, n, focus, screen, width, close, unit, button, viewport, left);
    env->SetFloatArrayRegion(data, 0, n * 4, values);
    return target;
}

CORE(jfloat, focus)(JNIEnv*, jclass, jfloat t, jboolean shortLift) { return layout::focus(t, shortLift); }
CORE(jint, slide)(JNIEnv*, jclass, jint duration, jfloat remaining, jint travel) {
    return layout::slide(duration, remaining, travel);
}
CORE(jint, tint)(JNIEnv*, jclass, jfloat mix, jint levels) {
    return levels > 0 && levels <= 65536 ? layout::tint(mix, levels) : 0;
}
CORE(jint, sample)(JNIEnv*, jclass, jint w, jint h, jboolean cover) {
    return w > 0 && h > 0 ? layout::sample(w, h, cover) : 1;
}

CORE(jint, match)(JNIEnv* env, jclass, jstring name, jstring keywords, jstring query) {
    Input<text::kName> n, k;
    Input<text::kQuery> q;
    if (!n.read(env, name) || !q.read(env, query) || (keywords && !k.read(env, keywords))) return -2;
    return text::match(n.view(), k.view(), q.view());
}

CORE(jstring, recent)(JNIEnv* env, jclass, jstring saved, jstring pkg, jboolean add, jint limit) {
    Input<1024> list;
    Input<256> app;
    if (!list.read(env, saved) || !app.read(env, pkg) || !app.length || limit < 1) return nullptr;
    jchar out[1024 + 256 + 1];
    int n = text::recent(list.view(), app.view(), add, limit, out);
    return n < 0 ? saved : env->NewString(out, n);
}
CORE(jint, videoLink)(JNIEnv* env, jclass, jstring s) {
    Input<2048> in;
    return in.read(env, s) ? text::link(in.view()) : -2;
}
CORE(jint, videoResult)(JNIEnv* env, jclass, jbyteArray array, jint n) {
    if (!array || n < 0 || n > 8192 + 22 || n > env->GetArrayLength(array)) return -1;
    // A bounded, read-only scan. No allocation, blocking or JNI calls while pinned.
    auto* buf = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(array, nullptr));
    if (!buf) return -1;
    int at = text::video(buf, n);
    env->ReleasePrimitiveArrayCritical(array, buf, JNI_ABORT);
    return at;
}
CORE(jint, programSlot)(JNIEnv* env, jclass, jlongArray rows, jint size, jint source, jlong pos,
                        jlong duration, jlong metric, jlong id) {
    if (!rows || size < 0 || size > 256 || (source != 0 && source != 2 && source != 3)) return -1;
    int limit = env->GetArrayLength(rows) / 3;
    if (size > limit || limit > 256) return -1;
    auto* data = static_cast<jlong*>(env->GetPrimitiveArrayCritical(rows, nullptr));
    if (!data) return -1;
    int at = policy::programSlot(data, size, limit, source, pos, duration, metric, id);
    env->ReleasePrimitiveArrayCritical(rows, data, JNI_ABORT);
    return at;
}
CORE(jstring, episodeLabel)(JNIEnv* env, jclass, jstring season, jstring episode, jstring title) {
    if (!season || !episode || !title) return nullptr;
    int a = env->GetStringLength(season), b = env->GetStringLength(episode), c = env->GetStringLength(title);
    if (a > 256 || b < 1 || b > 256 || c > 1024) return nullptr;
    jchar text[256 + 256 + 1024 + 8];
    int n = 0;
    auto append = [&](jstring src, int len) {
        env->GetStringRegion(src, 0, len, text + n);
        n += len;
        return !env->ExceptionCheck();
    };
    auto separator = [&] { text[n++] = ' '; text[n++] = 0xb7; text[n++] = ' '; };
    if (a) {
        text[n++] = 'S';
        if (!append(season, a)) return nullptr;
        separator();
    }
    text[n++] = 'E';
    if (!append(episode, b)) return nullptr;
    if (c) {
        separator();
        if (!append(title, c)) return nullptr;
    }
    return env->NewString(text, n);
}
CORE(jlong, presentation)(JNIEnv*, jclass, jlong step, jlong now, jlong ready, jlong target,
                          jlong pts, jlong newest) {
    return policy::presentation(step, now, ready, target, pts, newest);
}
CORE(jlong, airPlayDelayUs)(JNIEnv* env, jclass, jlongArray state, jlong pts, jlong now, jint mode, jint audioMs) {
    if (!state || env->GetArrayLength(state) != airplay::Slots) return 0;
    jlong values[airplay::Slots];
    env->GetLongArrayRegion(state, 0, airplay::Slots, values);
    if (env->ExceptionCheck()) return 0;
    auto wait = airplay::schedule(values, pts, now, mode, audioMs);
    env->SetLongArrayRegion(state, 0, airplay::Slots, values);
    return wait;
}
CORE(jint, armAirPlayMirror)(JNIEnv*, jclass, jint port) {
#if defined(__linux__)
    return airplay::armMirror(port);
#else
    (void)port;
    return 0;
#endif
}
CORE(jint, weatherCode)(JNIEnv*, jclass, jint code) { return policy::wwo(code); }
CORE(jint, weatherSymbol)(JNIEnv* env, jclass, jstring symbol) {
    Input<128> input;
    return input.read(env, symbol) ? policy::met(input.view()) : -1;
}
CORE(jint, temperatureColor)(JNIEnv*, jclass, jint temp, jboolean fahrenheit) {
    return static_cast<jint>(policy::temperature(temp, fahrenheit));
}
CORE(jdouble, apparent)(JNIEnv*, jclass, jdouble t, jdouble rh, jdouble wind) {
    return policy::apparent(t, rh, wind);
}
CORE(jint, audioKind)(JNIEnv*, jclass, jint device, jboolean sink, jboolean source, jboolean renders) {
    return policy::audioKind(device, sink, source, renders);
}
CORE(jint, audioAction)(JNIEnv*, jclass, jboolean connect, jboolean paired, jboolean bonding, jint state, jint sent) {
    return policy::audioAction(connect, paired, bonding, state, sent);
}
CORE(jint, audioOrder)(JNIEnv* env, jclass, jintArray data, jint count) {
    if (!data || count < 0 || count > policy::audio::Limit || env->GetArrayLength(data) < 2*count) return -1;
    jint flags[policy::audio::Limit], rows[policy::audio::Limit];
    if (count) env->GetIntArrayRegion(data, 0, count, flags);
    if (env->ExceptionCheck()) return -1;
    int result = policy::audio::order(flags, count, rows);
    if (count && result >= 0) env->SetIntArrayRegion(data, count, count, rows);
    return result;
}
CORE(jint, backgroundMode)(JNIEnv* env, jclass, jstring response) {
    Input<512> input;
    return input.read(env, response) ? text::mode(input.view()) : -1;
}
CORE(jboolean, backgroundPackage)(JNIEnv* env, jclass, jstring name) {
    Input<512> input;
    return input.read(env, name) && checklist::packageName(input.view(), true);
}
CORE(jint, checklistRows)(JNIEnv* env, jclass, jcharArray chars, jint start, jint end,
                          jboolean eof, jintArray output) {
    if (!chars || !output || start < 0 || start > end || end > env->GetArrayLength(chars)
            || end-start > checklist::Block || env->GetArrayLength(output) < checklist::Slots) return -1;
    jchar data[checklist::Block];
    jint rows[checklist::Slots];
    if (end > start) env->GetCharArrayRegion(chars, start, end-start, data);
    if (env->ExceptionCheck()) return -1;
    int used = checklist::read({data, end-start}, eof, rows);
    env->SetIntArrayRegion(output, 0, 1 + rows[0] * checklist::Stride, rows);
    return used;
}
CORE(jint, fileName)(JNIEnv* env, jclass, jstring name) {
    Input<238> input;
    return input.read(env, name) ? text::filename(input.view()) : 0;
}
CORE(jlong, iconDirectory)(JNIEnv* env, jclass, jbyteArray bytes, jint length) {
    if (!bytes || length < 22) return 0;
    jbyte table[6 + 16 * 256];
    int n = env->GetArrayLength(bytes);
    if (size_t(n) > sizeof(table)) n = sizeof(table);
    env->GetByteArrayRegion(bytes, 0, n, table);
    if (env->ExceptionCheck()) return 0;
    return icon::entry(reinterpret_cast<uint8_t*>(table), length, n);
}

CORE(jlong, dibSize)(JNIEnv* env, jclass, jbyteArray bytes, jint start, jint size) {
    if (!bytes || start < 0 || size < 40 || start > env->GetArrayLength(bytes) - size) return 0;
    jbyte header[40];
    env->GetByteArrayRegion(bytes, start, sizeof(header), header);
    icon::Dib dib{};
    if (env->ExceptionCheck() || !dib.init(reinterpret_cast<const uint8_t*>(header), start, size)) return 0;
    return (jlong(dib.width) << 32) | dib.height;
}

static bool openWords(JNIEnv* env, jobject memory, words::Table& table) {
    if (!memory) return false;
    const auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(memory));
    return data && table.open(data, env->GetDirectBufferCapacity(memory));
}

CORE(jint, wordCount)(JNIEnv* env, jclass, jobject memory) {
    words::Table table;
    return openWords(env, memory, table) && table.valid() ? table.count : 0;
}

CORE(jint, wordIndex)(JNIEnv* env, jclass, jobject memory, jstring key, jint hash) {
    words::Table table;
    if (!openWords(env, memory, table)) return -1;
    Input<256> input;
    if (input.read(env, key)) return table.find(hash, input.chars, input.length);
    if (!key || input.length <= 256 || input.length > 4096) return -1;
    const jchar* chars = env->GetStringChars(key, nullptr);
    if (!chars) return -1;
    int index = table.find(hash, chars, input.length);
    env->ReleaseStringChars(key, chars);
    return index;
}

CORE(jstring, wordValue)(JNIEnv* env, jclass, jobject memory, jint index) {
    words::Table table;
    const uint8_t* bytes;
    uint32_t n;
    if (!openWords(env, memory, table) || !table.value(index, bytes, n)) return nullptr;
    jchar chars[4096];
    memcpy(chars, bytes, n * 2);
    return env->NewString(chars, n);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_startsVideo0(
        JNIEnv* env, jclass, jbyteArray data, jboolean hevc) {
    if (!data) return -1;
    const jsize size = env->GetArrayLength(data);
    // A sender may put the parameter set after a large payload. Avoid asking
    // ART to pin or duplicate the entire packet. Overlap the 00 00 01 prefix
    // so even a split immediately before the NAL header is unambiguous.
    constexpr jsize block = 8192;
    jbyte bytes[block];
    for (jsize at = 0; size - at >= 4; ) {
        // Most packets carry the parameter set in the first few bytes.
        const jsize limit = at == 0 ? 64 : block;
        const jsize n = size - at < limit ? size - at : limit;
        env->GetByteArrayRegion(data, at, n, bytes);
        if (env->ExceptionCheck()) return -1;
        if (media::startsVideo(reinterpret_cast<const uint8_t*>(bytes), n, hevc)) return 1;
        at += n - 3;
    }
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_OfferGroups_order0(
        JNIEnv* env, jclass, jcharArray data, jint length, jint count, jintArray order) {
    if (!data || !order || count < 0 || count > offers::kMax || length < count * 2
            || length > offers::kUnits || env->GetArrayLength(data) < length
            || env->GetArrayLength(order) < count) return -1;
    jchar rows[offers::kUnits];
    jint indices[offers::kMax];
    env->GetCharArrayRegion(data, 0, length, rows);
    if (env->ExceptionCheck()) return -1;
    int n = offers::order({rows, length}, count, indices);
    if (n > 0) env->SetIntArrayRegion(order, 0, n, indices);
    return n;
}

CORE(jint, serviceIndex)(JNIEnv* env, jclass, jstring labels, jint count, jstring service) {
    Input<offers::kUnits> names;
    Input<text::kName> term;
    if (!names.read(env, labels) || !term.read(env, service)) return -2;
    return offers::service(names.view(), count, term.view());
}

CORE(jboolean, titleMatches)(JNIEnv* env, jclass, jcharArray data, jint length,
                            jint primary, jint extra, jintArray positions) {
    if (!data || !positions || length < 0 || length > offers::kIdUnits ||
        env->GetArrayLength(data) < length || extra < 0 || extra > offers::kTitles ||
        env->GetArrayLength(positions) < extra) return false;
    jchar ids[offers::kIdUnits];
    jint indices[offers::kTitles];
    env->GetCharArrayRegion(data, 0, length, ids);
    if (env->ExceptionCheck() || !offers::matches({ids, length}, primary, extra, indices)) return false;
    if (extra) env->SetIntArrayRegion(positions, 0, extra, indices);
    return true;
}

// Only the final indices cross back to the UI for a supported query. If a
// label needs Android's Unicode rules, return partial scores instead.
CORE(jint, search)(JNIEnv* env, jclass, jcharArray catalog, jint length, jint count,
                   jstring query, jcharArray kinds, jint actions, jintArray winners, jbyteArray partial) {
    constexpr int limit = 14, capacity = 2048;
    Input<text::kQuery> q;
    if (!catalog || !winners || !partial || !q.read(env, query)
            || count < 1 || count > capacity || actions < 0 || actions > count
            || length < 2 * count || length > 65536 || env->GetArrayLength(catalog) < length
            || env->GetArrayLength(partial) < count || env->GetArrayLength(winners) < limit) return -1;
    jchar categories[(text::kQuery + 7) / 8];
    if (kinds) {
        int units = (q.length + 7) / 8;
        if (env->GetArrayLength(kinds) < units) return -1;
        env->GetCharArrayRegion(kinds, 0, units, categories);
        if (env->ExceptionCheck()) return -1;
    }
    jbyte scores[capacity];
    jchar data[text::kSearchWindow];
    int status = text::scoreBlocks(length, q.view(), count, actions, scores, kinds ? categories : nullptr,
        [&](int start, int take) -> const jchar* {
            env->GetCharArrayRegion(catalog, start, take, data);
            return env->ExceptionCheck() ? nullptr : data;
        });
    if (status < 0) return -1;
    if (status > 0) {
        env->SetByteArrayRegion(partial, 0, count, scores);
        return -2;
    }
    jint sorted[limit];
    int n = 0;
    for (int rank = 0; rank <= 4 && n < limit; ++rank)
        for (int i = 0; i < count && n < limit; ++i)
            if (scores[i] == rank) sorted[n++] = i;
    if (n) env->SetIntArrayRegion(winners, 0, n, sorted);
    return n;
}

#ifdef __ANDROID__
#include "airplay/airplay_planar.h"
CORE(jboolean, mirrorDraw)(JNIEnv* env, jclass, jintArray state, jobject data, jint offset,
        jint iw, jint ih, jint stride, jint slice, jint sw, jint sh,
        jboolean full, jboolean sd, jint zoom) {
    if (!state || env->GetArrayLength(state)!=10 || offset<0) return false;
    auto* ptr=data ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(data)) : nullptr;
    const auto bytes=data ? env->GetDirectBufferCapacity(data) : 0;
    if (bytes<offset || (data && !ptr)) return false;
    jint values[10];
    env->GetIntArrayRegion(state,0,10,values);
    if (!planar::draw(values, ptr ? ptr+offset : nullptr, bytes-offset, iw, ih, stride,
                      slice, sw, sh, full, sd, zoom)) return false;
    if (ptr) env->SetIntArrayRegion(state,0,10,values);
    return true;
}
#endif
