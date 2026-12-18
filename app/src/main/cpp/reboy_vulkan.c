/*
 * ReBoy : backend Vulkan hors écran (+ chargement de pilotes Turnip via libadrenotools).
 *
 * Aucun symbole Vulkan n'est lié statiquement : tout est résolu dynamiquement via
 * vkGetInstanceProcAddr obtenu depuis adrenotools_open_libvulkan (pilote Turnip)
 * ou depuis libvulkan.so (pilote système).
 */
#include "reboy_vulkan.h"
#include "libretro_vulkan.h"

#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef REBOY_HAS_ADRENOTOOLS
#include <adrenotools/driver.h>
#endif

#ifdef __ANDROID__
#include <android/log.h>
#define VLOGI(...) __android_log_print(ANDROID_LOG_INFO, "ReBoyCore", __VA_ARGS__)
#define VLOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ReBoyCore", __VA_ARGS__)
#else
#define VLOGI(...) fprintf(stderr, __VA_ARGS__)
#define VLOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

#define MAX_WAIT_SEMS 8
#define STAGING_SLOTS 2

/* Configuration pilote demandée par Kotlin */
static char cfg_hook_dir[1024] = "";
static char cfg_driver_dir[1024] = "";
static char cfg_driver_lib[256] = "";

/* Bibliothèque Vulkan actuellement ouverte (réutilisée si même pilote) */
static void *vk_lib = NULL;
static char loaded_driver_dir[1024] = "";
static char loaded_driver_lib[256] = "";
static char active_gpu_name[VK_MAX_PHYSICAL_DEVICE_NAME_SIZE + 64] = "";

/* Interface de négociation fournie par le cœur */
static const struct retro_hw_render_context_negotiation_interface_vulkan *vk_neg = NULL;

/* État Vulkan de la session */
static bool vk_active = false;
static VkInstance vk_instance = VK_NULL_HANDLE;
static VkPhysicalDevice vk_gpu = VK_NULL_HANDLE;
static VkDevice vk_device = VK_NULL_HANDLE;
static VkQueue vk_queue = VK_NULL_HANDLE;
static uint32_t vk_queue_family = 0;
static VkPhysicalDeviceMemoryProperties vk_mem_props;
static VkCommandPool vk_cmd_pool = VK_NULL_HANDLE;
static pthread_mutex_t vk_queue_mutex = PTHREAD_MUTEX_INITIALIZER;

/* Double tampon ping-pong (staging + command buffer + fence) pour éviter le stall CPU↔GPU */
typedef struct {
    VkCommandBuffer cmd;
    VkFence fence;
    bool pending;
    VkBuffer buf;
    VkDeviceMemory mem;
    size_t size;
    void *ptr;
    unsigned w;
    unsigned h;
    bool is_bgra;
    bool flip_y;
} StagingSlot;

static StagingSlot vk_slots[STAGING_SLOTS];
static int vk_slot_idx = 0;

/* Dernière image transmise par set_image() */
static VkImage vk_cur_image = VK_NULL_HANDLE;
static VkFormat vk_cur_format = VK_FORMAT_R8G8B8A8_UNORM;
static VkImageLayout vk_cur_layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
static VkSemaphore vk_wait_sems[MAX_WAIT_SEMS];
static uint32_t vk_num_wait_sems = 0;

/* Pointeurs de fonctions Vulkan résolus dynamiquement */
static PFN_vkGetInstanceProcAddr p_vkGetInstanceProcAddr = NULL;
static PFN_vkCreateInstance p_vkCreateInstance = NULL;
static PFN_vkEnumeratePhysicalDevices p_vkEnumeratePhysicalDevices = NULL;
static PFN_vkGetPhysicalDeviceProperties p_vkGetPhysicalDeviceProperties = NULL;
static PFN_vkGetPhysicalDeviceMemoryProperties p_vkGetPhysicalDeviceMemoryProperties = NULL;
static PFN_vkGetPhysicalDeviceQueueFamilyProperties p_vkGetPhysicalDeviceQueueFamilyProperties = NULL;
static PFN_vkGetDeviceProcAddr p_vkGetDeviceProcAddr = NULL;
static PFN_vkDestroyInstance p_vkDestroyInstance = NULL;
static PFN_vkCreateDevice p_vkCreateDevice = NULL;
static PFN_vkGetDeviceQueue p_vkGetDeviceQueue = NULL;

