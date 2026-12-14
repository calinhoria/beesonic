// Parses a .milk preset's warp and comp shaders and compiles its per-frame code the way projectM 4.1.8 does, and
// prints what fails.
#include "HLSLParser.h"
#include "HLSLTree.h"
#include "GLSLGenerator.h"
extern "C" {
#include "projectm-eval/api/projectm-eval.h"
// The evaluator asks its host for these; nothing here runs on two threads.
void projectm_eval_memory_host_lock_mutex() {}
void projectm_eval_memory_host_unlock_mutex() {}
}
#include <fstream>
#include <iostream>
#include <regex>
#include <set>
#include <sstream>
using namespace std;
static string header;
// The per-frame equations: a preset with one that does not compile is refused whole.
static bool equations(const string& file, const string& kind, const string& code) {
    if (code.empty()) return true;
    auto *ctx = projectm_eval_context_create(nullptr, nullptr);
    auto *made = projectm_eval_code_compile(ctx, code.c_str());
    if (!made) {
        int line = 0, column = 0;
        const char *why = projectm_eval_get_error(ctx, &line, &column);
        cout << file << " " << kind << ": " << (why ? why : "does not compile") << " (line " << line << ", column " << column << ")\n";
    } else {
        projectm_eval_code_destroy(made);
    }
    projectm_eval_context_destroy(ctx);
    return made != nullptr;
}
static bool check(const string& file, const string& kind, const string& code) {
    if (code.empty()) return true;
    string program = code;
    size_t found = program.find("shader_body");
    if (found == string::npos) { cout << file << " " << kind << ": no shader_body\n"; return false; }
    program.replace(found, 11, kind == "warp" ?
        "\nvoid PS(float4 _vDiffuse : COLOR, float4 _uv : TEXCOORD0, float2 _rad_ang : TEXCOORD1, out float4 _return_value : COLOR0, out float4 _mv_tex_coords : COLOR1)\n" :
        "\nvoid PS(float4 _vDiffuse : COLOR, float2 _uv : TEXCOORD0, float2 _rad_ang : TEXCOORD1, out float4 _return_value : COLOR)\n");
    found = program.find('{', found);
    program.replace(found, 1, kind == "warp" ? "{\nfloat3 ret = 0;\n_mv_tex_coords.xy = _uv.xy;\n" : "{\nfloat3 ret = 0;\n");
    found = program.rfind('}');
    program.replace(found, 1, "_return_value = float4(ret.xyz, 1.0);\n}\n");
    string full = header + (kind == "warp" ? "#define rad _rad_ang.x\n#define ang _rad_ang.y\n#define uv _uv.xy\n#define uv_orig _uv.zw\n"
                                          : "#define rad _rad_ang.x\n#define ang _rad_ang.y\n#define uv _uv.xy\n#define uv_orig _uv.xy\n#define hue_shader _vDiffuse.xyz\n") + program;
    M4::Allocator allocator; M4::HLSLTree tree(&allocator); M4::HLSLParser parser(&allocator, &tree);
    string pre;
    if (!parser.ApplyPreprocessor("", full.c_str(), full.size(), pre)) { cout << file << " " << kind << ": preprocessing failed\n"; return false; }
    smatch m;
    set<string> names;
    regex use("sampler_([A-Za-z0-9_]+)");
    for (sregex_iterator i(code.begin(), code.end(), use), e; i != e; ++i) names.insert((*i)[1]);
    while (regex_search(pre, m, regex("sampler(2D|3D|)(\\s+|\\().*"))) pre.replace(m.position(), m.length(), "");
    for (auto& n : names) pre.insert(0, "uniform sampler2D sampler_" + n + ";\n");
    if (!parser.Parse("", pre.c_str(), pre.size())) {
        istringstream lines(pre); string line; int n = 0;
        cout << file << " " << kind << ": HLSL parsing failed\n";
        while (getline(lines, line)) { ++n; cout << "  " << n << ": " << line << "\n"; }
        return false;
    }
    M4::GLSLGenerator gen;
    if (!gen.Generate(&tree, M4::GLSLGenerator::Target_FragmentShader, M4::GLSLGenerator::Version_300_ES, "PS",
                      M4::GLSLGenerator::Options(M4::GLSLGenerator::Flag_AlternateNanPropagation))) {
        cout << file << " " << kind << ": GLSL generating failed\n"; return false;
    }
    // Where presetlint.sh asks for it, the GLSL too, to be compiled: GLSL is stricter about types than HLSL.
    if (const char* dir = getenv("PRESETLINT_GLSL")) {
        static int number = 0;
        ofstream out(string(dir) + "/" + to_string(number++) + ".frag");
        out << "// " << file << " " << kind << "\n" << gen.GetResult();
    }
    return true;
}
int main(int argc, char** argv) {
    ifstream h(argv[1]); stringstream hs; hs << h.rdbuf(); header = hs.str();
    int bad = 0;
    for (int a = 2; a < argc; a++) {
        ifstream f(argv[a]); string line, warp, comp, init, frame;
        while (getline(f, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            auto eq = line.find('='); if (eq == string::npos) continue;
            string key = line.substr(0, eq), value = line.substr(eq + 1);
            if (!value.empty() && value[0] == '`') value = value.substr(1);
            if (key.rfind("warp_", 0) == 0) warp += value + "\n";
            if (key.rfind("comp_", 0) == 0) comp += value + "\n";
            if (key.rfind("per_frame_init_", 0) == 0) init += value + "\n";
            else if (key.rfind("per_frame_", 0) == 0) frame += value + "\n";
        }
        bad += !equations(argv[a], "per_frame_init", init) + !equations(argv[a], "per_frame", frame);
        if (!check(argv[a], "warp", warp)) bad++;
        if (!check(argv[a], "comp", comp)) bad++;
    }
    cout << (bad ? "FAILED " : "ok ") << bad << "\n";
    return bad != 0;
}
