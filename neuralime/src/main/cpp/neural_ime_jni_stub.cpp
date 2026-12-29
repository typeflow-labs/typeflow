// SPDX-License-Identifier: GPL-3.0-only
// Open-source fallback JNI stub for TypeFlow UI builds without proprietary TypeFlow Core weights.
// Official release APKs link the prebuilt TypeFlow Core neural engine (`libjni_neuralime.so`).
#include <jni.h>

namespace {
jobjectArray empty_string_array(JNIEnv* env) {
    jclass str_cls = env->FindClass("java/lang/String");
    return env->NewObjectArray(0, str_cls, nullptr);
}
}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeInitFromAssets(JNIEnv*, jclass, jobject, jstring) {
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeIsReady(JNIEnv*, jclass) {
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeSetAppPackage(JNIEnv*, jclass, jstring) {}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeUpdateLayout(
    JNIEnv*, jclass, jstring, jfloat, jfloat, jintArray, jfloatArray, jfloatArray, jfloatArray, jfloatArray, jint
) {}

JNIEXPORT jobjectArray JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeDecodeSwipe(
    JNIEnv* env, jclass, jintArray, jintArray, jintArray, jint, jstring
) {
    return empty_string_array(env);
}

JNIEXPORT jobjectArray JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeDecodeTaps(
    JNIEnv* env, jclass, jintArray, jintArray, jintArray, jint, jstring, jstring
) {
    return empty_string_array(env);
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeOnWordCommitted(
    JNIEnv*, jclass, jstring, jstring, jintArray, jintArray, jint
) {}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeOnBackspaceUnlearn(JNIEnv*, jclass, jstring) {}

JNIEXPORT jstring JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeBootstrapMessages(
    JNIEnv* env, jclass, jobjectArray, jobjectArray, jint
) {
    return env->NewStringUTF("{}");
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeSetPolicyFlags(
    JNIEnv*, jclass, jboolean, jboolean, jboolean, jboolean
) {}

JNIEXPORT jstring JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeGetStatsJson(JNIEnv* env, jclass) {
    return env->NewStringUTF("{\"ready\":false}");
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeResetPersonalMemory(JNIEnv*, jclass) {}

JNIEXPORT jboolean JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeExportMemoryCapsule(JNIEnv*, jclass, jstring) {
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeImportMemoryCapsule(JNIEnv*, jclass, jstring, jboolean) {
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeSetIncognitoMode(JNIEnv*, jclass, jboolean) {}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeSetAutocorrectMode(JNIEnv*, jclass, jint) {}

JNIEXPORT jstring JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeConsumeLearningEvent(JNIEnv* env, jclass) {
    return env->NewStringUTF("");
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeRevertAutocorrectAndShield(JNIEnv*, jclass, jstring, jstring) {}

JNIEXPORT jboolean JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeAddUserWord(JNIEnv*, jclass, jstring, jboolean) {
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeRemoveUserWord(JNIEnv*, jclass, jstring) {
    return JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_helium314_keyboard_neuralime_NeuralImeJni_nativeGetLearnedWordsJson(JNIEnv* env, jclass, jint) {
    return env->NewStringUTF("[]");
}

}  // extern "C"
