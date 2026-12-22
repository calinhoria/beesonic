// projectM in a web page: one canvas, driven from projectm.js. The settings are those of the TV (tv/native/viz.cpp).
#include <emscripten.h>
#include <emscripten/html5_webgl.h>

#include <string>

#include <projectM-4/projectM.h>

namespace {

projectm_handle pm = nullptr;
EMSCRIPTEN_WEBGL_CONTEXT_HANDLE context = 0;
bool failed = false;
std::string why;

void onFailed(const char *, const char *message, void *) {
    failed = true;
    why = message ? message : "";
}

} // namespace

extern "C" {

/** Starts on the canvas a CSS selector names; 0 when there is no WebGL 2. */
EMSCRIPTEN_KEEPALIVE int viz_start(const char *canvas, int width, int height) {
    EmscriptenWebGLContextAttributes a;
    emscripten_webgl_init_context_attributes(&a);
    a.majorVersion = 2;
    a.alpha = a.depth = a.stencil = a.antialias = false;
    a.powerPreference = EM_WEBGL_POWER_PREFERENCE_HIGH_PERFORMANCE;
    context = emscripten_webgl_create_context(canvas, &a);
    if (context <= 0 || emscripten_webgl_make_context_current(context) != EMSCRIPTEN_RESULT_SUCCESS) return 0;
    // The grid of motion vectors is a texture of floats, drawn to and read smoothly.
    for (const char *name : {"EXT_color_buffer_float", "OES_texture_float", "OES_texture_float_linear"})
        emscripten_webgl_enable_extension(context, name);
    pm = projectm_create();
    if (!pm) return 0;
    projectm_set_window_size(pm, width, height);
    projectm_set_mesh_size(pm, 48, 36);
    projectm_set_fps(pm, 60);
    projectm_set_aspect_correction(pm, true);
    // The page chooses the presets, and a change is a cut.
    projectm_set_preset_locked(pm, true);
    projectm_set_hard_cut_enabled(pm, false);
    projectm_set_soft_cut_duration(pm, 0.0);
    projectm_set_preset_duration(pm, 86400.0);
    projectm_set_preset_switch_failed_event_callback(pm, onFailed, nullptr);
    return 1;
}

EMSCRIPTEN_KEEPALIVE void viz_size(int width, int height) { projectm_set_window_size(pm, width, height); }

/** The text of a .milk file. Null when it is shown, else why not; the one before goes on then. */
EMSCRIPTEN_KEEPALIVE const char *viz_load(const char *text) {
    failed = false;
    projectm_load_preset_data(pm, text, false);
    return failed ? why.c_str() : nullptr;
}

EMSCRIPTEN_KEEPALIVE void viz_push(const float *pcm, int frames) {
    projectm_pcm_add_float(pm, pcm, static_cast<unsigned int>(frames), PROJECTM_STEREO);
}

EMSCRIPTEN_KEEPALIVE void viz_draw() { projectm_opengl_render_frame(pm); }

} // extern "C"
