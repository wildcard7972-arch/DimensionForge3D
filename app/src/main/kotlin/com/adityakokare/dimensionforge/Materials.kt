package com.adityakokare.dimensionforge

import com.google.android.filament.Engine
import com.google.android.filament.Material
import com.google.android.filament.filamat.MaterialBuilder

/**
 * The one custom material: metallic/roughness PBR whose direct lighting can blend in wrapped
 * "subsurface" light and cel bands. It is compiled on the device when first needed.
 */
object SurfaceMaterial {
    private val FLOATS = listOf("roughness", "metallic", "sss", "toon", "toonSteps", "rim", "hasBase", "hasNormal", "hasRough", "hasMetal")
    val MAPS = listOf("baseMap", "normalMap", "roughMap", "metalMap")

    private const val CODE = """
        void material(inout MaterialInputs material) {
            vec2 uv = getUV0();
            material.normal = materialParams.hasNormal > 0.5
                ? texture(materialParams_normalMap, uv).xyz * 2.0 - 1.0
                : vec3(0.0, 0.0, 1.0);
            prepareMaterial(material);
            material.baseColor.rgb = materialParams.baseColor;
            if (materialParams.hasBase > 0.5) material.baseColor.rgb *= texture(materialParams_baseMap, uv).rgb;
            material.roughness = materialParams.roughness;
            if (materialParams.hasRough > 0.5) material.roughness *= texture(materialParams_roughMap, uv).g;
            material.metallic = materialParams.metallic;
            if (materialParams.hasMetal > 0.5) material.metallic *= texture(materialParams_metalMap, uv).b;
        }

        vec3 surfaceShading(const MaterialInputs materialInputs,
                const ShadingData shadingData, const LightData lightData) {
            vec3 n = getWorldNormalVector();
            vec3 v = getWorldViewVector();
            vec3 l = lightData.l;
            vec3 h = normalize(v + l);
            float rawNoL = dot(n, l);
            float NoL = clamp(rawNoL, 0.0, 1.0);
            float NoV = clamp(dot(n, v), 0.0001, 1.0);
            float NoH = clamp(dot(n, h), 0.0, 1.0);
            float LoH = clamp(dot(l, h), 0.0, 1.0);
            float a = max(shadingData.roughness, 0.045);
            float a2 = a * a;
            float d = NoH * NoH * (a2 - 1.0) + 1.0;
            float D = a2 / (3.14159265 * d * d);
            float V = 0.5 / max(NoL * sqrt(NoV * NoV * (1.0 - a2) + a2)
                    + NoV * sqrt(NoL * NoL * (1.0 - a2) + a2), 0.00001);
            vec3 F = shadingData.f0 + (vec3(1.0) - shadingData.f0) * pow(1.0 - LoH, 5.0);

            float wrap = materialParams.sss * 0.5;
            float diffuse = clamp((rawNoL + wrap) / ((1.0 + wrap) * (1.0 + wrap)), 0.0, 1.0);
            float steps = materialParams.toonSteps;
            diffuse = mix(diffuse, ceil(diffuse * steps) / steps, materialParams.toon);
            vec3 scatter = materialParams.sssColor * materialParams.sss
                    * clamp(wrap + 0.1 - abs(rawNoL), 0.0, 1.0);
            float rim = pow(1.0 - NoV, 3.0) * materialParams.rim * NoL;

            vec3 color = (shadingData.diffuseColor * (vec3(diffuse) + scatter) + vec3(rim)) / 3.14159265
                    + D * V * F * NoL;
            return color * lightData.colorIntensity.rgb
                    * (lightData.colorIntensity.w * lightData.attenuation * lightData.visibility);
        }
    """

    fun build(engine: Engine): Material {
        MaterialBuilder.init()
        val builder = MaterialBuilder()
            .name("df_surface")
            .shading(MaterialBuilder.Shading.LIT)
            .customSurfaceShading(true)
            .require(MaterialBuilder.VertexAttribute.UV0)
            .doubleSided(true)
            .flipUV(false)
            .uniformParameter(MaterialBuilder.UniformType.FLOAT3, "baseColor")
            .uniformParameter(MaterialBuilder.UniformType.FLOAT3, "sssColor")
        FLOATS.forEach { builder.uniformParameter(MaterialBuilder.UniformType.FLOAT, it) }
        MAPS.forEach {
            builder.samplerParameter(MaterialBuilder.SamplerType.SAMPLER_2D, MaterialBuilder.SamplerFormat.FLOAT,
                MaterialBuilder.ParameterPrecision.DEFAULT, it)
        }
        val result = builder.material(CODE)
            .platform(MaterialBuilder.Platform.MOBILE)
            .targetApi(MaterialBuilder.TargetApi.OPENGL)
            .build()
        check(result.isValid) { "Surface material failed to compile (see logcat tag 'Filament')" }
        val buffer = result.buffer
        return Material.Builder().payload(buffer, buffer.remaining()).build(engine)
    }
}
