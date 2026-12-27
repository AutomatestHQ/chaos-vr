// SPDX-License-Identifier: MIT
#ifdef __ANDROID__
#include <jni.h>
#include "chaosvr/version.h"

extern "C" JNIEXPORT jstring JNICALL
Java_org_automatest_chaosvr_NativeBridge_nativeGetVersion(JNIEnv* env, jclass /*clazz*/) {
    return env->NewStringUTF(chaosvr::engine_version());
}
#endif
