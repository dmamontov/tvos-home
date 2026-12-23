#pragma once
#include "airplay/airplay_peers.h"
#include <cstring>

// Compiled with the pinned bridge. Each callback gets the base pointer
// installed by android_callbacks_fill. The server owns this context until
// raop_destroy has joined the receiver threads.
struct PairedContext : android_callback_ctx_t {
    airplay::Peers peers;
    jmethodID onDisplayKind = nullptr;
    // The only value passed to the UI is the display family. Do not retain device
    // identifiers, names or models, and leave the receiver's admission result alone.
    static void displayKind(void* cls, char*, char* model, char*, bool*) {
        auto& ctx = get(cls);
        if (!ctx.onDisplayKind || !model || !*model) return;
        const jint kind = !std::strncmp(model, "iPhone", 6) ? 1 : 2;
        JNIEnv* env = nullptr;
        const auto result = ctx.jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (result == JNI_EDETACHED) {
            if (ctx.jvm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        } else if (result != JNI_OK) return;
        env->CallVoidMethod(ctx.callback_obj, ctx.onDisplayKind, kind);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            LOGE("AirPlay display type unavailable");
        }
        if (result == JNI_EDETACHED) ctx.jvm->DetachCurrentThread();
    }
    static PairedContext& get(void* cls) {
        return *static_cast<PairedContext*>(static_cast<android_callback_ctx_t*>(cls));
    }
    static bool known(void* cls, const char* key) {
        bool found = get(cls).peers.known(key);
        LOGI("AirPlay pairing lookup: %s", found ? "known" : "new");
        return found;
    }
    static void remember(void* cls, const char*, const char* key, const char*) {
        if (get(cls).peers.remember(key)) LOGI("AirPlay pairing saved");
        else LOGE("AirPlay pairing not saved");
    }
};
