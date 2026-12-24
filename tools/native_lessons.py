"""Generate editable, self-contained Vulkan Studio projects from native/Course/main.cpp.

Normal builds only copy and specialize source. --check runs optional host syntax
checks in memory; no output from glslc or clang is packaged with the lessons.
"""
import argparse
from pathlib import Path
import re
import subprocess
from textwrap import dedent, indent

from android_ndk import executable, host_tag, ndk_path

ROOT = Path(__file__).resolve().parents[1]
COURSE = (ROOT / 'native/Course/main.cpp').read_text(encoding='utf-8')
GLSL = dict(re.findall(r'constexpr char (\w+)\[\] = R"glsl\((.*?)\)glsl";', COURSE, re.S))
TOPICS = [
    '顶点缓冲 · 修改 geometry 中的三个顶点位置和颜色。',
    '暂存复制 · 查看 upload 的 vkCmdCopyBuffer，尝试改变叶片数量。',
    '索引绘制 · 修改 geometry 的 ids，观察两个三角形共用的顶点。',
    '统一缓冲 · 在 updateCamera 改变旋转速度与缩放。',
    '纹理采样 · 在 pixels 修改夕阳的颜色，或在 main.frag 处理采样结果。',
    '深度测试 · 尝试关闭 depthTestEnable，比较立方体各面的遮挡。',
    '加载 OBJ · 在 loadObj 中编辑内嵌的正二十面体。',
    '多级纹理 · 在 main.frag 观察不同采样层级的着色。',
    '多重采样 · 在 renderTargets 中修改采样数，观察轮廓。',
    '计算着色器 · 修改 main.comp 的粒子运动，再查看 dispatch 中的内存屏障。',
    '实例绘制 · 修改 instanceCount，观察 main.vert 如何使用 gl_InstanceIndex。',
    '多线程录制 · 查看 recordLayer 如何在独立命令池中录制两层动画。',
    'glTF 与 KTX2 · 查看 loadGltf 中的网格与 loadKtx2 中的纹理数据。',
]
HEADER = r'''// 本文件直接调用 Vulkan。窗口由应用借出，返回时保留最后一帧。
// 入口在文件末尾。长按并拖动可移动图案或旋转模型。
#define VK_USE_PLATFORM_ANDROID_KHR
#include <android/native_window.h>
#include <vulkan/vulkan.h>
#include "studio_assets.hpp"
#include <cstdio>
#include <cstddef>
#include <thread>
'''
ENTRY = r'''} // namespace

extern "C" int studio_main(ANativeWindow* window) {
    if (!window) return 1;
    try {
        using Clock = std::chrono::steady_clock;
        auto previous = Clock::now(), deadline = previous;
        unsigned resumes = studio::resume_count();
        double seconds = 0;
        constexpr float duration = 0.f; // 0 表示持续运行，也可指定秒数
        unsigned frames = 0;
        std::unique_ptr<Scene> scene;
        int rebuilds = 0, width = 0, height = 0;
        bool resized = false, rebuild = false;
        while (duration <= 0 || seconds < duration) {
            auto bounds = studio::window_size();
            if (bounds.width <= 0 || bounds.height <= 0) {
                std::this_thread::sleep_for(std::chrono::milliseconds(16));
                previous = deadline = Clock::now();
                continue;
            }
            bool changed = width != bounds.width || height != bounds.height;
            if (changed) rebuilds = 0; // 每个新尺寸单独计算重试次数
            if (!scene || changed || rebuild) {
                width = bounds.width;
                height = bounds.height;
                VkExtent2D requested{uint32_t(width), uint32_t(height)};
                if (scene) {
                    scene->resize(window, requested);
                } else {
                    scene = std::make_unique<Scene>();
                    scene->open(window, requested);
                }
                rebuild = false;
                resized = frames > 0;
                previous = deadline = Clock::now();
            }
            unsigned generation = studio::resume_count();
            auto now = Clock::now();
            // 只跳过跨越暂停的间隔，低帧率时仍按实际耗时推进动画。
            if (generation == resumes) seconds += std::chrono::duration<double>(now - previous).count();
            resumes = generation;
            previous = now;
            auto point = studio::touch();
            VkResult r = scene->draw(float(seconds), point.x, point.y, point.down ? 1.f : 0.f);
            if (r == VK_TIMEOUT || r == VK_NOT_READY) continue;
            if (r == VK_ERROR_OUT_OF_DATE_KHR || r == VK_ERROR_SURFACE_LOST_KHR) {
                if (++rebuilds > 4) check(r,"rebuild");
                if (r == VK_ERROR_SURFACE_LOST_KHR) scene.reset();
                rebuild = true;
                continue;
            }
            if (r != VK_SUBOPTIMAL_KHR) check(r,"draw");
            studio::frame_presented();
            rebuilds = 0;
            ++frames;
            if (resized) {
                LOG("resize frame=%u size=%ux%u presented", frames, scene->extent.width, scene->extent.height);
                resized = false;
            } else if (frames % 300 == 1) {
                LOG("frame=%u vkQueueSubmit=0 vkQueuePresentKHR=%d", frames, int(r));
            }
            // 绝对时间表避免睡眠误差逐帧累积。长时间中断后从当前时刻继续。
            auto interval = std::chrono::nanoseconds(1000000000LL / studio::target_fps());
            deadline += interval;
            auto end = Clock::now();
            if (deadline + interval < end) deadline = end;
            else std::this_thread::sleep_until(deadline);
        }
        LOG("frames=%u", frames);
        return frames ? 0 : 2;
    } catch (const std::exception& e) {
        std::fprintf(stderr, "%s\n", e.what());
        return 3;
    }
}
'''


