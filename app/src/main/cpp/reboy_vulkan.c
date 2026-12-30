/*
 * ReBoy : backend Vulkan hors écran (+ chargement de pilotes Turnip via libadrenotools).
 *
 * Aucun symbole Vulkan n'est lié statiquement : tout est résolu dynamiquement via
 * vkGetInstanceProcAddr obtenu depuis adrenotools_open_libvulkan (pilote Turnip)
 * ou depuis libvulkan.so (pilote système).
 */
#ifdef __ANDROID__
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include "reboy_vulkan.h"
#include "libretro_vulkan.h"
#include "reboy_direct.h"

#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef REBOY_HAS_ADRENOTOOLS
#include <adrenotools/driver.h>
#endif

#ifdef __ANDROID__
#define EGL_EGLEXT_PROTOTYPES
#include <EGL/eglext.h>
#include <GLES2/gl2ext.h>
#include <android/hardware_buffer.h>
#include <android/log.h>
#define VLOGI(...) __android_log_print(ANDROID_LOG_INFO, "ReBoyCore", __VA_ARGS__)
#define VLOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ReBoyCore", __VA_ARGS__)
#else
#define VLOGI(...) fprintf(stderr, __VA_ARGS__)
#define VLOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

#define MAX_WAIT_SEMS 8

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

/* Tampons de relecture (staging + command buffer + fence), utilisés à tour de rôle : voir reboy_ring.h */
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

static StagingSlot vk_slots[READ_SLOTS];
static bool vk_unread[READ_SLOTS];
static int vk_calm = 0;
static bool vk_queued = false; /* une copie a été demandée depuis la dernière lecture */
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

static bool direct_wanted = true;
static void direct_vk_open(void);
static void direct_vk_close(void);
static uint32_t direct_vk_extensions(const char *out[2]);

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

/*
 * Le cœur garde un jeu de ressources par numéro, et ne réutilise un numéro qu'après
 * iface_wait_sync_index : il peut donc préparer une image pendant que la carte graphique dessine la précédente.
 */
static uint32_t iface_get_sync_index(void *handle) {
    (void)handle;
    return (uint32_t)vk_slot_idx;
}

static uint32_t iface_get_sync_index_mask(void *handle) {
    (void)handle;
    return (1u << READ_SLOTS) - 1u;
}

static void iface_set_command_buffers(void *handle, uint32_t num_cmd, const VkCommandBuffer *cmd) {
    (void)handle; (void)num_cmd; (void)cmd;
}

/* Attend que la carte graphique ait fini tout ce qui a été envoyé jusqu'à ce tampon. */
static void slot_wait(StagingSlot *s) {
    if (!s->pending || !vk_device || !s->fence || !p_vkWaitForFences) return;
    p_vkWaitForFences(vk_device, 1, &s->fence, VK_TRUE, UINT64_MAX);
    s->pending = false;
}

static bool slot_ready(int i) {
    StagingSlot *s = &vk_slots[i];
    if (s->pending && p_vkWaitForFences(vk_device, 1, &s->fence, VK_TRUE, 0) == VK_SUCCESS) s->pending = false;
    return !s->pending;
}

