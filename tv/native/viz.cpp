// The MilkDrop visualizer's bridge: one projectM instance per view, driven from that view's GL thread only.
// Every call below runs on that thread, so no locking is needed; nothing here is global.

#include <android/log.h>
#include <jni.h>

#include <string>

#include <projectM-4/projectM.h>

#define TAG "BeeSonicViz"

namespace {

struct Engine {
    projectm_handle pm = nullptr;
    /** Set by projectM's callback, which runs inside projectm_load_preset_data. */
    bool failed = false;
    std::string why;
};

void onFailed(const char *, const char *message, void *data) {
    auto *e = static_cast<Engine *>(data);
    e->failed = true;
    e->why = message ? message : "";
}

Engine *engine(jlong h) { return reinterpret_cast<Engine *>(h); }

} // namespace

extern "C" {

/** A new engine in the GL context current on this thread; 0 when projectM could not start (no GLES 3). */
JNIEXPORT jlong JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeCreate(
        JNIEnv *, jclass, jint width, jint height, jint meshW, jint meshH, jint fps) {
    projectm_handle pm = projectm_create();
    if (!pm) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "projectm_create failed");
        return 0;
    }
    auto *e = new Engine();
    e->pm = pm;
    projectm_set_window_size(pm, width, height);
    projectm_set_mesh_size(pm, meshW, meshH);
    projectm_set_fps(pm, fps);
    projectm_set_aspect_correction(pm, true);
    // The app chooses the presets; projectM never switches on its own, and a change is a cut, never a blend that
    // renders two presets at once.
    projectm_set_preset_locked(pm, true);
    projectm_set_hard_cut_enabled(pm, false);
    projectm_set_soft_cut_duration(pm, 0.0);
    projectm_set_preset_duration(pm, 86400.0);
    projectm_set_preset_switch_failed_event_callback(pm, onFailed, e);
    return reinterpret_cast<jlong>(e);
}

/** Frees the engine. Its GL objects go too, so call it with the engine's context (or a fresh one, which has none). */
JNIEXPORT void JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeDestroy(JNIEnv *, jclass, jlong h) {
    Engine *e = engine(h);
    if (!e) return;
    projectm_destroy(e->pm);
    delete e;
}

JNIEXPORT void JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeResize(JNIEnv *, jclass, jlong h, jint width, jint height) {
    Engine *e = engine(h);
    if (e && width > 0 && height > 0) projectm_set_window_size(e->pm, width, height);
}

JNIEXPORT void JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeRender(JNIEnv *, jclass, jlong h) {
    Engine *e = engine(h);
    if (e) projectm_opengl_render_frame(e->pm);
}

/** [frames] stereo frames, LRLR, -1..1. The array is only read: JNI_ABORT spares the copy back. */
JNIEXPORT void JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeAddPcm(JNIEnv *env, jclass, jlong h, jfloatArray pcm, jint frames) {
    Engine *e = engine(h);
    if (!e || frames <= 0) return;
    auto *data = static_cast<jfloat *>(env->GetPrimitiveArrayCritical(pcm, nullptr));
    if (!data) return;
    projectm_pcm_add_float(e->pm, data, static_cast<unsigned int>(frames), PROJECTM_STEREO);
    env->ReleasePrimitiveArrayCritical(pcm, data, JNI_ABORT);
}

/** Switches to the preset in [text] (a .milk file's contents); false, with the old one still showing, when it is broken. */
JNIEXPORT jboolean JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeLoad(JNIEnv *env, jclass, jlong h, jstring text) {
    Engine *e = engine(h);
    if (!e) return JNI_FALSE;
    const char *data = env->GetStringUTFChars(text, nullptr);
    if (!data) return JNI_FALSE;
    e->failed = false;
    projectm_load_preset_data(e->pm, data, false);
    env->ReleaseStringUTFChars(text, data);
    if (e->failed) __android_log_print(ANDROID_LOG_WARN, TAG, "preset refused: %s", e->why.c_str());
    return e->failed ? JNI_FALSE : JNI_TRUE;
}

/** The pixels of song image [name] (RGBA, rows from the top, in a direct buffer), for presets' sampler_<name>. */
JNIEXPORT void JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeSetTexture(
        JNIEnv *env, jclass, jlong h, jstring name, jint width, jint height, jobject rgba) {
    Engine *e = engine(h);
    if (!e) return;
    auto *pixels = static_cast<const unsigned char *>(env->GetDirectBufferAddress(rgba));
    if (!pixels || env->GetDirectBufferCapacity(rgba) < static_cast<jlong>(width) * height * 4) return;
    const char *n = env->GetStringUTFChars(name, nullptr);
    if (!n) return;
    projectm_bs_set_texture(e->pm, n, width, height, pixels);
    env->ReleaseStringUTFChars(name, n);
}

/** Song values for presets: song1 to song48. */
JNIEXPORT void JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeSetVars(JNIEnv *env, jclass, jlong h, jfloatArray values, jint count) {
    Engine *e = engine(h);
    if (!e || count <= 0) return;
    jfloat buffer[PROJECTM_BS_SONG_VARS];
    const jint n = count < PROJECTM_BS_SONG_VARS ? count : PROJECTM_BS_SONG_VARS;
    env->GetFloatArrayRegion(values, 0, n, buffer);
    projectm_bs_set_vars(e->pm, buffer, n);
}

/** Whether a frame ends on the screen (the default), or only in [nativeOutputTexture] for the app to draw. */
JNIEXPORT void JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeSetPresent(JNIEnv *, jclass, jlong h, jboolean present) {
    Engine *e = engine(h);
    if (e) projectm_bs_set_present(e->pm, present ? 1 : 0);
}

/** The texture holding the last frame; 0 with none. */
JNIEXPORT jint JNICALL Java_com_beesonic_tv_viz_Milkdrop_nativeOutputTexture(JNIEnv *, jclass, jlong h) {
    Engine *e = engine(h);
    return e ? static_cast<jint>(projectm_bs_output_texture(e->pm)) : 0;
}

} // extern "C"
