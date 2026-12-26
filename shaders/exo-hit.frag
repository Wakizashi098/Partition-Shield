// ============================================================================
// exo-hit.frag — Partition Shield: аддитивный светящийся эффект попадания (v12)
//
// Рисуется отдельным квадом поверх купола с Blending.additive: свечение реально
// ДОБАВЛЯЕТСЯ к картинке (блик, гало, линза, звезда, иглы), поэтому удар
// «светится», а не просто подменяет цвет купола.
//
// Координаты v_local — смещение от точки удара в единицах радиуса эффекта
// (1.0 = радиус R_h из ExoRenderer.hitRadiusPx: 4..10 тайлов = 32..80 px).
// u_dir — единичная нормаль наружу от центра купола через точку удара.
// u_strength — яркость (растёт с долей урона от HP сегмента, потолок 100% HP).
// Время жизни — HIT_LIFE = 2.5 с (скорость анимации вдвое выше прежних 5 с;
// плавное затухание встроено в fadeAll, без резкого обрыва в конце).
// GLSL ES 2.0 / OpenGL 2.x.
// ============================================================================
#define HIGHP

float PI = 3.14159265;
const float HIT_LIFE = 2.5;

uniform vec4 u_color;     // цвет команды (щита)
uniform float u_time;     // глобальное время (мерцание искр)
uniform float u_age;      // секунд с момента попадания
uniform float u_strength; // яркость удара (с учётом доли урона)
uniform float u_seed;     // случайный сид попадания
uniform vec2 u_dir;       // нормаль наружу (единичный вектор)
uniform float u_px;       // размер пикселя экрана в единицах R_h (для AA)

varying vec2 v_local;

float hash11(float n){
    return fract(sin(n * 127.1 + 3.7) * 43758.5453123);
}

