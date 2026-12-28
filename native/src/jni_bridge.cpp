// SPDX-License-Identifier: MIT
#ifdef __ANDROID__
#include <jni.h>
#include <cstring>
#include <vector>
#include "chaosvr/acoustic_limiter.h"
#include "chaosvr/atw_compositor.h"
#include "chaosvr/hrtf_mixer.h"
#include "chaosvr/kid_ipd.h"
#include "chaosvr/version.h"
#include "chaosvr/world_catalog.h"

extern "C" JNIEXPORT jstring JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeGetVersion(JNIEnv* env, jclass /*clazz*/) {
    return env->NewStringUTF(chaosvr::engine_version());
}

extern "C" JNIEXPORT jfloat JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeClampKidIpdMm(JNIEnv* /*env*/, jclass /*clazz*/,
                                                             jfloat requested_mm) {
    return chaosvr::KidIpdEngine::clampAndSnapMm(requested_mm);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeNegotiateRefreshHz(JNIEnv* env, jclass /*clazz*/,
                                                                  jintArray rates) {
    std::vector<int> list;
    if (rates != nullptr) {
        const jsize len = env->GetArrayLength(rates);
        list.resize(static_cast<size_t>(len));
        env->GetIntArrayRegion(rates, 0, len, reinterpret_cast<jint*>(list.data()));
    }
    return chaosvr::AtwCompositor::negotiateRefreshRateHz(list);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeWorldTriangleBudget(JNIEnv* env, jclass /*clazz*/,
                                                                   jstring slug) {
    if (slug == nullptr) {
        return static_cast<jint>(120000);
    }
    const char* raw = env->GetStringUTFChars(slug, nullptr);
    if (raw == nullptr) {
        return static_cast<jint>(120000);
    }
    uint32_t budget = 120000;
    if (std::strcmp(raw, "voxel-bastion") == 0) {
        budget = chaosvr::WorldCatalog::kVoxelBastionMaxTrisPerEye;
    } else {
        for (const auto& w : chaosvr::WorldCatalog::worlds()) {
            if (std::strcmp(w.slug, raw) == 0) {
                budget = w.max_triangles_per_eye;
                break;
            }
        }
    }
    env->ReleaseStringUTFChars(slug, raw);
    return static_cast<jint>(budget);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeMixHrtfSurround(
    JNIEnv* env,
    jclass /*clazz*/,
    jint channel_count,
    jfloatArray interleaved_pcm,
    jint sample_rate_hz,
    jfloat qx,
    jfloat qy,
    jfloat qz,
    jfloat qw,
    jint room_preset) {
    if (interleaved_pcm == nullptr || channel_count <= 0) {
        return env->NewFloatArray(0);
    }
    const jsize len = env->GetArrayLength(interleaved_pcm);
    if (len < channel_count) {
        return env->NewFloatArray(0);
    }
    std::vector<float> input(static_cast<size_t>(len));
    env->GetFloatArrayRegion(interleaved_pcm, 0, len, input.data());

    chaosvr::ChannelLayout layout = chaosvr::ChannelLayout::Stereo;
    if (channel_count == 1) layout = chaosvr::ChannelLayout::Mono;
    else if (channel_count == 6) layout = chaosvr::ChannelLayout::Surround51;
    else if (channel_count == 8) layout = chaosvr::ChannelLayout::Surround71;

    chaosvr::AcousticSafetyLimiter limiter;
    chaosvr::ResonanceHrtfMixer mixer([&limiter](std::vector<chaosvr::StereoFrame>& pcm) {
        limiter.processInPlace(pcm);
    });
    if (room_preset == 0) mixer.setRoomPreset(chaosvr::RoomPreset::Dry);
    else if (room_preset == 2) mixer.setRoomPreset(chaosvr::RoomPreset::Hall);
    else mixer.setRoomPreset(chaosvr::RoomPreset::Warm);

    std::vector<chaosvr::StereoFrame> mixed;
    const chaosvr::Quat pose{qw, qx, qy, qz};
    mixer.mixBlock(layout, input, sample_rate_hz, pose, mixed);

    std::vector<float> out(mixed.size() * 2);
    for (size_t i = 0; i < mixed.size(); ++i) {
        out[i * 2] = mixed[i].left;
        out[i * 2 + 1] = mixed[i].right;
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (result != nullptr && !out.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    return result;
}
#endif
