package com.thermalvision.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.thermalvision.client.ItemRenderState;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * 包装 MultiBufferSource，将顶点颜色替换为绿色热标记
 * Wraps MultiBufferSource, overriding vertex colors to green thermal markers.
 *
 * 两种模式 / Two modes:
 *   filterNonBody=false: 全部变绿（ArmorLayerMixin 用）/ All green (for ArmorLayerMixin)
 *   filterNonBody=true:  建模变绿，物品走原始渲染（YSM 兼容）/ Body green, items passthrough (YSM compat)
 */
public class ThermalBufferSource implements MultiBufferSource {

    private final MultiBufferSource delegate;
    private final float heat;
    private final boolean filterNonBody;

    public ThermalBufferSource(MultiBufferSource delegate, float heat) {
        this(delegate, heat, false);
    }

    public ThermalBufferSource(MultiBufferSource delegate, float heat, boolean filterNonBody) {
        this.delegate = delegate;
        this.heat = heat;
        this.filterNonBody = filterNonBody;
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        String name = renderType.toString();

        // 丢弃阴影 / Discard shadow
        if (name.contains("shadow")) {
            return NoOpVertexConsumer.INSTANCE;
        }

        // 文字/名字标签：顶点格式没有法线，放行原始渲染（不染绿、不崩）。
        // Text/name tags: vertex format has no normal → pass through (no tint, no crash).
        var elements = renderType.format().getElements();
        boolean hasNormal = elements.contains(com.mojang.blaze3d.vertex.DefaultVertexFormat.ELEMENT_NORMAL);
        if (!hasNormal) {
            return delegate.getBuffer(renderType);
        }

        if (filterNonBody) {
            // 手持物（2D 物品 / 3D 方块 / 盾牌等）：渲染期间计数器 >0，放行原始渲染。
            // Held items (2D / 3D blocks / shields): counter > 0 during their render → pass through.
            if (ItemRenderState.rendering()) {
                return delegate.getBuffer(renderType);
            }
            // vanilla 实体：自定义着色器（alpha 裁形 + 纯绿）。关键修正——
            // 用【该渲染层自己的纹理】做 alpha，而不是全局 currentTexture。
            // 村民的外袍是单独一层、用袍子纹理；若用主纹理 alpha 去裁袍子几何，会因纹理不一致
            // 把袍子裁掉（漏白→显示成灰）。从 renderType.toString() 解析出本层纹理即可各自正确。
            // Vanilla entities: custom shader (alpha-cutout + green). KEY FIX — use THIS layer's
            // OWN texture for alpha, not the global currentTexture. The villager robe is a
            // separate layer with the robe texture; using the body texture's alpha to cut the
            // robe geometry discards it (→ gray). Parse this layer's texture from toString.
            boolean vanillaTexture = name.contains("minecraft:textures");
            if (vanillaTexture
                    && renderType.format() == com.mojang.blaze3d.vertex.DefaultVertexFormat.NEW_ENTITY) {
                ResourceLocation tex = parseTexture(name);
                if (tex != null) {
                    VertexConsumer original = delegate.getBuffer(ThermalRenderType.getThermalEntity(tex));
                    return new ThermalVertexConsumer(original, heat);
                }
            }
            // YSM 等模型：白色纹理层纯绿，不依赖纹理 alpha/RGB，整模型完整变白。
            // YSM/other: white-texture pure green, no alpha/RGB dependency, whole model fully white.
            VertexConsumer original = delegate.getBuffer(ThermalRenderType.getThermalLayer());
            return new ThermalVertexConsumer(original, heat);
        }

        // 默认模式（盔甲层）：白色纹理纯绿 / Default (armor): white-texture pure green
        VertexConsumer original = delegate.getBuffer(ThermalRenderType.getThermalLayer());
        return new ThermalVertexConsumer(original, heat);
    }

    // 从 RenderType.toString() 里解析出 minecraft: 命名空间的纹理路径。
    // 1.20.1 的 toString 形如 ...TextureStateShard[Optional[minecraft:textures/.../x.png]]...
    // 解析失败返回 null（调用方会退回白纹理纯绿，安全）。
    // Parse a minecraft: texture ResourceLocation from a RenderType.toString().
    // 1.20.1 format: ...TextureStateShard[Optional[minecraft:textures/.../x.png]]...
    // Returns null on failure (caller falls back to white-texture green, safe).
    private static ResourceLocation parseTexture(String renderTypeName) {
        int key = renderTypeName.indexOf("minecraft:textures/");
        if (key < 0) return null;
        int end = renderTypeName.indexOf(".png", key);
        if (end < 0) return null;
        String full = renderTypeName.substring(key, end + 4);   // minecraft:textures/.../x.png
        int colon = full.indexOf(':');
        try {
            return new ResourceLocation(full.substring(0, colon), full.substring(colon + 1));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 空 VertexConsumer，丢弃所有顶点数据
     * No-op VertexConsumer that discards all vertex data.
     */
    enum NoOpVertexConsumer implements VertexConsumer {
        INSTANCE;

        @Override public VertexConsumer vertex(double x, double y, double z) { return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer uv(float u, float v) { return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { return this; }
        @Override public void endVertex() {}
        @Override public void defaultColor(int r, int g, int b, int a) {}
        @Override public void unsetDefaultColor() {}
        @Override public void vertex(float x, float y, float z,
                                     float r, float g, float b, float a,
                                     float texU, float texV, int overlayUV, int lightmapUV,
                                     float nx, float ny, float nz) {}
    }
}
