#pragma once

#include <stdint.h>
#include <vulkan/vulkan.h>

// Keep device creation and vendor allocation out of the app process. These checks only establish
// prerequisites for the renderer's shared memfd allocation, bind and mapping test.
static inline const char *venus_host_allocation_problem(VkPhysicalDevice pd, int extension,
                                                        PFN_vkGetPhysicalDeviceExternalBufferProperties buffer_properties,
                                                        PFN_vkGetPhysicalDeviceProperties2 properties,
                                                        PFN_vkGetPhysicalDeviceMemoryProperties memory_properties)
{
    if (!extension)
        return "VK_EXT_external_memory_host missing";
    if (!buffer_properties || !properties || !memory_properties)
        return "physical device queries unavailable";
    const VkExternalMemoryHandleTypeFlagBits handle = VK_EXTERNAL_MEMORY_HANDLE_TYPE_HOST_ALLOCATION_BIT_EXT;
    VkPhysicalDeviceExternalBufferInfo info = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_BUFFER_INFO,
        .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
        .handleType = handle,
    };
    VkExternalBufferProperties buffer = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_BUFFER_PROPERTIES};
    buffer_properties(pd, &info, &buffer);
    const VkExternalMemoryProperties *external = &buffer.externalMemoryProperties;
    if (!(external->externalMemoryFeatures & VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT) ||
        !(external->compatibleHandleTypes & handle))
        return "host allocation is not importable for transfer buffers";
    if (external->externalMemoryFeatures & VK_EXTERNAL_MEMORY_FEATURE_DEDICATED_ONLY_BIT)
        return "transfer buffers require dedicated host allocations";

    VkPhysicalDeviceExternalMemoryHostPropertiesEXT host = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_MEMORY_HOST_PROPERTIES_EXT,
    };
    VkPhysicalDeviceProperties2 props = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2, .pNext = &host};
    properties(pd, &props);
    VkDeviceSize alignment = host.minImportedHostPointerAlignment;
    if (!alignment || (alignment & (alignment - 1)) || alignment > SIZE_MAX)
        return "invalid host pointer alignment";

    VkPhysicalDeviceMemoryProperties memory;
    memory_properties(pd, &memory);
    const VkMemoryPropertyFlags needed = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    for (uint32_t i = 0; i < memory.memoryTypeCount; i++)
        if ((memory.memoryTypes[i].propertyFlags & needed) == needed)
            return NULL;
    return "no host-visible coherent memory type";
}
