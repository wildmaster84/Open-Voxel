package net.openvoxel.engine.gfx;

import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkExtent3D;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageFormatProperties;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkImageSubresourceLayers;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkLayerProperties;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkOffset2D;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkViewport;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.EXTDebugUtils.*;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import net.openvoxel.engine.world.block.Block;

/**
 * Vulkan implementation of {@link Gfx}. Honors the createProgram contract:
 * the same GLSL 330 sources are compiled to SPIR-V via shaderc
 * (VulkanShaders), loose uniforms become one std140 UBO with dynamic
 * offsets, and pipelines are cached per (program, vertex layout, state).
 *
 * GL parity tricks (both reproduce GL's exact NDC→window mapping, so
 * shaders and matrices are untouched):
 *  - viewport height is negative (Vulkan 1.1 / VK_KHR_maintenance1),
 *    flipping Vulkan's top-down NDC y to GL's bottom-up; front face is
 *    therefore CCW (matching the existing world winding).
 *  - VulkanShaders appends gl_Position.z = (z+w)*0.5 after every
 *    gl_Position assignment, remapping GL's [-w,w] clip z to
 *    Vulkan's [0,w]; including the z=w far-plane overlay trick.
 *
 * Frames: FRAMES in flight (see the constant below), each with its own
 * command buffer, fence, semaphores, UBO slice cursor and mesh/UBO
 * storage. Resources deleted mid-frame are destroyed FRAMES frames
 * later, after that slot's fence.
 */
public final class VulkanGfx implements Gfx {
    private static final int FRAMES = 2;
    private static final int INITIAL_SLICES = 256;
    private static final int UBO_PER_POOL = 1024;
    private static final int SAMP_PER_POOL = 2048;
    private static final int VK_API_VERSION_1_1 = (1 << 22) | (1 << 12);

    // ---- probe result (created before the GLFW window) ----
    static final class Probe {
        final VkInstance instance;
        Probe(VkInstance instance) { this.instance = instance; }
    }