static PFN_vkDestroyDevice p_vkDestroyDevice = NULL;
static PFN_vkDeviceWaitIdle p_vkDeviceWaitIdle = NULL;
static PFN_vkCreateCommandPool p_vkCreateCommandPool = NULL;
static PFN_vkDestroyCommandPool p_vkDestroyCommandPool = NULL;
static PFN_vkAllocateCommandBuffers p_vkAllocateCommandBuffers = NULL;
static PFN_vkBeginCommandBuffer p_vkBeginCommandBuffer = NULL;
static PFN_vkEndCommandBuffer p_vkEndCommandBuffer = NULL;
static PFN_vkResetCommandBuffer p_vkResetCommandBuffer = NULL;
static PFN_vkCreateFence p_vkCreateFence = NULL;
static PFN_vkDestroyFence p_vkDestroyFence = NULL;
static PFN_vkWaitForFences p_vkWaitForFences = NULL;
static PFN_vkResetFences p_vkResetFences = NULL;
static PFN_vkQueueSubmit p_vkQueueSubmit = NULL;
static PFN_vkCreateBuffer p_vkCreateBuffer = NULL;
static PFN_vkDestroyBuffer p_vkDestroyBuffer = NULL;
static PFN_vkGetBufferMemoryRequirements p_vkGetBufferMemoryRequirements = NULL;
static PFN_vkAllocateMemory p_vkAllocateMemory = NULL;
static PFN_vkFreeMemory p_vkFreeMemory = NULL;
static PFN_vkBindBufferMemory p_vkBindBufferMemory = NULL;
static PFN_vkMapMemory p_vkMapMemory = NULL;
static PFN_vkUnmapMemory p_vkUnmapMemory = NULL;
static PFN_vkCmdPipelineBarrier p_vkCmdPipelineBarrier = NULL;
static PFN_vkCmdCopyImageToBuffer p_vkCmdCopyImageToBuffer = NULL;

/* ------------------------------------------------------------------ */
/* Callbacks retro_hw_render_interface_vulkan                          */
/* ------------------------------------------------------------------ */

static void iface_set_image(void *handle, const struct retro_vulkan_image *image,
                            uint32_t num_semaphores, const VkSemaphore *semaphores,
                            uint32_t src_queue_family) {
    (void)handle;
    (void)src_queue_family;
    if (!image) {
        vk_cur_image = VK_NULL_HANDLE;
        vk_num_wait_sems = 0;
        return;
    }
    vk_cur_image = image->create_info.image;
    vk_cur_format = image->create_info.format;
    vk_cur_layout = image->image_layout;
    vk_num_wait_sems = 0;
    if (semaphores && num_semaphores > 0) {
        uint32_t n = num_semaphores > MAX_WAIT_SEMS ? MAX_WAIT_SEMS : num_semaphores;
        for (uint32_t i = 0; i < n; i++) vk_wait_sems[i] = semaphores[i];
        vk_num_wait_sems = n;
    }
}

static uint32_t iface_get_sync_index(void *handle) {
    (void)handle;
    return 0;
}

static uint32_t iface_get_sync_index_mask(void *handle) {
    (void)handle;
    return 1u;
}

static void iface_set_command_buffers(void *handle, uint32_t num_cmd, const VkCommandBuffer *cmd) {
    (void)handle; (void)num_cmd; (void)cmd;
}

static void iface_wait_sync_index(void *handle) {
    (void)handle;
    StagingSlot *s = &vk_slots[vk_slot_idx];
    if (s->pending && vk_device && s->fence && p_vkWaitForFences) {
        p_vkWaitForFences(vk_device, 1, &s->fence, VK_TRUE, UINT64_MAX);
        s->pending = false;
    }
}