static void iface_wait_sync_index(void *handle) {
    (void)handle;
    slot_wait(&vk_slots[vk_slot_idx]);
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
    uint32_t direct_ext_count = 0;
    if (vk_neg && vk_neg->create_device) {
        struct retro_vulkan_context ctx;
        memset(&ctx, 0, sizeof(ctx));
        const char *exts[2];
        direct_ext_count = direct_vk_extensions(exts);
        bool made = vk_neg->create_device(&ctx, vk_instance, vk_gpu, VK_NULL_HANDLE,
                                          p_vkGetInstanceProcAddr, exts, direct_ext_count, NULL, 0, NULL);
        if (!made && direct_ext_count) {
            direct_ext_count = 0;
            memset(&ctx, 0, sizeof(ctx));
            made = vk_neg->create_device(&ctx, vk_instance, vk_gpu, VK_NULL_HANDLE,
                                         p_vkGetInstanceProcAddr, NULL, 0, NULL, 0, NULL);
        }
        if (made) {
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
    memset(vk_unread, 0, sizeof(vk_unread));
    vk_queued = false;
    vk_slot_idx = 0;
    for (int i = 0; i < READ_SLOTS; i++) {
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
    if (negotiated && direct_ext_count == 2) direct_vk_open();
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

/* Prépare l'image du cœur à être copiée ([begin]), puis la lui rend dans l'état où il l'a donnée. */
static void core_image_barrier(VkCommandBuffer cmd, bool begin) {
    VkImageMemoryBarrier b = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = begin ? VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_MEMORY_WRITE_BIT : VK_ACCESS_TRANSFER_READ_BIT,
        .dstAccessMask = begin ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
        .oldLayout = begin ? vk_cur_layout : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
        .newLayout = begin ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : vk_cur_layout,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = vk_cur_image,
        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
    };
    p_vkCmdPipelineBarrier(cmd, begin ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT,
                           begin ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                           0, 0, NULL, 0, NULL, 1, &b);
}

/* Enregistre dans [cur] la copie de l'image du cœur vers la mémoire lisible par le processeur. */
static bool record_copy(StagingSlot *cur, unsigned width, unsigned height) {
    if (!vk_cur_image || width == 0 || height == 0) return false;
    if (!ensure_slot_staging(cur, (size_t)width * height * 4)) return false;
    p_vkResetCommandBuffer(cur->cmd, 0);

    VkCommandBufferBeginInfo bi = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
    };
    if (p_vkBeginCommandBuffer(cur->cmd, &bi) != VK_SUCCESS) return false;

    core_image_barrier(cur->cmd, true);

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

    core_image_barrier(cur->cmd, false);

    return p_vkEndCommandBuffer(cur->cmd) == VK_SUCCESS;
}

void reboy_vk_end_frame(unsigned width, unsigned height, bool flip_y, bool copy) {
    if (!vk_active) return;
    StagingSlot *cur = &vk_slots[vk_slot_idx];
    slot_wait(cur);
    /* Sans copie (avance rapide, image répétée), on envoie quand même la barrière que le cœur attendra. */
    copy = copy && record_copy(cur, width, height);

    VkPipelineStageFlags wait_stages[MAX_WAIT_SEMS];
    for (uint32_t i = 0; i < vk_num_wait_sems; i++) wait_stages[i] = VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSubmitInfo si = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .waitSemaphoreCount = vk_num_wait_sems,
        .pWaitSemaphores = vk_num_wait_sems ? vk_wait_sems : NULL,
        .pWaitDstStageMask = vk_num_wait_sems ? wait_stages : NULL,
        .commandBufferCount = copy ? 1 : 0,
        .pCommandBuffers = copy ? &cur->cmd : NULL,
    };
    vk_num_wait_sems = 0;

    p_vkResetFences(vk_device, 1, &cur->fence);
    pthread_mutex_lock(&vk_queue_mutex);
    VkResult sres = p_vkQueueSubmit(vk_queue, 1, &si, cur->fence);
    pthread_mutex_unlock(&vk_queue_mutex);
    if (sres != VK_SUCCESS) {
        VLOGE("vkQueueSubmit échoué : %d", (int)sres);
        return;
    }
    cur->pending = true;
    cur->w = width;
    cur->h = height;
    cur->is_bgra = (vk_cur_format == VK_FORMAT_B8G8R8A8_UNORM || vk_cur_format == VK_FORMAT_B8G8R8A8_SRGB);
    cur->flip_y = flip_y;
    vk_unread[vk_slot_idx] = copy;
    vk_queued = copy;
    vk_slot_idx = (vk_slot_idx + 1) % READ_SLOTS;
}

bool reboy_vk_next_image(bool latest, GpuImage *out) {
    if (!vk_active) return false;
    int i = ring_pick(vk_slot_idx, vk_unread, vk_queued, latest, &vk_calm, slot_ready);
    vk_queued = false;
    if (i < 0) return false;
    StagingSlot *s = &vk_slots[i];
    slot_wait(s);
    *out = (GpuImage){ s->ptr, s->w, s->h, s->is_bgra, s->flip_y };
    return true;
}

/* ------------------------------------------------------------------ */
/* Affichage direct : AHardwareBuffer partagé entre Vulkan et OpenGL   */
/* ------------------------------------------------------------------ */

void reboy_vk_set_direct(bool on) { direct_wanted = on; }

#ifndef __ANDROID__

static uint32_t direct_vk_extensions(const char *out[2]) { (void)out; return 0; }
static void direct_vk_open(void) {}
static void direct_vk_close(void) {}
bool reboy_vk_direct_ready(void) { return false; }
bool reboy_vk_direct_frame(unsigned width, unsigned height, bool flip_y) {
    (void)width; (void)height; (void)flip_y;
    return false;
}

#else

typedef struct {
    AHardwareBuffer *ahb;
    EGLImageKHR egl;
    VkImage image;
    VkDeviceMemory mem;
    VkCommandBuffer cmd;
    VkFence fence;
    bool pending; /* la carte graphique dessine peut-être encore dedans */
    unsigned w, h;
} SharedImage;

static SharedImage shared[DIRECT_SLOTS];
static bool direct_ready = false;

static PFN_vkCreateImage p_vkCreateImage = NULL;
static PFN_vkDestroyImage p_vkDestroyImage = NULL;
static PFN_vkBindImageMemory p_vkBindImageMemory = NULL;
static PFN_vkCmdBlitImage p_vkCmdBlitImage = NULL;
static PFN_vkCmdClearColorImage p_vkCmdClearColorImage = NULL;
static PFN_vkCmdCopyBufferToImage p_vkCmdCopyBufferToImage = NULL;
static PFN_vkGetAndroidHardwareBufferPropertiesANDROID p_vkGetAndroidHardwareBufferPropertiesANDROID = NULL;
static PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC p_eglGetNativeClientBufferANDROID = NULL;
static PFNEGLCREATEIMAGEKHRPROC p_eglCreateImageKHR = NULL;
static PFNEGLDESTROYIMAGEKHRPROC p_eglDestroyImageKHR = NULL;
static PFNGLEGLIMAGETARGETTEXTURE2DOESPROC p_glEGLImageTargetTexture2DOES = NULL;

/* Extensions à demander pour partager des images : les deux, ou aucune si la carte ne les a pas. */
static uint32_t direct_vk_extensions(const char *out[2]) {
    static const char *const wanted[2] = {
        VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
        VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME,
    };
    if (!direct_wanted || direct_root() == EGL_NO_CONTEXT) return 0;
    PFN_vkEnumerateDeviceExtensionProperties list = (PFN_vkEnumerateDeviceExtensionProperties)
        p_vkGetInstanceProcAddr(vk_instance, "vkEnumerateDeviceExtensionProperties");
    uint32_t n = 0, found = 0;
    if (!list || list(vk_gpu, NULL, &n, NULL) != VK_SUCCESS || !n) return 0;
    VkExtensionProperties *props = calloc(n, sizeof(*props));
    if (!props) return 0;
    list(vk_gpu, NULL, &n, props);
    for (int k = 0; k < 2; k++)
        for (uint32_t i = 0; i < n; i++)
            if (strcmp(props[i].extensionName, wanted[k]) == 0) { out[found++] = wanted[k]; break; }
    free(props);
    return found == 2 ? 2 : 0;
}

/* La carte accepte-t-elle de copier dans une image partagée de ce format ? */
static bool direct_format_ok(void) {
    PFN_vkGetPhysicalDeviceImageFormatProperties2 query = (PFN_vkGetPhysicalDeviceImageFormatProperties2)
        p_vkGetInstanceProcAddr(vk_instance, "vkGetPhysicalDeviceImageFormatProperties2");
    if (!query) return false;
    VkPhysicalDeviceExternalImageFormatInfo ext = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO,
        .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID,
    };
    VkPhysicalDeviceImageFormatInfo2 info = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_FORMAT_INFO_2,
        .pNext = &ext,
        .format = VK_FORMAT_R8G8B8A8_UNORM,
        .type = VK_IMAGE_TYPE_2D,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
    };
    VkExternalImageFormatProperties ext_props = { .sType = VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES };
    VkImageFormatProperties2 props = { .sType = VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2, .pNext = &ext_props };
    return query(vk_gpu, &info, &props) == VK_SUCCESS &&
           (ext_props.externalMemoryProperties.externalMemoryFeatures & VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT);
}