    /** Instance + a graphics-capable device must exist before the window
     *  is created without a GL context. Returns null → OpenGL fallback. */
    static Probe probe() {
        try {
            // LWJGL's thread-local MemoryStack defaults to 64 KB, which a
            // driver-derived array can exceed (see hasDeviceExtension: 250
            // extensions is already 65000 bytes). Raise the ceiling before any
            // Vulkan struct is pushed. This is belt-and-braces - the arrays
            // that scale with driver data are allocated on the heap - but it
            // keeps headroom for the ones that scale with our own counts.
            // Must run before the stack is first used on this thread.
            org.lwjgl.system.Configuration.STACK_SIZE.set(256);
            // LWJGL's VK class self-initializes on class load (static block
            // calls create() unless VULKAN_EXPLICIT_INIT is set), so an
            // unconditional create() here throws "already been created".
            try {
                org.lwjgl.vulkan.VK.create(); // explicit-init mode only
            } catch (IllegalStateException ignored) {
            }
            if (!GLFWVulkan.glfwVulkanSupported()) {
                System.out.println("[gfx][vulkan] glfwVulkanSupported() = false");
                return null;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer required = GLFWVulkan.glfwGetRequiredInstanceExtensions();
                if (required == null) return null;
                boolean wantValidation = System.getenv("OPENVOXEL_VK_VALIDATION") != null; // TEMP debug
                PointerBuffer exts = MemoryUtil.memAllocPointer(required.remaining() + 1);
                exts.put(required);
                if (wantValidation) exts.put(stack.UTF8(org.lwjgl.vulkan.EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME));
                exts.flip();
                PointerBuffer layers = null;
                if (wantValidation) {
                    IntBuffer pCount = stack.mallocInt(1);
                    vkEnumerateInstanceLayerProperties(pCount, null);
                    if (pCount.get(0) > 0) {
                        VkLayerProperties.Buffer props = VkLayerProperties.malloc(pCount.get(0), stack);
                        vkEnumerateInstanceLayerProperties(pCount, props);
                        for (int i = 0; i < props.capacity(); i++) {
                            if ("VK_LAYER_KHRONOS_validation".equals(props.get(i).layerNameString())) {
                                layers = MemoryUtil.memAllocPointer(1)
                                        .put(stack.UTF8("VK_LAYER_KHRONOS_validation")).flip();
                                break;
                            }
                        }
                    }
                }
                VkApplicationInfo app = VkApplicationInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                        .pApplicationName(stack.UTF8("Open-Voxel"))
                        .apiVersion(VK_API_VERSION_1_0);
                VkInstanceCreateInfo ci = VkInstanceCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                        .pApplicationInfo(app)
                        .ppEnabledExtensionNames(exts)
                        .ppEnabledLayerNames(layers);
                PointerBuffer pInst = stack.mallocPointer(1);
                if (vkCreateInstance(ci, null, pInst) != VK_SUCCESS) {
                    System.out.println("[gfx][vulkan] vkCreateInstance failed");
                    return null;
                }
                VkInstance instance = new VkInstance(pInst.get(0), ci);
                IntBuffer pCount = stack.mallocInt(1);
                vkEnumeratePhysicalDevices(instance, pCount, null);
                if (pCount.get(0) == 0) {
                    vkDestroyInstance(instance, null);
                    System.out.println("[gfx][vulkan] no physical devices");
                    return null;
                }
                if (wantValidation) { // TEMP debug: capture validation messages
                    VkDebugUtilsMessengerCreateInfoEXT dci = VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT)
                            .messageSeverity(VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT
                                    | VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT)
                            .messageType(VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT
                                    | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT
                                    | VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT)
                            .pfnUserCallback((severity, type, pData, user) -> {
                                System.out.println("[vkval] " + VkDebugUtilsMessengerCallbackDataEXT.create(pData).pMessageString());
                                return VK_FALSE;
                            });
                    LongBuffer pMsg = stack.mallocLong(1);
                    if (vkCreateDebugUtilsMessengerEXT(instance, dci, null, pMsg) == VK_SUCCESS) {
                        debugMessenger = pMsg.get(0);
                        System.out.println("[gfx][vulkan] validation messenger active");
                    } else {
                        System.out.println("[gfx][vulkan] validation messenger FAILED to create");
                    }
                }
                return new Probe(instance);
            }
        } catch (Throwable t) {
            System.out.println("[gfx][vulkan] probe failed: " + t);
            return null;
        }
    }

    // ---- core objects ----
    private final long window;
    private VkInstance instance;
    private long surface;
    private static long debugMessenger; // TEMP debug
    private VkPhysicalDevice pdevice;
    private VkDevice device;
    private VkQueue queue;
    private int queueFamily;
    private long commandPool;
    private final VkCommandBuffer[] cmds = new VkCommandBuffer[FRAMES];
    private final long[] fences = new long[FRAMES];
    private final long[] imageAvailable = new long[FRAMES];
    /** One per SWAPCHAIN IMAGE, not per frame slot. Present's use of this
     *  semaphore is not tracked by any fence, so reusing a frame-slot
     *  semaphore while a present is still pending is a spec violation
     *  (VUID-vkQueueSubmit-pSignalSemaphores-00067) and makes the driver
     *  serialize. Indexed by the acquired image index: an image cannot be
     *  re-acquired until its previous present finished, so by the time we
     *  signal this semaphore again the earlier present is guaranteed done. */
    private long[] renderFinished;
    private int frameSlot = 0;
    private int minUboAlign = 256;
    private String deviceName = "?";
    private int apiVersion;

    // ---- swapchain ----
    private long swapchain;
    private long[] swapImages;
    private long[] swapViews;
    private long[] framebuffers;
    private int imageIndex;
    private int swapW, swapH;
    // One attachment pair per in-flight frame; never share writable depth/MSAA across slots.
    private final long[] depthImages = new long[FRAMES], depthMemories = new long[FRAMES], depthViews = new long[FRAMES];
    private final long[] msaaImages = new long[FRAMES], msaaMemories = new long[FRAMES], msaaViews = new long[FRAMES];
    private int samples = VK_SAMPLE_COUNT_1_BIT;
    private int shadowFormat;
    private boolean shadowLinear;
    private long shadowPass, shadowSampler;
    private ShadowTarget shadowTarget, shadowFallback;
    private final Set<ShadowTarget> retiredShadowTargets = new HashSet<>();
    private boolean shadowActive, mainStarted;
    private boolean savedBlend, savedDepthTest, savedDepthWrite, savedLequal, savedCull, savedPoly;
    private float savedPolyUnits;
    private int depthFormat;
    private int colorFormat = VK_FORMAT_B8G8R8A8_UNORM;
    private boolean swapchainDirty = false;
    private int presentMode = KHRSurface.VK_PRESENT_MODE_FIFO_KHR;

    // ---- render passes ----
    private long passFull;   // color CLEAR + depth CLEAR (normal frame start)
    private long passResume; // preserves both attachments across a shadow refresh

    // ---- descriptors ----
    private long uboLayout, samplerLayout;
    private long samplerNearest, samplerLinear, samplerBlocks;
    private float blockAnisotropy = 1f, blockMipBias;
    private final List<DescPool> descPools = new ArrayList<>();

    private static final class DescPool {
        final long handle;
        int uboUsed, sampUsed;
        DescPool(long handle) { this.handle = handle; }
    }

    // ---- frame state ----
    private boolean frameActive = false, passActive = false;
    private float clearR, clearG, clearB, clearA;
    private final int[] viewport = new int[4];
    private final int[] scissor = new int[4];
    private boolean scissorEnabled = false;
    // Per-slot vertex arena for dynamic meshes (see uploadMeshData).
    private final long[] arenaBuf = new long[FRAMES];
    private final long[] arenaMem = new long[FRAMES];
    private final ByteBuffer[] arenaMap = new ByteBuffer[FRAMES];
    private final long[] arenaSize = new long[FRAMES];
    private final long[] arenaCursor = new long[FRAMES];
    // Batched static-mesh upload staging. The old path did a full GPU
    // round-trip setup PER UPLOAD (staging alloc + fence create + one-off
    // command buffer + vkQueueSubmit) - 5-15 chunk batches per chunk meant
    // thousands of submits at join, ~0.5-1ms each, which starved the mesh
    // drain (slow join, ghost-block lag on edits). Now all of a frame's
    // static uploads share ONE staging buffer + ONE submit + ONE fence,
    // flushed lazily before the first draw that could read them.
    private final long[] upStageBuf = new long[FRAMES];
    private final long[] upStageMem = new long[FRAMES];
    private final ByteBuffer[] upStageMap = new ByteBuffer[FRAMES];
    private final long[] upStageSize = new long[FRAMES];
    private final long[] upStageCursor = new long[FRAMES];
    private final long[] flushFence = new long[FRAMES];
    private final VkCommandBuffer[] flushCmd = new VkCommandBuffer[FRAMES];
    /** True while this slot's flush submit is still in flight. flushUploads
     *  may run more than once per frame (lazily at the first draw, again if
     *  the staging buffer grows mid-drain, and as the endFrame safety net),
     *  and resetting flushCmd/flushFence while the previous flush is still
     *  pending is illegal (VUID-vkResetCommandBuffer-commandBuffer-00046 /
     *  VUID-vkResetFences-pFences-01123). Waiting the fence first makes the
     *  reuse safe; beginFrame's flush-fence wait clears it too. */
    private final boolean[] flushArmed = new boolean[FRAMES];
    /** Pending copy ops for the current frame: dst buffer, staging src
     *  offset, byte size. Grown geometrically; render thread only. */
    private long[] opDst = new long[64];
    private long[] opSrc = new long[64];
    private long[] opSize = new long[64];
    private int opCount = 0;
    /** Recycled static-mesh device buffers, keyed by pow2 capacity bucket.
     *  Every remesh frees same-sized buffers a frame later; reusing them
     *  skips vkAllocateMemory/vkFreeMemory (~0.5-2ms EACH on Intel), which
     *  was the dominant per-batch cost after submit batching. Entry:
     *  {buffer, memory, capacity}. Vertex and index caches are separate. */
    private final java.util.Map<Integer, ArrayDeque<long[]>> vertBufCache = new java.util.HashMap<>();
    private final java.util.Map<Integer, ArrayDeque<long[]>> idxBufCache = new java.util.HashMap<>();
    private static final int BUF_CACHE_PER_BUCKET = 16;

    /** Capacity normalized to a pow2 bucket so reuse always finds its bucket. */
    private static long normBufCap(long need) {
        long c = 4096;
        while (c < need) c <<= 1;
        return c;
    }

    /** Pops a cached (buffer, memory, capacity) of the right bucket, or
     *  allocates a fresh one. Index buffers use the index cache. */
    private long[] acquireStaticBuffer(long need, boolean index) {
        long cap = normBufCap(need);
        int bucket = Long.numberOfTrailingZeros(cap);
        java.util.Map<Integer, ArrayDeque<long[]>> cache = index ? idxBufCache : vertBufCache;
        ArrayDeque<long[]> q = cache.get(bucket);
        if (q != null) {
            long[] got = q.poll();
            if (got != null) return got;
        }
        long[] mem = new long[1];
        long buf = createBuffer(cap,
                (index ? VK_BUFFER_USAGE_INDEX_BUFFER_BIT : VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)
                        | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, mem, null, null);
        return new long[]{buf, mem[0], cap};
    }

    /** Returns a buffer to its cache; destroys when the bucket is full. */
    private void releaseStaticBuffer(long buf, long mem, long cap, boolean index) {
        if (buf == 0) return;
        int bucket = Long.numberOfTrailingZeros(cap);
        java.util.Map<Integer, ArrayDeque<long[]>> cache = index ? idxBufCache : vertBufCache;
        ArrayDeque<long[]> q = cache.computeIfAbsent(bucket, k -> new ArrayDeque<>());
        if (q.size() < BUF_CACHE_PER_BUCKET) {
            q.add(new long[]{buf, mem, cap});
        } else {
            vkDestroyBuffer(device, buf, null);
            vkFreeMemory(device, mem, null);
        }
    }
    private boolean blendOn, depthTestOn, depthWriteOn = true, lequal, cullOn, polyOn;
    private float polyUnits;
    private VkProgram currentProgram;
    private final long[] boundTexture = new long[4];
    /** Scratch key for pipeline cache lookups (render thread only); keys
     *  stored in the pipelines map are separate, never-mutated instances. */
    private final PipeKey scratchKey = new PipeKey(new int[0],
            false, false, false, false, false, false, false, 0f);

    // ---- resources ----
    private final Map<Long, VkTexture> textures = new HashMap<>();
    private long texCounter = 1;
    private VkTexture whiteTexture;
    private final List<VkProgram> programs = new ArrayList<>();
    private final Set<VkMesh> liveMeshes = new HashSet<>();
    private final Set<VkMesh> pendingCopies = new HashSet<>();
    @SuppressWarnings("unchecked")
    private final ArrayDeque<Runnable>[] deleteQueues = new ArrayDeque[FRAMES];

    // ---- reusable command-recording buffers (single render thread) ----
    private final LongBuffer pSet1 = MemoryUtil.memAllocLong(1);
    private final LongBuffer pSet2 = MemoryUtil.memAllocLong(1);
    private final IntBuffer pOff1 = MemoryUtil.memAllocInt(1);
    private final LongBuffer pVb1 = MemoryUtil.memAllocLong(1);
    private final LongBuffer pVbOff1 = MemoryUtil.memAllocLong(1);
    private final LongBuffer pFence1 = MemoryUtil.memAllocLong(1);
    private final IntBuffer pImageIdx1 = MemoryUtil.memAllocInt(1);

    private boolean disposed = false;

    VulkanGfx(Probe probe, long window) {
        this.window = window;
        this.instance = probe.instance;
        for (int i = 0; i < FRAMES; i++) deleteQueues[i] = new ArrayDeque<>();
        createSurface();
        pickPhysicalDevice();
        createLogicalDevice();
        initCommandAndSync();
        depthFormat = chooseDepthFormat();
        colorFormat = chooseSurfaceFormat();
        samples = chooseSamples(net.openvoxel.engine.Settings.get().antiAliasingSamples);
        shadowFormat = chooseShadowFormat();
        initRenderPasses();
        System.out.println("[gfx][vulkan] MSAA: " + samples + "x; sun shadows: " + (shadowFormat != 0));
        initDescriptorLayouts();
        newDescriptorPool();
        samplerNearest = createSampler(true);
        samplerLinear = createSampler(false);
        samplerBlocks = createBlockSampler();
        whiteTexture = createWhiteTexture();
        if (shadowFormat != 0) {
            shadowSampler = createShadowSampler();
            shadowFallback = createShadowTarget(1);
            VkCommandBuffer init = beginOneOff();
            recordShadowBegin(init, shadowFallback);
            vkCmdEndRenderPass(init);
            endOneOff(init);
        }
        presentMode = choosePresentMode(net.openvoxel.engine.Settings.get().vsync);
        if (!recreateSwapchain()) {
            throw new RuntimeException("[vulkan] initial swapchain creation failed (minimized?)");
        }
        System.out.println("[gfx][vulkan] ready: " + swapW + "x" + swapH);
    }

    private static void check(int err, String what) {
        if (err != VK_SUCCESS) {
            throw new RuntimeException("[vulkan] " + what + " failed: " + err);
        }
    }

    private static int alignUp(int v, int a) {
        if (a <= 1) return v;
        return (v + a - 1) & ~(a - 1);
    }

    private void createSurface() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pSurface = stack.mallocLong(1);
            check(GLFWVulkan.glfwCreateWindowSurface(instance, window, null, pSurface), "glfwCreateWindowSurface");
            surface = pSurface.get(0);
        }
    }

    private void pickPhysicalDevice() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.mallocInt(1);
            check(vkEnumeratePhysicalDevices(instance, pCount, null), "enumerate physical devices");
            int n = pCount.get(0);
            PointerBuffer handles = stack.mallocPointer(n);
            check(vkEnumeratePhysicalDevices(instance, pCount, handles), "enumerate physical devices");
            IntBuffer pSupported = stack.mallocInt(1);
            int bestScore = -1;
            for (int i = 0; i < n; i++) {
                long h = handles.get(i);
                VkPhysicalDevice pd = new VkPhysicalDevice(h, instance);
                vkGetPhysicalDeviceQueueFamilyProperties(pd, pCount, null);
                int fams = pCount.get(0);
                VkQueueFamilyProperties.Buffer props = VkQueueFamilyProperties.malloc(fams, stack);
                vkGetPhysicalDeviceQueueFamilyProperties(pd, pCount, props);
                int family = -1;
                for (int f = 0; f < fams; f++) {
                    if ((props.get(f).queueFlags() & VK_QUEUE_GRAPHICS_BIT) == 0) continue;
                    KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(pd, f, surface, pSupported);
                    if (pSupported.get(0) == VK_TRUE) { family = f; break; }
                }
                if (family < 0) continue;
                VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.malloc(stack);
                vkGetPhysicalDeviceProperties(pd, p);
                int score = 1;
                if (p.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) score = 3;
                else if (p.deviceType() == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) score = 2;
                if (score > bestScore) {
                    bestScore = score;
                    pdevice = pd;
                    queueFamily = family;
                    deviceName = p.deviceNameString();
                    apiVersion = p.apiVersion();
                    long align = p.limits().minUniformBufferOffsetAlignment();
                    minUboAlign = align < 1 ? 16 : (int) align;
                }
            }
            if (pdevice == null) {
                throw new RuntimeException("[vulkan] no device with a graphics+present queue");
            }
        }
    }

    private boolean hasDeviceExtension(String name) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.mallocInt(1);
            vkEnumerateDeviceExtensionProperties(pdevice, (ByteBuffer) null, pCount, null);
            VkExtensionProperties.Buffer props = VkExtensionProperties.malloc(pCount.get(0), stack);
            vkEnumerateDeviceExtensionProperties(pdevice, (ByteBuffer) null, pCount, props);
            for (int i = 0; i < props.capacity(); i++) {
                if (name.equals(props.get(i).extensionNameString())) return true;
            }
        }
        return false;
    }

    private void createLogicalDevice() {
        // Negative viewport height (GL y-flip) needs Vulkan 1.1 or the
        // maintenance1 extension.
        boolean m1 = apiVersion >= VK_API_VERSION_1_1;
        List<String> exts = new ArrayList<>();
        exts.add("VK_KHR_swapchain");
        if (!m1 && hasDeviceExtension("VK_KHR_maintenance1")) {
            exts.add("VK_KHR_maintenance1");
            m1 = true;
        }
        if (!m1) {
            throw new RuntimeException("[vulkan] device lacks Vulkan 1.1 / VK_KHR_maintenance1 (required for GL-style y flip)");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pExts = stack.mallocPointer(exts.size());
            for (String e : exts) pExts.put(stack.UTF8(e));
            pExts.flip();
            VkDeviceQueueCreateInfo.Buffer qcis = VkDeviceQueueCreateInfo.calloc(1, stack);
            qcis.get(0).sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                    .queueFamilyIndex(queueFamily)
                    .pQueuePriorities(stack.floats(1f));
            VkDeviceCreateInfo ci = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                    .pQueueCreateInfos(qcis)
                    .ppEnabledExtensionNames(pExts);
            org.lwjgl.vulkan.VkPhysicalDeviceFeatures supported = org.lwjgl.vulkan.VkPhysicalDeviceFeatures.calloc(stack);
            vkGetPhysicalDeviceFeatures(pdevice, supported);
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(pdevice, props);
            if (BlockMipmaps.ENABLED) {
                float maxBias = props.limits().maxSamplerLodBias();
                blockMipBias = Math.max(-maxBias, Math.min(maxBias, BlockMipmaps.BIAS));
                if (supported.samplerAnisotropy() && BlockMipmaps.ANISOTROPY > 1) {
                    blockAnisotropy = Math.min(props.limits().maxSamplerAnisotropy(), BlockMipmaps.ANISOTROPY);
                    ci.pEnabledFeatures(org.lwjgl.vulkan.VkPhysicalDeviceFeatures.calloc(stack).samplerAnisotropy(true));
                }
            }
            PointerBuffer pDev = stack.mallocPointer(1);
            check(vkCreateDevice(pdevice, ci, null, pDev), "vkCreateDevice");
            device = new VkDevice(pDev.get(0), pdevice, ci);
            PointerBuffer pQueue = stack.mallocPointer(1);
            vkGetDeviceQueue(device, queueFamily, 0, pQueue);
            queue = new VkQueue(pQueue.get(0), device);
            System.out.println("[gfx][vulkan] device: " + deviceName);
        }
    }

    private void initCommandAndSync() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo cpi = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .queueFamilyIndex(queueFamily)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateCommandPool(device, cpi, null, ph), "vkCreateCommandPool");
            commandPool = ph.get(0);
            VkCommandBufferAllocateInfo cai = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(FRAMES);
            PointerBuffer pCmds = stack.mallocPointer(FRAMES);
            check(vkAllocateCommandBuffers(device, cai, pCmds), "vkAllocateCommandBuffers");
            for (int i = 0; i < FRAMES; i++) cmds[i] = new VkCommandBuffer(pCmds.get(i), device);
            VkSemaphoreCreateInfo sci = VkSemaphoreCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            VkFenceCreateInfo fci = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO)
                    .flags(VK_FENCE_CREATE_SIGNALED_BIT);
            for (int i = 0; i < FRAMES; i++) {
                check(vkCreateSemaphore(device, sci, null, ph), "vkCreateSemaphore");
                imageAvailable[i] = ph.get(0);
                check(vkCreateFence(device, fci, null, ph), "vkCreateFence");
                fences[i] = ph.get(0);
            }
        }
    }

    private int chooseDepthFormat() {
        int[] candidates = {VK_FORMAT_D32_SFLOAT, VK_FORMAT_D24_UNORM_S8_UINT, VK_FORMAT_D16_UNORM};
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageFormatProperties props = VkImageFormatProperties.malloc(stack);
            for (int f : candidates) {
                int err = vkGetPhysicalDeviceImageFormatProperties(pdevice, f, VK_IMAGE_TYPE_2D,
                        VK_IMAGE_TILING_OPTIMAL, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, 0, props);
                if (err == VK_SUCCESS) return f;
            }
        }
        return VK_FORMAT_D16_UNORM;
    }

    /** Preferred surface format, queried before the render passes are
     *  created (they must match the swapchain format). */
    private int chooseSurfaceFormat() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.mallocInt(1);
            check(KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(pdevice, surface, pCount, null), "surface formats");
            VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.malloc(pCount.get(0), stack);
            check(KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(pdevice, surface, pCount, formats), "surface formats");
            for (int i = 0; i < formats.capacity(); i++) {
                if (formats.get(i).format() == VK_FORMAT_B8G8R8A8_UNORM) return VK_FORMAT_B8G8R8A8_UNORM;
            }
            return formats.get(0).format();
        }
    }

    private int imageSampleCounts(int format, int usage) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageFormatProperties props = VkImageFormatProperties.malloc(stack);
            return vkGetPhysicalDeviceImageFormatProperties(pdevice, format, VK_IMAGE_TYPE_2D,
                    VK_IMAGE_TILING_OPTIMAL, usage, 0, props) == VK_SUCCESS ? props.sampleCounts() : 0;
        }
    }

    static int selectSamples(int requested, int supported) {
        for (int n : new int[]{8, 4, 2}) if (n <= requested && (supported & n) != 0) return n;
        return VK_SAMPLE_COUNT_1_BIT;
    }

    private int chooseSamples(int requested) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(pdevice, props);
            int mask = props.limits().framebufferColorSampleCounts() & props.limits().framebufferDepthSampleCounts();
            mask &= imageSampleCounts(colorFormat, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
            mask &= imageSampleCounts(depthFormat, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT);
            return selectSamples(requested, mask);
        }
    }

    private int chooseShadowFormat() {
        // Depth-only formats avoid stencil-layout complications for sampled images.
        for (int f : new int[]{VK_FORMAT_D32_SFLOAT, VK_FORMAT_D16_UNORM})
            if ((imageSampleCounts(f, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    & VK_SAMPLE_COUNT_1_BIT) != 0) return f;
        return 0;
    }

    public boolean supportsSunShadows() { return shadowFormat != 0; }
    public int activeMsaaSamples() { return samples; }
    public boolean sunShadowLinearFiltering() { return shadowLinear; }

    private void initRenderPasses() {
        boolean msaa = samples != VK_SAMPLE_COUNT_1_BIT;
        int present = KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        int depthStages = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        int mainStages = depthStages | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        int mainWrites = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer atts = VkAttachmentDescription.calloc(msaa ? 3 : 2, stack);
            atts.get(0).format(colorFormat).samples(samples)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(msaa ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : present);
            atts.get(1).format(depthFormat).samples(samples)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            VkAttachmentReference.Buffer colorRef = VkAttachmentReference.calloc(1, stack);
            colorRef.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkAttachmentReference depthRef = VkAttachmentReference.calloc(stack);
            depthRef.attachment(1).layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
            subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(colorRef).pDepthStencilAttachment(depthRef);
            if (msaa) {
                atts.get(2).format(colorFormat).samples(VK_SAMPLE_COUNT_1_BIT)
                        .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                        .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(present);
                VkAttachmentReference.Buffer resolve = VkAttachmentReference.calloc(1, stack);
                resolve.get(0).attachment(2).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                subpass.get(0).pResolveAttachments(resolve);
            }
            VkSubpassDependency.Buffer dep = VkSubpassDependency.calloc(2, stack);
            dep.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(mainStages).dstStageMask(mainStages).srcAccessMask(mainWrites)
                    .dstAccessMask(mainWrites | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
            dep.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(mainStages).dstStageMask(mainStages).srcAccessMask(mainWrites)
                    .dstAccessMask(mainWrites | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
            VkRenderPassCreateInfo rpci = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(atts).pSubpasses(subpass).pDependencies(dep);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateRenderPass(device, rpci, null, ph), "main render pass");
            passFull = ph.get(0);
            atts.get(0).loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                    .initialLayout(msaa ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : present);
            atts.get(1).loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).initialLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            check(vkCreateRenderPass(device, rpci, null, ph), "resume render pass");
            passResume = ph.get(0);
        }
        if (shadowFormat == 0 || shadowPass != 0) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer atts = VkAttachmentDescription.calloc(1, stack);
            atts.get(0).format(shadowFormat).samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
            VkAttachmentReference ref = VkAttachmentReference.calloc(stack)
                    .attachment(0).layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            VkSubpassDescription.Buffer sub = VkSubpassDescription.calloc(1, stack);
            sub.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS).pDepthStencilAttachment(ref);
            VkSubpassDependency.Buffer dep = VkSubpassDependency.calloc(2, stack);
            // Previous frames may still sample the cached map. Synchronize those reads
            // with the next write, then make the new depth values visible to terrain.
            dep.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | depthStages).dstStageMask(depthStages)
                    .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            dep.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(depthStages).dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .srcAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            VkRenderPassCreateInfo ci = VkRenderPassCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(atts).pSubpasses(sub).pDependencies(dep);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateRenderPass(device, ci, null, ph), "sun shadow render pass");
            shadowPass = ph.get(0);
        }
    }

    private void initDescriptorLayouts() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer ph = stack.mallocLong(1);
            VkDescriptorSetLayoutBinding.Buffer uboB = VkDescriptorSetLayoutBinding.calloc(1, stack);
            uboB.get(0).binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo lci = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(uboB);
            check(vkCreateDescriptorSetLayout(device, lci, null, ph), "ubo set layout");
            uboLayout = ph.get(0);
            VkDescriptorSetLayoutBinding.Buffer sampB = VkDescriptorSetLayoutBinding.calloc(1, stack);
            sampB.get(0).binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            lci.pBindings(sampB);
            check(vkCreateDescriptorSetLayout(device, lci, null, ph), "sampler set layout");
            samplerLayout = ph.get(0);
        }
    }

    private DescPool newDescriptorPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).descriptorCount(UBO_PER_POOL);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(SAMP_PER_POOL);
            VkDescriptorPoolCreateInfo ci = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .flags(VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                    .maxSets(UBO_PER_POOL + SAMP_PER_POOL)
                    .pPoolSizes(sizes);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device, ci, null, ph), "vkCreateDescriptorPool");
            DescPool p = new DescPool(ph.get(0));
            descPools.add(p);
            return p;
        }
    }

    /** Allocates one descriptor set from the given layout; grows pools on
     *  demand. samplerType picks which pool counter to spend. */
    private long allocDescriptorSet(long layout, boolean samplerType, DescPool[] poolOut) {
        for (DescPool p : descPools) {
            if (samplerType ? p.sampUsed < SAMP_PER_POOL : p.uboUsed < UBO_PER_POOL) {
                long set = tryAllocDescriptorSet(p, layout);
                if (set != 0) {
                    if (samplerType) p.sampUsed++; else p.uboUsed++;
                    poolOut[0] = p;
                    return set;
                }
            }
        }
        DescPool p = newDescriptorPool();
        long set = tryAllocDescriptorSet(p, layout);
        if (set == 0) throw new RuntimeException("[vulkan] descriptor set allocation failed");
        if (samplerType) p.sampUsed++; else p.uboUsed++;
        poolOut[0] = p;
        return set;
    }

    private long tryAllocDescriptorSet(DescPool pool, long layout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetAllocateInfo ai = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(pool.handle)
                    .pSetLayouts(stack.longs(layout));
            LongBuffer ps = stack.mallocLong(1);
            if (vkAllocateDescriptorSets(device, ai, ps) != VK_SUCCESS) return 0;
            return ps.get(0);
        }
    }

    private long createSampler(boolean nearest) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int filter = nearest ? VK_FILTER_NEAREST : VK_FILTER_LINEAR;
            VkSamplerCreateInfo sci = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(filter).minFilter(filter)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .mipLodBias(0f).anisotropyEnable(false)
                    .compareEnable(false).minLod(0f).maxLod(0f);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateSampler(device, sci, null, ph), "vkCreateSampler");
            return ph.get(0);
        }
    }

    private long createBlockSampler() {
        if (!BlockMipmaps.ENABLED) return createSampler(true);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo sci = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .mipLodBias(blockMipBias).anisotropyEnable(blockAnisotropy > 1f)
                    .maxAnisotropy(blockAnisotropy).compareEnable(false)
                    .minLod(0f).maxLod(VK_LOD_CLAMP_NONE);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateSampler(device, sci, null, ph), "vkCreateSampler (blocks)");
            return ph.get(0);
        }
    }

    private VkTexture createWhiteTexture() {
        ByteBuffer px = ByteBuffer.allocate(4);
        px.put((byte) -1).put((byte) -1).put((byte) -1).put((byte) -1).flip();
        long handle = createTextureRGBA(1, 1, px, true);
        return textures.get(handle);
    }

    // ---- memory / buffer / image helpers ----

    private int findMemoryType(int typeBits, int props) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties mp = VkPhysicalDeviceMemoryProperties.malloc(stack);
            vkGetPhysicalDeviceMemoryProperties(pdevice, mp);
            for (int i = 0; i < mp.memoryTypeCount(); i++) {
                if ((typeBits & (1 << i)) != 0 && (mp.memoryTypes(i).propertyFlags() & props) == props) return i;
            }
        }
        throw new RuntimeException("[vulkan] no memory type with properties " + props);
    }

    /** Creates a buffer; optionally maps it. Returns the VkBuffer handle. */
    private long createBuffer(long size, int usage, int memProps,
                              long[] memOut, ByteBuffer[] mapOut, long[] addrOut) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo ci = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateBuffer(device, ci, null, ph), "vkCreateBuffer");
            long buf = ph.get(0);
            VkMemoryRequirements mr = VkMemoryRequirements.malloc(stack);
            vkGetBufferMemoryRequirements(device, buf, mr);
            int type = findMemoryType(mr.memoryTypeBits(), memProps);
            VkMemoryAllocateInfo mai = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(mr.size()).memoryTypeIndex(type);
            check(vkAllocateMemory(device, mai, null, ph), "vkAllocateMemory");
            memOut[0] = ph.get(0);
            check(vkBindBufferMemory(device, buf, memOut[0], 0), "vkBindBufferMemory");
            if (mapOut != null) {
                PointerBuffer pp = stack.mallocPointer(1);
                check(vkMapMemory(device, memOut[0], 0, size, 0, pp), "vkMapMemory");
                addrOut[0] = pp.get(0);
                mapOut[0] = MemoryUtil.memByteBuffer(addrOut[0], (int) size).order(ByteOrder.nativeOrder());
            }
            return buf;
        }
    }

    private long createImageView(long image, int format, int aspect) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo ci = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D).format(format)
                    .subresourceRange(VkImageSubresourceRange.calloc(stack)
                            .aspectMask(aspect).baseMipLevel(0).levelCount(1)
                            .baseArrayLayer(0).layerCount(1));
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateImageView(device, ci, null, ph), "vkCreateImageView");
            return ph.get(0);
        }
    }

    /** Creates an OPTIMAL-tiling 2D image in device-local memory. */
    private long createImage2D(int w, int h, int format, int usage, int aspect,
                               long[] memOut, long[] viewOut) {
        return createImage2D(w, h, format, usage, aspect, memOut, viewOut, VK_SAMPLE_COUNT_1_BIT);
    }

    private long createImage2D(int w, int h, int format, int usage, int aspect,
                               long[] memOut, long[] viewOut, int sampleCount) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo ci = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D).format(format)
                    .extent(VkExtent3D.calloc(stack).set(w, h, 1))
                    .mipLevels(1).arrayLayers(1).samples(sampleCount)
                    .tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateImage(device, ci, null, ph), "vkCreateImage");
            long image = ph.get(0);
            memOut[0] = 0;
            if (viewOut != null) viewOut[0] = 0;
            try {
                VkMemoryRequirements mr = VkMemoryRequirements.malloc(stack);
                vkGetImageMemoryRequirements(device, image, mr);
                int type = findMemoryType(mr.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                VkMemoryAllocateInfo mai = VkMemoryAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO).allocationSize(mr.size()).memoryTypeIndex(type);
                check(vkAllocateMemory(device, mai, null, ph), "vkAllocateMemory");
                memOut[0] = ph.get(0);
                check(vkBindImageMemory(device, image, memOut[0], 0), "vkBindImageMemory");
                if (viewOut != null) viewOut[0] = createImageView(image, format, aspect);
                return image;
            } catch (RuntimeException e) {
                vkDestroyImage(device, image, null);
                if (memOut[0] != 0) vkFreeMemory(device, memOut[0], null);
                memOut[0] = 0;
                throw e;
            }
        }
    }

    private VkCommandBuffer beginOneOff() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo ai = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            PointerBuffer pc = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device, ai, pc), "alloc one-off cmd");
            VkCommandBuffer cmd = new VkCommandBuffer(pc.get(0), device);
            VkCommandBufferBeginInfo bi = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
            check(vkBeginCommandBuffer(cmd, bi), "begin one-off cmd");
            return cmd;
        }
    }

    private void endOneOff(VkCommandBuffer cmd) {
        check(vkEndCommandBuffer(cmd), "end one-off cmd");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSubmitInfo si = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(cmd));
            LongBuffer pf = stack.mallocLong(1);
            VkFenceCreateInfo fci = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            check(vkCreateFence(device, fci, null, pf), "one-off fence");
            long fence = pf.get(0);
            check(vkQueueSubmit(queue, si, fence), "one-off submit");
            LongBuffer pfw = stack.longs(fence);
            check(vkWaitForFences(device, pfw, true, -1L), "one-off wait");
            vkDestroyFence(device, fence, null);
            vkFreeCommandBuffers(device, commandPool, stack.pointers(cmd));
        }
    }

    // ---- swapchain ----

    private void destroyAttachment(long[] images, long[] memories, long[] views, int slot) {
        if (views[slot] != 0) vkDestroyImageView(device, views[slot], null);
        if (images[slot] != 0) vkDestroyImage(device, images[slot], null);
        if (memories[slot] != 0) vkFreeMemory(device, memories[slot], null);
        images[slot] = memories[slot] = views[slot] = 0;
    }

    private void destroySwapchainObjects() {
        if (framebuffers != null) for (long fb : framebuffers) vkDestroyFramebuffer(device, fb, null);
        if (swapViews != null) for (long v : swapViews) vkDestroyImageView(device, v, null);
        for (int slot = 0; slot < FRAMES; slot++) {
            destroyAttachment(depthImages, depthMemories, depthViews, slot);
            destroyAttachment(msaaImages, msaaMemories, msaaViews, slot);
        }
        if (renderFinished != null) {
            for (long s : renderFinished) vkDestroySemaphore(device, s, null);
            renderFinished = null;
        }
        if (swapchain != 0) { KHRSwapchain.vkDestroySwapchainKHR(device, swapchain, null); swapchain = 0; }
        framebuffers = null; swapViews = null; swapImages = null;
    }

    /** Picks the present mode for the vsync setting. Vsync on is always
     *  FIFO (guaranteed). Off prefers MAILBOX (low latency, no tearing),
     *  falls back to IMMEDIATE, then FIFO when neither is supported. */
    private int choosePresentMode(boolean vsync) {
        if (vsync) return KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.mallocInt(1);
            check(KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(pdevice, surface, pCount, null), "present modes");
            IntBuffer modes = stack.mallocInt(pCount.get(0));
            check(KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(pdevice, surface, pCount, modes), "present modes");
            boolean mailbox = false, immediate = false;
            for (int i = 0; i < pCount.get(0); i++) {
                int m = modes.get(i);
                if (m == KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR) mailbox = true;
                if (m == KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR) immediate = true;
            }
            if (mailbox) return KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
            if (immediate) return KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
            System.out.println("[gfx][vulkan] no unsynced present mode; staying on FIFO");
            return KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
        }
    }

    @Override
    public void setVsync(boolean on) {
        int want = choosePresentMode(on);
        if (want == presentMode) return;
        presentMode = want;
        swapchainDirty = true; // recreated at the next beginFrame
        System.out.println("[gfx][vulkan] vsync " + (on ? "on (FIFO)" : "off (present mode " + want + ")"));
    }

    /** (Re)creates the swapchain and framebuffers. Callers must ensure the
     *  device is idle. Returns false when the surface is unavailable
     *  (minimized); retry next frame. */
    private boolean recreateSwapchain() {
        for (;;) {
            try {
                return recreateSwapchainOnce();
            } catch (RuntimeException e) {
                String message = e.getMessage();
                // Never crash merely because the requested sample count exceeds available VRAM.
                if (samples == VK_SAMPLE_COUNT_1_BIT || message == null
                        || !(message.endsWith("failed: " + VK_ERROR_OUT_OF_DEVICE_MEMORY)
                        || message.endsWith("failed: " + VK_ERROR_OUT_OF_HOST_MEMORY))) throw e;
                vkDeviceWaitIdle(device);
                destroySwapchainObjects();
                for (VkProgram p : programs) {
                    for (long pipeline : p.pipelines.values()) vkDestroyPipeline(device, pipeline, null);
                    p.pipelines.clear();
                }
                vkDestroyRenderPass(device, passFull, null);
                vkDestroyRenderPass(device, passResume, null);
                samples = chooseSamples(samples / 2);
                initRenderPasses();
                System.err.println("[gfx][vulkan] MSAA allocation failed; falling back to " + samples + "x");
            }
        }
    }

    private boolean recreateSwapchainOnce() {
        vkDeviceWaitIdle(device);
        if (swapchain != 0) destroySwapchainObjects();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR caps = VkSurfaceCapabilitiesKHR.malloc(stack);
            check(KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(pdevice, surface, caps), "surface caps");
            int w, h;
            VkExtent2D ce = caps.currentExtent();
            if (ce.width() == 0xFFFFFFFF || ce.width() == 0) {
                IntBuffer pw = stack.mallocInt(1), ph2 = stack.mallocInt(1);
                GLFW.glfwGetFramebufferSize(window, pw, ph2);
                w = pw.get(0); h = ph2.get(0);
            } else {
                w = ce.width(); h = ce.height();
            }
            if (w <= 0 || h <= 0) return false;
            int imageCount = caps.minImageCount() + 1;
            // The swapchain must hold at least one image per frame in flight:
            // vkAcquireNextImageKHR can only hand out an image no in-flight
            // frame is still using, so FRAMES > imageCount stalls the acquire.
            if (imageCount < FRAMES) imageCount = FRAMES;
            if (caps.maxImageCount() > 0 && imageCount > caps.maxImageCount()) imageCount = caps.maxImageCount();
            VkSwapchainCreateInfoKHR sci = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType(KHRSwapchain.VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR)
                    .surface(surface).minImageCount(imageCount)
                    .imageFormat(colorFormat)
                    .imageColorSpace(KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                    .imageExtent(VkExtent2D.calloc(stack).set(w, h))
                    .imageArrayLayers(1)
                    .imageUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)
                    .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .preTransform(caps.currentTransform())
                    .compositeAlpha(KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                    .clipped(true)
                    .presentMode(presentMode);
            LongBuffer ph = stack.mallocLong(1);
            check(KHRSwapchain.vkCreateSwapchainKHR(device, sci, null, ph), "vkCreateSwapchainKHR");
            swapchain = ph.get(0);
            IntBuffer pCount = stack.mallocInt(1);
            check(KHRSwapchain.vkGetSwapchainImagesKHR(device, swapchain, pCount, null), "swapchain images");
            LongBuffer imgs = stack.mallocLong(pCount.get(0));
            check(KHRSwapchain.vkGetSwapchainImagesKHR(device, swapchain, pCount, imgs), "swapchain images");
            int n = pCount.get(0);
            VkSemaphoreCreateInfo semci = VkSemaphoreCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            renderFinished = new long[n];
            for (int i = 0; i < n; i++) {
                check(vkCreateSemaphore(device, semci, null, ph), "vkCreateSemaphore");
                renderFinished[i] = ph.get(0);
            }
            swapImages = new long[n];
            swapViews = new long[n];
            framebuffers = new long[n * FRAMES];
            for (int i = 0; i < n; i++) {
                swapImages[i] = imgs.get(i);
                swapViews[i] = createImageView(swapImages[i], colorFormat, VK_IMAGE_ASPECT_COLOR_BIT);
            }
            long[] mem = new long[1];
            long[] view = new long[1];
            boolean msaa = samples != VK_SAMPLE_COUNT_1_BIT;
            for (int slot = 0; slot < FRAMES; slot++) {
                depthImages[slot] = createImage2D(w, h, depthFormat, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,
                        VK_IMAGE_ASPECT_DEPTH_BIT, mem, view, samples);
                depthMemories[slot] = mem[0]; depthViews[slot] = view[0];
                if (msaa) {
                    msaaImages[slot] = createImage2D(w, h, colorFormat, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
                            VK_IMAGE_ASPECT_COLOR_BIT, mem, view, samples);
                    msaaMemories[slot] = mem[0]; msaaViews[slot] = view[0];
                }
                for (int i = 0; i < n; i++) {
                    LongBuffer att = msaa ? stack.longs(msaaViews[slot], depthViews[slot], swapViews[i])
                                          : stack.longs(swapViews[i], depthViews[slot]);
                    VkFramebufferCreateInfo fci = VkFramebufferCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                            .renderPass(passFull).attachmentCount(att.remaining()).pAttachments(att).width(w).height(h).layers(1);
                    check(vkCreateFramebuffer(device, fci, null, ph), "vkCreateFramebuffer");
                    framebuffers[slot*n+i] = ph.get(0);
                }
            }
            swapW = w; swapH = h;
            viewport(0, 0, w, h);
            setScissor(false, 0, 0, w, h);
            return true;
        }
    }

    // ---- frame loop ----

    private void queueDelete(Runnable r) {
        deleteQueues[frameSlot].add(r);
    }

    private void processDeletes(int slot) {
        ArrayDeque<Runnable> q = deleteQueues[slot];
        while (!q.isEmpty()) q.poll().run();
    }

    @Override
    public boolean beginFrame() {
        if (swapchainDirty) {
            if (recreateSwapchain()) swapchainDirty = false;
            else return false;
        }
        int slot = frameSlot;
        pFence1.put(0, fences[slot]);
        check(vkWaitForFences(device, pFence1, true, -1L), "wait fence");
        // The slot's batched-upload flush was submitted BEFORE the frame
        // cmd, but the frame fence only tracks the frame submit; wait the
        // flush's own fence too before reusing its staging buffer.
        if (flushFence[slot] != 0) {
            pFence1.put(0, flushFence[slot]);
            check(vkWaitForFences(device, pFence1, true, -1L), "wait flush fence");
            flushArmed[slot] = false;
        }
        // Ops staged outside a frame (init-time meshes) must flush against
        // the slot's staging BEFORE the cursor reset below clobbers them.
        if (opCount > 0) flushUploads();
        upStageCursor[slot] = 0; // slot's uploads are done; staging reusable
        processDeletes(slot);
        arenaCursor[slot] = 0; // slot's GPU work is done; arena is reusable
        // Propagate mesh uploads from the other slot into this one (the
        // upload wrote only the slot that was current at upload time; the
        // other slot's fence has now completed, so the copy is safe).
        if (!pendingCopies.isEmpty()) {
            for (VkMesh m : pendingCopies) {
                int src = m.lastUploadSlot;
                int dst = (src + 1) % FRAMES;
                int fc = m.byteCounts[src];
                if (fc > 0 && m.addr[dst] != 0 && m.capacityBytes[dst] >= fc) {
                    MemoryUtil.memCopy(m.addr[src], m.addr[dst], fc);
                    m.byteCounts[dst] = fc;
                }
                m.pendingCopy = false;
            }
            pendingCopies.clear();
        }
        for (VkProgram p : programs) {
            p.sliceCursor[slot] = 0;
            p.dirty = true; // first draw of the frame snapshots uniforms
        }
        pImageIdx1.put(0, 0);
        int err = KHRSwapchain.vkAcquireNextImageKHR(device, swapchain, -1L, imageAvailable[slot], 0L, pImageIdx1);
        if (err == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) {
            if (recreateSwapchain()) {
                swapchainDirty = false;
                err = acquireImage(slot);
            } else {
                swapchainDirty = true;
                return false;
            }
        }
        if (err != VK_SUCCESS && err != KHRSwapchain.VK_SUBOPTIMAL_KHR) return false;
        imageIndex = pImageIdx1.get(0);
        check(vkResetCommandBuffer(cmds[slot], 0), "reset cmd");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferBeginInfo bi = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
            check(vkBeginCommandBuffer(cmds[slot], bi), "begin cmd");
        }
        frameActive = true;
        passActive = false;
        mainStarted = false;
        shadowActive = false;
        return true;
    }

    private int acquireImage(int slot) {
        return KHRSwapchain.vkAcquireNextImageKHR(device, swapchain, -1L, imageAvailable[slot], 0L, pImageIdx1);
    }

    @Override
    public void endFrame() {
        if (!frameActive) return;
        int slot = frameSlot;
        // Safety net: uploads staged this frame with no draw to trigger the
        // lazy flush still need their copies submitted (and the staging
        // fence armed) before the slot cycles.
        flushUploads();
        if (shadowActive) endSunShadow();
        if (!passActive) beginPass();
        vkCmdEndRenderPass(cmds[slot]);
        check(vkEndCommandBuffer(cmds[slot]), "end cmd");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer waitSem = stack.longs(imageAvailable[slot]);
            IntBuffer waitStage = stack.ints(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
            PointerBuffer pCmds = stack.pointers(cmds[slot]);
            LongBuffer sigSem = stack.longs(renderFinished[imageIndex]);
            VkSubmitInfo si = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .waitSemaphoreCount(1).pWaitSemaphores(waitSem)
                    .pWaitDstStageMask(waitStage)
                    .pCommandBuffers(pCmds)
                    .pSignalSemaphores(sigSem);
            pFence1.put(0, fences[slot]);
            check(vkResetFences(device, pFence1), "reset fence");
            check(vkQueueSubmit(queue, si, fences[slot]), "queue submit");
            LongBuffer swapchains = stack.longs(swapchain);
            IntBuffer pIdx = stack.ints(imageIndex);
            VkPresentInfoKHR pi = VkPresentInfoKHR.calloc(stack)
                    .sType(KHRSwapchain.VK_STRUCTURE_TYPE_PRESENT_INFO_KHR)
                    .pWaitSemaphores(sigSem)
                    .swapchainCount(1).pSwapchains(swapchains).pImageIndices(pIdx);
            int err = KHRSwapchain.vkQueuePresentKHR(queue, pi);
            if (err == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR || err == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                swapchainDirty = true;
            } else if (err != VK_SUCCESS) {
                System.out.println("[gfx][vulkan] present failed: " + err);
            }
        }
        frameActive = false;
        passActive = false;
        frameSlot = (frameSlot + 1) % FRAMES;
    }

    /** Open lazily so the sun map can render first without resolving an empty main pass. */
    private void beginPass() {
        long pass = mainStarted ? passResume : passFull;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearValue.Buffer clears = VkClearValue.calloc(2, stack);
            clears.get(0).color(VkClearColorValue.calloc(stack)
                    .float32(stack.floats(clearR, clearG, clearB, clearA)));
            clears.get(1).depthStencil(VkClearDepthStencilValue.calloc(stack).set(1f, 0));
            VkRenderPassBeginInfo bi = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(pass).framebuffer(framebuffers[frameSlot * swapImages.length + imageIndex])
                    .renderArea(VkRect2D.calloc(stack)
                            .offset(VkOffset2D.calloc(stack).set(0, 0))
                            .extent(VkExtent2D.calloc(stack).set(swapW, swapH)))
                    .clearValueCount(2).pClearValues(clears);
            vkCmdBeginRenderPass(cmds[frameSlot], bi, VK_SUBPASS_CONTENTS_INLINE);
        }
        applyViewportScissor();
        passActive = true;
        mainStarted = true;
    }

    /** Applies tracked viewport/scissor as dynamic state. GL viewport
     *  coords are bottom-left origin; Vulkan's are top-down, so the
     *  viewport uses a NEGATIVE height (Vulkan 1.1 / maintenance1) with
     *  y measured from the bottom; reproducing GL's exact NDC mapping.
     *  The existing world winding uses CCW front faces. */
    private void applyViewportScissor() {
        VkCommandBuffer cmd = cmds[frameSlot];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkViewport.Buffer vps = VkViewport.calloc(1, stack);
            vps.get(0).set(viewport[0], swapH - viewport[1], viewport[2], -viewport[3], 0f, 1f);
            vkCmdSetViewport(cmd, 0, vps);
            VkRect2D.Buffer scs = VkRect2D.calloc(1, stack);
            int sx = 0, sy = 0, sw = swapW, sh = swapH;
            if (scissorEnabled) {
                sx = scissor[0];
                sy = swapH - (scissor[1] + scissor[3]);
                sw = scissor[2];
                sh = scissor[3];
            }
            scs.get(0).offset(VkOffset2D.calloc(stack).set(sx, sy))
                    .extent(VkExtent2D.calloc(stack).set(sw, sh));
            vkCmdSetScissor(cmd, 0, scs);
        }
    }

    @Override
    public void clear(boolean color, boolean depth) {
        if (!frameActive || (!color && !depth) || shadowActive) return;
        // The initial render pass clears both attachments. In-frame clears
        // (player preview/UI) must preserve MSAA samples and the other attachment.
        if (!passActive && !mainStarted) return;
        if (!passActive) beginPass();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearAttachment.Buffer atts = VkClearAttachment.calloc((color ? 1 : 0) + (depth ? 1 : 0), stack);
            int i = 0;
            if (color) atts.get(i++).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).colorAttachment(0)
                    .clearValue(VkClearValue.calloc(stack).color(VkClearColorValue.calloc(stack)
                            .float32(stack.floats(clearR, clearG, clearB, clearA))));
            if (depth) atts.get(i).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                    .clearValue(VkClearValue.calloc(stack).depthStencil(VkClearDepthStencilValue.calloc(stack).set(1f, 0)));
            int x = 0, y = 0, w = swapW, h = swapH;
            if (scissorEnabled) {
                x = Math.max(0, scissor[0]); y = Math.max(0, swapH - scissor[1] - scissor[3]);
                w = Math.min(swapW, scissor[0] + scissor[2]) - x;
                h = Math.min(swapH, swapH - scissor[1]) - y;
            }
            if (w <= 0 || h <= 0) return;
            VkClearRect.Buffer rect = VkClearRect.calloc(1, stack);
            rect.get(0).rect(VkRect2D.calloc(stack).offset(VkOffset2D.calloc(stack).set(x,y))
                    .extent(VkExtent2D.calloc(stack).set(w,h))).baseArrayLayer(0).layerCount(1);
            vkCmdClearAttachments(cmds[frameSlot], atts, rect);
        }
    }

    @Override
    public void setClearColor(float r, float g, float b, float a) {
        clearR = r; clearG = g; clearB = b; clearA = a;
    }

    @Override
    public void viewport(int x, int y, int w, int h) {
        viewport[0] = x; viewport[1] = y; viewport[2] = w; viewport[3] = h;
        if (frameActive && passActive && !shadowActive) applyViewportScissor();
    }

    @Override
    public void getViewport(int[] out4) {
        System.arraycopy(viewport, 0, out4, 0, 4);
    }

    @Override
    public void setScissor(boolean enabled, int x, int y, int w, int h) {
        scissorEnabled = enabled;
        scissor[0] = x; scissor[1] = y; scissor[2] = w; scissor[3] = h;
        if (frameActive && passActive && !shadowActive) applyViewportScissor();
    }

    @Override
    public boolean isScissorEnabled() { return scissorEnabled; }

    @Override
    public void getScissorBox(int[] out4) {
        System.arraycopy(scissor, 0, out4, 0, 4);
    }

    // ---- state (pipeline-key inputs) ----

    @Override public void setBlend(boolean on) { blendOn = on; }
    @Override public void setDepthTest(boolean on) { depthTestOn = on; }
    @Override public void setDepthMask(boolean on) { depthWriteOn = on; }
    @Override public void setDepthFuncLessOrEqual(boolean leq) { lequal = leq; }
    @Override public void setCullFace(boolean on) { cullOn = on; }
    @Override public boolean isCullFaceEnabled() { return cullOn; }
    @Override public void setPolygonOffset(float units, boolean on) { polyUnits = units; polyOn = on; }
    @Override public boolean isDepthTestEnabled() { return depthTestOn; }

    @Override
    public void setLineWidth(float width) {
        // Vulkan lines are 1px; OutlineRenderer's 1.5f renders as 1px.
    }

    // ---- resource types ----

    private static final class VkTexture {
        final long image, memory, view, set;
        final DescPool pool;
        VkTexture(long image, long memory, long view, long set, DescPool pool) {
            this.image = image; this.memory = memory; this.view = view;
            this.set = set; this.pool = pool;
        }
    }

    private static final class VkMesh implements GfxMesh {
        final int[] attribs;
        final Gfx.VertexLayout layout;
        final int strideBytes;
        final boolean dynamic;
        final long[] buffers = new long[FRAMES];
        final long[] memory = new long[FRAMES];
        final long[] addr = new long[FRAMES];
        final long[] capacityBytes = new long[FRAMES];
        final int[] byteCounts = new int[FRAMES];
        long ibo;        // element buffer for indexed meshes (0 = none)
        long iboMem;
        long iboCap;     // capacity of the recycled IBO (bucket key)
        int indexCount;  // >0 → drawMesh draws indexed (TRIANGLES only)
        final ByteBuffer[] mapped = new ByteBuffer[FRAMES];
        /** Dynamic meshes: byte offset of this frame's upload in the arena. */
        final int[] regionOffset = new int[FRAMES];
        int lastUploadSlot;
        boolean pendingCopy;
        VkMesh(Gfx.VertexLayout layout, boolean dynamic) {
            this.layout = layout;
            this.attribs = layout.encoded.clone();
            this.dynamic = dynamic;
            this.strideBytes = layout.strideBytes;
        }
    }

    private final class VkProgram implements GfxProgram {
        final Map<String, VulkanShaders.Uniform> uniforms;
        final int blockSize;
        final String[] samplerNames, samplerTypes;
        final int[] samplerUnits;
        final boolean hasUbo;
        long vsModule, fsModule;
        long pipelineLayout;
        int uboSetIndex = -1, samplerSetIndex = -1;
        final int sliceStride;
        final long[] uboBuffer = new long[FRAMES];
        final long[] uboMemory = new long[FRAMES];
        final long[] uboAddr = new long[FRAMES];
        final ByteBuffer[] uboMapped = new ByteBuffer[FRAMES];
        final long[] uboSet = new long[FRAMES];
        final DescPool[] uboSetPool = new DescPool[FRAMES];
        final int[] uboSize = new int[FRAMES];
        final int[] sliceCursor = new int[FRAMES];
        final int[] lastSliceOffset = new int[FRAMES];
        final byte[] uniformCache;
        final ByteBuffer cacheView;
        boolean dirty = true;
        final Map<PipeKey, Long> pipelines = new HashMap<>();
        VkProgram(VulkanShaders.Compiled c) {
            uniforms = c.uniforms;
            blockSize = c.blockSize;
            samplerNames = c.samplers.keySet().toArray(new String[0]);
            samplerTypes = c.samplers.values().toArray(new String[0]);
            samplerUnits = new int[samplerNames.length];
            hasUbo = c.blockSize > 0;
            sliceStride = hasUbo ? alignUp(blockSize, minUboAlign) : 0;
            uniformCache = new byte[Math.max(blockSize, 1)];
            cacheView = ByteBuffer.wrap(uniformCache).order(ByteOrder.nativeOrder());
        }
        @Override public int nativeId() { return 0; }
    }

    // ---- sun shadow depth target (single sample, cached across frames) ----
    private static final long SHADOW_HANDLE = -1L;
    private static final class ShadowTarget {
        long image, memory, view, framebuffer, set;
        DescPool pool;
        int size;
    }

    private long createShadowSampler() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties props = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(pdevice, shadowFormat, props);
            shadowLinear = (props.optimalTilingFeatures() & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) != 0;
            int filter = shadowLinear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
            VkSamplerCreateInfo ci = VkSamplerCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .minFilter(filter).magFilter(filter).mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
                    .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE)
                    .compareEnable(true).compareOp(VK_COMPARE_OP_LESS_OR_EQUAL).minLod(0f).maxLod(0f);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateSampler(device, ci, null, ph), "sun shadow comparison sampler");
            return ph.get(0);
        }
    }

    private ShadowTarget createShadowTarget(int size) {
        ShadowTarget t = new ShadowTarget();
        t.size = size;
        long[] mem = new long[1], view = new long[1];
        try {
            t.image = createImage2D(size, size, shadowFormat,
                    VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                    VK_IMAGE_ASPECT_DEPTH_BIT, mem, view);
            t.memory = mem[0]; t.view = view[0];
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer ph = stack.mallocLong(1);
                VkFramebufferCreateInfo fb = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO).renderPass(shadowPass)
                        .attachmentCount(1).pAttachments(stack.longs(t.view)).width(size).height(size).layers(1);
                check(vkCreateFramebuffer(device, fb, null, ph), "sun shadow framebuffer");
                t.framebuffer = ph.get(0);
                DescPool[] pool = new DescPool[1];
                t.set = allocDescriptorSet(samplerLayout, true, pool); t.pool = pool[0];
                VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
                info.get(0).sampler(shadowSampler).imageView(t.view)
                        .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
                VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
                write.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(t.set).dstBinding(0)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(info);
                vkUpdateDescriptorSets(device, write, null);
            }
            return t;
        } catch (RuntimeException e) {
            destroyShadowTarget(t);
            throw e;
        }
    }

    private void destroyShadowTarget(ShadowTarget t) {
        if (t == null) return;
        if (t.set != 0) { freeDescriptorSet(t.pool, t.set); t.pool.sampUsed--; }
        if (t.framebuffer != 0) vkDestroyFramebuffer(device, t.framebuffer, null);
        if (t.view != 0) vkDestroyImageView(device, t.view, null);
        if (t.image != 0) vkDestroyImage(device, t.image, null);
        if (t.memory != 0) vkFreeMemory(device, t.memory, null);
    }

    public boolean ensureSunShadow(int size) {
        if (!supportsSunShadows()) return false;
        if (shadowTarget != null && shadowTarget.size == size) return true;
        disposeSunShadow();
        try {
            shadowTarget = createShadowTarget(size);
            return true;
        } catch (RuntimeException e) {
            System.err.println("[vulkan] sun shadow allocation: " + e.getMessage());
            return false;
        }
    }

    public void disposeSunShadow() {
        ShadowTarget old = shadowTarget;
        shadowTarget = null;
        boundTexture[1] = 0;
        if (old != null) {
            if (frameActive) {
                retiredShadowTargets.add(old);
                queueDelete(() -> { if (retiredShadowTargets.remove(old)) destroyShadowTarget(old); });
            } else {
                // No current submission will fence older slots; wait before retiring.
                vkDeviceWaitIdle(device);
                destroyShadowTarget(old);
            }
        }
    }

    private void recordShadowBegin(VkCommandBuffer cmd, ShadowTarget t) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearValue.Buffer clear = VkClearValue.calloc(1, stack);
            clear.get(0).depthStencil(VkClearDepthStencilValue.calloc(stack).set(1f, 0));
            VkRenderPassBeginInfo bi = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(shadowPass).framebuffer(t.framebuffer)
                    .renderArea(VkRect2D.calloc(stack).offset(VkOffset2D.calloc(stack).set(0,0))
                            .extent(VkExtent2D.calloc(stack).set(t.size,t.size))).clearValueCount(1).pClearValues(clear);
            vkCmdBeginRenderPass(cmd, bi, VK_SUBPASS_CONTENTS_INLINE);
        }
    }

    public void beginSunShadow() {
        if (!frameActive || shadowActive || shadowTarget == null) throw new IllegalStateException("No sun shadow target/frame");
        VkCommandBuffer cmd = cmds[frameSlot];
        if (passActive) vkCmdEndRenderPass(cmd);
        shadowActive = passActive = true;
        savedBlend = blendOn; savedDepthTest = depthTestOn; savedDepthWrite = depthWriteOn;
        savedLequal = lequal; savedCull = cullOn; savedPoly = polyOn; savedPolyUnits = polyUnits;
        blendOn = false; depthTestOn = depthWriteOn = cullOn = polyOn = true;
        lequal = false; polyUnits = 1.5f;
        int size = shadowTarget.size;
        recordShadowBegin(cmd, shadowTarget);
        // Positive height deliberately matches the GL shadow UV convention:
        // NDC -1 maps to texel coordinate 0. Reverse front winding for this pass.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkViewport.Buffer vp = VkViewport.calloc(1, stack);
            vp.get(0).set(0,0,size,size,0f,1f);
            vkCmdSetViewport(cmd,0,vp);
            VkRect2D.Buffer sc = VkRect2D.calloc(1,stack);
            sc.get(0).offset(VkOffset2D.calloc(stack).set(0,0)).extent(VkExtent2D.calloc(stack).set(size,size));
            vkCmdSetScissor(cmd,0,sc);
        }
    }

    public void endSunShadow() {
        if (!shadowActive) return;
        vkCmdEndRenderPass(cmds[frameSlot]);
        shadowActive = passActive = false;
        blendOn = savedBlend; depthTestOn = savedDepthTest; depthWriteOn = savedDepthWrite;
        lequal = savedLequal; cullOn = savedCull; polyOn = savedPoly; polyUnits = savedPolyUnits;
    }

    public void bindSunShadow() { boundTexture[1] = shadowTarget == null ? 0 : SHADOW_HANDLE; }

    // ---- programs ----

    @Override
    public GfxProgram createProgram(String vertexSource, String fragmentSource) {
        VulkanShaders.Compiled c = VulkanShaders.compile(vertexSource, fragmentSource);
        VkProgram p = new VkProgram(c);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer ph = stack.mallocLong(1);
            VkShaderModuleCreateInfo mci = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO);
            mci.pCode(c.vertexSpv);
            check(vkCreateShaderModule(device, mci, null, ph), "vertex shader module");
            p.vsModule = ph.get(0);
            mci.pCode(c.fragmentSpv);
            check(vkCreateShaderModule(device, mci, null, ph), "fragment shader module");
            p.fsModule = ph.get(0);
            int n = (p.hasUbo ? 1 : 0) + p.samplerNames.length;
            LongBuffer setLayouts = stack.mallocLong(n);
            if (p.hasUbo) { setLayouts.put(uboLayout); p.uboSetIndex = 0; }
            if (p.samplerNames.length > 0) { p.samplerSetIndex = setLayouts.position();
                for (String ignored : p.samplerNames) setLayouts.put(samplerLayout); }
            setLayouts.flip();
            VkPipelineLayoutCreateInfo lci = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(setLayouts);
            check(vkCreatePipelineLayout(device, lci, null, ph), "vkCreatePipelineLayout");
            p.pipelineLayout = ph.get(0);
        }
        if (p.hasUbo) {
            for (int s = 0; s < FRAMES; s++) {
                p.uboSize[s] = p.sliceStride * INITIAL_SLICES;
                long[] mem = new long[1];
                ByteBuffer[] map = new ByteBuffer[1];
                long[] addr = new long[1];
                p.uboBuffer[s] = createBuffer(p.uboSize[s], VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                        mem, map, addr);
                p.uboMemory[s] = mem[0];
                p.uboMapped[s] = map[0];
                p.uboAddr[s] = addr[0];
                DescPool[] pool = new DescPool[1];
                p.uboSet[s] = allocDescriptorSet(uboLayout, false, pool);
                p.uboSetPool[s] = pool[0];
                writeUboDescriptor(p.uboSet[s], p.uboBuffer[s], p.blockSize);
            }
        }
        programs.add(p);
        return p;
    }

    private void writeUboDescriptor(long set, long buffer, int range) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack);
            bi.get(0).buffer(buffer).offset(0).range(range);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(1, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set).dstBinding(0).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                    .descriptorCount(1).pBufferInfo(bi);
            vkUpdateDescriptorSets(device, writes, null);
        }
    }

    @Override
    public void useProgram(GfxProgram program) {
        currentProgram = program == null ? null : (VkProgram) program;
    }

    @Override
    public void deleteProgram(GfxProgram gp) {
        VkProgram p = (VkProgram) gp;
        programs.remove(p);
        if (currentProgram == p) currentProgram = null;
        queueDelete(() -> {
            for (long pipe : p.pipelines.values()) vkDestroyPipeline(device, pipe, null);
            p.pipelines.clear();
            vkDestroyPipelineLayout(device, p.pipelineLayout, null);
            vkDestroyShaderModule(device, p.vsModule, null);
            vkDestroyShaderModule(device, p.fsModule, null);
            if (p.hasUbo) {
                for (int s = 0; s < FRAMES; s++) {
                    freeDescriptorSet(p.uboSetPool[s], p.uboSet[s]);
                    vkDestroyBuffer(device, p.uboBuffer[s], null);
                    vkFreeMemory(device, p.uboMemory[s], null);
                }
            }
        });
    }

    private void freeDescriptorSet(DescPool pool, long set) {
        LongBuffer sets = MemoryUtil.memAllocLong(1).put(0, set);
        vkFreeDescriptorSets(device, pool.handle, sets);
        MemoryUtil.memFree(sets);
    }

    // ---- uniform setters (write the Java-side cache; snapshot at draw) ----

    @Override
    public void uniform1f(GfxProgram gp, String name, float v) {
        VkProgram p = (VkProgram) gp;
        VulkanShaders.Uniform u = p.uniforms.get(name);
        if (u == null) return;
        p.cacheView.position(u.offset).putFloat(v);
        p.dirty = true;
    }

    @Override
    public void uniform1i(GfxProgram gp, String name, int v) {
        VkProgram p = (VkProgram) gp;
        VulkanShaders.Uniform u = p.uniforms.get(name);
        if (u == null) {
            for (int i = 0; i < p.samplerNames.length; i++)
                if (p.samplerNames[i].equals(name) && v >= 0 && v < boundTexture.length) p.samplerUnits[i] = v;
            return;
        }
        p.cacheView.position(u.offset).putInt(v);
        p.dirty = true;
    }

    @Override
    public void uniform3f(GfxProgram gp, String name, float x, float y, float z) {
        VkProgram p = (VkProgram) gp;
        VulkanShaders.Uniform u = p.uniforms.get(name);
        if (u == null) return;
        p.cacheView.position(u.offset).putFloat(x).putFloat(y).putFloat(z);
        p.dirty = true;
    }

    @Override
    public void uniform4f(GfxProgram gp, String name, float x, float y, float z, float w) {
        VkProgram p = (VkProgram) gp;
        VulkanShaders.Uniform u = p.uniforms.get(name);
        if (u == null) return;
        p.cacheView.position(u.offset).putFloat(x).putFloat(y).putFloat(z).putFloat(w);
        p.dirty = true;
    }

    @Override
    public void uniformMatrix4(GfxProgram gp, String name, float[] m) {
        VkProgram p = (VkProgram) gp;
        VulkanShaders.Uniform u = p.uniforms.get(name);
        if (u == null) return;
        ByteBuffer bb = p.cacheView.position(u.offset);
        for (int i = 0; i < 16; i++) bb.putFloat(m[i]);
        p.dirty = true;
    }

    @Override
    public void uniformMatrix4(GfxProgram gp, String name, FloatBuffer m) {
        VkProgram p = (VkProgram) gp;
        VulkanShaders.Uniform u = p.uniforms.get(name);
        if (u == null) return;
        ByteBuffer bb = p.cacheView.position(u.offset);
        // GL reads from the buffer's position without consuming it; callers
        // reuse matrix buffers across uniforms (JOML absolute writes), so a
        // relative get() here would poison the next call's position.
        int base = m.position();
        for (int i = 0; i < 16; i++) bb.putFloat(m.get(base + i));
        p.dirty = true;
    }

    // ---- textures ----

    @Override
    public long createTextureRGBA(int width, int height, ByteBuffer rgbaPixels, boolean nearestFilter) {
        return createTextureRGBANow(width, height, rgbaPixels, nearestFilter);
    }

    private long createTextureRGBANow(int width, int height, ByteBuffer rgbaPixels, boolean nearestFilter) {
        long size = (long) width * height * 4;
        long[] smem = new long[1];
        ByteBuffer[] smap = new ByteBuffer[1];
        long[] saddr = new long[1];
        int stageUsage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
        long staging = createBuffer(size, stageUsage,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                smem, smap, saddr);
        {
            // THE FIX: do not consume the caller's buffer. Callers free with
            // memAddress(buffer) / stbi_image_free, which include position ; 
            // advancing the caller's position turns their free into a wild
            // free of a mid-buffer pointer (NT heap corruption, fast-fail).
            smap[0].put(rgbaPixels.duplicate());
        }
        long[] imem = new long[1];
        long[] iview = new long[1];
        long image = createImage2D(width, height, VK_FORMAT_R8G8B8A8_UNORM,
                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT, imem, iview);
        VkCommandBuffer cmd = beginOneOff();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .srcAccessMask(0).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .subresourceRange(VkImageSubresourceRange.calloc(stack)
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0)
                            .levelCount(1).baseArrayLayer(0).layerCount(1));
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            VkBufferImageCopy.Buffer copies = VkBufferImageCopy.calloc(1, stack);
            copies.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0)
                    .imageSubresource(VkImageSubresourceLayers.calloc(stack)
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0)
                            .baseArrayLayer(0).layerCount(1))
                    .imageOffset(org.lwjgl.vulkan.VkOffset3D.calloc(stack).set(0, 0, 0))
                    .imageExtent(VkExtent3D.calloc(stack).set(width, height, 1));
            vkCmdCopyBufferToImage(cmd, staging, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copies);
            barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, barrier);
        }
        endOneOff(cmd);
        vkUnmapMemory(device, smem[0]);
        vkDestroyBuffer(device, staging, null);
        vkFreeMemory(device, smem[0], null);
        DescPool[] pool = new DescPool[1];
        long set = allocDescriptorSet(samplerLayout, true, pool);
        if (set != 0) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
            ii.get(0).sampler(nearestFilter ? samplerNearest : samplerLinear)
                    .imageView(iview[0])
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(1, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set).dstBinding(0).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).pImageInfo(ii);
            vkUpdateDescriptorSets(device, writes, null);
        }
        }
        long handle = texCounter++;
        textures.put(handle, new VkTexture(image, imem[0], iview[0], set, pool[0]));
        return handle;
    }

    @Override
    public void bindTexture(long handle, int unit) {
        if (unit >= 0 && unit < boundTexture.length) boundTexture[unit] = handle;
    }

    // ---- 2D texture arrays (block batching). Same handle space and VkTexture
    // bookkeeping as 2D textures: the image just has arrayLayers > 1 and the
    // view is VK_IMAGE_VIEW_TYPE_2D_ARRAY, so the existing sampler descriptor
    // set plumbing binds arrays with zero changes; the shader's
    // sampler2DArray picks the layer per-vertex. All array binds arrive on
    // unit 0, exactly like 2D binds. ----

    @Override
    public long createTextureArray(int layers, int width, int height) {
        long[] imem = new long[1];
        long[] iview = new long[1];
        long image = createImage2DArray(width, height, layers, imem, iview);
        DescPool[] pool = new DescPool[1];
        long set = allocDescriptorSet(samplerLayout, true, pool);
        if (set != 0) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
                ii.get(0).sampler(samplerBlocks)
                        .imageView(iview[0])
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(1, stack);
                writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(set).dstBinding(0).dstArrayElement(0)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).pImageInfo(ii);
                vkUpdateDescriptorSets(device, writes, null);
            }
        }
        long handle = texCounter++;
        textures.put(handle, new VkTexture(image, imem[0], iview[0], set, pool[0]));
        return handle;
    }

    @Override
    public void uploadTextureArrayLayer(long handle, int layer, java.nio.ByteBuffer rgbaPixels, int width, int height) {
        VkTexture t = textures.get(handle);
        if (t == null) return;
        int levels = BlockMipmaps.levels(width, height);
        long size = BlockMipmaps.bytes(width, height, levels);
        long[] smem = new long[1];
        ByteBuffer[] smap = new ByteBuffer[1];
        long[] saddr = new long[1];
        long staging = createBuffer(size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                smem, smap, saddr);
        ByteBuffer chain = BlockMipmaps.build(rgbaPixels, width, height, levels);
        try { smap[0].put(chain); }
        finally { MemoryUtil.memFree(chain); }
        VkCommandBuffer cmd = beginOneOff();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .srcAccessMask(0).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(t.image)
                    .subresourceRange(VkImageSubresourceRange.calloc(stack)
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0)
                            .levelCount(levels).baseArrayLayer(layer).layerCount(1));
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            VkBufferImageCopy.Buffer copies = VkBufferImageCopy.calloc(levels, stack);
            int w = width, h = height;
            long off = 0;
            for (int mip = 0; mip < levels; mip++) {
                copies.get(mip).bufferOffset(off).bufferRowLength(0).bufferImageHeight(0)
                        .imageSubresource(VkImageSubresourceLayers.calloc(stack)
                                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(mip)
                                .baseArrayLayer(layer).layerCount(1))
                        .imageOffset(org.lwjgl.vulkan.VkOffset3D.calloc(stack).set(0, 0, 0))
                        .imageExtent(VkExtent3D.calloc(stack).set(w, h, 1));
                off += (long)w * h * 4;
                w = Math.max(1, w >> 1); h = Math.max(1, h >> 1);
            }
            vkCmdCopyBufferToImage(cmd, staging, t.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copies);
            barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, barrier);
        }
        endOneOff(cmd);
        vkUnmapMemory(device, smem[0]);
        vkDestroyBuffer(device, staging, null);
        vkFreeMemory(device, smem[0], null);
    }

    @Override
    public void bindTextureArray(long handle, int unit) {
        // Identical to bindTexture: array and 2D binds share unit 0, and the
        // draw path resolves whatever handle is bound there.
        if (unit >= 0 && unit < boundTexture.length) boundTexture[unit] = handle;
    }

    /** Like createImage2D but with arrayLayers > 1 and a 2D_ARRAY view. */
    private long createImage2DArray(int w, int h, int layers, long[] memOut, long[] viewOut) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo ci = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D).format(VK_FORMAT_R8G8B8A8_UNORM)
                    .extent(VkExtent3D.calloc(stack).set(w, h, 1))
                    .mipLevels(BlockMipmaps.levels(w, h)).arrayLayers(layers).samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            LongBuffer ph = stack.mallocLong(1);
            check(vkCreateImage(device, ci, null, ph), "vkCreateImage (array)");
            long image = ph.get(0);
            VkMemoryRequirements mr = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, image, mr);
            int type = findMemoryType(mr.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            VkMemoryAllocateInfo mai = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(mr.size()).memoryTypeIndex(type);
            check(vkAllocateMemory(device, mai, null, ph), "vkAllocateMemory (array)");
            memOut[0] = ph.get(0);
            check(vkBindImageMemory(device, image, memOut[0], 0), "vkBindImageMemory (array)");
            VkImageViewCreateInfo vi = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D_ARRAY)
                    .format(VK_FORMAT_R8G8B8A8_UNORM)
                    .subresourceRange(VkImageSubresourceRange.calloc(stack)
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0)
                            .levelCount(BlockMipmaps.levels(w, h)).baseArrayLayer(0).layerCount(layers));
            check(vkCreateImageView(device, vi, null, ph), "vkCreateImageView (array)");
            viewOut[0] = ph.get(0);
            return image;
        }
    }

    @Override
    public void deleteTexture(long handle) {
        VkTexture t = textures.remove(handle);
        if (t == null) return;
        queueDelete(() -> {
            freeDescriptorSet(t.pool, t.set);
            vkDestroyImageView(device, t.view, null);
            vkDestroyImage(device, t.image, null);
            vkFreeMemory(device, t.memory, null);
        });
    }

    // ---- meshes ----

    @Override
    public GfxMesh createMesh(int[] attribSizes, boolean dynamic) {
        return createMesh(new Gfx.VertexLayout(attribSizes, new int[attribSizes.length]), dynamic);
    }

    @Override
    public GfxMesh createMesh(Gfx.VertexLayout layout, boolean dynamic) {
        VkMesh m = new VkMesh(layout, dynamic);
        liveMeshes.add(m);
        return m;
    }

    @Override
    public void uploadMeshData(GfxMesh meshHandle, FloatBuffer data, int floatCount) {
        VkMesh m = (VkMesh) meshHandle;
        long bytes = (long) floatCount * 4;
        if (bytes <= 0) {
            // Zero-vertex upload (e.g. an empty cloud rebuild in clear
            // weather). GL treats a 0-byte glBufferData as a no-op, but a
            // 0-size VkBuffer reports no valid memory types and allocation
            // fails ("no memory type with properties 6"). Mark the mesh
            // empty; draws already skip count <= 0.
            for (int s = 0; s < FRAMES; s++) m.byteCounts[s] = 0;
            return;
        }
        if (m.dynamic) {
            // Bump-allocate into this slot's arena. Unlike GL (where a draw
            // executes against the data uploaded just before it), Vulkan
            // draws run at queue time; every recorded draw would read the
            // frame's FINAL upload if dynamic meshes reused one buffer at
            // offset 0. Each upload therefore gets its own region and the
            // draw binds it by offset.
            int slot = frameSlot;
            long aligned = (bytes + 15) & ~15L;
            if (arenaCursor[slot] + aligned > arenaSize[slot]) {
                growArena(slot, arenaCursor[slot] + aligned);
            }
            ByteBuffer dst = arenaMap[slot];
            dst.position((int) arenaCursor[slot]);
            dst.asFloatBuffer().put(data.duplicate()); // never consume the caller's position
            m.regionOffset[slot] = (int) arenaCursor[slot];
            m.byteCounts[slot] = floatCount * 4;
            arenaCursor[slot] += aligned;
            return;
        }
        // Static meshes: ONE device-local buffer shared by both frame slots,
        // filled through a staging copy. Host-visible memory on a dGPU can be
        // a small PCIe window; the GPU would re-fetch vertex data over PCIe
        // on EVERY draw, which was the Vulkan perf gap vs GL (whose driver
        // puts VBOs in VRAM). A fresh allocation per upload (old buffer dies
        // via queueDelete) keeps this safe against in-flight frames without
        // per-slot duplication or fences on the render thread.
        long[] got = acquireStaticBuffer(Math.max(bytes * 2, 4096), false);
        long buf = got[0];
        stageUpload(buf, data, bytes);
        long ob = m.buffers[0], om = m.memory[0], ocap = m.capacityBytes[0];
        if (ob != 0) {
            queueDelete(() -> releaseStaticBuffer(ob, om, ocap, false));
        }
        for (int s = 0; s < FRAMES; s++) {
            m.buffers[s] = buf;
            m.memory[s] = got[1];
            m.mapped[s] = null;
            m.addr[s] = 0;
            m.capacityBytes[s] = got[2];
            m.byteCounts[s] = floatCount * 4;
        }
    }

    /** Packed-layout upload (ByteBuffer vertex data). Static meshes only ; 
     *  the packed format exists for chunk meshes, which are write-once. */
    @Override
    public void uploadMeshData(GfxMesh meshHandle, ByteBuffer data, int byteCount) {
        VkMesh m = (VkMesh) meshHandle;
        if (m.dynamic) throw new UnsupportedOperationException("packed dynamic meshes");
        if (byteCount <= 0) {
            for (int s = 0; s < FRAMES; s++) m.byteCounts[s] = 0;
            return;
        }
        // Same fresh-allocation-per-upload static flow as the FloatBuffer
        // path (see there): device-local buffer, staging copy, old buffer
        // dies via queueDelete a frame later.
        long[] got = acquireStaticBuffer(Math.max((long) byteCount * 2, 4096), false);
        long buf = got[0];
        stageUpload(buf, data, byteCount);
        long ob = m.buffers[0], om = m.memory[0], ocap = m.capacityBytes[0];
        if (ob != 0) {
            queueDelete(() -> releaseStaticBuffer(ob, om, ocap, false));
        }
        for (int s = 0; s < FRAMES; s++) {
            m.buffers[s] = buf;
            m.memory[s] = got[1];
            m.mapped[s] = null;
            m.addr[s] = 0;
            m.capacityBytes[s] = got[2];
            m.byteCounts[s] = byteCount;
        }
    }

    /** Element buffer for indexed chunk meshes: device-local buffer via
     *  the same staging-copy flow as static vertex uploads. */
    @Override
    public void uploadIndexData(GfxMesh meshHandle, java.nio.ByteBuffer indices, int indexCount) {
        VkMesh m = (VkMesh) meshHandle;
        long bytes = (long) indexCount * 2L;
        long[] got = acquireStaticBuffer(Math.max(bytes * 2, 4096), true);
        long buf = got[0];
        stageUpload(buf, indices, bytes);
        long ob = m.ibo, om = m.iboMem;
        if (ob != 0) {
            long ocap = m.iboCap;
            queueDelete(() -> releaseStaticBuffer(ob, om, ocap, true));
        }
        m.ibo = buf;
        m.iboMem = got[1];
        m.iboCap = got[2];
        m.indexCount = indexCount;
    }

    /** Copies `data` (bytes long) into this slot's upload staging buffer and
     *  records a pending device-buffer copy; nothing is submitted here.
     *  All of the frame's uploads flush as ONE command buffer + ONE submit
     *  + ONE fence (see flushUploads), lazily before the first draw that
     *  could read them. Never consumes the caller's buffer position. */
    private void stageUpload(long dst, FloatBuffer data, long bytes) {
        stageUpload(dst, bytes, stage -> stage.asFloatBuffer().put(data.duplicate()));
    }

    /** ByteBuffer variant for packed vertex layouts and index buffers. */
    private void stageUpload(long dst, ByteBuffer data, long bytes) {
        stageUpload(dst, bytes, stage -> stage.put(data.duplicate()));
    }

    private void stageUpload(long dst, long bytes,
                             java.util.function.Consumer<ByteBuffer> stager) {
        int slot = frameSlot;
        long cursor = upStageCursor[slot];
        if (upStageBuf[slot] == 0 || cursor + bytes > upStageSize[slot]) {
            // Pending ops reference the current staging at their recorded
            // offsets; flush them against it BEFORE replacing it.
            flushUploads();
            cursor = upStageCursor[slot];
            growUploadStaging(slot, upStageCursor[slot] + bytes);
        }
        ByteBuffer stage = upStageMap[slot];
        stage.clear();
        stage.position((int) cursor);
        stager.accept(stage); // never consume the caller's position
        if (opCount == opDst.length) {
            opDst = java.util.Arrays.copyOf(opDst, opDst.length * 2);
            opSrc = java.util.Arrays.copyOf(opSrc, opSrc.length * 2);
            opSize = java.util.Arrays.copyOf(opSize, opSize.length * 2);
        }
        opDst[opCount] = dst;
        opSrc[opCount] = cursor;
        opSize[opCount] = bytes;
        opCount++;
        upStageCursor[slot] = (cursor + bytes + 15) & ~15L; // 16-align regions
    }

    /** Submits all pending upload copies as one command buffer with one
     *  fence. Called lazily at the first draw of the frame (draws are the
     *  only readers of uploaded data) and at endFrame as a safety net.
     *  Queue submission order puts this ahead of the frame's command
     *  buffer, so every draw recorded after the flush sees the data ; 
     *  the same guarantee the old per-upload submits had, at a fraction
     *  of the driver overhead (the old path did one vkQueueSubmit +
     *  fence + staging allocation PER CHUNK BATCH; thousands at join,
     *  which starved the mesh drain into ghost-block lag). */
    private void flushUploads() {
        if (opCount == 0) return;
        int slot = frameSlot;
        if (upStageBuf[slot] == 0) return; // no staging ever created
        // This slot's previous flush may still be in flight (flushUploads can
        // run more than once per frame). Reset of the cmd buffer and fence
        // below is only legal once that submit has completed.
        if (flushArmed[slot]) {
            pFence1.put(0, flushFence[slot]);
            check(vkWaitForFences(device, pFence1, true, -1L), "wait flush fence (reuse)");
            flushArmed[slot] = false;
        }
        if (flushCmd[slot] == null) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBufferAllocateInfo ai = VkCommandBufferAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                        .commandPool(commandPool)
                        .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                        .commandBufferCount(1);
                PointerBuffer pc = stack.mallocPointer(1);
                check(vkAllocateCommandBuffers(device, ai, pc), "alloc flush cmd");
                flushCmd[slot] = new VkCommandBuffer(pc.get(0), device);
            }
            VkFenceCreateInfo fci = VkFenceCreateInfo.calloc()
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            LongBuffer pf = MemoryUtil.memAllocLong(1);
            check(vkCreateFence(device, fci, null, pf), "flush fence");
            flushFence[slot] = pf.get(0);
            MemoryUtil.memFree(pf);
        }
        VkCommandBuffer cmd = flushCmd[slot];
        check(vkResetCommandBuffer(cmd, 0), "reset flush cmd");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferBeginInfo bi = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
            check(vkBeginCommandBuffer(cmd, bi), "begin flush cmd");
            org.lwjgl.vulkan.VkBufferCopy.Buffer regions =
                    org.lwjgl.vulkan.VkBufferCopy.calloc(1, stack);
            for (int i = 0; i < opCount; i++) {
                // Each op targets a different device buffer, so it needs
                // its own copy command; all inside this ONE cmd buffer.
                regions.get(0).srcOffset(opSrc[i]).dstOffset(0).size(opSize[i]);
                vkCmdCopyBuffer(cmd, upStageBuf[slot], opDst[i], regions);
            }
            // One pipeline barrier covering every destination; a draw must
            // never read a half-copied vertex or index buffer.
            VkBufferMemoryBarrier.Buffer barriers = VkBufferMemoryBarrier.calloc(opCount, stack);
            for (int i = 0; i < opCount; i++) {
                barriers.get(i).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT
                                | VK_ACCESS_INDEX_READ_BIT)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .buffer(opDst[i]).offset(0).size(opSize[i]);
            }
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_VERTEX_INPUT_BIT, 0, null, barriers, null);
            check(vkEndCommandBuffer(cmd), "end flush cmd");
            VkSubmitInfo si = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(cmd));
            pFence1.put(0, flushFence[slot]);
            check(vkResetFences(device, pFence1), "reset flush fence");
            check(vkQueueSubmit(queue, si, flushFence[slot]), "flush submit");
            flushArmed[slot] = true;
        }
        opCount = 0;
    }

    /** Grows this slot's upload staging buffer. Only safe mid-frame after
     *  flushUploads(); pending ops no longer reference the staging. The
     *  old staging dies via queueDelete (fence-gated like every other
     *  per-slot resource). */
    private void growUploadStaging(int slot, long need) {
        long newSize = Math.max(Math.max(upStageSize[slot] * 2, (need + 65535) & ~65535L), 1L << 20);
        long[] mem = new long[1];
        ByteBuffer[] map = new ByteBuffer[1];
        long[] addr = new long[1];
        long buf = createBuffer(newSize, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                mem, map, addr);
        long ob = upStageBuf[slot], om = upStageMem[slot];
        if (ob != 0) {
            queueDelete(() -> {
                vkDestroyBuffer(device, ob, null);
                vkFreeMemory(device, om, null);
            });
        }
        upStageBuf[slot] = buf;
        upStageMem[slot] = mem[0];
        upStageMap[slot] = map[0];
        upStageSize[slot] = newSize;
    }

    /** Grows a slot's dynamic-mesh arena. The old buffer stays alive via
     *  queueDelete; draws already recorded this frame may reference it. */
    private void growArena(int slot, long need) {
        long newSize = Math.max(Math.max(arenaSize[slot] * 2, 1L << 20), (need + 65535) & ~65535L);
        long[] mem = new long[1];
        ByteBuffer[] map = new ByteBuffer[1];
        long[] addr = new long[1];
        long buf = createBuffer(newSize, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                mem, map, addr);
        if (arenaBuf[slot] != 0) {
            long ob = arenaBuf[slot], om = arenaMem[slot];
            queueDelete(() -> {
                vkDestroyBuffer(device, ob, null);
                vkFreeMemory(device, om, null);
            });
        }
        arenaBuf[slot] = buf;
        arenaMem[slot] = mem[0];
        arenaMap[slot] = map[0];
        arenaSize[slot] = newSize;
    }

    @Override
    public void deleteMesh(GfxMesh meshHandle) {
        VkMesh m = (VkMesh) meshHandle;
        liveMeshes.remove(m);
        pendingCopies.remove(m);
        queueDelete(() -> {
            for (int s = 0; s < FRAMES; s++) {
                // Static meshes share one buffer across slots; recycle it once.
                if (m.buffers[s] != 0 && (s == 0 || m.buffers[s] != m.buffers[0])) {
                    releaseStaticBuffer(m.buffers[s], m.memory[s], m.capacityBytes[s], false);
                }
            }
            if (m.ibo != 0) {
                releaseStaticBuffer(m.ibo, m.iboMem, m.iboCap, true);
            }
        });
    }

    // ---- draw ----

    @Override
    public void drawMesh(GfxMesh mesh, boolean asLines) {
        drawInternal(mesh, 0, -1, asLines);
    }

    @Override
    public void drawMeshRange(GfxMesh mesh, int firstVertex, int vertexCount, boolean asLines) {
        drawInternal(mesh, firstVertex, vertexCount, asLines);
    }

    private void drawInternal(GfxMesh meshHandle, int firstVertex, int requestedCount, boolean asLines) {
        if (!frameActive) return;
        VkProgram p = currentProgram;
        if (p == null || meshHandle == null) return;
        // Lazy upload flush: draws are the only readers of staged upload
        // data, so the first draw of the frame submits all pending copies
        // (one submit total; see flushUploads).
        if (opCount > 0) flushUploads();
        VkMesh m = (VkMesh) meshHandle;
        int slot = frameSlot;
        int total = m.byteCounts[slot] / m.strideBytes;
        int count = requestedCount >= 0 ? requestedCount : total - firstVertex;
        if (count <= 0 || firstVertex < 0 || firstVertex + count > total) return;
        if (!passActive) beginPass();
        if (p.hasUbo && p.dirty) snapshotUniforms(p);
        scratchKey.set(m.attribs, asLines, blendOn, depthTestOn, depthWriteOn,
                lequal, cullOn, polyOn, polyUnits);
        scratchKey.shadow = shadowActive;
        Long pipelineBoxed = p.pipelines.get(scratchKey);
        long pipeline = pipelineBoxed == null
                ? createPipeline(p, new PipeKey(m.attribs, asLines, blendOn, depthTestOn,
                        depthWriteOn, lequal, cullOn, polyOn, polyUnits).target(shadowActive))
                : pipelineBoxed;
        VkCommandBuffer cmd = cmds[slot];
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        if (p.hasUbo) {
            pSet1.put(0, p.uboSet[slot]);
            pOff1.put(0, p.lastSliceOffset[slot]);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout,
                    p.uboSetIndex, pSet1, pOff1);
        }
        for (int i = 0; i < p.samplerNames.length; i++) {
            int unit = p.samplerUnits[i];
            long set;
            if (p.samplerTypes[i].endsWith("Shadow")) {
                ShadowTarget target = boundTexture[unit] == SHADOW_HANDLE && shadowTarget != null
                        ? shadowTarget : shadowFallback;
                if (target == null) throw new IllegalStateException("Comparison texture unavailable");
                set = target.set;
            } else {
                VkTexture t = textures.get(boundTexture[unit]);
                if (t == null) t = whiteTexture;
                set = t.set;
            }
            pSet2.put(0, set);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout,
                    p.samplerSetIndex + i, pSet2, null);
        }
        pVb1.put(0, m.dynamic ? arenaBuf[slot] : m.buffers[slot]);
        pVbOff1.put(0, m.dynamic
                ? (long) m.regionOffset[slot] + (long) firstVertex * m.strideBytes
                : 0);
        vkCmdBindVertexBuffers(cmd, 0, pVb1, pVbOff1);
        if (m.indexCount > 0) {
            vkCmdBindIndexBuffer(cmd, m.ibo, 0, VK_INDEX_TYPE_UINT16);
            vkCmdDrawIndexed(cmd, m.indexCount, 1, 0, 0, 0);
        } else {
            vkCmdDraw(cmd, count, 1, m.dynamic ? 0 : firstVertex, 0);
        }
    }

    /** Copies the program's uniform cache into a fresh UBO slice. GL
     *  semantics: uniforms persist per program, so only dirty snapshots
     *  consume slices. */
    private void snapshotUniforms(VkProgram p) {
        int slot = frameSlot;
        if (p.sliceCursor[slot] + p.sliceStride > p.uboSize[slot]) growUbo(p);
        p.lastSliceOffset[slot] = p.sliceCursor[slot];
        ByteBuffer ub = p.uboMapped[slot];
        ub.position(p.lastSliceOffset[slot]);
        ub.put(p.uniformCache, 0, p.blockSize);
        p.sliceCursor[slot] += p.sliceStride;
        p.dirty = false;
    }

    private void growUbo(VkProgram p) {
        int slot = frameSlot;
        int oldSize = p.uboSize[slot];
        int need = p.sliceCursor[slot] + p.sliceStride;
        int newSize = Math.max(oldSize * 2, alignUp(need, 4096));
        long[] mem = new long[1];
        ByteBuffer[] map = new ByteBuffer[1];
        long[] addr = new long[1];
        long newBuf = createBuffer(newSize, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                mem, map, addr);
        MemoryUtil.memCopy(p.uboAddr[slot], addr[0], oldSize);
        writeUboDescriptor(p.uboSet[slot], newBuf, p.blockSize);
        long ob = p.uboBuffer[slot], om = p.uboMemory[slot];
        queueDelete(() -> {
            vkDestroyBuffer(device, ob, null);
            vkFreeMemory(device, om, null);
        });
        p.uboBuffer[slot] = newBuf;
        p.uboMemory[slot] = mem[0];
        p.uboMapped[slot] = map[0];
        p.uboAddr[slot] = addr[0];
        p.uboSize[slot] = newSize;
    }

    private static final class PipeKey {
        int[] attribs;
        boolean lines, blend, depthTest, depthWrite, lequal, cull, polyOn, shadow;
        PipeKey target(boolean shadow) { this.shadow = shadow; return this; }
        float polyUnits;
        /** Fields are non-final so a single scratch instance can serve all
         *  lookups (one PipeKey per drawMesh call was ~100+ allocations per
         *  frame of pure garbage); keys STORED in the pipelines map are
         *  never mutated after construction. */
        void set(int[] attribs, boolean lines, boolean blend, boolean depthTest,
                 boolean depthWrite, boolean lequal, boolean cull, boolean polyOn, float polyUnits) {
            this.attribs = attribs; this.lines = lines; this.blend = blend;
            this.depthTest = depthTest; this.depthWrite = depthWrite;
            this.lequal = lequal; this.cull = cull; this.polyOn = polyOn;
            this.polyUnits = polyUnits;
        }
        PipeKey(int[] attribs, boolean lines, boolean blend, boolean depthTest,
                boolean depthWrite, boolean lequal, boolean cull, boolean polyOn, float polyUnits) {
            this.attribs = attribs;
            this.lines = lines;
            this.blend = blend;
            this.depthTest = depthTest;
            this.depthWrite = depthWrite;
            this.lequal = lequal;
            this.cull = cull;
            this.polyOn = polyOn;
            this.polyUnits = polyUnits;
        }
        @Override
        public boolean equals(Object o) {
            if (!(o instanceof PipeKey)) return false;
            PipeKey k = (PipeKey) o;
            return Arrays.equals(attribs, k.attribs) && lines == k.lines
                    && blend == k.blend && depthTest == k.depthTest
                    && depthWrite == k.depthWrite && lequal == k.lequal
                    && cull == k.cull && polyOn == k.polyOn && shadow == k.shadow
                    && Float.compare(polyUnits, k.polyUnits) == 0;
        }
        @Override
        public int hashCode() {
            int h = 31 * Arrays.hashCode(attribs)
                    + (lines ? 1 : 0) + (blend ? 2 : 0) + (depthTest ? 4 : 0)
                    + (depthWrite ? 8 : 0) + (lequal ? 16 : 0)
                    + (cull ? 32 : 0) + (polyOn ? 64 : 0) + (shadow ? 128 : 0);
            return 31 * h + Float.floatToRawIntBits(polyUnits);
        }
    }

    /** VkFormat for one encoded attribute entry: (type << 4) | count. */
    private static int attribFormat(int enc) {
        int type = enc >>> 4, count = enc & 15;
        switch (type) {
            case Gfx.VertexLayout.T_USHORT_NORM:
                switch (count) {
                    case 1: return VK_FORMAT_R16_UNORM;
                    case 2: return VK_FORMAT_R16G16_UNORM;
                    case 3: return VK_FORMAT_R16G16B16_UNORM;
                    default: return VK_FORMAT_R16G16B16A16_UNORM;
                }
            case Gfx.VertexLayout.T_UBYTE_NORM:
                switch (count) {
                    case 1: return VK_FORMAT_R8_UNORM;
                    case 2: return VK_FORMAT_R8G8_UNORM;
                    case 3: return VK_FORMAT_R8G8B8_UNORM;
                    default: return VK_FORMAT_R8G8B8A8_UNORM;
                }
            default: // T_FLOAT
                switch (count) {
                    case 1: return VK_FORMAT_R32_SFLOAT;
                    case 2: return VK_FORMAT_R32G32_SFLOAT;
                    case 3: return VK_FORMAT_R32G32B32_SFLOAT;
                    default: return VK_FORMAT_R32G32B32A32_SFLOAT;
                }
        }
    }

    /** Bytes occupied by one encoded attribute entry. */
    private static int attribBytes(int enc) {
        return (enc & 15) * Gfx.VertexLayout.componentBytes(enc >>> 4);
    }

    private long createPipeline(VkProgram p, PipeKey key) {
        net.openvoxel.engine.rendering.RenderStats.log("PIPELINE-CREATED attribs="
                + java.util.Arrays.toString(key.attribs) + " lines=" + key.lines
                + " blend=" + key.blend + " depthTest=" + key.depthTest
                + " depthWrite=" + key.depthWrite + " lequal=" + key.lequal
                + " cull=" + key.cull + " poly=" + key.polyOn + "/" + key.polyUnits);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT).module(p.vsModule)
                    .pName(stack.UTF8("main"));
            stages.get(1).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(p.fsModule)
                    .pName(stack.UTF8("main"));
            int stride = 0;
            for (int a : key.attribs) stride += attribBytes(a);
            VkVertexInputBindingDescription.Buffer bindDescs = VkVertexInputBindingDescription.calloc(1, stack);
            bindDescs.get(0).binding(0).stride(stride)
                    .inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
            VkVertexInputAttributeDescription.Buffer attribs =
                    VkVertexInputAttributeDescription.calloc(key.attribs.length, stack);
            int off = 0;
            for (int i = 0; i < key.attribs.length; i++) {
                attribs.get(i).binding(0).location(i)
                        .format(attribFormat(key.attribs[i])).offset(off);
                off += attribBytes(key.attribs[i]);
            }
            VkPipelineVertexInputStateCreateInfo vertexInput =
                    VkPipelineVertexInputStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                            .pVertexBindingDescriptions(bindDescs)
                            .pVertexAttributeDescriptions(attribs);
            VkPipelineInputAssemblyStateCreateInfo ia =
                    VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                            .topology(key.lines ? VK_PRIMITIVE_TOPOLOGY_LINE_LIST
                                                : VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            VkPipelineViewportStateCreateInfo vs =
                    VkPipelineViewportStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                            .viewportCount(1).scissorCount(1);
            VkPipelineRasterizationStateCreateInfo rs =
                    VkPipelineRasterizationStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                            .depthClampEnable(false).rasterizerDiscardEnable(false)
                            .polygonMode(VK_POLYGON_MODE_FILL)
                            .cullMode(key.cull ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE)
                            // Mesh geometry is CCW-outward (GL's front face). The negative
                            // viewport height keeps NDC y-up, so the winding in framebuffer
                            // coordinates is NOT flipped: front stays counter-clockwise.
                            // (CLOCKWISE here culls the front faces - the world renders
                            // inside-out, which is what happened when culling got turned on.)
                            .frontFace(key.shadow ? VK_FRONT_FACE_CLOCKWISE : VK_FRONT_FACE_COUNTER_CLOCKWISE)
                            .lineWidth(1f)
                            .depthBiasEnable(key.polyOn && !key.lines) // GL POLYGON_OFFSET_FILL is fill-only
                            .depthBiasConstantFactor(key.polyUnits)
                            .depthBiasSlopeFactor(key.polyUnits);
            VkPipelineMultisampleStateCreateInfo ms =
                    VkPipelineMultisampleStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                            .rasterizationSamples(key.shadow ? VK_SAMPLE_COUNT_1_BIT : samples);
            VkPipelineDepthStencilStateCreateInfo ds =
                    VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                            .depthTestEnable(key.depthTest).depthWriteEnable(key.depthWrite)
                            .depthCompareOp(key.lequal ? VK_COMPARE_OP_LESS_OR_EQUAL : VK_COMPARE_OP_LESS)
                            .depthBoundsTestEnable(false).stencilTestEnable(false)
                            .minDepthBounds(0f).maxDepthBounds(1f);
            VkPipelineColorBlendAttachmentState.Buffer cba =
                    VkPipelineColorBlendAttachmentState.calloc(1, stack);
            cba.get(0).blendEnable(key.blend)
                    .srcColorBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA)
                    .dstColorBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .colorBlendOp(VK_BLEND_OP_ADD)
                    .srcAlphaBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA)
                    .dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .alphaBlendOp(VK_BLEND_OP_ADD)
                    .colorWriteMask(0xF);
            VkPipelineColorBlendStateCreateInfo cb =
                    VkPipelineColorBlendStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                            .logicOpEnable(false);
            if (!key.shadow) cb.attachmentCount(1).pAttachments(cba);
            VkPipelineDynamicStateCreateInfo dyn =
                    VkPipelineDynamicStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                            .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            VkGraphicsPipelineCreateInfo gpi = VkGraphicsPipelineCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(ia)
                    .pViewportState(vs)
                    .pRasterizationState(rs)
                    .pMultisampleState(ms)
                    .pDepthStencilState(ds)
                    .pColorBlendState(cb)
                    .pDynamicState(dyn)
                    .layout(p.pipelineLayout)
                    .renderPass(key.shadow ? shadowPass : passFull)
                    .subpass(0);
            VkGraphicsPipelineCreateInfo.Buffer bufs = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            bufs.put(0, gpi); // indexed put: put(gpi) would advance position,
                              // leaving remaining()==0 → driver creates ZERO
                              // pipelines and we'd bind a garbage handle
            LongBuffer pp = stack.mallocLong(1);
            check(vkCreateGraphicsPipelines(device, 0L, bufs, null, pp), "vkCreateGraphicsPipelines");
            long pipeline = pp.get(0);
            p.pipelines.put(key, pipeline);
            return pipeline;
        }
    }
    @Override
    public String backendName() { return "Vulkan"; }

    @Override
    public String deviceName() { return deviceName; }

    @Override
    public void dispose() {
        if (disposed || device == null) return;
        disposed = true;
        try {
            vkDeviceWaitIdle(device);
        } catch (Throwable ignored) {
        }
        for (VkMesh m : liveMeshes) {
            for (int s = 0; s < FRAMES; s++) {
                // Static meshes share one buffer across slots - destroy once.
                if (m.buffers[s] != 0 && (s == 0 || m.buffers[s] != m.buffers[0])) {
                    vkDestroyBuffer(device, m.buffers[s], null);
                    vkFreeMemory(device, m.memory[s], null);
                }
            }
        }
        liveMeshes.clear();
        pendingCopies.clear();
        for (ArrayDeque<long[]> q : vertBufCache.values()) {
            for (long[] e : q) { vkDestroyBuffer(device, e[0], null); vkFreeMemory(device, e[1], null); }
        }
        vertBufCache.clear();
        for (ArrayDeque<long[]> q : idxBufCache.values()) {
            for (long[] e : q) { vkDestroyBuffer(device, e[0], null); vkFreeMemory(device, e[1], null); }
        }
        idxBufCache.clear();
        for (int s = 0; s < FRAMES; s++) {
            if (upStageBuf[s] != 0) {
                vkDestroyBuffer(device, upStageBuf[s], null);
                vkFreeMemory(device, upStageMem[s], null);
                upStageBuf[s] = 0;
            }
            if (flushFence[s] != 0) {
                vkDestroyFence(device, flushFence[s], null);
                flushFence[s] = 0;
            }
        }
        for (int s = 0; s < FRAMES; s++) {
            if (arenaBuf[s] != 0) {
                vkDestroyBuffer(device, arenaBuf[s], null);
                vkFreeMemory(device, arenaMem[s], null);
                arenaBuf[s] = 0;
            }
        }
        for (VkTexture t : textures.values()) {
            freeDescriptorSet(t.pool, t.set);
            vkDestroyImageView(device, t.view, null);
            vkDestroyImage(device, t.image, null);
            vkFreeMemory(device, t.memory, null);
        }
        textures.clear();
        for (VkProgram p : programs) {
            for (long pipe : p.pipelines.values()) vkDestroyPipeline(device, pipe, null);
            vkDestroyPipelineLayout(device, p.pipelineLayout, null);
            vkDestroyShaderModule(device, p.vsModule, null);
            vkDestroyShaderModule(device, p.fsModule, null);
            if (p.hasUbo) {
                for (int s = 0; s < FRAMES; s++) {
                    freeDescriptorSet(p.uboSetPool[s], p.uboSet[s]);
                    vkDestroyBuffer(device, p.uboBuffer[s], null);
                    vkFreeMemory(device, p.uboMemory[s], null);
                }
            }
        }
        programs.clear();
        for (ShadowTarget old : retiredShadowTargets) destroyShadowTarget(old);
        retiredShadowTargets.clear();
        destroyShadowTarget(shadowTarget);
        destroyShadowTarget(shadowFallback);
        if (shadowSampler != 0) vkDestroySampler(device, shadowSampler, null);
        if (shadowPass != 0) vkDestroyRenderPass(device, shadowPass, null);
        for (DescPool dp : descPools) vkDestroyDescriptorPool(device, dp.handle, null);
        descPools.clear();
        vkDestroyDescriptorSetLayout(device, uboLayout, null);
        vkDestroyDescriptorSetLayout(device, samplerLayout, null);
        vkDestroySampler(device, samplerNearest, null);
        vkDestroySampler(device, samplerLinear, null);
        vkDestroySampler(device, samplerBlocks, null);
        destroySwapchainObjects();
        vkDestroyRenderPass(device, passFull, null);
        vkDestroyRenderPass(device, passResume, null);
        for (int i = 0; i < FRAMES; i++) {
            vkDestroySemaphore(device, imageAvailable[i], null);
            vkDestroyFence(device, fences[i], null);
        }
        vkDestroyCommandPool(device, commandPool, null);
        MemoryUtil.memFree(pSet1);
        MemoryUtil.memFree(pSet2);
        MemoryUtil.memFree(pOff1);
        MemoryUtil.memFree(pVb1);
        MemoryUtil.memFree(pVbOff1);
        MemoryUtil.memFree(pFence1);
        MemoryUtil.memFree(pImageIdx1);
        vkDestroyDevice(device, null);
        KHRSurface.vkDestroySurfaceKHR(instance, surface, null);
        vkDestroyInstance(instance, null);
        instance = null;
    }
}