static void iface_lock_queue(void *handle) {
    (void)handle;
    pthread_mutex_lock(&vk_queue_mutex);
}

static void iface_unlock_queue(void *handle) {
    (void)handle;
    pthread_mutex_unlock(&vk_queue_mutex);
}

static void iface_set_signal_semaphore(void *handle, VkSemaphore sem) {
    (void)handle; (void)sem;
}

static struct retro_hw_render_interface_vulkan vk_iface;

/* ------------------------------------------------------------------ */
/* Chargement pilote (libadrenotools Turnip ou libvulkan.so système)   */
/* ------------------------------------------------------------------ */

static void copy_str(char *dst, size_t cap, const char *src) {
    if (!src) { dst[0] = 0; return; }
    strncpy(dst, src, cap - 1);
    dst[cap - 1] = 0;
}

void reboy_vk_set_driver(const char *hook_dir, const char *driver_dir, const char *driver_lib) {
    copy_str(cfg_hook_dir, sizeof(cfg_hook_dir), hook_dir);
    copy_str(cfg_driver_dir, sizeof(cfg_driver_dir), driver_dir);
    copy_str(cfg_driver_lib, sizeof(cfg_driver_lib), driver_lib);
}

bool reboy_vk_has_custom_driver(void) {
    return cfg_driver_dir[0] != 0 && cfg_driver_lib[0] != 0;
}

void reboy_vk_set_negotiation(const void *iface) {
    vk_neg = (const struct retro_hw_render_context_negotiation_interface_vulkan *)iface;
}

const void *reboy_vk_get_hw_interface(void) {
    return vk_active ? &vk_iface : NULL;
}

bool reboy_vk_is_active(void) {
    return vk_active;
}

const char *reboy_vk_active_gpu_name(void) {
    return active_gpu_name;
}

static bool open_vk_library(void) {
    bool want_custom = reboy_vk_has_custom_driver();
    if (vk_lib && strcmp(loaded_driver_dir, cfg_driver_dir) == 0 && strcmp(loaded_driver_lib, cfg_driver_lib) == 0) {
        return true;
    }

    if (vk_lib) {
        /* Ne ferme pas l'ancien namespace linkernsbypass agressivement : on réouvre simplement. */
        vk_lib = NULL;
        p_vkGetInstanceProcAddr = NULL;
    }

#ifdef REBOY_HAS_ADRENOTOOLS
    if (want_custom) {
        char dir_slash[1028];
        size_t len = strlen(cfg_driver_dir);
        if (len > 0 && cfg_driver_dir[len - 1] != '/')
            snprintf(dir_slash, sizeof(dir_slash), "%s/", cfg_driver_dir);
        else
            copy_str(dir_slash, sizeof(dir_slash), cfg_driver_dir);

        VLOGI("Chargement pilote Vulkan custom : %s%s (hooks: %s)", dir_slash, cfg_driver_lib, cfg_hook_dir);
        vk_lib = adrenotools_open_libvulkan(
            RTLD_NOW,
            ADRENOTOOLS_DRIVER_CUSTOM,
            NULL,
            cfg_hook_dir,
            dir_slash,
            cfg_driver_lib,
            NULL,
            NULL
        );
        if (!vk_lib) {
            VLOGE("adrenotools_open_libvulkan échoué : %s — repli sur libvulkan.so système", dlerror());
        } else {
            copy_str(loaded_driver_dir, sizeof(loaded_driver_dir), cfg_driver_dir);
            copy_str(loaded_driver_lib, sizeof(loaded_driver_lib), cfg_driver_lib);
            VLOGI("Pilote Turnip chargé avec succès !");
        }
    }
#else
    if (want_custom) {
        VLOGE("libadrenotools absent de cette architecture : utilisation du pilote Vulkan système");
    }
#endif

    if (!vk_lib) {
        vk_lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        if (!vk_lib) {
            VLOGE("dlopen(libvulkan.so) impossible : %s", dlerror());
            return false;
        }
        loaded_driver_dir[0] = 0;
        loaded_driver_lib[0] = 0;
        VLOGI("Pilote Vulkan système chargé");
    }

    p_vkGetInstanceProcAddr = (PFN_vkGetInstanceProcAddr)dlsym(vk_lib, "vkGetInstanceProcAddr");
    if (!p_vkGetInstanceProcAddr) {
        VLOGE("vkGetInstanceProcAddr introuvable");
        vk_lib = NULL;
        return false;
    }
    return true;
}

