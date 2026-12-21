#pragma once
#include "glb.hpp"
#include <cstddef>

// 每个 Scene 对应一个交换链。顶点和索引只上传一次，每个目标单独持有深度附件。
struct Spacecraft {
    VkDevice d{};
    VkPhysicalDeviceMemoryProperties memory{};
    VkPipeline pipeline{};
    VkBuffer geometry{};
    VkDeviceMemory storage{};
    VkDeviceSize indexOffset{};
    uint32_t count{};
    struct Depth {VkImage image{};VkDeviceMemory data{};VkImageView view{};};
    std::vector<Depth> depths;
    VkDeviceMemory allocate(VkMemoryRequirements req,VkMemoryPropertyFlags flags){
        VkMemoryAllocateInfo a{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        a.allocationSize=req.size;
        for(uint32_t i=0;i<memory.memoryTypeCount;i++){
            if(!(req.memoryTypeBits&(1u<<i))||(memory.memoryTypes[i].propertyFlags&flags)!=flags)continue;
            a.memoryTypeIndex=i;
            VkDeviceMemory m;
            VK(vkAllocateMemory(d,&a,nullptr,&m));
            return m;
        }
        glb::require(false,"Vulkan memory type unavailable");return VK_NULL_HANDLE;
    }
    void upload(VkDevice device,VkPhysicalDevice gpu){
        d=device;
        vkGetPhysicalDeviceMemoryProperties(gpu,&memory);
        const auto& bytes=studio::assets_dawn_glb; // 在文件面板替换 assets/dawn.glb
        glb::Mesh mesh(bytes,sizeof(bytes));
        count=uint32_t(mesh.indices.size());
        indexOffset=mesh.vertices.size()*sizeof(glb::Vertex);
        VkBufferCreateInfo b{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        b.size=indexOffset+count*sizeof(uint32_t);
        b.usage=VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
        VK(vkCreateBuffer(d,&b,nullptr,&geometry));
        VkMemoryRequirements req;
        vkGetBufferMemoryRequirements(d,geometry,&req);
        storage=allocate(req,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        VK(vkBindBufferMemory(d,geometry,storage,0));
        void* out;
        VK(vkMapMemory(d,storage,0,b.size,0,&out));
        std::memcpy(out,mesh.vertices.data(),indexOffset);
        std::memcpy(static_cast<unsigned char*>(out)+indexOffset,mesh.indices.data(),b.size-indexOffset);
        vkUnmapMemory(d,storage);
    }
    VkImageView depth(VkExtent2D size){
        auto& z=depths.emplace_back();
        VkImageCreateInfo image{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        image.imageType=VK_IMAGE_TYPE_2D;image.format=VK_FORMAT_D16_UNORM;
        image.extent={size.width,size.height,1};image.mipLevels=image.arrayLayers=1;
        image.samples=VK_SAMPLE_COUNT_1_BIT;
        image.usage=VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
        VK(vkCreateImage(d,&image,nullptr,&z.image));
        VkMemoryRequirements req;
        vkGetImageMemoryRequirements(d,z.image,&req);
        z.data=allocate(req,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        VK(vkBindImageMemory(d,z.image,z.data,0));
        VkImageViewCreateInfo view{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        view.image=z.image;view.format=image.format;view.viewType=VK_IMAGE_VIEW_TYPE_2D;
        view.subresourceRange={VK_IMAGE_ASPECT_DEPTH_BIT,0,1,0,1};
        VK(vkCreateImageView(d,&view,nullptr,&z.view));
        return z.view;
    }
    template<class Create>
    void build(Create create,VkPipelineVertexInputStateCreateInfo& vi,VkPipelineDepthStencilStateCreateInfo& depth){
        using V=glb::Vertex;
        VkVertexInputBindingDescription binding{0,sizeof(V),VK_VERTEX_INPUT_RATE_VERTEX};
        VkVertexInputAttributeDescription attrs[]={
            {0,0,VK_FORMAT_R32G32B32_SFLOAT,offsetof(V,position)},
            {1,0,VK_FORMAT_R32G32B32_SFLOAT,offsetof(V,normal)},
            {2,0,VK_FORMAT_R32G32B32_SFLOAT,offsetof(V,color)}};
        auto original=vi;
        vi.vertexBindingDescriptionCount=1;vi.pVertexBindingDescriptions=&binding;
        vi.vertexAttributeDescriptionCount=3;vi.pVertexAttributeDescriptions=attrs;
        depth.depthTestEnable=depth.depthWriteEnable=VK_TRUE;
        depth.depthCompareOp=VK_COMPARE_OP_LESS;
        create(pipeline,studio::mesh_vert,studio::mesh_frag);
        depth.depthTestEnable=depth.depthWriteEnable=VK_FALSE;
        vi=original;
    }
    void draw(VkCommandBuffer cmd){
        VkDeviceSize zero=0;
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
        vkCmdBindVertexBuffers(cmd,0,1,&geometry,&zero);
        vkCmdBindIndexBuffer(cmd,geometry,indexOffset,VK_INDEX_TYPE_UINT32);
        vkCmdDrawIndexed(cmd,count,1,0,0,0);
    }
    ~Spacecraft(){
        if(!d)return;
        for(auto z:depths){
            vkDestroyImageView(d,z.view,nullptr);vkDestroyImage(d,z.image,nullptr);vkFreeMemory(d,z.data,nullptr);
        }
        vkDestroyPipeline(d,pipeline,nullptr);
        vkDestroyBuffer(d,geometry,nullptr);vkFreeMemory(d,storage,nullptr);
    }
};