def span(text, start, stop, replacement=''):
    """Replace [start, stop), failing loudly if the upstream markers change."""
    a = text.index(start)
    b = text.index(stop, a + len(start))
    return text[:a] + replacement + text[b:]


def block(text, start, stop, spaces=0):
    a = text.index(start) + len(start)
    return indent(dedent(text[a:text.index(stop, a)]).strip(), ' ' * spaces) + '\n'


def shaders(n, camera, texture):
    vert = GLSL['cameraVert' if camera else 'basicVert']
    frag = GLSL['sampleFrag' if texture else 'colorFrag']
    if not camera:
        body = ''
        if n in (11, 12):
            body = '    float t=pc.view.z, id=float(gl_InstanceIndex);\n'
            body += block(vert, f'if (lessonId == {n}.0) {{\n', '    } else', 4)
        elif n != 10:
            angle = 'pc.view.z*0.48' if n == 2 else 'sin(pc.view.z)*0.21'
            body = f'    p=rotate({angle})*p;\n'
        else:
            vert = span(vert, 'mat2 rotate(', 'void main()')
        vert = span(vert, '    float t=pc.view.z,', '    vec2 ratio', body)
    if texture and n != 8:
        frag = span(frag, '    if (uv.z', '    outColor')
    if not texture and n != 10:
        frag = frag[:frag.index('    // 第 10')] + '    outColor = vec4(tint.rgb, 1.0);\n}\n'
    result = {'main.vert': vert, 'main.frag': frag}
    if n == 10:
        result['main.comp'] = GLSL['swarmComp']
    return result


def geometry(n):
    src = COURSE[COURSE.index('    void geometry()'):COURSE.index('    // [04]')]
    if n == 10:
        return '    void geometry() {\n' + block(src, '        } else {\n', '            return;', 8) + '    }\n\n'
    branch = 'stage==4 || stage==9' if n in (4, 9) else f'stage=={n}'
    body = block(src, f'if ({branch}) {{\n', '        } else', 8)
    start = '        if (stage==1)' if n in (5, 6, 8, 12) else '        auto quad='
    src = span(src, start, '        vertexCount=uint32_t', body)
    return src.replace('stage==8 ? 7.0f : 1.0f', '7.0f' if n == 8 else '1.0f').replace(
        'stage==8?1.f:0.f', '1.f' if n == 8 else '0.f').replace(
        'stage==4 ? 10 : 48', '10' if n == 4 else '48').replace(
        '(stage==4) ? .36f : .48f+.045f*sinf(3*t)', '.36f' if n == 4 else '.48f+.045f*sinf(3*t)')


