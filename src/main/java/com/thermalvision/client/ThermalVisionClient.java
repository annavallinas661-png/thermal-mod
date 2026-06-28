package com.thermalvision.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.thermalvision.ThermalVisionMod;
import net.minecraft.world.level.Level;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端核心：视觉模式切换、按键绑定、事件处理
 * Client core: vision mode toggling, keybind, event handling.
 *
 * X 键切换，优先级 热成像 > 夜视仪，背包中无设备则无反应。
 * X key toggles; priority: Thermal > NVG. No device in inventory = no action.
 */
public class ThermalVisionClient {

    public enum VisionMode { OFF, THERMAL, NIGHTVISION }

    private static VisionMode mode = VisionMode.OFF;
    public static boolean renderingWorld = false;
    static KeyMapping key;

    // 网格染绿开关：控制 Embeddium appender 是否把热源方块染绿。与 mode 分离，
    // 是为了正确处理关闭：关闭时立刻设 false（触发的重建产生正常网格，不再是绿色），
    // 但 mode 保持 THERMAL 几帧让全屏着色器把"还没重建完的残留绿色"转成白色，避免一闪。
    // 若关闭仍用 mode 判断，重建会又染一次绿，导致绿色永久残留。
    // Mesh-tint switch: whether the Embeddium appender tints heat blocks green. Separate
    // from mode so close works: set false immediately on close (rebuild produces NORMAL
    // meshes), while mode stays THERMAL a few frames so the post-shader converts residual
    // green to white. If close used mode, rebuild would re-tint green and leave it stuck.
    private static boolean meshTintActive = false;

    // 延迟关闭倒计时 / deferred-close countdown
    private static int pendingCloseFrames = 0;

    public static boolean isActive() { return mode == VisionMode.THERMAL; }
    public static boolean isNightVisionActive() { return mode == VisionMode.NIGHTVISION; }
    public static boolean isAnyActive() { return mode != VisionMode.OFF; }
    public static VisionMode getMode() { return mode; }

    /** Embeddium appender 是否应染绿（关闭时立即关，避免重建又染绿）
     *  whether the appender should tint green (turned off immediately on close) */
    public static boolean isMeshTintActive() { return meshTintActive; }

    /**
     * 每渲染帧调用：推进延迟关闭。倒计时结束时真正关闭热成像。
     * Called each render frame: advances the deferred close. Actually turns thermal off when done.
     */
    public static void tickPendingClose() {
        if (pendingCloseFrames > 0) {
            pendingCloseFrames--;
            if (pendingCloseFrames == 0) {
                mode = VisionMode.OFF;
                HeatMap.clear();
            }
        }
    }

