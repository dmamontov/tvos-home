#pragma once
#include "system/profiles.h"

// Read-only package matching for the model picker. These flags never authorize
// disabling or launching a package. The platform owns package visibility.
namespace families {
using text::View;
enum Family { Other, Tcl, Philips, Sony, Xiaomi, Hisense, Skyworth, Haier, Changhong,
              Vestel, Cvte, Zeasn, Sdmc, Scbc, Amazon, Realtek, Amlogic, Mediatek };
constexpr int Installed = 32, Generic = 64, Batch = 256, Fields = 8, MaxRows = 1024;
constexpr int bit(int family) { return family ? 1 << (family - 1) : 0; }

template<size_t N>
inline bool starts(const char* name, const char (&s)[N]) {
    return !strncmp(name, s, N - 1);
}

inline bool generic(const char* p) {
    if (!*p || !strcmp(p, "android")) return true;
    static constexpr const char* prefixes[] = {
        "com.android.", "com.google.", "android.", "fusion.android.",
        "com.netflix.", "com.amazon.amazonvideo", "com.amazon.avod", "com.disney.",
        "com.spotify.", "com.apple.atve", "tv.pluto.", "com.tubitv", "com.wbd.",
        "com.hbo.", "com.peacock", "com.fubo", "com.hulu.", "in.startv.",
        "com.tencent.", "com.iqiyi.", "com.facebook.", "com.rakuten.",
        "com.plexapp.", "com.deezer.", "com.dazn", "com.crunchyroll.",
        "air.com.vudu.", "com.cbs.", "com.espn.", "com.mlb.", "org.videolan.",
        "org.smarttube.", "com.teamst.vanced", "com.kodi.", "org.xbmc."
    };
    for (auto prefix : prefixes) if (*p == *prefix && !strncmp(p, prefix, strlen(prefix))) return true;
    return false;
}

inline int vendor(const char* p) {
    if (starts(p,"com.tcl.") || starts(p,"cn.tcl.") || starts(p,"com.falcon.") ||
        starts(p,"com.ffalcon.") || starts(p,"com.tcltv.") || strstr(p,".tcl.")) return Tcl;
    if (starts(p,"org.droidtv.") || starts(p,"com.tpvision.") || starts(p,"com.philips.") ||
        strstr(p,".droidtv.") || strstr(p,".tpvision.")) return Philips;
    if (starts(p,"com.sony.") || strstr(p,".bravia.") || strstr(p,".sonydtv.")) return Sony;
    if (starts(p,"com.xiaomi.") || starts(p,"com.mitv.") || starts(p,"com.miui.") ||
        starts(p,"com.mi.tv.") || starts(p,"com.duokan.")) return Xiaomi;
    if (starts(p,"com.hisense.") || starts(p,"com.jamdeo.") || strstr(p,".hisense.")) return Hisense;
    if (starts(p,"com.skyworth.") || starts(p,"com.coocaa.") || starts(p,"com.tianci.") ||
        starts(p,"com.sdt.")) return Skyworth;
    if (starts(p,"com.haier.") || starts(p,"com.haierubic.") || starts(p,"com.homwee.")) return Haier;
    if (starts(p,"com.changhong.") || starts(p,"com.gdch.") || starts(p,"cn.changhong.")) return Changhong;
    if (starts(p,"com.vestel.") || starts(p,"com.beko.") || starts(p,"com.arcelik.")) return Vestel;
    if (starts(p,"com.cvte.") || starts(p,"cn.cvte.") || starts(p,"com.cultraview.")) return Cvte;
    if (starts(p,"com.zeasn.") || starts(p,"cn.zeasn.") || starts(p,"com.whaleos.")) return Zeasn;
    if (starts(p,"com.sdmc.") || starts(p,"com.nes.") || starts(p,"com.sei.")) return Sdmc;
    if (starts(p,"com.apps.") || starts(p,"com.mk.tv.") || starts(p,"com.oceanwing.") ||
        starts(p,"com.zhixin.")) return Scbc;
    if (starts(p,"com.amazon.tv.") || starts(p,"com.amazon.fireos") || starts(p,"com.amazon.device.")) return Amazon;
    if (starts(p,"com.realtek.") || starts(p,"com.rtk.")) return Realtek;
    if (starts(p,"com.droidlogic.") || starts(p,"com.amlogic.") || starts(p,"com.meson.")) return Amlogic;
    if (starts(p,"com.mediatek.") || starts(p,"com.mstar.") || starts(p,"com.mtk.")) return Mediatek;
    return Other;
}

inline int classify(View name) {
    char text[257];
    if (name.size > 256) return -1;
    for (int i = 0; i < name.size; ++i) {
        int ch = name.data[i];
        if (ch <= 0 || ch > 127) return -1; // platform Unicode case folding
        text[i] = char(ch >= 'A' && ch <= 'Z' ? ch + 32 : ch);
    }
    text[name.size] = 0;
    return vendor(text) | (generic(text) ? Generic : 0);
}

// Metadata is often hundreds of characters long. Scan it once and dispatch
// aliases by their first letter. The TV and the catalog use different aliases.
inline int aliases(View t, bool hw) {
    int mask = 0;
    for (int i = 0; i < t.size; ++i) {
        switch (t.data[i]) {
        case 'a':
            if (t.at(i,"arcelik")) mask |= bit(Vestel);
            break;
        case 'b':
            if (t.at(i,"bravia")) mask |= bit(Sony);
            if (t.at(i,"beko")) mask |= bit(Vestel);
            break;
        case 'c':
            if (t.at(i,"coocaa")) mask |= bit(Skyworth);
            if (t.at(i,"changhong") || t.at(i,"chiq")) mask |= bit(Changhong);
            break;
        case 'd':
            if (t.at(i,"droidtv")) mask |= bit(Philips);
            break;
        case 'f':
            if (t.at(i,"ffalcon")) mask |= bit(Tcl);
            break;
        case 'g':
            if (t.at(i,"grundig")) mask |= bit(Vestel);
            break;
        case 'h':
            if (t.at(i,"hisense")) mask |= bit(Hisense);
            if (t.at(i,"haier") || t.at(i,"homwee")) mask |= bit(Haier);
            if (!hw && t.at(i,"hitachi")) mask |= bit(Vestel);
            break;
        case 'i':
            if (!hw && t.at(i,"ifalcon")) mask |= bit(Tcl);
            break;
        case 'j':
            if (t.at(i,"jamdeo")) mask |= bit(Hisense);
            if (!hw && t.at(i,"jvc")) mask |= bit(Vestel);
            break;
        case 'm':
            if (t.at(i,"mitv") || (hw ? t.at(i,"mibox") : t.at(i,"mi-box") || t.at(i,"mi-tv"))) mask |= bit(Xiaomi);
            if (t.at(i,"metz")) mask |= bit(Skyworth);
            break;
        case 'o':
            if (!hw && t.at(i,"onn")) mask |= bit(Sdmc);
            break;
        case 'p':
            if (t.at(i,"philips")) mask |= bit(Philips);
            break;
        case 'r':
            if (t.at(i,"redmi")) mask |= bit(Xiaomi);
            break;
        case 's':
            if (t.at(i,"sony")) mask |= bit(Sony);
            if (t.at(i,"skyworth") || t.at(i,"strong")) mask |= bit(Skyworth);
            if (!hw && t.at(i,"sharp")) mask |= bit(Sdmc);
            break;
        case 't':
            if (t.at(i,"tcl") || t.at(i,"thomson")) mask |= bit(Tcl);
            if (hw ? t.at(i,"tpv") : t.at(i,"tpvision")) mask |= bit(Philips);
            if (t.at(i,"toshiba")) mask |= bit(Hisense);
            if (!hw && t.at(i,"telefunken")) mask |= bit(Vestel);
            break;
        case 'v':
            if (t.at(i,"vestel")) mask |= bit(Vestel);
            break;
        case 'w':
            if (!hw && t.at(i,"walmart")) mask |= bit(Sdmc);
            break;
        case 'x':
            if (t.at(i,"xiaomi")) mask |= bit(Xiaomi);
            break;
        }
    }
    return mask;
}

inline bool mentions(View text, View word) {
    if (word.size < 3) return false;
    for (int i = 0; i <= text.size - word.size; ++i)
        if (text.data[i] == word.data[0] && text.at(i, word)) return true;
    return false;
}

// Result: score, total matched, vendor matches, vendor total, common families,
// then the positions of the first three matching vendor packages in input order.
inline bool row(const int8_t* codes, int n, int tv, View text, View model, View device, View product,
                int32_t* out) {
    int matched = 0, shared = 0, vendors = 0, mask = 0;
    out[5] = out[6] = out[7] = -1;
    for (int i = 0; i < n; ++i) {
        int type = codes[i] & 31;
        if (type > Mediatek || codes[i] < 0) return false;
        mask |= bit(type);
        bool oem = !(codes[i] & Generic);
        if (oem) ++vendors;
        if (!(codes[i] & Installed)) continue;
        ++matched;
        if (oem) {
            if (shared < 3) out[5 + shared] = i;
            ++shared;
        }
    }
    mask |= aliases(text, false);
    int common = mask & tv;
    int hits = (mentions(text, model) ? 1 : 0)
             | (mentions(text, device) ? 2 : 0)
             | (mentions(text, product) ? 4 : 0);
    out[0] = !matched || (tv && mask && !common && !shared) ? INT32_MIN :
             profiles::similarity(matched, n, shared, vendors, common != 0, hits);
    out[1] = matched; out[2] = shared; out[3] = vendors; out[4] = common;
    return true;
}

// Keep every exact hardware match. Other results fill only the remaining slots.
// Strict comparisons preserve the source order when scores are equal.
inline int best(const int32_t* scores, int n, bool hardware, int32_t* indices) {
    int count = 0;
    for (int i = 0; i < n; ++i) {
        int score = scores[i];
        if (score == INT32_MIN || (hardware && score < 35)) continue;
        bool exact = hardware && score >= 100;
        if (!exact && count >= 25 && score <= scores[indices[count - 1]]) continue;
        int j = count;
        while (j && scores[indices[j - 1]] < score) {
            indices[j] = indices[j - 1];
            --j;
        }
        indices[j] = i;
        if (count < 25 || (exact && scores[indices[count]] >= 100)) ++count;
    }
    return count;
}
} // namespace families