def generate(n):
    texture = n in (5, 6, 8, 13)
    depth = n in (6, 7, 13)
    camera = 4 <= n <= 9 or n == 13
    compute = n == 10
    parallel = n == 12
    files = shaders(n, camera, texture)
    cpp = f'// {n:02} · {TOPICS[n-1]}\n' + HEADER
    cpp += COURSE[COURSE.index('#include <algorithm>'):COURSE.index('constexpr int lesson')]
    cpp += COURSE[COURSE.index('namespace {'):COURSE.index('const uint32_t basicSPV')]
    cpp += COURSE[COURSE.index('struct Vertex {\n'):COURSE.index('// 两种入口')]
    cpp = span(cpp, '#define LOG', 'void check', r'''#define LOG(...) do { std::printf(__VA_ARGS__); std::puts(""); std::fflush(stdout); } while(0)
''')
    cpp = span(cpp, '    int stage;', '    string warning;')
    cpp = span(cpp, '    void open(', '        VkApplicationInfo', '    void open(ANativeWindow* window, VkExtent2D requested) {\n')
    cpp = cpp.replace('Course', 'Scene').replace('stage,properties', f'{n},properties')
    cpp = cpp.replace('float(stage)', '0').replace('x, y, stage, reserved', 'x, y, padding, reserved')
    cpp = span(cpp, '    void geometry()', '    // [04]', geometry(n))
    if n != 7:
        cpp = span(cpp, '    // [07]', '    // [13]')
    if n != 13:
        cpp = span(cpp, '    // [13]', '    void geometry()')
    if parallel:
        cpp = cpp.replace('        if (stage==12) {', '        {', 1)
    else:
        cpp = span(cpp, '    VkCommandPool threadPools', '    VkFence fence')
        cpp = span(cpp, '        if (stage==12)', '        VkFenceCreateInfo')
        cpp = span(cpp, '    // [12]', '    void record(')
        cpp = re.sub(r'^.*threadPools.*\n', '', cpp, flags=re.M)
    if n == 1:
        cpp = span(cpp, '    // [02]', '    void upload(')
        cpp = span(cpp, '        if (stage==1)', '    void geometry()', '''        buffer(target,bytes,role,host);
        write(target,data,bytes);
    }

''')
    elif compute:
        cpp = span(cpp, '    void write(', '    void geometry()')
    else:
        cpp = span(cpp, '        if (stage==1)', '        buffer(staging,bytes')
    if compute or n == 1:
        cpp = span(cpp, '    void endUpload()', '    VkDeviceMemory allocate')
    if not camera:
        cpp = span(cpp, '    // [04]', '    void image(')
        cpp = cpp.replace('        if (camera()) updateCamera(in);\n', '')
    else:
        cpp = re.sub(r'^        if \(stage==(\d+)\) \{ (.+) \}\n',
                     lambda m: '        ' + m[2] + '\n' if int(m[1]) == n else '', cpp, flags=re.M)
        cpp = cpp.replace('stage==6 ? 2.06f : 2.68f', '2.06f' if n == 6 else '2.68f')
        cpp = cpp.replace('stage==8?.14f:1.9f', '.14f' if n == 8 else '1.9f')
        cpp = cpp.replace('stage==8?.15f:1.2f', '.15f' if n == 8 else '1.2f')
        cpp = cpp.replace('-(stage==8 ? .41f*w : 0.f)', '-.41f*w' if n == 8 else '')
        cpp = cpp.replace('if (camera()) updateCamera', 'updateCamera')
    if not texture:
        cpp = span(cpp, '    // 用代码生成', '    // 描述符')
        cpp = cpp.replace('        if (textured()) uploadTexture();\n', '')
    else:
        cpp = cpp.replace('if (textured()) uploadTexture();', 'uploadTexture();')
        if n == 13:
            cpp = span(cpp, '    // 用代码生成', '    void transition')
        if n != 8:
            if n != 13:
                cpp = span(cpp, '            if (stage==8)', '            size_t offset')
            cpp = span(cpp, '        VkFormatProperties features', '        auto data=stage')
            cpp = span(cpp, '        // [08]', '        transition(mipLevels-1')
            cpp = cpp.replace('        constexpr auto src=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;\n', '')
        else:
            cpp = span(cpp, '            float u=(x+', '                float tile=', '            Point c{};\n            {\n')
            cpp = cpp.replace('if (stage==8) {', '{')
        cpp = cpp.replace('stage==13 ? loadKtx2() : pixels()', 'loadKtx2()' if n == 13 else 'pixels()')
        cpp = cpp.replace('stage==13 ? 8 : textureSize', '8' if n == 13 else 'textureSize')
        cpp = cpp.replace('stage==13 ? VK_FILTER_NEAREST : VK_FILTER_LINEAR',
                          'VK_FILTER_NEAREST' if n == 13 else 'VK_FILTER_LINEAR')
    if not (texture or depth or n == 9):
        cpp = span(cpp, '    void image(', '    VkImageView makeView')
    if not camera and not compute:
        cpp = span(cpp, '    // 描述符', '    void renderTargets()')
        cpp = cpp.replace('        makeDescriptors();\n', '')
    if camera and not depth:
        cpp = re.sub(r'        if \(depth\(\)\) \{\n            rx=.*?        \}\n', '', cpp, flags=re.S)
    if not depth:
        cpp = span(cpp, '        // [06]', '        // [09]')
        cpp = span(cpp, '        if (depth()) {\n            attachments', 'if (samples>1) {', '        ')
    if n != 9:
        cpp = span(cpp, '        // [09]', '        // 附件')
        if depth:
            cpp = span(cpp, '        } else if (samples>1)', '        VkSubpassDependency', '        }\n')
        else:
            cpp = span(cpp, '        if (samples>1) {', '        VkSubpassDependency')
    else:
        cpp = cpp.replace('if (stage==9) {', '{')
    cpp = span(cpp, '        vs=camera()', '        makeGraphics();', '''        vs=module(studio::main_vert);
        fs=module(studio::main_frag);
''')
    if compute:
        cpp = cpp.replace('swarmSPV', 'studio::main_comp')
    else:
        cpp = span(cpp, '        if (compute()) {\n            cs=', '        vs=module')
        cpp = span(cpp, '    // [10]', '    // [12]' if parallel else '    void record(')
        cpp = cpp.replace('        if (compute()) dispatch();\n', '')
    if camera or parallel:
        cpp = span(cpp, '        if (!camera() && stage!=12)', '        VkClearValue clear')
    else:
        cpp = cpp.replace('if (!camera() && stage!=12) ', '')
    branch = block(cpp[cpp.index('    void record('):],
                   '        if (stage==12) {\n' if parallel else '        } else {\n',
                   '        } else {' if parallel else '        }\n        vkCmdEndRenderPass', 8)
    cpp = span(cpp, '        if (stage==12)', '        vkCmdEndRenderPass', branch)
    if parallel:
        cpp = span(cpp, '    void recordInline()', '    // 单帧在途')
    else:
        if not camera:
            cpp = span(cpp, '        if (camera()) vkCmdBindDescriptorSets', '        VkDeviceSize offset')
        cpp = cpp.replace('stage==11 ? 13 : 1', '13' if n == 11 else '1')
        if n != 11:
            cpp = re.sub(r'^.*// \[11\].*\n', '', cpp, flags=re.M)
    for name, enabled in [('textured', texture), ('camera', camera), ('depth', depth), ('compute', compute)]:
        cpp = cpp.replace(name+'()', str(enabled).lower())
    cpp = cpp.replace('if (true) ', '').replace('if (!false) ', '')
    cpp = re.sub(r'^        if \(false\) [^\n{]*;\n', '', cpp, flags=re.M)
    # Remove constant paths so the editor shows only the operations used in this project.
    cpp = re.sub(r'^\s*if \((!true|!\w+ && !\w+|false && !\(bits & VK_QUEUE_COMPUTE_BIT\))\) [^\n]*\n',
                 '\n', cpp, flags=re.M)
    cpp = cpp.replace('true && !(bits', '!(bits')
    cpp = cpp.replace('true || samples>1 ? 2 : 1', '2').replace('false || samples>1', 'samples>1')
    cpp = cpp.replace('true ? VK_SHADER_STAGE_COMPUTE_BIT : 0', 'VK_SHADER_STAGE_COMPUTE_BIT')
    cpp = cpp.replace(' | (false ? VK_SHADER_STAGE_COMPUTE_BIT : 0)', '')
    cpp = re.sub(r'\b(true|false) \? ("[^"]+"|[\w.]+)\s+: ("[^"]+"|[\w.]+)',
                 lambda m: m[2] if m[1] == 'true' else m[3], cpp)
    if n != 9:
        cpp = re.sub(r'samples>1 \? [\w.]+ : ([\w.]+)', r'\1', cpp)
    if camera:
        cpp = span(cpp, '    VkShaderStageFlags pushStages()', '    void pipelines()')
        cpp = cpp.replace('        VkPushConstantRange range{pushStages(),0,sizeof(Input)};\n', '')
    if not compute:
        cpp = span(cpp, '        color.blendEnable=false;', '        VkPipelineColorBlendStateCreateInfo')
        cpp = cpp.replace('    VkPipeline graphics{}, simulation{};', '    VkPipeline graphics{};')
        cpp = cpp.replace('    VkShaderModule vs{}, fs{}, cs{};', '    VkShaderModule vs{}, fs{};')
        cpp = cpp.replace('            vkDestroyPipeline(device,simulation,nullptr);\n', '')
        cpp = cpp.replace('            vkDestroyShaderModule(device,cs,nullptr);\n', '')
    if not texture:
        cpp = cpp.replace('        constexpr auto textureType=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;\n', '')
        cpp = cpp.replace(', {1,textureType,1,VK_SHADER_STAGE_FRAGMENT_BIT,nullptr}', '')
        cpp = cpp.replace(',{textureType,1}', '')
        cpp = cpp.replace('        VkDescriptorImageInfo img{sampler,picture.view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};\n','')
        cpp = cpp.replace('        updates[1].pImageInfo=&img;\n', '')
        cpp = cpp.replace('VkWriteDescriptorSet updates[2]', 'VkWriteDescriptorSet updates[1]')
    if not (camera or compute):
        cpp = span(cpp, '    VkDescriptorPool descriptorPool', '    VkPipelineLayout layout')
        cpp = span(cpp, '            vkDestroyDescriptorPool', '            vkDestroyShaderModule')
        cpp = cpp.replace('        if (setLayout) { li.setLayoutCount=1; li.pSetLayouts=&setLayout; }\n','')
    if n in (1, 2, 10):
        cpp = span(cpp, '        if (indexCount) {', 'vkCmdDraw(cmd,vertexCount,1,0,0);', '        ')
        cpp = re.sub(r'^        if \(indexCount\) upload.*\n', '', cpp, flags=re.M)
    if not parallel:
        cpp = cpp.replace('#include <future>\n', '')
    if n != 7:
        cpp = cpp.replace('#include <sstream>\n', '')
    cpp += ENTRY
    if re.search(r'android_main|JNIEXPORT|COURSE_APK|\.inc"|lessonId|(?<!\.)\bstage\b', cpp):
        raise ValueError(f'lesson {n} still contains host or lesson selection code')
    files = {'main.cpp': cpp, **files}
    if sum(len(s.encode()) for s in files.values()) > 256 * 1024:
        raise ValueError(f'lesson {n} exceeds the project limit')
    return files


