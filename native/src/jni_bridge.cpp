// SPDX-License-Identifier: MIT
#ifdef __ANDROID__
#include <jni.h>
#include <cstring>
#include <vector>
#include "chaosvr/atw_compositor.h"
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
#endif