#define LOAD_DIRECT(fn) do { \
    p_##fn = (PFN_##fn)p_vkGetDeviceProcAddr(vk_device, #fn); \
    if (!p_##fn) { VLOGE("Affichage direct impossible : " #fn " manque"); return; } \
} while (0)

static void direct_vk_open(void) {
    LOAD_DIRECT(vkCreateImage);
    LOAD_DIRECT(vkDestroyImage);
    LOAD_DIRECT(vkBindImageMemory);
    LOAD_DIRECT(vkCmdBlitImage);
    LOAD_DIRECT(vkCmdClearColorImage);
    LOAD_DIRECT(vkCmdCopyBufferToImage);
    LOAD_DIRECT(vkGetAndroidHardwareBufferPropertiesANDROID);
    p_eglGetNativeClientBufferANDROID = (PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC)eglGetProcAddress("eglGetNativeClientBufferANDROID");
    p_eglCreateImageKHR = (PFNEGLCREATEIMAGEKHRPROC)eglGetProcAddress("eglCreateImageKHR");
    p_eglDestroyImageKHR = (PFNEGLDESTROYIMAGEKHRPROC)eglGetProcAddress("eglDestroyImageKHR");
    p_glEGLImageTargetTexture2DOES = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)eglGetProcAddress("glEGLImageTargetTexture2DOES");
    if (!p_eglGetNativeClientBufferANDROID || !p_eglCreateImageKHR || !p_eglDestroyImageKHR || !p_glEGLImageTargetTexture2DOES) return;
    if (!direct_format_ok()) { VLOGI("Affichage direct impossible : format refusé"); return; }
    direct_ready = true;
}

