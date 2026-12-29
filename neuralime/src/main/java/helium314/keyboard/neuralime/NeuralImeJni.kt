// SPDX-License-Identifier: Apache-2.0
package helium314.keyboard.neuralime

import android.content.res.AssetManager
import android.util.Log

object NeuralImeJni {
    private const val TAG = "NeuralImeJni"

    @JvmField
    val isLibraryLoaded: Boolean = try {
        try { System.loadLibrary("onnxruntime") } catch (_: UnsatisfiedLinkError) {}
        System.loadLibrary("jni_neuralime")
        true
    } catch (t: Throwable) {
        Log.e(TAG, "Failed to load native libjni_neuralime.so", t)
        false
    }

    @JvmStatic
    external fun nativeInitFromAssets(assetManager: AssetManager, profileSavePath: String): Boolean

    @JvmStatic
    external fun nativeIsReady(): Boolean

    @JvmStatic
    external fun nativeSetAppPackage(packageName: String)

    @JvmStatic
    external fun nativeUpdateLayout(
        lang: String,
        kbWidth: Float,
        kbHeight: Float,
        codes: IntArray,
        cx: FloatArray,
        cy: FloatArray,
        rx: FloatArray,
        ry: FloatArray,
        numKeys: Int
    )

    @JvmStatic
    external fun nativeDecodeSwipe(
        xs: IntArray,
        ys: IntArray,
        ts: IntArray,
        numPoints: Int,
        contextText: String
    ): Array<String>

    @JvmStatic
    external fun nativeDecodeTaps(
        xs: IntArray?,
        ys: IntArray?,
        ts: IntArray?,
        numTaps: Int,
        typedWord: String,
        contextText: String
    ): Array<String>

    @JvmStatic
    external fun nativeOnWordCommitted(
        word: String,
        contextText: String,
        tapXs: IntArray?,
        tapYs: IntArray?,
        numTaps: Int
    )

    @JvmStatic
    external fun nativeOnBackspaceUnlearn(cancelledWord: String)

    @JvmStatic
    external fun nativeBootstrapMessages(
        registers: Array<String>,
        messages: Array<String>,
        minFreq: Int
    ): String

    @JvmStatic
    external fun nativeSetPolicyFlags(
        preferEOverYo: Boolean,
        abstentionGate: Boolean,
        tttEnabled: Boolean,
        dualLayout: Boolean
    )

    @JvmStatic
    external fun nativeGetStatsJson(): String

    @JvmStatic
    external fun nativeResetPersonalMemory()

    @JvmStatic
    external fun nativeExportMemoryCapsule(dstPath: String): Boolean

    @JvmStatic
    external fun nativeImportMemoryCapsule(srcPath: String, merge: Boolean): Boolean

    @JvmStatic
    external fun nativeSetIncognitoMode(incognito: Boolean)

    @JvmStatic
    external fun nativeSetAutocorrectMode(mode: Int)

    @JvmStatic
    external fun nativeConsumeLearningEvent(): String

    @JvmStatic
    external fun nativeRevertAutocorrectAndShield(origWord: String, correctedWord: String)

    @JvmStatic
    external fun nativeAddUserWord(word: String, addShield: Boolean): Boolean

    @JvmStatic
    external fun nativeRemoveUserWord(word: String): Boolean

    @JvmStatic
    external fun nativeGetLearnedWordsJson(maxItems: Int): String
}