float hash21(vec2 p){
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

float lumOf(vec3 c){
    return dot(c, vec3(0.299, 0.587, 0.114));
}

vec3 richColor(vec3 team, float sat){
    float l = lumOf(team);
    return clamp(mix(vec3(l), team, sat), 0.0, 1.0);
}

// Та же палитра, что и в exo-dome.frag.
vec3 brightTeamColor(vec3 team){
    vec3 rich = richColor(team, 1.62);
    return clamp(rich * 1.10, 0.0, 1.0);
}

vec3 coreLightColor(vec3 team){
    return clamp(mix(brightTeamColor(team), vec3(1.0, 0.94, 1.0), 0.42), 0.0, 1.0);
}

float gauss(float x){
    return exp(-x * x);
}

// Светящийся удар (по референсу): на кромке щита вспыхивает бело-раскалённая
// линза-пузырь вдоль поверхности (яркий белый контур, сиреневая заливка со
// вторым бликом), из точки контакта бьют горячая звезда-вспышка, короткая
// ударная волна и рой острых игл-осколков (белые у основания → розово-пурпурные
// к остриям, с искорками на концах). Всё складывается аддитивно.
vec3 hitBurst(vec2 hv, float ph, float strength, vec3 lineCol, vec3 teamCol, vec3 coreCol, float pxHv, float hAng, float seed){
    vec2 ct = vec2(cos(hAng), sin(hAng));   // нормаль наружу
    vec2 tg = vec2(-ct.y, ct.x);            // касательная вдоль кромки
    float dn = dot(hv, ct);                 // по нормали (+ наружу)
    float dt = dot(hv, tg);                 // вдоль кромки
    float d = length(hv);

    vec3 hotCore = vec3(1.0, 0.985, 1.0);
    vec3 paleLilac = mix(coreCol, vec3(1.0, 0.93, 1.0), 0.55);
    vec3 pinkGlow = mix(teamCol, vec3(1.0, 0.42, 0.88), 0.62);
    vec3 magenta = mix(teamCol, vec3(1.0, 0.28, 0.80), 0.74);
    vec3 violetGlow = mix(teamCol, vec3(0.64, 0.40, 1.0), 0.48);

    float atk = smoothstep(0.0, 0.020, ph);
    // Плавное затухание: вся вспышка (линза, звезда, иглы, гало, искры) уходит
    // в ноль по smoothstep в последние ~48% жизни — без мгновенного исчезновения.
    float fadeAll = 1.0 - smoothstep(0.52, 1.0, ph);
    float rec = exp(-ph * 3.0);            // общее затухание (жизнь 2.5 с)
    float recFast = exp(-ph * 6.0);        // быстрая горячая часть
    float recSlow = exp(-ph * 1.25);       // долгое мягкое свечение

    // 1) Широкое мягкое гало вокруг удара: свет «разливается» по куполу
    //    и хорошо заметен даже на ярком куполе и на тёмном фоне снаружи.
    float haloWide = gauss(d / 1.05);
    float haloMid = gauss(d / 0.58);
    float haloCore = gauss(d / 0.26);
    vec3 o = violetGlow * haloWide * (0.16 + 0.44 * recSlow) * 0.62 * strength * atk;
    o += pinkGlow * haloMid * (0.20 + 0.50 * recSlow) * 0.60 * strength * atk;
    o += mix(violetGlow, pinkGlow, 0.55) * haloCore * (0.28 + 0.72 * rec) * 0.72 * strength * atk;

    // 2) Линза-пузырь вдоль кромки (лежит внутри купола, касаясь кромки).
    float grow = 1.0 - 0.14 * recFast;      // лёгкий «поп» в первые кадры
    float ln = dn + 0.30;                   // центр линзы чуть внутри кромки
    float lx = ln / (0.255 * grow);         // полуширина по нормали
    float ly = dt / (0.80 * grow);          // полуширина вдоль кромки
    float ell = length(vec2(lx, ly));
    float ringO = gauss((ell - 1.0) / 0.070);
    float ringGlow = gauss((ell - 1.0) / 0.23);
    // Внутренний блик — не второе кольцо, а тонкий серп у внешней стенки линзы.
    float ringI = gauss((ell - 0.80) / 0.044);
    float body = 1.0 - smoothstep(0.48, 0.99, ell);
    float outerSide = 0.55 + 0.45 * smoothstep(-0.55, -0.03, dn);
    float lensPulse = 0.62 + 0.38 * rec;
    // яркий белый контур (ярче с внешней стороны)
    o += paleLilac * ringO * outerSide * 1.62 * strength * atk * lensPulse;
    o += hotCore * ringO * gauss(dt / 0.44) * 0.46 * strength * atk * lensPulse;
    // мягкое цветное свечение вокруг контура
    o += mix(pinkGlow, violetGlow, 0.40) * ringGlow * (0.55 + 0.45 * outerSide) * 0.52 * strength * atk * (0.35 + 0.65 * rec);
    // тонкий внутренний блик-серп у внешнего края (не перекрывает заливку)
    o += paleLilac * ringI * outerSide * outerSide * 0.58 * strength * atk * lensPulse;
    // сиреневая полупрозрачная заливка внутри линзы (ярче к внешней стороне)
    o += mix(violetGlow, paleLilac, 0.62) * body * (0.15 + 0.25 * outerSide) * 0.64 * strength * atk * (0.35 + 0.65 * recSlow);
    // глянцевый блик-полоска у внешнего края внутри линзы
    float spec = gauss((lx - 0.60) / 0.080) * gauss(ly / 0.62) * body;
    o += paleLilac * spec * 0.52 * strength * atk * lensPulse;

    // 3) Раскалённое ядро в точке контакта + звезда лучей.
    float hot = gauss(d / 0.135);
    o += hotCore * hot * 1.70 * strength * atk * (0.34 + 0.66 * recFast);
    float stA = atan(dt, dn);
    float rayA = pow(abs(cos(2.0 * stA)), 24.0);              // 4 главных луча (крест)
    float rayB = pow(abs(cos(2.0 * stA + PI * 0.5)), 40.0);   // 4 коротких диагональных
    float star = (rayA + 0.45 * rayB) * exp(-d * 4.0) * (0.40 + 0.60 * recFast);
    o += mix(paleLilac, hotCore, 0.55) * star * 1.20 * strength * atk;
    o += hotCore * rayA * exp(-d * 10.0) * 1.25 * strength * atk * (0.30 + 0.70 * recFast);

    // 4) Короткая ударная волна: тонкое быстрое кольцо, не перекрывает линзу и иглы.
    float wt = clamp(ph / 0.20, 0.0, 1.0);
    float wr = mix(0.05, 1.02, 1.0 - (1.0 - wt) * (1.0 - wt));
    float ww = 0.018 + 0.032 * wt;
    float shock = gauss((d - wr) / ww) * (1.0 - wt) * (1.0 - wt);
    o += mix(pinkGlow, hotCore, 0.35) * shock * 0.40 * strength * atk;

    // 5) Рой острых игл-осколков: расходятся из точки удара (в основном наружу),
    //    быстро удлиняются за первые ~0.6 с (pSpread), белые у основания и
    //    розово-пурпурные к острию, с мерцающими искорками на концах; затем
    //    вся вспышка плавно гаснет по fadeAll.
    float pt = clamp((ph - 0.010) / 0.24, 0.0, 1.0);
    // Иглы появляются быстро; общее плавное затухание применяет fadeAll в конце.
    float pFade = smoothstep(0.004, 0.036, ph);
    float pSpread = 1.0 - pow(1.0 - pt, 2.4);
    for(int k = 0; k < 14; k++){
        float fk = float(k);
        float h1 = hash11(seed * 0.17 + fk * 1.731 + 2.7);
        float h2 = hash11(seed * 0.29 + fk * 4.113 + 5.1);
        float h3 = hash11(seed * 0.41 + fk * 2.917 + 8.3);
        float h4 = hash11(seed * 0.53 + fk * 6.271 + 11.7);
        // ~68% игл — в наружную полусферу (±70°), остальные — вбок/внутрь.
        float beta = (h1 < 0.68) ? mix(-1.22, 1.22, h1 / 0.68) : PI + mix(-1.15, 1.15, (h1 - 0.68) / 0.32);
        vec2 nd = ct * cos(beta) + tg * sin(beta);
        float r0 = 0.04 + 0.14 * h3;
        float reach = mix(0.46, 1.0, h2);
        float r1 = max(r0 + 0.08, reach * mix(0.22, 1.0, pSpread));
        float al = dot(hv, nd);
        float pe = abs(dot(hv, vec2(-nd.y, nd.x)));
        float t = clamp((al - r0) / max(r1 - r0, 0.0001), 0.0, 1.0);
        float inside = step(r0, al) * step(al, r1 + 0.0001) * smoothstep(0.0, 0.035, al - r0);
        // Игла: широкая у основания, сужается к острию (минимум ~1 пиксель).
        float w0 = mix(0.034, 0.064, h4);
        float w = w0 * (1.0 - t);
        float wMin = max(w, pxHv * 0.85);
        float core = (1.0 - smoothstep(wMin * 0.30, wMin, pe)) * inside;
        float glow = gauss(pe / (w0 * 1.70)) * inside * (1.0 - 0.55 * t);
        float tipFade = 1.0 - smoothstep(0.80, 1.0, t);
        float tw = 0.80 + 0.20 * sin(ph * 22.0 + fk * 1.9 + seed);
        vec3 c0 = mix(hotCore, paleLilac, t * 0.75);
        vec3 c1 = mix(pinkGlow, magenta, t * 0.85);
        vec3 pc = mix(c0, c1, smoothstep(0.05, 0.72, t));
        o += pc * core * tipFade * (0.55 + 0.65 * (1.0 - t)) * 1.45 * strength * pFade * tw;
        o += pc * glow * tipFade * 0.55 * strength * pFade * tw;
        // Искорка на острие иглы.
        vec2 tipD = hv - nd * r1;
        float tipSpark = gauss(length(tipD) / 0.032) * (0.55 + 0.45 * sin(ph * 30.0 + fk * 2.3 + h1 * 6.28));
        o += mix(hotCore, pinkGlow, 0.35) * tipSpark * 0.75 * strength * pFade * smoothstep(0.12, 0.55, pSpread);
    }

    // 6) Пара мерцающих звёздочек-искр вокруг удара.
    for(int k = 0; k < 5; k++){
        float fk = float(k);
        float g1 = hash11(seed * 0.31 + fk * 3.17 + 1.3);
        float g2 = hash11(seed * 0.47 + fk * 5.23 + 7.9);
        float ga = mix(-2.5, 2.5, g1);
        float gr = mix(0.34, 1.04, g2) * mix(0.55, 1.0, pSpread);
        vec2 gdir = ct * cos(ga) + tg * sin(ga);
        vec2 gd = hv - gdir * gr;
        float born = mod(fk * 0.137 + g1 * 0.11, 0.62);
        float gage = clamp((ph - born) / 0.34, 0.0, 1.0);
        float genv = smoothstep(0.0, 0.18, gage) * (1.0 - smoothstep(0.55, 1.0, gage));
        float gsz = 0.032 + 0.048 * g2;
        float gx = abs(gd.x) / gsz;
        float gy = abs(gd.y) / gsz;
        float cross = exp(-gx * 3.2) * gauss(gy * 3.4) + exp(-gy * 3.2) * gauss(gx * 3.4);
        float gcore = gauss(length(gd) / (gsz * 0.72));
        float gtw = 0.55 + 0.45 * sin(ph * 38.0 + g1 * 30.0 + u_time * 1.7);
        o += mix(paleLilac, pinkGlow, g2 * 0.6) * (cross * 0.95 + gcore * 1.00) * genv * gtw * 1.05 * strength;
    }

    // Плавный сход к нулю до края квада (u_extent = 1.5).
    return o * fadeAll * (1.0 - smoothstep(1.12, 1.46, d));
}

void main(){
    vec2 hv = v_local;
    float d = length(hv);
    if(d > 1.47) discard;

    float ph = clamp(u_age / HIT_LIFE, 0.0, 1.0);
    float hAng = atan(u_dir.y, u_dir.x);
    vec3 team = u_color.rgb;
    vec3 brightTeam = brightTeamColor(team);
    vec3 coreLight = coreLightColor(team);
    vec3 lineCol = mix(brightTeam, coreLight, 0.42);

    vec3 rgb = hitBurst(hv, ph, u_strength, lineCol, brightTeam, coreLight, u_px, hAng, u_seed);
    rgb = max(rgb, vec3(0.0));
    float peak = max(rgb.r, max(rgb.g, rgb.b));
    if(peak < 0.003) discard;

    // Аддитивный блендинг: добавляем цвет к кадру (alpha = 1).
    gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
}