    private static boolean hasThermalGoggles(LocalPlayer player) {
        if (player == null) return false;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(ThermalVisionMod.THERMAL_GOGGLES.get())) return true;
        }
        return false;
    }

    private static boolean hasNightVisionGoggles(LocalPlayer player) {
        if (player == null) return false;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(ThermalVisionMod.NIGHT_VISION_GOGGLES.get())) return true;
        }
        return false;
    }

    // === MOD BUS 事件（注册阶段）/ MOD BUS events (registration phase) ===
    @Mod.EventBusSubscriber(modid = ThermalVisionMod.MOD_ID,
            bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class ModEvents {

        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            key = new KeyMapping(
                    "key.thermalvision.toggle",
                    InputConstants.Type.KEYSYM,
                    GLFW.GLFW_KEY_X,
                    "category.thermalvision");
            event.register(key);
        }

        @SubscribeEvent
        public static void onClientSetup(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) {
            // 检测 Embeddium 并注册区块网格热源集成（没装则降级到标记）
            // Detect Embeddium and register chunk-mesh heat integration (fallback to markers if absent)
            event.enqueueWork(EmbeddiumHeatHook::init);
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        @SubscribeEvent
        public static void onAddLayers(EntityRenderersEvent.AddLayers event) {
            // 为所有 LivingEntity 渲染器添加热成像层
            // Add thermal layer to all LivingEntity renderers
            for (EntityType type : ForgeRegistries.ENTITY_TYPES) {
                EntityRenderer renderer = event.getRenderer(type);
                if (renderer instanceof LivingEntityRenderer living) {
                    living.addLayer(new ThermalFeatureRenderer(living));
                }
            }
            for (String skin : event.getSkins()) {
                LivingEntityRenderer playerRenderer = event.getSkin(skin);
                if (playerRenderer != null) {
                    playerRenderer.addLayer(new ThermalFeatureRenderer(playerRenderer));
                }
            }
        }
    }

    // === FORGE BUS 事件（运行时）/ FORGE BUS events (runtime) ===
    @Mod.EventBusSubscriber(modid = ThermalVisionMod.MOD_ID,
            bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static class ForgeEvents {

        /**
         * 标记玩家周围一定范围的区块 section 为"脏"，触发重新网格化，
         * 让热源方块的染绿状态更新（开/关热成像时调用）。
         * 用 setSectionDirty（与放/破方块相同的触发机制）而非 allChanged()，
         * 只重建附近区块而非全世界，避免明显卡顿。
         * 只在 Embeddium 在场时需要——降级标记方案每帧实时绘制。
         *
         * Marks chunk sections near the player dirty to trigger re-meshing, so heat-block
         * green tint updates on toggle. Uses setSectionDirty (same trigger as block
         * place/break) instead of allChanged(), rebuilding only nearby chunks — not the
         * whole world — to avoid a noticeable hitch. Only needed with Embeddium.
         */
        private static void rebuildChunksForHeat() {
            if (!EmbeddiumHeatHook.isEmbeddiumPresent()) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.levelRenderer == null || mc.player == null) return;

            // 玩家所在 section 坐标（方块坐标 >> 4）/ player's section coords (block >> 4)
            int csx = mc.player.blockPosition().getX() >> 4;
            int csy = mc.player.blockPosition().getY() >> 4;
            int csz = mc.player.blockPosition().getZ() >> 4;

            // 水平半径 8 section(≈128格)，垂直 ±4 section / horizontal radius 8 sections, vertical ±4
            int rH = 8, rV = 4;
            for (int dx = -rH; dx <= rH; dx++) {
                for (int dz = -rH; dz <= rH; dz++) {
                    for (int dy = -rV; dy <= rV; dy++) {
                        mc.levelRenderer.setSectionDirty(csx + dx, csy + dy, csz + dz);
                    }
                }
            }
        }

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            Minecraft mc = Minecraft.getInstance();

            while (key != null && key.consumeClick()) {
                if (mode != VisionMode.OFF) {
                    // 关闭 / Turn OFF
                    VisionMode was = mode;
                    if (was == VisionMode.THERMAL) {
                        EnvironmentState.reset();
                        // 关键：先关闭染绿开关，再触发重建——这样重建产生的是正常网格（不绿）。
                        // mode 仍保持 THERMAL，让着色器在倒计时期间把残留绿色转白。
                        // Key: turn off green-tint FIRST, then rebuild — so rebuilt meshes are
                        // normal (not green). mode stays THERMAL so the shader converts residual green.
                        meshTintActive = false;
                        rebuildChunksForHeat();
                        if (EmbeddiumHeatHook.isEmbeddiumPresent()) {
                            // 延迟关闭：保持热成像状态 8 帧，等绿网格被刷掉再真正关，避免绿色一闪
                            // Defer close: keep thermal 8 frames until green meshes are gone, avoid flash
                            pendingCloseFrames = 8;
                        } else {
                            // 无 Embeddium：立即关闭（降级标记每帧绘制，不会残留）
                            // No Embeddium: close immediately (per-frame markers leave nothing behind)
                            mode = VisionMode.OFF;
                            HeatMap.clear();
                        }
                    } else {
                        mode = VisionMode.OFF;
                    }
                    if (mc.player != null)
                        mc.player.displayClientMessage(Component.literal(
                                was == VisionMode.THERMAL
                                        ? "§c[Thermal] OFF"
                                        : "§c[NVG] OFF"), true);
                } else {
                    // 开启（热成像优先）/ Turn ON (thermal priority)
                    if (hasThermalGoggles(mc.player)) {
                        mode = VisionMode.THERMAL;
                        meshTintActive = true;       // 开启染绿 / enable green tint
                        pendingCloseFrames = 0;      // 取消任何待关闭 / cancel any pending close
                        // 立即采样环境，避免开启瞬间用默认值（晴天平原）渲染
                        // Sample environment immediately so the first frame isn't stale (clear/plains)
                        EnvironmentState.reset();
                        EnvironmentState.tick();
                        // 立即扫描热源方块，确保重建区块时 sources 已填充
                        // Scan heat sources now so they're populated before chunk rebuild
                        if (mc.level != null && mc.player != null)
                            HeatMap.tick(mc.level, mc.player);
                        // 重建区块：让已存在的热源方块（如已插好的火把）立刻染绿
                        // Rebuild chunks so existing heat blocks (e.g. already-placed torches) tint green now
                        rebuildChunksForHeat();
                        // 清空粒子 / Clear particles
                        ((com.thermalvision.client.mixin.ParticleEngineAccessor) mc.particleEngine)
                                .thermalvision$clearParticles();
                        if (mc.player != null)
                            mc.player.displayClientMessage(
                                    Component.literal("§a[Thermal] ON"), true);
                    } else if (hasNightVisionGoggles(mc.player)) {
                        mode = VisionMode.NIGHTVISION;
                        if (mc.player != null)
                            mc.player.displayClientMessage(
                                    Component.literal("§a[NVG] ON"), true);
                    }
                }
            }

            // 设备移出背包自动关闭 / Auto-off when device removed from inventory
            if (mode == VisionMode.THERMAL && !hasThermalGoggles(mc.player)) {
                // 同样先关染绿再重建，避免绿色残留 / turn off tint before rebuild to avoid stuck green
                meshTintActive = false;
                rebuildChunksForHeat();
                mode = VisionMode.OFF;
                pendingCloseFrames = 0;
                HeatMap.clear();
            }
            if (mode == VisionMode.NIGHTVISION && !hasNightVisionGoggles(mc.player)) {
                mode = VisionMode.OFF;
            }

            // 仅热成像激活时 tick 热力图 + 环境状态
            // Only tick heat map + environment state when thermal is active
            if (mode == VisionMode.THERMAL && mc.level != null && mc.player != null) {
                HeatMap.tick(mc.level, mc.player);
                EnvironmentState.tick();
            }
        }

        @SubscribeEvent
        public static void onRenderLevel(RenderLevelStageEvent event) {
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
                HeatRenderer.render(event.getPoseStack(), event.getCamera());
            }
        }
    }
}