bool reboy_vk_direct_ready(void) { return vk_active && direct_ready; }

static bool shared_wait(int i) {
    SharedImage *s = &shared[i];
    return p_vkWaitForFences(vk_device, 1, &s->fence, VK_TRUE, 200000000ull) == VK_SUCCESS;
}

/* Contexte racine actif. */
static void shared_free(int i) {
    SharedImage *s = &shared[i];
    GLuint tex = direct_texture(i);
    if (tex) glDeleteTextures(1, &tex);
    direct_set_texture(i, 0);
    if (s->egl != EGL_NO_IMAGE_KHR) p_eglDestroyImageKHR(direct_display(), s->egl);
    if (s->image) p_vkDestroyImage(vk_device, s->image, NULL);
    if (s->mem) p_vkFreeMemory(vk_device, s->mem, NULL);
    if (s->ahb) AHardwareBuffer_release(s->ahb);
    s->egl = EGL_NO_IMAGE_KHR;
    s->image = VK_NULL_HANDLE;
    s->mem = VK_NULL_HANDLE;
    s->ahb = NULL;
    s->w = s->h = 0;
}

static bool shared_submit(SharedImage *s) {
    VkPipelineStageFlags stages[MAX_WAIT_SEMS];
    for (uint32_t i = 0; i < vk_num_wait_sems; i++) stages[i] = VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSubmitInfo si = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .waitSemaphoreCount = vk_num_wait_sems,
        .pWaitSemaphores = vk_num_wait_sems ? vk_wait_sems : NULL,
        .pWaitDstStageMask = vk_num_wait_sems ? stages : NULL,
        .commandBufferCount = 1,
        .pCommandBuffers = &s->cmd,
    };
    p_vkResetFences(vk_device, 1, &s->fence);
    pthread_mutex_lock(&vk_queue_mutex);
    VkResult res = p_vkQueueSubmit(vk_queue, 1, &si, s->fence);
    pthread_mutex_unlock(&vk_queue_mutex);
    if (res != VK_SUCCESS) return false;
    vk_num_wait_sems = 0;
    s->pending = true;
    return true;
}