def check(files, ndk=None):
    ndk = ndk or ndk_path()
    tag = host_tag(ndk)
    glslc = ndk / 'shader-tools' / tag / executable('glslc')
    clang = ndk / 'toolchains/llvm/prebuilt' / tag / 'bin' / executable('clang++')
    header = '#include "studio_input.hpp"\nnamespace studio {\n'
    for name, data in files.items():
        if name == 'main.cpp':
            continue
        spv = subprocess.run([glslc, '--target-env=vulkan1.1', '-fshader-stage='+name[5:], '-o', '-', '-'],
                             input=data.encode(), stdout=subprocess.PIPE, check=True).stdout
        header += f'extern const uint32_t {name.replace(".", "_")}[{len(spv)//4}];\n'
    source = files['main.cpp'].replace('#include "studio_assets.hpp"', header+'}')
    for arch in ('x86_64', 'aarch64'):
        subprocess.run([clang, '--target='+arch+'-linux-android35', '-std=c++17', '-fPIC',
                        '-I', ROOT / 'app/src/main/assets/toolchain',
                        '-fsyntax-only', '-x', 'c++', '-'], input=source.encode(), check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true')
    parser.add_argument('--generated-dir', type=Path, default=ROOT / 'app/build/generated')
    parser.add_argument('--ndk', type=Path)
    args = parser.parse_args()
    for n in range(1, 14):
        files = generate(n)
        directory = args.generated_dir / 'courses/ondevice' / f'lesson{n:02}'
        directory.mkdir(parents=True, exist_ok=True)
        for name, text in files.items():
            (directory / name).write_bytes(text.encode())
        if args.check:
            check(files, args.ndk)
        print(directory.name, len(files), 'files', sum(len(s.encode()) for s in files.values()), 'bytes')


if __name__ == '__main__':
    main()
