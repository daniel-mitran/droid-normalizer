#include <jni.h>
#include "dn_core.h"

namespace {
struct Ctx { JNIEnv *env; jobject cb; jmethodID mid; double last; };

int on_progress(void *user, double p) {
    auto *c = (Ctx *)user;
    if (p - c->last < 0.005 && p < 1.0 && c->last >= 0) return 0;
    c->last = p;
    jboolean go = c->env->CallBooleanMethod(c->cb, c->mid, (jfloat)p);
    if (c->env->ExceptionCheck()) return 1;
    return go ? 0 : 1;
}
}

// out: [inLufs, inPeak, outLufs, outPeak, gain, limited]
extern "C" JNIEXPORT jint JNICALL
Java_it_mitran_droidnormalizer_NativeEngine_normalize(JNIEnv *env, jobject, jstring in, jstring out,
        jdouble target, jint bitrate, jdoubleArray result, jobject cb) {
    const char *i = env->GetStringUTFChars(in, nullptr);
    if (!i) return DN_E_MEMORY;
    const char *o = env->GetStringUTFChars(out, nullptr);
    if (!o) { env->ReleaseStringUTFChars(in, i); return DN_E_MEMORY; }
    dn_options opt{target, -1.0, 0.5, bitrate};
    dn_result r;
    Ctx ctx{env, cb, env->GetMethodID(env->GetObjectClass(cb), "onProgress", "(F)Z"), -1.0};
    int rc = dn_normalize(i, o, &opt, &r, on_progress, &ctx);
    env->ReleaseStringUTFChars(in, i);
    env->ReleaseStringUTFChars(out, o);
    if (!env->ExceptionCheck()) {
        jdouble v[6] = {r.in_lufs, r.in_peak_db, r.out_lufs, r.out_peak_db, r.gain_db, (double)r.limited};
        env->SetDoubleArrayRegion(result, 0, 6, v);
    }
    return rc;
}