static bool shared_begin(SharedImage *s) {
    p_vkResetCommandBuffer(s->cmd, 0);
    VkCommandBufferBeginInfo bi = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
    };
    return p_vkBeginCommandBuffer(s->cmd, &bi) == VK_SUCCESS;
}

/* Prend l'image partagée pour y écrire (son ancien contenu est oublié), ou la passe à OpenGL. */
static void shared_barrier(SharedImage *s, bool take) {
    VkImageMemoryBarrier b = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = take ? 0 : VK_ACCESS_TRANSFER_WRITE_BIT,
        .dstAccessMask = take ? VK_ACCESS_TRANSFER_WRITE_BIT : 0,
        .oldLayout = take ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
        .newLayout = take ? VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL : VK_IMAGE_LAYOUT_GENERAL,
        .srcQueueFamilyIndex = take ? VK_QUEUE_FAMILY_IGNORED : vk_queue_family,
        .dstQueueFamilyIndex = take ? VK_QUEUE_FAMILY_IGNORED : VK_QUEUE_FAMILY_FOREIGN_EXT,
        .image = s->image,
        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
    };
    p_vkCmdPipelineBarrier(s->cmd, take ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT,
                           take ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                           0, 0, NULL, 0, NULL, 1, &b);
}

/*
 * Certains pilotes (Turnip surtout) acceptent l'image partagée mais n'en rangent pas les pixels comme
 * OpenGL les lit : l'écran montrerait de la bouillie. On écrit donc un motif en Vulkan, à cinq endroits,
 * et on le relit en OpenGL avant de s'en servir. Contexte racine actif.
 */
#define PATTERN 64
static bool shared_check(int i) {
    SharedImage *s = &shared[i];
    if (s->w < PATTERN || s->h < PATTERN) return false;
    StagingSlot pat;
    memset(&pat, 0, sizeof(pat));
    /* Tampon déclaré comme source : ensure_slot_staging ne crée que des destinations. */
    VkBufferCreateInfo bci = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,
        .size = PATTERN * PATTERN * 4,
        .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
    };
    bool ok = p_vkCreateBuffer(vk_device, &bci, NULL, &pat.buf) == VK_SUCCESS;
    if (ok) {
        VkMemoryRequirements req;
        p_vkGetBufferMemoryRequirements(vk_device, pat.buf, &req);
        VkMemoryAllocateInfo mai = {
            .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .allocationSize = req.size,
            .memoryTypeIndex = find_mem_type(req.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, 0),
        };
        ok = mai.memoryTypeIndex != UINT32_MAX && p_vkAllocateMemory(vk_device, &mai, NULL, &pat.mem) == VK_SUCCESS &&
             p_vkBindBufferMemory(vk_device, pat.buf, pat.mem, 0) == VK_SUCCESS &&
             p_vkMapMemory(vk_device, pat.mem, 0, bci.size, 0, &pat.ptr) == VK_SUCCESS;
    }
    const int32_t right = (int32_t)(s->w - PATTERN), bottom = (int32_t)(s->h - PATTERN);
    const int32_t at[5][2] = {{0, 0}, {right, 0}, {0, bottom}, {right, bottom}, {right / 2, bottom / 2}};
    if (ok) {
        uint8_t *px = pat.ptr;
        for (int y = 0; y < PATTERN; y++)
            for (int x = 0; x < PATTERN; x++, px += 4) {
                px[0] = (uint8_t)(x * 4);
                px[1] = (uint8_t)(y * 4);
                px[2] = (uint8_t)((x ^ y) * 4);
                px[3] = 255;
            }
        ok = shared_begin(s);
    }
    if (ok) {
        shared_barrier(s, true);
        VkClearColorValue grey = { .float32 = {0.5f, 0.5f, 0.5f, 1.0f} };
        VkImageSubresourceRange all = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 };
        p_vkCmdClearColorImage(s->cmd, s->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &grey, 1, &all);
        VkImageMemoryBarrier again = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = s->image,
            .subresourceRange = all,
        };
        p_vkCmdPipelineBarrier(s->cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &again);
        VkBufferImageCopy regions[5];
        for (int k = 0; k < 5; k++)
            regions[k] = (VkBufferImageCopy){
                .imageSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
                .imageOffset = { at[k][0], at[k][1], 0 },
                .imageExtent = { PATTERN, PATTERN, 1 },
            };
        p_vkCmdCopyBufferToImage(s->cmd, pat.buf, s->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 5, regions);
        shared_barrier(s, false);
        ok = p_vkEndCommandBuffer(s->cmd) == VK_SUCCESS && shared_submit(s);
        if (ok) {
            /* Sans limite : les objets ci-dessous ne peuvent pas être détruits pendant que la carte s'en sert. */
            p_vkWaitForFences(vk_device, 1, &s->fence, VK_TRUE, UINT64_MAX);
            s->pending = false;
        }
    }
    if (ok) {
        static uint8_t got[PATTERN * PATTERN * 4];
        GLuint fbo;
        glGenFramebuffers(1, &fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, direct_texture(i), 0);
        ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
        glPixelStorei(GL_PACK_ALIGNMENT, 4);
        for (int k = 0; ok && k < 5; k++) {
            glReadPixels(at[k][0], at[k][1], PATTERN, PATTERN, GL_RGBA, GL_UNSIGNED_BYTE, got);
            ok = glGetError() == GL_NO_ERROR && memcmp(got, pat.ptr, sizeof(got)) == 0;
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glDeleteFramebuffers(1, &fbo);
    }
    destroy_slot_staging(&pat);
    if (!ok) VLOGE("Affichage direct : OpenGL ne relit pas ce que Vulkan écrit, on s'en passe");
    return ok;
}

