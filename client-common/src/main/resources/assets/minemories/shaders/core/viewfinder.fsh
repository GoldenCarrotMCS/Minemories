#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Scene;
uniform sampler2D SceneDepth;
layout(std140) uniform ViewfinderConfig {
    vec4 Exposure; // linear gain, R, B, peaking enabled
    vec4 Depth;    // raw depth -> diopters: scale, offset, near limit, focus
    vec4 Lens;     // pixels/diopter, radius limit, filter, stock
    vec4 Peak;     // acceptable diopters and radius, contrast ramp
    vec4 Viewport; // normalized origin and extent of the LCD, or full EVF
    vec4 Sensor;   // highlight shoulder, falloff, cropped width and height
};
layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

const vec3 LUMA = vec3(0.213, 0.715, 0.072);
const vec2 DISK[12] = vec2[12](
    vec2(0.36, 0.15), vec2(-0.15, 0.36), vec2(-0.36, -0.15), vec2(0.15, -0.36),
    vec2(0.96, 0.0), vec2(0.60, 0.60), vec2(0.0, 0.96), vec2(-0.60, 0.60),
    vec2(-0.96, 0.0), vec2(-0.60, -0.60), vec2(0.0, -0.96), vec2(0.60, -0.60));

float diopters(vec2 uv) {
    float raw = textureLod(SceneDepth, uv, 0.0).r;
    return raw > 0.0 ? max(raw * Depth.x + Depth.y, 0.0) : 0.0;
}

vec3 develop(vec3 rgb, vec2 center) {
    vec3 linear = mix(pow((rgb + 0.055) / 1.055, vec3(2.4)), rgb / 12.92,
                      lessThanEqual(rgb, vec3(0.04045))) * Exposure.x * vec3(Exposure.y, 1.0, Exposure.z);
    float brightest = max(max(linear.r, linear.g), linear.b);
    if (brightest > 0.65 && Sensor.x > 0.0) {
        float excess = brightest - 0.65;
        linear *= (0.65 + excess / (1.0 + Sensor.x * excess)) / brightest;
    }
    vec3 c = mix(1.055 * pow(linear, vec3(1.0 / 2.4)) - 0.055, linear * 12.92,
                 lessThanEqual(linear, vec3(0.0031308)));
    // PhotoProfile.Lens and FilmStock, in normalized sRGB.
    float gray = dot(c, LUMA);
    if (Lens.z == 1.0) c = c * vec3(1.06, 0.99, 0.80) + vec3(9, 4, 6) / 255.0;
    else if (Lens.z == 2.0) c = vec3((gray - 115.0/255.0) * 1.22 + 115.0/255.0);
    else if (Lens.z == 3.0) c = c * vec3(0.91, 1.06, 1.05) + vec3(-5, 0, 9) / 255.0;
    else if (Lens.z == 4.0) c = c * vec3(0.61, 0.62, 0.56) + gray * vec3(0.20, 0.18, 0.15)
                                  + vec3(36, 27, 33) / 255.0;
    if (Lens.w == 1.0) c += (c - dot(c, vec3(1.0/3.0))) * vec3(0.14, 0.18, 0.22) + vec3(0, 0, 4) / 255.0;
    else if (Lens.w == 2.0) c = c * vec3(0.95, 0.93, 0.88) + vec3(16, 12, 11) / 255.0;
    else if (Lens.w == 3.0) c = vec3((dot(c, vec3(0.28, 0.62, 0.10)) - 112.0/255.0) * 1.15 + 112.0/255.0);
    vec2 offset = clamp((center * 2.0 - 1.0) / Sensor.zw, -1.0, 1.0);
    float r2 = dot(offset, offset);
    return clamp(c * (1.0 - Sensor.y * r2 * r2), 0.0, 1.0);
}

void main() {
    // screenquad 的 +Y 指向裁剪空间上方。标定目标不采样世界画面。
    if (Exposure.x < -1.5) {
        fragColor = vec4(step(0.5, texCoord.y), step(0.5, texCoord.x), 0.0, 1.0);
        return;
    }
    vec2 center = (texCoord - Viewport.xy) / Viewport.zw;
    if (any(lessThan(center, vec2(0.0))) || any(greaterThan(center, vec2(1.0)))) {
        fragColor = vec4(textureLod(Scene, texCoord, 0.0).rgb * 0.72, 1.0);
        return;
    }
    vec4 scene = textureLod(Scene, center, 0.0);
    if (Exposure.x < 0.0) { fragColor = vec4(scene.rgb, 1.0); return; }
    vec2 pixel = 1.0 / vec2(textureSize(Scene, 0));
    float object = diopters(center);
    float delta = abs(object - Depth.w);
    float coc = delta * Lens.x;
    float radius = min(coc, Lens.y);
    vec3 color = scene.rgb;
    if (object > 0.0 && radius > 0.5) {
        vec3 sum = color;
        float weight = 1.0;
        for (int i = 0; i < 12; ++i) {
            vec2 uv = center + DISK[i] * radius * pixel;
            float other = diopters(uv);
            // Reject discontinuities and samples on the opposite side of the focus plane.
            if (abs(other - object) > object * 0.18 || (other - Depth.w) * (object - Depth.w) < 0.0) continue;
            sum += textureLod(Scene, uv, 0.0).rgb;
            weight += 1.0;
        }
        color = mix(color, sum / weight, min(radius / 3.0, 1.0));
    }
    color = develop(color, center);
    if (Exposure.w > 0.0 && object > 0.0 && object <= Depth.z + 0.00001 && delta <= Peak.x && coc <= Peak.y) {
        vec3 dx = textureLod(Scene, center + vec2(pixel.x, 0), 0.0).rgb
                - textureLod(Scene, center - vec2(pixel.x, 0), 0.0).rgb;
        vec3 dy = textureLod(Scene, center + vec2(0, pixel.y), 0.0).rgb
                - textureLod(Scene, center - vec2(0, pixel.y), 0.0).rgb;
        float edge = length(vec2(dot(dx, LUMA), dot(dy, LUMA)));
        color = mix(color, vec3(0.24, 1.0, 0.76), 0.82 * smoothstep(Peak.z, Peak.w, edge));
    }
    fragColor = vec4(color, scene.a);
}