#define LOAD_INST(fn) do { \
    p_##fn = (PFN_##fn)p_vkGetInstanceProcAddr(vk_instance, #fn); \
    if (!p_##fn) { VLOGE("Symbole instance Vulkan manquant : " #fn); reboy_vk_teardown(); return false; } \
} while (0)

#define LOAD_DEV(fn) do { \
    p_##fn = (PFN_##fn)p_vkGetDeviceProcAddr(vk_device, #fn); \
    if (!p_##fn) { VLOGE("Symbole device Vulkan manquant : " #fn); reboy_vk_teardown(); return false; } \
} while (0)

static bool create_default_device(void) {
    uint32_t qcount = 0;
    p_vkGetPhysicalDeviceQueueFamilyProperties(vk_gpu, &qcount, NULL);
    if (!qcount) return false;
    VkQueueFamilyProperties *qprops = calloc(qcount, sizeof(*qprops));
    if (!qprops) return false;
    p_vkGetPhysicalDeviceQueueFamilyProperties(vk_gpu, &qcount, qprops);
    uint32_t chosen = UINT32_MAX;
    for (uint32_t i = 0; i < qcount; i++) {
        if ((qprops[i].queueFlags & (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) ==
            (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) {
            chosen = i;
            break;
        }
    }
    if (chosen == UINT32_MAX) {
        for (uint32_t i = 0; i < qcount; i++) {
            if (qprops[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) { chosen = i; break; }
        }
    }
    free(qprops);
    if (chosen == UINT32_MAX) return false;

    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
        .queueFamilyIndex = chosen,
        .queueCount = 1,
        .pQueuePriorities = &prio,
    };
    VkDeviceCreateInfo dci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
        .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &qci,
    };
    if (p_vkCreateDevice(vk_gpu, &dci, NULL, &vk_device) != VK_SUCCESS) return false;
    vk_queue_family = chosen;
    p_vkGetDeviceQueue(vk_device, chosen, 0, &vk_queue);
    return true;
}

bool reboy_vk_init(void) {
    reboy_vk_teardown();
    if (!open_vk_library()) return false;

    p_vkCreateInstance = (PFN_vkCreateInstance)p_vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkCreateInstance");
    if (!p_vkCreateInstance) {
        VLOGE("vkCreateInstance introuvable");
        return false;
    }

    VkApplicationInfo app = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pApplicationName = "ReBoy",
        .applicationVersion = VK_MAKE_VERSION(1, 0, 0),
        .pEngineName = "ReBoy",
        .engineVersion = VK_MAKE_VERSION(1, 0, 0),
        .apiVersion = VK_API_VERSION_1_1,
    };
    if (vk_neg && vk_neg->get_application_info) {
        const VkApplicationInfo *core_app = vk_neg->get_application_info();
        if (core_app) {
            app = *core_app;
            if (app.apiVersion < VK_API_VERSION_1_1) app.apiVersion = VK_API_VERSION_1_1;
        }
    }

    VkInstanceCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pApplicationInfo = &app,
    };
    VkResult res = p_vkCreateInstance(&ici, NULL, &vk_instance);
    if (res != VK_SUCCESS) {
        VLOGE("vkCreateInstance échoué : %d", (int)res);
        vk_instance = VK_NULL_HANDLE;
        return false;
    }

    LOAD_INST(vkEnumeratePhysicalDevices);
    LOAD_INST(vkGetPhysicalDeviceProperties);
    LOAD_INST(vkGetPhysicalDeviceMemoryProperties);
    LOAD_INST(vkGetPhysicalDeviceQueueFamilyProperties);
    LOAD_INST(vkGetDeviceProcAddr);
    LOAD_INST(vkDestroyInstance);
    LOAD_INST(vkCreateDevice);
    LOAD_INST(vkGetDeviceQueue);

    uint32_t gpu_count = 0;
    p_vkEnumeratePhysicalDevices(vk_instance, &gpu_count, NULL);
    if (gpu_count == 0) {
        VLOGE("Aucun GPU Vulkan trouvé !");
        reboy_vk_teardown();
        return false;
    }
    VkPhysicalDevice *gpus = calloc(gpu_count, sizeof(*gpus));
    p_vkEnumeratePhysicalDevices(vk_instance, &gpu_count, gpus);
    vk_gpu = gpus[0];
    free(gpus);

    VkPhysicalDeviceProperties props;
    memset(&props, 0, sizeof(props));
    p_vkGetPhysicalDeviceProperties(vk_gpu, &props);
    p_vkGetPhysicalDeviceMemoryProperties(vk_gpu, &vk_mem_props);
    snprintf(active_gpu_name, sizeof(active_gpu_name), "%s (driver 0x%x, API %u.%u)",
             props.deviceName, props.driverVersion,
             VK_VERSION_MAJOR(props.apiVersion), VK_VERSION_MINOR(props.apiVersion));
    VLOGI("Vulkan GPU actif : %s [%s]", active_gpu_name,
          loaded_driver_lib[0] ? loaded_driver_lib : "système");

    bool negotiated = false;
    if (vk_neg && vk_neg->create_device) {
        struct retro_vulkan_context ctx;
        memset(&ctx, 0, sizeof(ctx));
        if (vk_neg->create_device(&ctx, vk_instance, vk_gpu, VK_NULL_HANDLE,
                                  p_vkGetInstanceProcAddr, NULL, 0, NULL, 0, NULL)) {
            vk_gpu = ctx.gpu;
            vk_device = ctx.device;
            vk_queue = ctx.queue;
            vk_queue_family = ctx.queue_family_index;
            negotiated = true;
            VLOGI("Device Vulkan négocié avec le cœur (queue family %u)", vk_queue_family);
        } else {
            VLOGE("create_device du cœur a échoué, tentative de création par défaut");
        }
    }
    if (!negotiated && !create_default_device()) {
        VLOGE("Impossible de créer le device Vulkan");
        reboy_vk_teardown();
        return false;
    }

    LOAD_DEV(vkDestroyDevice);
    LOAD_DEV(vkDeviceWaitIdle);
    LOAD_DEV(vkCreateCommandPool);
    LOAD_DEV(vkDestroyCommandPool);
    LOAD_DEV(vkAllocateCommandBuffers);
    LOAD_DEV(vkBeginCommandBuffer);
    LOAD_DEV(vkEndCommandBuffer);
    LOAD_DEV(vkResetCommandBuffer);
    LOAD_DEV(vkCreateFence);
    LOAD_DEV(vkDestroyFence);
    LOAD_DEV(vkWaitForFences);
    LOAD_DEV(vkResetFences);
    LOAD_DEV(vkQueueSubmit);
    LOAD_DEV(vkCreateBuffer);
    LOAD_DEV(vkDestroyBuffer);
    LOAD_DEV(vkGetBufferMemoryRequirements);
    LOAD_DEV(vkAllocateMemory);
    LOAD_DEV(vkFreeMemory);
    LOAD_DEV(vkBindBufferMemory);
    LOAD_DEV(vkMapMemory);
    LOAD_DEV(vkUnmapMemory);
    LOAD_DEV(vkCmdPipelineBarrier);
    LOAD_DEV(vkCmdCopyImageToBuffer);

    VkCommandPoolCreateInfo cpci = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
        .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
        .queueFamilyIndex = vk_queue_family,
    };
    if (p_vkCreateCommandPool(vk_device, &cpci, NULL, &vk_cmd_pool) != VK_SUCCESS) {
        VLOGE("vkCreateCommandPool échoué");
        reboy_vk_teardown();
        return false;
    }

    memset(vk_slots, 0, sizeof(vk_slots));
    vk_slot_idx = 0;
    for (int i = 0; i < STAGING_SLOTS; i++) {
        VkCommandBufferAllocateInfo cbai = {
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .commandPool = vk_cmd_pool,
            .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
            .commandBufferCount = 1,
        };
        if (p_vkAllocateCommandBuffers(vk_device, &cbai, &vk_slots[i].cmd) != VK_SUCCESS) {
            VLOGE("vkAllocateCommandBuffers échoué");
            reboy_vk_teardown();
            return false;
        }
        VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
        if (p_vkCreateFence(vk_device, &fci, NULL, &vk_slots[i].fence) != VK_SUCCESS) {
            VLOGE("vkCreateFence échoué");
            reboy_vk_teardown();
            return false;
        }
    }

    memset(&vk_iface, 0, sizeof(vk_iface));
    vk_iface.interface_type = RETRO_HW_RENDER_INTERFACE_VULKAN;
    vk_iface.interface_version = RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION;
    vk_iface.handle = &vk_iface;
    vk_iface.instance = vk_instance;
    vk_iface.gpu = vk_gpu;
    vk_iface.device = vk_device;
    vk_iface.get_device_proc_addr = p_vkGetDeviceProcAddr;
    vk_iface.get_instance_proc_addr = p_vkGetInstanceProcAddr;
    vk_iface.queue = vk_queue;
    vk_iface.queue_index = vk_queue_family;
    vk_iface.set_image = iface_set_image;
    vk_iface.get_sync_index = iface_get_sync_index;
    vk_iface.get_sync_index_mask = iface_get_sync_index_mask;
    vk_iface.set_command_buffers = iface_set_command_buffers;
    vk_iface.wait_sync_index = iface_wait_sync_index;
    vk_iface.lock_queue = iface_lock_queue;
    vk_iface.unlock_queue = iface_unlock_queue;
    vk_iface.set_signal_semaphore = iface_set_signal_semaphore;

    vk_cur_image = VK_NULL_HANDLE;
    vk_num_wait_sems = 0;
    vk_active = true;
    return true;
}

