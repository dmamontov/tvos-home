#pragma once
#include <string_view>

namespace optimization {
using S = std::string_view;
enum Group { Review, Ads, Analytics, Apps, Protected, PlayStore, SearchAssistant, Assistant, AssistantHelper };
enum Step { Skip, Apply, Done, Failed, Conflict, Unknown };

// 0 = unknown, 1 = candidate, 2 = reviewed device/firmware and inventory.
// Never infer equivalence between different boards from the marketing name.
inline int confidence(bool model, bool brand, bool board, bool product, bool firmware,
                      bool os, bool ambiguous, int present, int total, bool reviewed) {
    if (!model || !brand) return 0;
    if (!reviewed || ambiguous || !board || !product || !os || !firmware || total <= 0 ||
        present < 1 || present > total || 5LL * present < 4LL * total) return 1;
    return 2;
}

inline Group group(S name) {
    if (name.empty() || name.size()>255 || name.front()=='.' || name.back()=='.' ||
        name.find('.')==S::npos || name.find("..")!=S::npos) return Protected;
    for (char ch:name) if (!(ch>='a' && ch<='z') && !(ch>='A' && ch<='Z') &&
        !(ch>='0' && ch<='9') && ch!='_' && ch!='.') return Protected;
    if (name=="com.dmamontov.tvoshome") return Protected;
    for (S p: {"bluetooth","networkstack","inputmethod","permissioncontroller","systemui",
               "setupwraith","tvinput","accessibility","talkback","launcher","mediashell",
               ".drm", ".wifi", ".settings", ".keyboard", ".remotecontrol", ".tuner",
               "packageinstaller", ".updateservice", ".webview.", ".gms", ".leanbacklauncher."})
        if (name.find(p)!=S::npos) return Protected;
    // Separate opt-in choices, never profile recommendations. Katniss supplies both features.
    if (name=="com.android.vending") return PlayStore;
    if (name=="com.google.android.katniss" || name=="com.google.android.googlequicksearchbox")
        return SearchAssistant;
    if (name=="com.google.android.apps.googleassistant") return Assistant;
    if (name=="com.google.android.tv.assistant") return AssistantHelper;
    // Only explicit names can enter a quick cleanup. Everything else stays in manual review.
    if (name=="com.google.android.tvrecommendations" || name=="android.autoinstalls.config.xiaomi.amelie" ||
        name=="com.mitv.tvhome.michannel" || name=="com.xm.webcontent" ||
        name=="com.mitv.tvhome.mitvplus") return Ads;
    if (name=="com.miui.tv.analytics" || name=="com.xiaomi.statistic") return Analytics;
    if (name=="com.google.android.play.games" || name=="com.google.android.videos" ||
        name=="com.xiaomi.mimusic2" || name=="com.xiaomi.mitv.tvmanager") return Apps;
    return Review;
}

enum Capability { Verified, NeedsAccess, Partial, Unverified, Blocked };
inline Capability capability(bool supported, bool authorized, bool partial, bool blocked) {
    if (blocked) return Blocked;
    if (!supported) return Unverified;
    if (partial) return Partial;
    return authorized ? Verified : NeedsAccess;
}

// State comparison is independent of Android's representation (package/setting).
// A missed acknowledgement cannot authorize a write if the state has since drifted.
inline Step decide(int phase, bool readable, bool before, bool after, bool owned, bool allowed) {
    if (!readable) return Unknown;
    if (phase==0) {
        if (after) return Skip;
        if (!before) return Conflict;
        return allowed ? Apply : Skip;
    }
    if (phase==1) return after ? Done : before ? Failed : Conflict;
    if (phase==2 && owned) {
        if (before) return Skip;
        if (!after) return Conflict;
        return allowed ? Apply : Skip;
    }
    return Skip;
}
}
