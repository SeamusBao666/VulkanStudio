#pragma once
#include <cstdio>
#include <vector>
#include <algorithm>
#include <vulkan/vulkan.h>
#include "studio_assets.hpp"
#include "settings.hpp"

#ifndef VK
#define VK(call) do { VkResult r_=(call); if(r_!=VK_SUCCESS){ \
    printf("%s:%d %s VkResult=%d\n",__FILE__,__LINE__,#call,int(r_)); throw 2; } } while(0)
#endif

#ifdef DAWN_GLB
#include "mesh.hpp"
#endif

// 将双眼各自的位置、朝向和非对称视锥传给同一份着色器。
struct Camera {
    float eye[4];       // xyz 米，w 秒
    float rotation[4];  // 四元数 xyzw
    float limits[4];    // 左、右、上、下边界角的正切值
    float settings[4];  // 模型距离、颜色编码、动画速度、VR 按钮（0 隐藏，1 进入，2 退出）
    float motion[4];    // 双目用 xz 平移，平面摇杆用 xz 偏移和窗口像素宽高
#ifdef DAWN_GLB
    float orbit[4];     // xy 模型旋转角，z 捏合时显示三轴环
#endif
};

// 手部线段的两个端点、半径和颜色，两个端点相同时绘制关节。
struct Bone { float a[4],b[4],tint[4]; };
constexpr size_t maxBones=112;

struct Scene {
#ifdef DAWN_GLB
    Spacecraft ship;
#endif
    VkDevice d{};
    VkQueue queue{};
    VkRenderPass pass{};
    VkPipelineLayout layout{};
    VkPipeline pipeline{},stickPipeline{},handPipeline{},buttonPipeline{};
    VkRect2D button{};  // 用同一块像素区域绘制按钮和判断点击
    VkCommandPool pool{};
    VkExtent2D extent{};
    VkFormat format{};
    struct Target {
        VkImageView view{};
        VkFramebuffer fb{};
        VkCommandBuffer cmd{};
        VkFence fence{};
        VkSemaphore ready{};
        VkBuffer bones{};
        VkDeviceMemory memory{};
    };
    std::vector<Target> targets;
    VkShaderModule shader(const uint32_t* code,size_t bytes) {
        VkShaderModuleCreateInfo info{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        info.pCode=code;info.codeSize=bytes;
        VkShaderModule module;
        VK(vkCreateShaderModule(d,&info,nullptr,&module));
        return module;
    }
    void init(VkDevice device,VkQueue q,uint32_t family,VkFormat color,VkExtent2D size,
              const std::vector<VkImage>& images,bool xr,VkPhysicalDevice gpu,bool hands=false) {
        d=device;queue=q;extent=size;format=color;
        VkAttachmentDescription a{};
        a.format=color;a.samples=VK_SAMPLE_COUNT_1_BIT;
        a.loadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;a.storeOp=VK_ATTACHMENT_STORE_OP_STORE;
        a.stencilLoadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;a.stencilStoreOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
        a.initialLayout=VK_IMAGE_LAYOUT_UNDEFINED;
        a.finalLayout=xr?VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL:VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        VkAttachmentReference ref{0,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint=VK_PIPELINE_BIND_POINT_GRAPHICS;sub.colorAttachmentCount=1;sub.pColorAttachments=&ref;
        VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rp.attachmentCount=1;rp.pAttachments=&a;rp.subpassCount=1;rp.pSubpasses=&sub;
#ifdef DAWN_GLB
        ship.upload(d,gpu,hands);
        VkAttachmentDescription attachments[2]={a,a};
        auto& depthAttachment=attachments[1];
        depthAttachment.format=VK_FORMAT_D16_UNORM;
        depthAttachment.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR;
        depthAttachment.storeOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
        depthAttachment.finalLayout=VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
        VkAttachmentReference z{1,VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        sub.pDepthStencilAttachment=&z;
        rp.attachmentCount=2;rp.pAttachments=attachments;
#endif
        VK(vkCreateRenderPass(d,&rp,nullptr,&pass));
        VkPushConstantRange range{VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(Camera)};
        VkPipelineLayoutCreateInfo pl{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        pl.pushConstantRangeCount=1;pl.pPushConstantRanges=&range;
        VK(vkCreatePipelineLayout(d,&pl,nullptr,&layout));
        VkPipelineShaderStageCreateInfo stages[2]{};
        for(auto& stage:stages){stage.sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;stage.pName="main";}
        stages[0].stage=VK_SHADER_STAGE_VERTEX_BIT;
        stages[1].stage=VK_SHADER_STAGE_FRAGMENT_BIT;
        VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
        ia.topology=VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        VkViewport vp{0,0,float(size.width),float(size.height),0,1};
        VkRect2D rect{{0,0},size};
        VkPipelineViewportStateCreateInfo vs{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
        vs.viewportCount=vs.scissorCount=1;vs.pViewports=&vp;vs.pScissors=&rect;
        VkPipelineRasterizationStateCreateInfo rs{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
        rs.lineWidth=1;rs.polygonMode=VK_POLYGON_MODE_FILL;
        VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
        ms.rasterizationSamples=VK_SAMPLE_COUNT_1_BIT;
        VkPipelineColorBlendAttachmentState blend{};
        blend.colorWriteMask=15;
        VkPipelineColorBlendStateCreateInfo bs{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
        bs.attachmentCount=1;bs.pAttachments=&blend;
        VkGraphicsPipelineCreateInfo ci{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
        ci.stageCount=2;ci.pStages=stages;ci.pVertexInputState=&vi;ci.pInputAssemblyState=&ia;
        ci.pViewportState=&vs;ci.pRasterizationState=&rs;ci.pMultisampleState=&ms;ci.pColorBlendState=&bs;
        ci.layout=layout;ci.renderPass=pass;
        auto build=[&](VkPipeline& output,auto& vert,auto& frag){
            stages[0].module=shader(vert,sizeof(vert));
            stages[1].module=shader(frag,sizeof(frag));
            VkResult built=vkCreateGraphicsPipelines(d,VK_NULL_HANDLE,1,&ci,nullptr,&output);
            for(auto& stage:stages)vkDestroyShaderModule(d,stage.module,nullptr);
            VK(built);
        };
#ifdef DAWN_GLB
        VkPipelineDepthStencilStateCreateInfo depth{VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO};
        ci.pDepthStencilState=&depth;
        ship.build(build,vi,depth,blend);
#endif
        build(pipeline,studio::main_vert,studio::main_frag);
        if(!xr){
            build(stickPipeline,studio::main_vert,studio::joystick_frag);
            uint32_t unit=std::min(size.width,size.height);
            uint32_t h=std::max(1u,unit*14/100),w=std::min(size.width,h*5/2),pad=unit/24;
            button={{int32_t(size.width-pad-w),int32_t(pad)},{w,h}};
            VkViewport area{float(button.offset.x),float(button.offset.y),float(w),float(h),0,1};
            vs.pViewports=&area;
            vs.pScissors=&button;
            blend.blendEnable=VK_TRUE;
            blend.srcColorBlendFactor=VK_BLEND_FACTOR_SRC_ALPHA;
            blend.dstColorBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            blend.dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
            build(buttonPipeline,studio::main_vert,studio::vr_button_frag);
            vs.pViewports=&vp;
            vs.pScissors=&rect;
        }
        VkPhysicalDeviceMemoryProperties memory{};
        if(hands){
            vkGetPhysicalDeviceMemoryProperties(gpu,&memory);
            VkVertexInputBindingDescription binding{0,sizeof(Bone),VK_VERTEX_INPUT_RATE_INSTANCE};
            VkVertexInputAttributeDescription attributes[3]{};
            for(unsigned i=0;i<3;++i)attributes[i]={i,0,VK_FORMAT_R32G32B32A32_SFLOAT,16*i};
            vi.vertexBindingDescriptionCount=1;vi.pVertexBindingDescriptions=&binding;
            vi.vertexAttributeDescriptionCount=3;vi.pVertexAttributeDescriptions=attributes;
            blend.blendEnable=VK_TRUE;
            blend.srcColorBlendFactor=VK_BLEND_FACTOR_SRC_ALPHA;
            blend.dstColorBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            blend.dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
            build(handPipeline,studio::hands_vert,studio::hands_frag);
        }
        VkCommandPoolCreateInfo pc{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pc.flags=VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;pc.queueFamilyIndex=family;
        VK(vkCreateCommandPool(d,&pc,nullptr,&pool));
        targets.resize(images.size());
        for(size_t i=0;i<images.size();i++){
            auto& t=targets[i];
            VkImageViewCreateInfo view{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
            view.image=images[i];view.format=color;view.viewType=VK_IMAGE_VIEW_TYPE_2D;
            view.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
            VK(vkCreateImageView(d,&view,nullptr,&t.view));
            VkFramebufferCreateInfo fb{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
            fb.renderPass=pass;fb.attachmentCount=1;fb.pAttachments=&t.view;
#ifdef DAWN_GLB
            VkImageView views[]={t.view,ship.depth(size)};
            fb.attachmentCount=2;fb.pAttachments=views;
#endif
            fb.width=size.width;fb.height=size.height;fb.layers=1;
            VK(vkCreateFramebuffer(d,&fb,nullptr,&t.fb));
            VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
            ca.commandPool=pool;ca.commandBufferCount=1;
            VK(vkAllocateCommandBuffers(d,&ca,&t.cmd));
            VkFenceCreateInfo fc{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
            fc.flags=VK_FENCE_CREATE_SIGNALED_BIT;
            VK(vkCreateFence(d,&fc,nullptr,&t.fence));
            if(handPipeline){
                // 按交换链图像分配，复用时同一张图像的 fence 已完成。
                VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
                bi.size=maxBones*sizeof(Bone);
                bi.usage=VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT;
                VK(vkCreateBuffer(d,&bi,nullptr,&t.bones));
                VkMemoryRequirements req{};
                vkGetBufferMemoryRequirements(d,t.bones,&req);
                VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
                alloc.allocationSize=req.size;
                for(uint32_t k=0;k<memory.memoryTypeCount;k++)if(req.memoryTypeBits&(1u<<k)){
                    alloc.memoryTypeIndex=k;
                    if(memory.memoryTypes[k].propertyFlags&VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)break;
                }
                VK(vkAllocateMemory(d,&alloc,nullptr,&t.memory));
                VK(vkBindBufferMemory(d,t.bones,t.memory,0));
            }
            if(!xr){
                VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
                VK(vkCreateSemaphore(d,&sem,nullptr,&t.ready));
            }
        }
    }
    void draw(uint32_t index,Camera camera,VkSemaphore acquired=VK_NULL_HANDLE,
              bool panel=false,const std::vector<Bone>* hands=nullptr) {
        auto& t=targets.at(index);
        camera.settings[1]=(format==VK_FORMAT_B8G8R8A8_SRGB||format==VK_FORMAT_R8G8B8A8_SRGB)?1.f:0.f;
        VK(vkWaitForFences(d,1,&t.fence,VK_TRUE,UINT64_MAX));
        VK(vkResetFences(d,1,&t.fence));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        VK(vkBeginCommandBuffer(t.cmd,&begin));
        uint32_t count=(hands&&handPipeline)?uint32_t(std::min(maxBones,hands->size())):0;
        if(count){
            vkCmdUpdateBuffer(t.cmd,t.bones,0,count*sizeof(Bone),hands->data());
            VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
            barrier.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
            barrier.dstAccessMask=VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT;
            vkCmdPipelineBarrier(t.cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_VERTEX_INPUT_BIT,
                                 0,1,&barrier,0,nullptr,0,nullptr);
        }
        VkRenderPassBeginInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        rp.framebuffer=t.fb;rp.renderPass=pass;rp.renderArea.extent=extent;
#ifdef DAWN_GLB
        VkClearValue clears[2]{};
        clears[1].depthStencil.depth=1.f;
        rp.clearValueCount=2;rp.pClearValues=clears;
#endif
        vkCmdBeginRenderPass(t.cmd,&rp,VK_SUBPASS_CONTENTS_INLINE);
        vkCmdBindPipeline(t.cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,panel?stickPipeline:pipeline);
        vkCmdPushConstants(t.cmd,layout,VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(camera),&camera);
        vkCmdDraw(t.cmd,3,1,0,0);
#ifdef DAWN_GLB
        if(!panel)ship.draw(t.cmd,camera.orbit[2]>0);
#endif
        if(count){
            VkDeviceSize offset=0;
            vkCmdBindPipeline(t.cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,handPipeline);
            vkCmdBindVertexBuffers(t.cmd,0,1,&t.bones,&offset);
            vkCmdDraw(t.cmd,6,count,0,0);
        }
        if(buttonPipeline && camera.settings[3]>0){
            vkCmdBindPipeline(t.cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,buttonPipeline);
            vkCmdDraw(t.cmd,3,1,0,0);
        }
        vkCmdEndRenderPass(t.cmd);
        VK(vkEndCommandBuffer(t.cmd));
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        VkPipelineStageFlags wait=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        if(acquired){
            submit.waitSemaphoreCount=1;submit.pWaitSemaphores=&acquired;submit.pWaitDstStageMask=&wait;
            submit.signalSemaphoreCount=1;submit.pSignalSemaphores=&t.ready;
        }
        submit.commandBufferCount=1;submit.pCommandBuffers=&t.cmd;
        VK(vkQueueSubmit(queue,1,&submit,t.fence));
    }
    ~Scene(){
        if(!d)return;
        vkDeviceWaitIdle(d);
        for(auto& t:targets){
            vkDestroyBuffer(d,t.bones,nullptr);vkFreeMemory(d,t.memory,nullptr);
            vkDestroyFence(d,t.fence,nullptr);vkDestroySemaphore(d,t.ready,nullptr);
            vkDestroyFramebuffer(d,t.fb,nullptr);vkDestroyImageView(d,t.view,nullptr);
        }
        vkDestroyCommandPool(d,pool,nullptr);
        vkDestroyPipeline(d,handPipeline,nullptr);vkDestroyPipeline(d,stickPipeline,nullptr);
        vkDestroyPipeline(d,buttonPipeline,nullptr);
        vkDestroyPipeline(d,pipeline,nullptr);
        vkDestroyPipelineLayout(d,layout,nullptr);
        vkDestroyRenderPass(d,pass,nullptr);
    }
};