static uint32_t find_mem_type(uint32_t type_bits, VkMemoryPropertyFlags required, VkMemoryPropertyFlags preferred) {
    uint32_t fallback = UINT32_MAX;
    for (uint32_t i = 0; i < vk_mem_props.memoryTypeCount; i++) {
        if (!(type_bits & (1u << i))) continue;
        VkMemoryPropertyFlags flags = vk_mem_props.memoryTypes[i].propertyFlags;
        if ((flags & (required | preferred)) == (required | preferred)) return i;
        if (fallback == UINT32_MAX && (flags & required) == required) fallback = i;
    }
    return fallback;
}

static void destroy_slot_staging(StagingSlot *s) {
    if (!vk_device) return;
    if (s->ptr && p_vkUnmapMemory) { p_vkUnmapMemory(vk_device, s->mem); s->ptr = NULL; }
    if (s->buf && p_vkDestroyBuffer) { p_vkDestroyBuffer(vk_device, s->buf, NULL); s->buf = VK_NULL_HANDLE; }
    if (s->mem && p_vkFreeMemory) { p_vkFreeMemory(vk_device, s->mem, NULL); s->mem = VK_NULL_HANDLE; }
    s->size = 0;
    s->w = 0;
    s->h = 0;
}

static bool ensure_slot_staging(StagingSlot *s, size_t need) {
    if (s->buf && s->size >= need) return true;
    destroy_slot_staging(s);
    VkBufferCreateInfo bci = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,
        .size = need,
        .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
    };
    if (p_vkCreateBuffer(vk_device, &bci, NULL, &s->buf) != VK_SUCCESS) return false;
    VkMemoryRequirements req;
    p_vkGetBufferMemoryRequirements(vk_device, s->buf, &req);
    uint32_t mt = find_mem_type(req.memoryTypeBits,
                                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                                VK_MEMORY_PROPERTY_HOST_CACHED_BIT);
    if (mt == UINT32_MAX) { destroy_slot_staging(s); return false; }
    VkMemoryAllocateInfo mai = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .allocationSize = req.size,
        .memoryTypeIndex = mt,
    };
    if (p_vkAllocateMemory(vk_device, &mai, NULL, &s->mem) != VK_SUCCESS) { destroy_slot_staging(s); return false; }
    if (p_vkBindBufferMemory(vk_device, s->buf, s->mem, 0) != VK_SUCCESS) { destroy_slot_staging(s); return false; }
    if (p_vkMapMemory(vk_device, s->mem, 0, need, 0, &s->ptr) != VK_SUCCESS) { destroy_slot_staging(s); return false; }
    s->size = need;
    return true;
}