/* Contexte racine actif. */
static bool shared_create(int i, unsigned w, unsigned h) {
    SharedImage *s = &shared[i];
    AHardwareBuffer_Desc desc = {
        .width = w, .height = h, .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        .usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT,
    };
    if (AHardwareBuffer_allocate(&desc, &s->ahb) != 0) { s->ahb = NULL; return false; }

    VkAndroidHardwareBufferPropertiesANDROID props = { .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID };
    if (p_vkGetAndroidHardwareBufferPropertiesANDROID(vk_device, s->ahb, &props) != VK_SUCCESS) return false;
    VkExternalMemoryImageCreateInfo ext = {
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID,
    };
    VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = &ext,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_R8G8B8A8_UNORM,
        .extent = { w, h, 1 },
        .mipLevels = 1,
        .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
    };
    if (p_vkCreateImage(vk_device, &ici, NULL, &s->image) != VK_SUCCESS) { s->image = VK_NULL_HANDLE; return false; }
    VkImportAndroidHardwareBufferInfoANDROID import = {
        .sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID,
        .buffer = s->ahb,
    };
    VkMemoryDedicatedAllocateInfo dedicated = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,
        .pNext = &import,
        .image = s->image,
    };
    VkMemoryAllocateInfo mai = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &dedicated,
        .allocationSize = props.allocationSize,
        .memoryTypeIndex = find_mem_type(props.memoryTypeBits, 0, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT),
    };
    if (mai.memoryTypeIndex == UINT32_MAX) return false;
    if (p_vkAllocateMemory(vk_device, &mai, NULL, &s->mem) != VK_SUCCESS) { s->mem = VK_NULL_HANDLE; return false; }
    if (p_vkBindImageMemory(vk_device, s->image, s->mem, 0) != VK_SUCCESS) return false;

    const EGLint attr[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    s->egl = p_eglCreateImageKHR(direct_display(), EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID,
                                 p_eglGetNativeClientBufferANDROID(s->ahb), attr);
    if (s->egl == EGL_NO_IMAGE_KHR) return false;
    while (glGetError() != GL_NO_ERROR) {}
    GLuint tex;
    glGenTextures(1, &tex);
    direct_set_texture(i, tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    p_glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, s->egl);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    if (glGetError() != GL_NO_ERROR) return false;

    if (!s->cmd) {
        VkCommandBufferAllocateInfo cbai = {
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .commandPool = vk_cmd_pool,
            .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
            .commandBufferCount = 1,
        };
        if (p_vkAllocateCommandBuffers(vk_device, &cbai, &s->cmd) != VK_SUCCESS) { s->cmd = VK_NULL_HANDLE; return false; }
    }
    if (!s->fence) {
        VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
        if (p_vkCreateFence(vk_device, &fci, NULL, &s->fence) != VK_SUCCESS) { s->fence = VK_NULL_HANDLE; return false; }
    }
    s->w = w;
    s->h = h;
    return shared_check(i);
}

