package com.thermalvision.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * 热成像专用 RenderType / Custom RenderType for thermal overlay
 *
 * 关键属性 / Key properties:
 *   1. ENTITY_TRANSLUCENT_EMISSIVE — 自发光，无方向光照 / Emissive, no directional lighting
 *   2. VIEW_OFFSET_Z_LAYERING — 深度偏移防 Z-fighting / Depth offset to prevent Z-fighting
 *   3. NO_CULL — 双面渲染，无缺面 / Double-sided, no missing faces
 */
public class ThermalRenderType extends RenderType {

    // 继承 RenderType 所需的虚拟构造函数 / Dummy constructor required for extending RenderType
    private ThermalRenderType() {
        super("thermalvision_dummy", DefaultVertexFormat.POSITION,
                VertexFormat.Mode.QUADS, 0, false, false, () -> {}, () -> {});
    }

    private static final ResourceLocation WHITE_TEXTURE =
            new ResourceLocation("thermalvision", "textures/entity/white.png");

    private static final RenderType THERMAL_LAYER = create(
            "thermalvision_thermal",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            256,
            false, true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new RenderStateShard.TextureStateShard(WHITE_TEXTURE, false, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setLightmapState(LIGHTMAP)
                    .setOverlayState(OVERLAY)
                    .setLayeringState(VIEW_OFFSET_Z_LAYERING)
                    .createCompositeState(false)
    );

    public static RenderType getThermalLayer() {
        return THERMAL_LAYER;
    }

    // 着色器供应器：返回我们的自定义着色器；万一未加载（null），退回 vanilla 的
    // entity cutout 着色器兜底，确保供应器永不返回 null → Oculus 批量渲染不会 NPE 崩溃。
    // Shader supplier: returns our custom shader; if it failed to load (null), falls back
    // to vanilla's entity cutout shader, so the supplier NEVER returns null → no NPE crash
    // in Oculus's batched entity rendering.
    private static final RenderStateShard.ShaderStateShard THERMAL_ENTITY_SHADER =
            new RenderStateShard.ShaderStateShard(() -> {
                net.minecraft.client.renderer.ShaderInstance s = ThermalShaders.getThermalEntityShader();
                return s != null ? s
                        : net.minecraft.client.renderer.GameRenderer.getRendertypeEntityCutoutShader();
            });

    // 按实体真实纹理缓存渲染层 / per-texture render layer cache
    private static final java.util.Map<ResourceLocation, RenderType> TEX_LAYERS =
            new java.util.HashMap<>();

    /**
     * 用实体真实纹理 + 自定义热成像着色器的渲染层。着色器只用纹理 alpha 裁形状、
     * 输出纯绿（无视 RGB）：形状正确、动物无花色、不可被皮肤绕过。
     * Per-texture layer: entity's real texture + thermal shader (alpha cutout, pure green).
     */
    public static RenderType getThermalEntity(ResourceLocation texture) {
        return TEX_LAYERS.computeIfAbsent(texture, tex -> create(
                "thermalvision_entity",
                DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS,
                256,
                false, true,
                CompositeState.builder()
                        .setShaderState(THERMAL_ENTITY_SHADER)
                        .setTextureState(new RenderStateShard.TextureStateShard(tex, false, false))
                        .setTransparencyState(NO_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .setLightmapState(LIGHTMAP)
                        .setOverlayState(OVERLAY)
                        .createCompositeState(false)
        ));
    }
}