/* Conversion rapide mot 32 bits (auto-vectorisable NEON avec -O2). */
static void convert_pixels_fast(const uint32_t *src_base, unsigned w, unsigned h,
                                bool is_bgra, bool flip_y, uint32_t *dst_base) {
    if (!flip_y && is_bgra) {
        size_t total = (size_t)w * h;
        for (size_t i = 0; i < total; i++) dst_base[i] = 0xFF000000u | src_base[i];
        return;
    }
    if (!flip_y) {
        size_t total = (size_t)w * h;
        for (size_t i = 0; i < total; i++) {
            uint32_t px = src_base[i];
            dst_base[i] = 0xFF000000u | ((px & 0x000000FFu) << 16) | (px & 0x0000FF00u) | ((px >> 16) & 0x000000FFu);
        }
        return;
    }
    for (unsigned y = 0; y < h; y++) {
        const uint32_t *src = src_base + (size_t)(h - 1 - y) * w;
        uint32_t *dst = dst_base + (size_t)y * w;
        if (is_bgra) {
            for (unsigned x = 0; x < w; x++) dst[x] = 0xFF000000u | src[x];
        } else {
            for (unsigned x = 0; x < w; x++) {
                uint32_t px = src[x];
                dst[x] = 0xFF000000u | ((px & 0x000000FFu) << 16) | (px & 0x0000FF00u) | ((px >> 16) & 0x000000FFu);
            }
        }
    }
}

