// ============================================================================
// exo-aura.frag — Яркое свечение по краю купола (аддитивный ореол, v11)
// Синхронизировано с exo-dome.frag: насыщенный цвет команды (для фиолетовой —
// электро-фиолетовый) с холодным бело-сиреневым ядром, мягкий внешний ореол,
// пульсирующая кромка, без чёрного фона.
// ============================================================================
#define HIGHP

float PI = 3.14159265;

uniform vec4 u_color;
uniform float u_time;
uniform float u_health;
uniform float u_boost;
uniform float u_heat;
uniform float u_shape;
uniform float u_arcStart;
uniform float u_arcSpan;

varying vec2 v_local;

float shapeR(vec2 p){
    float r = length(p);
    if(r < 0.0001) return 0.0;
    float ang = atan(p.y, p.x);
    if(u_shape < 0.5){
        return r;
    }else if(u_shape < 1.5){
        float normal = floor((ang - PI / 6.0) / (PI / 3.0) + 0.5) * (PI / 3.0) + PI / 6.0;
        float theta = ang - normal;
        float boundary = 0.8660254 / max(0.2, cos(theta));
        return r / boundary;
    }else{
        float boundary = 0.70710678 / max(0.2, max(abs(cos(ang)), abs(sin(ang))));
        return r / boundary;
    }
}

vec3 richColor(vec3 team, float sat){
    float l = dot(team, vec3(0.299, 0.587, 0.114));
    return clamp(mix(vec3(l), team, sat), 0.0, 1.0);
}

vec3 brightTeamColor(vec3 team){
    vec3 rich = richColor(team, 1.62);
    return clamp(rich * 1.10, 0.0, 1.0);
}

vec3 coreLightColor(vec3 team){
    return clamp(mix(brightTeamColor(team), vec3(1.0, 0.94, 1.0), 0.42), 0.0, 1.0);
}

vec3 healthColor(vec3 team, float hp){
    vec3 hi = brightTeamColor(team);
    vec3 lo = mix(hi * 0.60, vec3(1.0, 0.36, 0.12), 0.55);
    float k = clamp((hp - 0.04) / 0.72, 0.0, 1.0);
    k = k * k * (3.0 - 2.0 * k);
    vec3 base = mix(lo, hi, k);
    float low = clamp((0.40 - hp) / 0.40, 0.0, 1.0);
    low = low * low;
    return mix(base, vec3(1.0, 0.42, 0.15), low * 0.45);
}

void main(){
    float r = length(v_local);
    if(r > 1.165) discard;

    float s = shapeR(v_local);
    float ang = atan(v_local.y, v_local.x);
    float degNorm = mod(degrees(ang) + 720.0, 360.0);
    float span = max(1.0, u_arcSpan);

    // Ореол только внутри углового сектора (для полного круга множитель 1).
    float arcMask = 1.0;
    if(span < 359.5){
        float relArc = mod(degNorm - u_arcStart + 720.0, 360.0);
        float edgeD = min(relArc, span - relArc);
        float arcN = max(0.0, edgeD) * (PI / 180.0) * max(r, 0.0001);
        arcMask = edgeD < 0.0 ? 0.0 : smoothstep(0.0, 0.012, arcN);
    }
    if(arcMask <= 0.001) discard;

    float hp = clamp(u_health, 0.0, 1.0);
    vec3 brightTeam = brightTeamColor(u_color.rgb);
    vec3 coreLight = coreLightColor(u_color.rgb);
    vec3 col = healthColor(u_color.rgb, hp);

    float dr = abs(s - 1.0);
    float t = u_time;
    float breathe = 0.86 + 0.14 * sin(t * 0.95 + ang * 2.5);
    float rot = 0.72 + 0.28 * sin(ang * 6.0 - t * 1.3);
    float rim = exp(-dr / 0.032) * breathe * rot * (0.35 + 0.19 * hp);
    // Внешнее свечение: только у кромки и снаружи (внутри купола = 0), плюс широкий bloom.
    float halo = exp(-dr / 0.026) * smoothstep(0.965, 0.995, s) * (1.0 - smoothstep(1.020, 1.110, r)) * breathe * (0.32 + 0.18 * hp);
    float bloom = exp(-dr / 0.072) * smoothstep(0.975, 0.998, s) * (1.0 - smoothstep(1.055, 1.165, r)) * breathe * (0.18 + 0.11 * hp);

    // Мягкие блики-искрины на кромке.
    float streak = exp(-dr / 0.022) * smoothstep(0.58, 0.94, sin(ang * 22.0 + t * 0.6 + sin(ang * 5.0) * 1.2)) * (0.85 + 0.15 * sin(t * 1.7 + ang * 3.0));

    float overdrive = exp(-dr / 0.085) * u_boost * 0.11;
    float hot = exp(-dr / 0.072) * smoothstep(0.3, 1.0, u_heat) * 0.13;

    float fadeEdge = 1.0 - smoothstep(1.060, 1.165, r);
    vec3 lilac = mix(coreLight, vec3(1.0, 0.93, 1.0), 0.35);
    vec3 pinkRim = mix(brightTeam, vec3(1.0, 0.40, 0.84), 0.70);
    vec3 rgb = lilac * (rim * 0.24 + streak * 0.08)
        + mix(pinkRim, coreLight, 0.30) * halo * 0.30
        + mix(brightTeam, coreLight, 0.35) * bloom * 0.20
        + vec3(0.55, 0.88, 1.0) * overdrive
        + vec3(1.0, 0.40, 0.12) * hot;
    rgb = clamp(rgb * fadeEdge * arcMask, 0.0, 1.0);
    float peak = max(rgb.r, max(rgb.g, rgb.b));
    if(peak < 0.004) discard;
    // Аддитивный блендинг (SRC_ALPHA, ONE): rgb_norm * alpha = rgb.
    gl_FragColor = vec4(clamp(rgb / peak, 0.0, 1.0), clamp(peak, 0.0, 1.0));
}
