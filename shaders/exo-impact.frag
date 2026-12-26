// ============================================================================
// exo-impact.frag — Мягкая вспышка, ударная волна и искры при попадании в щит
// Использование: рисовать небольшим аддитивным квадом в точке удара
// (Blending.additive), передавая u_progress от 0.0 до 1.0.
// Без белого горячего ядра: цвет команды/щита с лёгким холодным оттенком.
// ============================================================================
#define HIGHP

uniform vec4 u_color;     // цвет щита (цвет команды / тёплый оттенок при низком HP)
uniform float u_progress; // 0.0 (момент удара) .. 1.0 (исчезновение)
uniform float u_seed;     // случайный seed (например, id пули или x+y)
uniform float u_strength; // сила удара (0.5 .. 1.5)

varying vec2 v_uv;

float hash11(float n){
    return fract(sin(n * 127.1 + u_seed * 31.7) * 43758.5453123);
}

void main(){
    vec2 p = (v_uv - vec2(0.5)) * 2.0;
    float d = length(p);
    if(d > 1.0) discard;

    float t = clamp(u_progress, 0.0, 1.0);
    float fade = (1.0 - t) * (1.0 - t);
    float str = clamp(u_strength, 0.2, 1.6);
    float ang = atan(p.y, p.x);

    // 1. Мягкое свечение в центре (широкое и приглушённое, без белого ядра)
    float core = exp(-d * 5.0) * exp(-t * 5.0) * 0.72 * str;

    // 2. Главная мягкая ударная волна
    float r1 = 0.06 + t * 0.82;
    float w1 = 0.060 + t * 0.045;
    float ring1 = exp(-abs(d - r1) / w1) * fade * 0.78 * str;

    // 3. Вторая догоняющая волна
    float r2 = max(0.0, r1 - 0.16);
    float ring2 = exp(-abs(d - r2) / 0.04) * fade * 0.40 * str;

    // 4. Радиальные искры-иглы (16 лучей с разной длиной)
    float sparks = 0.0;
    for(int i = 0; i < 16; i++){
        float a0 = (float(i) / 16.0) * 6.28318531 + (hash11(float(i)) - 0.5) * 0.25;
        float da = abs(mod(ang - a0 + 3.14159265, 6.28318531) - 3.14159265);
        float len = 0.25 + 0.65 * hash11(float(i) + 17.3);
        float sd = t * len;
        float needle = exp(-da * 28.0) * exp(-abs(d - sd) / 0.060) * fade;
        sparks += needle;
    }

    vec3 c = u_color.rgb;
    vec3 rgb = mix(c, vec3(0.45, 0.82, 1.0), 0.15) * (core + ring1);
    rgb += mix(c, vec3(0.30, 0.75, 1.0), 0.25) * ring2;
    rgb += mix(c, vec3(0.90, 0.72, 0.40), 0.35) * sparks * 0.38 * str;

    // Мягкое затухание к краю квада
    rgb *= (1.0 - smoothstep(0.84, 1.0, d));
    rgb = max(rgb, vec3(0.0));
    float a = clamp(max(rgb.r, max(rgb.g, rgb.b)), 0.0, 1.0);
    if(a < 0.005) discard;
    gl_FragColor = vec4(rgb, a);
}