bool reboy_vk_readback(unsigned width, unsigned height, bool flip_y,
                       uint32_t **out_argb, unsigned *out_w, unsigned *out_h, size_t *out_cap) {
    if (!vk_active || !vk_cur_image || width == 0 || height == 0) return false;
    size_t px_count = (size_t)width * height;
    size_t bytes = px_count * 4;
    StagingSlot *cur = &vk_slots[vk_slot_idx];
    if (!ensure_slot_staging(cur, bytes)) return false;

    /* On réutilise ce slot : on attend sa copie précédente si elle n'est pas encore finie. */
    if (cur->pending) {
        p_vkWaitForFences(vk_device, 1, &cur->fence, VK_TRUE, UINT64_MAX);
        cur->pending = false;
    }
    p_vkResetFences(vk_device, 1, &cur->fence);
    p_vkResetCommandBuffer(cur->cmd, 0);

    VkCommandBufferBeginInfo bi = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
    };
    if (p_vkBeginCommandBuffer(cur->cmd, &bi) != VK_SUCCESS) return false;

    VkImageLayout orig_layout = vk_cur_layout;
    VkImageMemoryBarrier to_src = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_MEMORY_WRITE_BIT,
        .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
        .oldLayout = orig_layout,
        .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = vk_cur_image,
        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
    };
    p_vkCmdPipelineBarrier(cur->cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                           0, 0, NULL, 0, NULL, 1, &to_src);

    VkBufferImageCopy region = {
        .bufferOffset = 0,
        .bufferRowLength = 0,
        .bufferImageHeight = 0,
        .imageSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
        .imageOffset = { 0, 0, 0 },
        .imageExtent = { width, height, 1 },
    };
    p_vkCmdCopyImageToBuffer(cur->cmd, vk_cur_image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                             cur->buf, 1, &region);

    VkImageMemoryBarrier back = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
        .dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
        .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
        .newLayout = orig_layout,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = vk_cur_image,
        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
    };
    p_vkCmdPipelineBarrier(cur->cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                           0, 0, NULL, 0, NULL, 1, &back);

    if (p_vkEndCommandBuffer(cur->cmd) != VK_SUCCESS) return false;

    VkPipelineStageFlags wait_stages[MAX_WAIT_SEMS];
    for (uint32_t i = 0; i < vk_num_wait_sems; i++) wait_stages[i] = VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSubmitInfo si = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .waitSemaphoreCount = vk_num_wait_sems,
        .pWaitSemaphores = vk_num_wait_sems ? vk_wait_sems : NULL,
        .pWaitDstStageMask = vk_num_wait_sems ? wait_stages : NULL,
        .commandBufferCount = 1,
        .pCommandBuffers = &cur->cmd,
    };
    vk_num_wait_sems = 0;

    pthread_mutex_lock(&vk_queue_mutex);
    VkResult sres = p_vkQueueSubmit(vk_queue, 1, &si, cur->fence);
    pthread_mutex_unlock(&vk_queue_mutex);
    if (sres != VK_SUCCESS) {
        VLOGE("vkQueueSubmit échoué : %d", (int)sres);
        return false;
    }
    cur->pending = true;
    cur->w = width;
    cur->h = height;
    cur->is_bgra = (vk_cur_format == VK_FORMAT_B8G8R8A8_UNORM || vk_cur_format == VK_FORMAT_B8G8R8A8_SRGB);
    cur->flip_y = flip_y;

    /* Ping-pong : on lit immédiatement l'image N-1 déjà terminée par le GPU (ou N sur la toute 1re frame). */
    int prev_idx = (vk_slot_idx + 1) % STAGING_SLOTS;
    StagingSlot *read_slot = (vk_slots[prev_idx].pending && vk_slots[prev_idx].ptr && vk_slots[prev_idx].w > 0)
        ? &vk_slots[prev_idx]
        : cur;

    if (read_slot->pending) {
        p_vkWaitForFences(vk_device, 1, &read_slot->fence, VK_TRUE, UINT64_MAX);
        read_slot->pending = false;
    }

    size_t read_px = (size_t)read_slot->w * read_slot->h;
    if (read_px > *out_cap) {
        uint32_t *bigger = realloc(*out_argb, read_px * sizeof(uint32_t));
        if (!bigger) return false;
        *out_argb = bigger;
        *out_cap = read_px;
    }
    *out_w = read_slot->w;
    *out_h = read_slot->h;
    convert_pixels_fast((const uint32_t *)read_slot->ptr, read_slot->w, read_slot->h,
                        read_slot->is_bgra, read_slot->flip_y, *out_argb);

    vk_slot_idx = prev_idx;
    return true;
}

