package com.thermalvision.client;

import com.thermalvision.ThermalVisionMod;
import net.minecraftforge.fml.ModList;

/**
 * Embeddium 软依赖隔离层 / Embeddium soft-dependency isolation.
 *
 * 关键：先用 ModList 检测 Embeddium 是否加载，确认后才调用引用 org.embeddedt.* 的代码。
 * 由于 JVM 在首次执行到某方法时才会链接其引用的类，把对 Embeddium API 的引用关在
 * ThermalChunkMeshAppender 里、只在检测通过后调用，就能保证没装 Embeddium 时
 * 这些类永远不被加载，mod 不会因 NoClassDefFoundError 崩溃。
 *
 * Key: check Embeddium presence via ModList FIRST, then call code referencing
 * org.embeddedt.* only if present. Since the JVM links a method's referenced classes
 * lazily on first execution, keeping Embeddium API references inside
 * ThermalChunkMeshAppender and calling it only after the check guarantees those
 * classes are never loaded when Embeddium is absent — no NoClassDefFoundError.
 */
public final class EmbeddiumHeatHook {

    private static boolean embeddiumPresent = false;
    private static boolean initialized = false;

    /** 是否检测到 Embeddium / whether Embeddium was detected */
    public static boolean isEmbeddiumPresent() {
        return embeddiumPresent;
    }

    /**
     * 客户端启动时调用一次 / called once on client setup.
     * 检测 Embeddium，若存在则注册区块网格集成。
     * Detects Embeddium; if present, registers the chunk-mesh integration.
     */
    public static void init() {
        if (initialized) return;
        initialized = true;

        embeddiumPresent = ModList.get().isLoaded("embeddium");
        if (!embeddiumPresent) {
            ThermalVisionMod.LOGGER.info("[ThermalVision] Embeddium not found — using fallback block-heat markers.");
            return;
        }

        try {
            // 只有此刻（确认 Embeddium 存在后）才触碰引用 Embeddium 类的代码
            // Only now (Embeddium confirmed) do we touch code referencing Embeddium classes
            com.thermalvision.client.embeddium.ThermalChunkMeshAppender.register();
            ThermalVisionMod.LOGGER.info("[ThermalVision] Embeddium detected — real-shape heat-source rendering enabled.");
        } catch (Throwable t) {
            embeddiumPresent = false;
            ThermalVisionMod.LOGGER.error("[ThermalVision] Failed to hook Embeddium, falling back to markers.", t);
        }
    }

    private EmbeddiumHeatHook() {}
}
