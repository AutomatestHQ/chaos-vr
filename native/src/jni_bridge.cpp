// SPDX-License-Identifier: MIT
#ifdef __ANDROID__
#include <jni.h>
#include <cstring>
#include <mutex>
#include <vector>
#include "chaosvr/acoustic_limiter.h"
#include "chaosvr/atw_compositor.h"
#include "chaosvr/hrtf_mixer.h"
#include "chaosvr/hrtf_session.h"
#include "chaosvr/kid_ipd.h"
#include "chaosvr/version.h"
#include "chaosvr/remote_play_pipeline.h"
#include "chaosvr/world_catalog.h"

namespace {
std::mutex& globalRemotePlayMutex() {
    static std::mutex mtx;
    return mtx;
}

chaosvr::SurroundMatrixUpmixer71& globalRemotePlayUpmixer() {
    static chaosvr::SurroundMatrixUpmixer71 upmixer;
    return upmixer;
}

chaosvr::HrtfAudioSession& globalRemotePlayHrtfSession() {
    static chaosvr::HrtfAudioSession session;
    return session;
}

chaosvr::HrtfAudioSession& globalHrtfSession() {
    static chaosvr::HrtfAudioSession session;
    return session;
}
}  // namespace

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

    const chaosvr::Quat pose{qw, qx, qy, qz};
    const std::vector<float> out = globalHrtfSession().mixBlock(
        static_cast<int>(channel_count),
        input,
        static_cast<int>(sample_rate_hz),
        pose,
        static_cast<int>(room_preset));

    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (result != nullptr && !out.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeResetHrtfSession(JNIEnv* /*env*/, jclass /*clazz*/) {
    globalHrtfSession().reset();
}

extern "C" JNIEXPORT void JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeResetRemotePlayHrtfSession(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(globalRemotePlayMutex());
    globalRemotePlayUpmixer().reset();
    globalRemotePlayHrtfSession().reset();
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeMixRemotePlaySurround71(
    JNIEnv* env, jclass /*clazz*/, jint input_channels, jfloatArray interleaved_pcm,
    jint sample_rate_hz, jfloat qx, jfloat qy, jfloat qz, jfloat qw, jint room_preset) {
    if (interleaved_pcm == nullptr || input_channels <= 0) return env->NewFloatArray(0);
    const jsize len = env->GetArrayLength(interleaved_pcm);
    if (len < input_channels) return env->NewFloatArray(0);
    std::vector<float> input(static_cast<size_t>(len));
    env->GetFloatArrayRegion(interleaved_pcm, 0, len, input.data());
    std::vector<float> out;
    {
        std::lock_guard<std::mutex> lock(globalRemotePlayMutex());
        out = globalRemotePlayUpmixer().processGameAudioToBinaural(
            static_cast<int>(input_channels), input, static_cast<int>(sample_rate_hz),
            chaosvr::Quat{qw, qx, qy, qz}, static_cast<int>(room_preset), globalRemotePlayHrtfSession());
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (result != nullptr && !out.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    return result;
}
#endif