void reboy_vk_teardown(void) {
    if (vk_device) {
        pthread_mutex_lock(&vk_queue_mutex);
        if (p_vkDeviceWaitIdle) p_vkDeviceWaitIdle(vk_device);
        pthread_mutex_unlock(&vk_queue_mutex);
        for (int i = 0; i < STAGING_SLOTS; i++) {
            destroy_slot_staging(&vk_slots[i]);
            if (vk_slots[i].fence && p_vkDestroyFence) p_vkDestroyFence(vk_device, vk_slots[i].fence, NULL);
        }
        if (vk_cmd_pool && p_vkDestroyCommandPool) p_vkDestroyCommandPool(vk_device, vk_cmd_pool, NULL);
        if (vk_neg && vk_neg->destroy_device) vk_neg->destroy_device();
        if (p_vkDestroyDevice) p_vkDestroyDevice(vk_device, NULL);
    }
    if (vk_instance && p_vkDestroyInstance) p_vkDestroyInstance(vk_instance, NULL);
    memset(vk_slots, 0, sizeof(vk_slots));
    vk_slot_idx = 0;
    vk_cmd_pool = VK_NULL_HANDLE;
    vk_device = VK_NULL_HANDLE;
    vk_queue = VK_NULL_HANDLE;
    vk_gpu = VK_NULL_HANDLE;
    vk_instance = VK_NULL_HANDLE;
    vk_cur_image = VK_NULL_HANDLE;
    vk_num_wait_sems = 0;
    vk_active = false;
    memset(&vk_iface, 0, sizeof(vk_iface));
}
