#include <android/asset_manager_jni.h>
#include <jni.h>

#include "qr_code.h"
#include "wechat_detector.h"

#define JNI(type, name) extern "C" JNIEXPORT type JNICALL Java_org_kryptopass_qr_scanner_Native_##name

namespace {

/** The rectangle of the plane that is seen on the screen. Its data is null if it does not fit in the buffer. */
Luma crop(JNIEnv* env, jobject plane, jint stride, jint left, jint top, jint width, jint height)
{
    const auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(plane));
    const jlong size = env->GetDirectBufferCapacity(plane);
    const bool fits = data && left >= 0 && top >= 0 && width > 0 && height > 0 && left + width <= stride
        && static_cast<jlong>(top + height - 1) * stride + left + width <= size;
    return {fits ? data + static_cast<ptrdiff_t>(top) * stride + left : nullptr, width, height, stride};
}

} // namespace

/** UTF-8, because the text of JNI is not. */
JNI(jbyteArray, read)(JNIEnv* env, jobject, jobject plane, jint stride, jint left, jint top, jint width, jint height, jboolean harder, jfloatArray corners)
{
    const Luma luma = crop(env, plane, stride, left, top, width, height);
    if (!luma.data) return nullptr;
    const auto code = readQr(luma, harder);
    if (!code) return nullptr;
    env->SetFloatArrayRegion(corners, 0, 8, code->corners);
    const auto size = static_cast<jsize>(code->text.size());
    jbyteArray text = env->NewByteArray(size);
    if (text) env->SetByteArrayRegion(text, 0, size, reinterpret_cast<const jbyte*>(code->text.data()));
    return text;
}

JNI(jbyteArray, write)(JNIEnv* env, jobject, jbyteArray text)
{
    std::string content(env->GetArrayLength(text), 0);
    env->GetByteArrayRegion(text, 0, static_cast<jsize>(content.size()), reinterpret_cast<jbyte*>(content.data()));
    int side = 0;
    const auto dark = writeQr(content, side);
    jbyteArray cells = env->NewByteArray(static_cast<jsize>(dark.size()));
    if (cells) env->SetByteArrayRegion(cells, 0, static_cast<jsize>(dark.size()), reinterpret_cast<const jbyte*>(dark.data()));
    return cells;
}

JNI(jlong, openDetector)(JNIEnv* env, jobject, jobject assets, jint side)
{
    AAssetManager* manager = AAssetManager_fromJava(env, assets);
    auto* detector = new WeChatDetector(side);
    if (detector->net.load_param(manager, "wechat/detect.param") == 0 && detector->net.load_model(manager, "wechat/detect.bin") == 0)
        return reinterpret_cast<jlong>(detector);
    delete detector;
    return 0;
}

JNI(void, closeDetector)(JNIEnv*, jobject, jlong detector)
{
    delete reinterpret_cast<WeChatDetector*>(detector);
}

/** @param box left, top, right, bottom and score. */
JNI(jboolean, detect)(JNIEnv* env, jobject, jlong detector, jobject plane, jint stride, jint left, jint top, jint width, jint height, jfloatArray box)
{
    const Luma luma = crop(env, plane, stride, left, top, width, height);
    Box best{};
    if (!luma.data || !reinterpret_cast<WeChatDetector*>(detector)->detect(luma, best)) return false;
    const float values[] = {best.left, best.top, best.right, best.bottom, best.score};
    env->SetFloatArrayRegion(box, 0, 5, values);
    return true;
}