bool reboy_vk_direct_frame(unsigned width, unsigned height, bool flip_y) {
    if (!reboy_vk_direct_ready() || !vk_cur_image || !width || !height) return false;
    int i = direct_take();
    if (i < 0) return true; /* l'écran a de l'avance à rattraper : cette image est sautée */
    SharedImage *s = &shared[i];
    if (s->pending) {
        p_vkWaitForFences(vk_device, 1, &s->fence, VK_TRUE, UINT64_MAX);
        s->pending = false;
    }
    if (s->w != width || s->h != height) {
        bool ok = false;
        if (direct_root_enter()) {
            shared_free(i);
            ok = shared_create(i, width, height);
            if (!ok) shared_free(i);
            glFlush();
            direct_root_leave();
        }
        if (!ok) {
            direct_ready = false;
            direct_cancel(i);
            return false;
        }
    }
    bool ok = shared_begin(s);
    if (ok) {
        core_image_barrier(s->cmd, true);
        shared_barrier(s, true);
        const int32_t w = (int32_t)width, h = (int32_t)height;
        VkImageBlit region = {
            .srcSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
            .srcOffsets = { { 0, flip_y ? h : 0, 0 }, { w, flip_y ? 0 : h, 1 } },
            .dstSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
            .dstOffsets = { { 0, 0, 0 }, { w, h, 1 } },
        };
        p_vkCmdBlitImage(s->cmd, vk_cur_image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                         s->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region, VK_FILTER_NEAREST);
        core_image_barrier(s->cmd, false);
        shared_barrier(s, false);
        ok = p_vkEndCommandBuffer(s->cmd) == VK_SUCCESS && shared_submit(s);
    }
    if (!ok) {
        direct_ready = false;
        direct_cancel(i);
        return false;
    }
    direct_publish(i, width, height, NULL, shared_wait);
    return true;
}

/* La carte graphique est au repos. */
static void direct_vk_close(void) {
    direct_ready = false;
    if (!p_vkCreateImage) return;
    if (direct_root_enter()) {
        /* L'écran d'abord : direct_clear attend qu'il ait lâché ses images. */
        direct_clear();
        for (int i = 0; i < DIRECT_SLOTS; i++) shared_free(i);
        direct_root_leave();
    }
    for (int i = 0; i < DIRECT_SLOTS; i++)
        if (shared[i].fence) p_vkDestroyFence(vk_device, shared[i].fence, NULL);
    memset(shared, 0, sizeof(shared));
    p_vkCreateImage = NULL;
}

#endif


void reboy_vk_teardown(void) {
    if (vk_device) {
        pthread_mutex_lock(&vk_queue_mutex);
        if (p_vkDeviceWaitIdle) p_vkDeviceWaitIdle(vk_device);
        pthread_mutex_unlock(&vk_queue_mutex);
        direct_vk_close();
        for (int i = 0; i < READ_SLOTS; i++) {
            destroy_slot_staging(&vk_slots[i]);
            if (vk_slots[i].fence && p_vkDestroyFence) p_vkDestroyFence(vk_device, vk_slots[i].fence, NULL);
        }
        if (vk_cmd_pool && p_vkDestroyCommandPool) p_vkDestroyCommandPool(vk_device, vk_cmd_pool, NULL);
        if (vk_neg && vk_neg->destroy_device) vk_neg->destroy_device();
        if (p_vkDestroyDevice) p_vkDestroyDevice(vk_device, NULL);
    }
    if (vk_instance && p_vkDestroyInstance) p_vkDestroyInstance(vk_instance, NULL);
    memset(vk_slots, 0, sizeof(vk_slots));
    memset(vk_unread, 0, sizeof(vk_unread));
    vk_queued = false;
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
