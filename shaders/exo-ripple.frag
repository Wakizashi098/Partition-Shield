// ============================================================================
// exo-ripple.frag — Мягкая энергетическая рябь от движения и действий игрока внутри щита
// Использование: аддитивный квад под игроком или в точке стройки/клика.
// ============================================================================
#define HIGHP

uniform vec4 u_color;     // цвет команды / щита
uniform float u_time;     // секунды
uniform float u_speed;    // 0..1 нормированная скорость игрока
uniform float u_health;   // 0..1 прочность щита (меняет цвет)
uniform float u_pulse;    // 0..1 разовый всплеск при действии (стройка/переключение)

varying vec2 v_uv;

// Тёмная насыщенная палитра по прочности (синхронизирована с exo-dome.frag / ExoRenderer).
vec3 healthColor(vec3 team, float hp){
    vec3 highCol = mix(team, vec3(0.22, 0.80, 1.0), 0.14) * 0.86;
    vec3 darkCol = mix(team, vec3(0.02, 0.05, 0.10), 0.42) * 0.55;
    float k = clamp((hp - 0.06) / 0.76, 0.0, 1.0);
    k = k * k * (3.0 - 2.0 * k);
    vec3 base = mix(darkCol, highCol, k);
    float low = clamp((0.38 - hp) / 0.38, 0.0, 1.0) * 0.55 * 0.42;
    return mix(base, vec3(0.95, 0.38, 0.14), low);
}

void main(){
    vec2 p = (v_uv - vec2(0.5)) * 2.0;
    float d = length(p);
    if(d > 1.0) discard;

    float hp = clamp(u_health, 0.0, 1.0);
    vec3 col = healthColor(u_color.rgb, hp);

    float spd = clamp(u_speed, 0.0, 1.0);
    // Более медленные и мягкие волны.
    float w1 = fract(u_time * (0.35 + spd * 0.50));
    float w2 = fract(w1 + 0.5);

    float ring1 = exp(-abs(d - w1 * 0.90) / 0.060) * (1.0 - w1) * (0.20 + 0.48 * spd);
    float ring2 = exp(-abs(d - w2 * 0.90) / 0.060) * (1.0 - w2) * (0.16 + 0.36 * spd);
    float center = exp(-d * 3.6) * (0.10 + 0.20 * spd);
    float burst = exp(-abs(d - (1.0 - u_pulse) * 0.92) / 0.075) * u_pulse * 0.70;

    vec3 rgb = col * (ring1 + ring2 + center) + mix(col, vec3(0.50, 0.84, 0.98), 0.20) * burst;
    rgb *= (1.0 - smoothstep(0.85, 1.0, d));
    rgb = max(rgb, vec3(0.0));
    float a = clamp(max(rgb.r, max(rgb.g, rgb.b)) * (0.45 + 0.55 * hp), 0.0, 1.0);
    if(a < 0.005) discard;
    gl_FragColor = vec4(rgb, a);
}
