// ============================================================================
// exo-dome.frag — Partition Shield: полупрозрачный энергокупол с тонкой
// неоновой гекс-сеткой (v11, стиль по референсу: фиолетовая сфера с облачной
// дымкой, тонкими сиренево-белыми швами и яркой бело-сиреневой кромкой).
//
//   • fill: глубокая полупрозрачная плёнка цвета команды (normal blend),
//     сквозь неё видны блоки; внутри медленно дрейфуют мягкие облачные
//     сгустки (fbm-шум), дающие «живую» неоднородность как на референсе;
//   • hex-сетка: тонкие ровные светло-сиреневые неоновые линии с лёгким
//     свечением, почти без фаски; яркость чуть варьируется по ячейкам;
//   • кромка: чёткое яркое бело-сиреневое кольцо + внутреннее свечение +
//     мягкий сиреневый ореол снаружи + лёгкие плазменные прожилки у обода;
//   • спокойное состояние: только «дыхание» обода, медленный дрейф облаков
//     и редкие тихие искры у кромки (без бегущих колец и молний);
//   • ячейки: появление/ремонт, апгрейд, мягкий пульс регенерации
//     (HEAL_WAVE_TIME: ячейка чуть светлеет и плавно пульсирует, без волн
//     и частиц), низкое HP / пробоина (тёплые угли) — всё в цветах команды;
//   • удар (u_hitPos / u_hitAge / u_hitStr / u_hitBright): в куполе остаётся
//     только мягкий отклик самой ячейки (подсветка штриховки и края гекса).
//     Основной светящийся эффект удара (линза, звезда, иглы, гало) рисуется
//     отдельным АДДИТИВНЫМ шейдером exo-hit.frag, поэтому он действительно
//     светится поверх купола и за его кромкой. Время жизни анимации — 2.5 с
//     (вдвое быстрее прежних 5 с), затухание плавное.
//   • u_hitGlow[4]: 1 — ненаправленный урон (splash/взрыв): ячейка мягко
//     подсвечивается сильнее, без аддитивной анимации удара и без частиц.
//
// Шаблон (пустые/непостроенные ячейки) и офлайн-купол НЕ рисуются.
// GLSL ES 2.0 / OpenGL 2.x.
// ============================================================================
#define HIGHP

float PI = 3.14159265;
const float SQRT3 = 1.7320508;
const float IN_R = 0.8660254;

// --- uniform-ы из ExoRenderer.java ---
uniform sampler2D u_state;
uniform vec4 u_color;
uniform float u_time;
uniform float u_glitch;
uniform float u_online;
uniform float u_throttle;
uniform float u_px;
uniform float u_shape;
uniform float u_arcStart;
uniform float u_arcSpan;
uniform float u_boost;
uniform float u_domeHeat;
uniform float u_fuel;
uniform float u_cell;
uniform float u_gridHalf;
uniform float u_gridSize;
uniform float u_avgHp;
uniform vec2 u_hitPos[4];
uniform float u_hitAge[4];
uniform float u_hitStr[4];
uniform float u_hitBright[4];
uniform float u_hitGlow[4];

varying vec2 v_local;

// Время жизни отклика ячейки на удар (секунды): 2.5 с — вдвое быстрее прежних 5 с
// (должно совпадать с ExoRenderer.HIT_ANIM_TIME).
const float HIT_LIFE = 2.5;
// Яркость анимации урона уменьшена на 44% (множитель 0.56).
const float HIT_DIM = 0.56;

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

// Насыщенный яркий цвет команды (для жёлтой — золото, для фиолетовой — сочный
// электро-фиолетовый), но не белый.
vec3 brightTeamColor(vec3 team){
    vec3 rich = richColor(team, 1.62);
    return clamp(rich * 1.10, 0.0, 1.0);
}

// Светлый тон (ядра линий, кромка, дуги): высветленный цвет команды с холодным
// бело-сиреневым оттенком (как на референсе: бледная лаванда, без бежевого).
vec3 coreLightColor(vec3 team){
    return clamp(mix(brightTeamColor(team), vec3(1.0, 0.94, 1.0), 0.42), 0.0, 1.0);
}

// Гладкий value-noise и мягкий fbm для облачной дымки внутри купола.
float vnoise(vec2 q){
    vec2 i = floor(q);
    vec2 f = fract(q);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float cloudFbm(vec2 q){
    float v = 0.0;
    float a = 0.5;
    for(int i = 0; i < 4; i++){
        v += a * vnoise(q);
        q = q * 1.93 + vec2(17.3, 9.1);
        a *= 0.5;
    }
    return v;
}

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

// Яркая палитра по прочности: высокий HP — светящийся цвет команды,
// низкий HP — тёплый оранжево-золотой (без белых вспышек).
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

float hexRadius(){
    return max(u_cell * 0.5, 0.00001);
}

vec2 cellCenter(vec2 id){
    float hr = hexRadius();
    return vec2(SQRT3 * hr * (id.x + id.y * 0.5), 1.5 * hr * id.y);
}

vec2 hexCellId(vec2 p){
    float hr = hexRadius();
    float q = (0.57735027 * p.x - 0.33333334 * p.y) / hr;
    float r = (0.6666667 * p.y) / hr;
    float s = -q - r;
    float rq = floor(q + 0.5);
    float rr = floor(r + 0.5);
    float rs = floor(s + 0.5);
    float dq = abs(rq - q);
    float dr = abs(rr - r);
    float ds = abs(rs - s);
    if(dq > dr && dq > ds){
        rq = -rr - rs;
    }else if(dr > ds){
        rr = -rq - rs;
    }
    return vec2(rq, rr);
}

vec4 cellAt(vec2 id){
    if(id.x < -u_gridHalf - 0.01 || id.y < -u_gridHalf - 0.01 || id.x > u_gridHalf + 0.01 || id.y > u_gridHalf + 0.01){
        return vec4(0.0);
    }
    vec2 uv = (id + vec2(u_gridHalf) + 0.5) / u_gridSize;
    return texture2D(u_state, uv);
}

float stateOf(vec4 c){ return floor(c.r * 255.0 + 0.5); }
float byteOf(float v){ return floor(v * 255.0 + 0.5); }

// >0 внутри гекса, 0 на шве, <0 снаружи (единицы радиуса описанной окружности).
float hexEdge(vec2 rel){
    return IN_R - max(abs(rel.x), max(abs(dot(rel, vec2(0.5, IN_R))), abs(dot(rel, vec2(-0.5, IN_R)))));
}

// Диагональная штриховка внутри гекса (полосы медленно ползут).
float hatchMask(vec2 rel, float tt){
    float coord = (rel.x + rel.y) * 3.4 + tt * 0.42;
    float phase = abs(fract(coord) - 0.5) * 2.0;
    return smoothstep(0.74, 0.94, phase);
}

// Мягкий пульс регенерации: 0 → 1 → 0 с нулевой производной на концах,
// поэтому циклы HEAL_WAVE_TIME перетекают друг в друга без рывка.
float healPulse(float ph){
    float p = clamp(ph, 0.0, 1.0);
    return 0.5 - 0.5 * cos(2.0 * PI * p);
}

void main(){
    // Неактивный/офлайн щит не показываем вообще: только реальный работающий щит.
    if(u_online < 0.5) discard;

    vec2 p = v_local;
    float r = length(p);
    float s = shapeR(p);
    float px = max(u_px, 0.00001);

    // Внешний ореол/свечение купола выходит за форму лишь чуть-чуть;
    // всё, что дальше 1.17R, — discard (удар рисует отдельный квад exo-hit).
    if(s > 1.17) discard;

    float ang = r > 0.00001 ? atan(p.y, p.x) : 0.0;

    // Угловой сектор (частичное покрытие). Режем поле по радиусу, но оставляем
    // полосу для свечения стенки среза, чтобы сектор выглядел завершённым, а не
    // «вырезанным куском»: вдоль обеих радиальных кромок рисуется такая же
    // яркая кромка + ореол + bloom, как по внешнему радиусу купола.
    float span = max(1.0, u_arcSpan);
    float arcEdgeDist = 100.0;
    float signedArcD = 100.0;   // расстояние до радиальной стенки сектора (+ внутри)
    float arcGlowD = 100.0;     // то же для ореолов: у центра не размазывается
    float arcAA = 1.0;
    float arcHalfAA = 0.0020;
    if(span < 359.5){
        float degNorm = mod(degrees(ang) + 720.0, 360.0);
        float relArc = mod(degNorm - u_arcStart + 720.0, 360.0);
        float degEdge = (relArc <= span) ? min(relArc, span - relArc) : -min(relArc - span, 360.0 - relArc);
        float arcAngD = degEdge * (PI / 180.0);
        signedArcD = arcAngD * r;
        arcGlowD = arcAngD * max(r, 0.20);
        if(arcGlowD < -0.095) discard;
        arcEdgeDist = max(0.0, signedArcD);
        arcHalfAA = max(1.4 * px, 0.0020);
        arcAA = smoothstep(-arcHalfAA, arcHalfAA, arcGlowD);
    }

    float t = u_time;
    vec3 team = u_color.rgb;
    vec3 brightTeam = brightTeamColor(team);
    vec3 coreLight = coreLightColor(team);
    vec3 lineCol = mix(brightTeam, coreLight, 0.42);
    float hpGlobal = u_avgHp > 0.001 ? clamp(u_avgHp, 0.0, 1.0) : 1.0;
    vec3 domeCol = healthColor(team, hpGlobal);

    // Границы формы: мягкий край, яркая кромка, свечение внутрь и наружу.
    float aa = max(1.5 * px, 0.0020);
    float inside = 1.0 - smoothstep(1.0 - aa, 1.0, s);
    float inBody = 1.0 - smoothstep(1.0 - aa, 1.0 + aa, s);
    float dr = s - 1.0;
    float innerRim = exp(-max(1.0 - s, 0.0) / 0.064) * inside;
    // Внешний ореол — у кромки и снаружи (внутри купола строго 0), плюс широкий bloom.
    float outerHalo = exp(-max(dr, 0.0) / 0.028) * smoothstep(0.975, 0.998, s) * (1.0 - smoothstep(1.022, 1.050, s));
    float outerBloom = exp(-max(dr, 0.0) / 0.070) * smoothstep(0.972, 0.998, s) * (1.0 - smoothstep(1.050, 1.095, s));
    float innerBloom = exp(-max(1.0 - s, 0.0) / 0.140) * inside;

    // ======================================================================
    // СПОКОЙНАЯ АНИМАЦИЯ ПОЛНОСТЬЮ ЗАРЯЖЕННОГО КУПОЛА
    // Только три спокойных элемента (никаких «полос»-молний, течений, бегущих
    // колец, вращающихся штрихов, треугольников и звёзд в простое):
    //   1) «дыхание» контура — плавная синусоида яркости/толщины обода (цикл 3.4 с,
    //      в секции 3);
    //   2) медленный широкий мягкий скан-блик, проходящий по граням сот раз в ~6 с;
    //   3) тихие искры, плавно дрейфующие вдоль кромки (секция 4).
    // ======================================================================
    float scanP = fract(t / 6.0 + 0.08);
    float scanPos = mix(-1.45, 1.45, scanP);
    float scanCoord = p.x * 0.74 + p.y * 0.67;
    float scanD = (scanCoord - scanPos) / 0.27;
    float scan = exp(-(scanD * scanD)) * smoothstep(0.0, 0.14, scanP) * (1.0 - smoothstep(0.86, 1.0, scanP));

    // ======================================================================
    // 1. ФИОЛЕТОВАЯ ПОЛУПРОЗРАЧНАЯ ЗАЛИВКА С ОБЛАЧНОЙ ДЫМКОЙ (normal blending)
    // ======================================================================
    float fres = clamp(s, 0.0, 1.0);
    fres = fres * fres;

    // Медленно дрейфующие мягкие облачные сгустки внутри плёнки (как на референсе:
    // сиренево-белёсые пятна на глубоком фиолетовом фоне).
    vec2 cp = p * 2.15 + vec2(t * 0.020, -t * 0.014);
    float cNoise = cloudFbm(cp);
    float cloud = smoothstep(0.44, 0.76, cNoise);
    float cloudSoft = smoothstep(0.30, 0.86, cNoise);

    // Полупрозрачная плёнка цвета команды (сквозь неё виден рельеф) + облака + скан-блик.
    // Тон насыщенный (минимум белого), чтобы над тёмными блоками получался глубокий
    // фиолетовый, как на референсе, а облака давали сиренево-белёсые сгустки.
    vec3 fillTint = mix(brightTeam, vec3(1.0, 0.92, 1.0), 0.10);
    float fillA = (0.32 + 0.12 * fres + 0.055 * cloud
        + 0.060 * scan * (0.50 + 0.50 * fres)) * inside * arcAA;
    fillA = clamp(fillA, 0.0, 0.54);

    vec3 fillCol = fillTint * (0.82 + 0.20 * fres + 0.08 * scan);
    fillCol = mix(fillCol, coreLight * 1.02, cloud * 0.34);
    fillCol = clamp(mix(fillCol, domeCol * 0.92, 0.14 * (1.0 - fres)), 0.0, 1.0);

    vec3 premult = fillCol * fillA;
    float alpha = fillA;
    vec3 emis = vec3(0.0);

    // Облачная дымка: мягкое сиреневое свечение сгустков (медленный дрейф, без колец).
    emis += mix(fillTint, coreLight, 0.60) * inBody * arcAA * cloudSoft * 0.042 * (0.55 + 0.45 * fres);

    // Скан-блик: мягкая широкая полупрозрачная полоса, проходящая по граням сот.
    emis += mix(brightTeam, coreLight, 0.45) * scan * 0.080
        * (0.42 + 0.58 * fres) * inside * arcAA;

    // ======================================================================
    // 2. HEX-СЕТКА И ЯЧЕЙКИ (строго внутри формы)
    // ======================================================================
    if(s < 1.0 + aa){
        vec2 id = hexCellId(p);
        bool inGrid = id.x > -u_gridHalf - 0.5 && id.y > -u_gridHalf - 0.5 && id.x < u_gridHalf + 0.5 && id.y < u_gridHalf + 0.5;

        if(inGrid){
            vec4 cd = cellAt(id);
            float hr = hexRadius();
            vec2 rel = (p - cellCenter(id)) / hr;
            float edge = hexEdge(rel);

            // state (0..3) в младших 2 битах R; фаза волны регенерации (0..63) — в битах 2..7.
            float rawState = stateOf(cd);
            float st = mod(rawState, 4.0);
            float healPhase = floor(rawState / 4.0 + 0.5) / 63.0;
            float hpFrac = clamp(byteOf(cd.g) / 255.0, 0.0, 1.0);
            float rawTier = byteOf(cd.b);
            float tier = mod(rawTier, 128.0);
            float healing = step(127.5, rawTier);
            float aux = byteOf(cd.a) / 255.0;

            bool active = st > 0.5 && st < 1.5;
            bool assembling = st > 1.5 && st < 2.5;
            bool upgrading = st > 2.5;
            bool exists = active || upgrading;

            // Тонкие чёткие светло-сиреневые неоновые швы (как на референсе):
            // линия ~0.06 радиуса вписанной окружности ячейки, без выбеливания.
            float seamW = 0.060;
            float seam = 1.0 - smoothstep(0.0, seamW, edge);
            float seamCore = 1.0 - smoothstep(0.0, seamW * 0.42, edge);
            float seamGlow = exp(-edge / 0.150) * smoothstep(0.0, 0.03, edge + 0.02);
            float seamBloom = exp(-edge / 0.30) * smoothstep(0.0, 0.04, edge + 0.02);
            float bodyMask = smoothstep(seamW * 0.45, seamW * 2.1, edge);
            float cellFade = inBody * arcAA;
            float tierK = 1.0 + min(tier, 10.0) * 0.010;
            float rimGridK = 0.90 + 0.20 * fres;
            vec3 seamCoreCol = mix(lineCol, vec3(1.0, 0.96, 1.0), 0.40);

            // Статичные вариации ячеек: в спокойном состоянии сетка не «бегает» —
            // её освежает только медленный широкий скан-блик.
            float cellTone = 0.5 + 0.5 * sin(id.x * 1.7 + id.y * 2.3);
            float cellGrad = 0.5 + 0.5 * sin((rel.x * 0.78 + rel.y * 0.62) * 2.2 + id.x * 1.1 + id.y * 0.7);
            // Лёгкая неоднородность яркости ячеек (как на референсе).
            float cellVar = 0.80 + 0.20 * hash21(id + 3.71);
            // Статичный глянцевый блик внутри ячейки (верх-лево) — объём и «сочность».
            float cellSheen = 0.5 + 0.5 * dot(rel / IN_R, vec2(-0.55, 0.62));
            cellSheen *= cellSheen;

            // Появление/ремонт: волна «кристаллизации» от центра ячейки к краю.
            float appear = (active && !upgrading) ? clamp(aux, 0.0, 1.0) : 1.0;
            float settle = appear * appear * (3.0 - 2.0 * appear);
            // Плавное проявление швов вместе с ячейкой (без резкого «вспыхивания»).
            float seamAppear = (active && !upgrading) ? smoothstep(0.0, 0.92, appear) : 1.0;

            // --- Неоновые швы-границы гекса (яркое ядро + мягкое свечение + bloom) ---
            if(exists || assembling){
                float gridI = (0.78 + 0.12 * cellTone + 0.06 * cellGrad) * rimGridK * cellVar * tierK;
                if(active) gridI *= 0.84 + 0.22 * hpFrac;
                gridI *= 1.0 + 0.42 * scan;
                if(assembling) gridI *= 0.92 + 0.10 * sin(t * 2.0 + id.x + id.y);
                emis += seamCoreCol * seamCore * cellFade * gridI * 0.62 * seamAppear;
                emis += lineCol * seamGlow * cellFade * gridI * 0.12 * seamAppear;
                emis += mix(lineCol, coreLight, 0.55) * seamBloom * cellFade * gridI * 0.045 * seamAppear;

                // Тонкая внутренняя фаска ячейки.
                float bevel = 1.0 - smoothstep(0.0, 0.024, abs(edge - 0.095));
                emis += mix(brightTeam, lineCol, 0.50) * bevel * bodyMask * cellFade
                    * (0.035 + 0.015 * cellGrad) * (0.75 + 0.25 * cellTone) * (1.0 + 0.40 * scan) * rimGridK * cellVar * seamAppear;
            }

            if(exists){
                vec3 fullCol = healthColor(team, hpFrac);

                float rn = clamp(1.0 - edge / IN_R, 0.0, 1.0);
                float front = mix(-0.12, 1.14, settle);
                float filled = 1.0 - smoothstep(front - 0.11, front + 0.11, rn);

                vec3 cellCol = mix(mix(fullCol, coreLight, 0.34), fullCol, settle);
                cellCol *= 0.90 + 0.10 * cellGrad;

                // Лёгкое полупрозрачное тело ячейки (градиент + глянцевый блик).
                float bodyA = bodyMask * cellFade * (0.032 + 0.048 * hpFrac) * filled
                    * (0.35 + 0.65 * settle) * (0.82 + 0.30 * cellGrad) * (0.86 + 0.30 * cellSheen) * cellVar;
                bodyA = clamp(bodyA, 0.0, 0.26);
                premult = cellCol * bodyA + premult * (1.0 - bodyA);
                alpha = bodyA + alpha * (1.0 - bodyA);

                emis += mix(cellCol, coreLight, 0.45) * bodyMask * cellFade
                    * (0.014 + 0.018 * cellGrad + 0.022 * cellSheen + 0.030 * scan) * filled * settle
                    * (0.55 + 0.45 * hpFrac) * (0.90 + 0.10 * cellTone) * rimGridK * cellVar;

                // --- Появление/ремонт: плавная гекс-кристаллизация из центра + свечение ---
                if(active && !upgrading && appear < 0.995){
                    float trace = (1.0 - settle) * smoothstep(0.0, 0.05, appear);
                    emis += lineCol * seamCore * cellFade * trace * 1.05;
                    emis += lineCol * seamGlow * cellFade * trace * 0.42;
                    // Дополнительное свечение по внутреннему краю гекса.
                    float edgeGlowA = exp(-edge / 0.18) * bodyMask * cellFade;
                    emis += mix(brightTeam, coreLight, 0.40) * edgeGlowA * (0.18 + 0.36 * (1.0 - settle)) * smoothstep(0.0, 0.12, appear);

                    // Чёткий гексагональный фронт кристаллизации + мягкий широкий ореол вокруг него.
                    float fd = (rn - front) / 0.12;
                    float frontGlowA = exp(-fd * fd) * smoothstep(0.0, 0.05, appear) * (1.0 - smoothstep(0.80, 0.995, appear));
                    emis += mix(fullCol, coreLight, 0.60) * frontGlowA * bodyMask * cellFade * (0.86 + 0.14 * cellGrad);
                    float fdW = (rn - front) / 0.26;
                    float frontHaloA = exp(-fdW * fdW) * smoothstep(0.0, 0.08, appear) * (1.0 - smoothstep(0.75, 0.995, appear));
                    emis += mix(brightTeam, coreLight, 0.45) * frontHaloA * bodyMask * cellFade * 0.18;

                    float ht = hatchMask(rel, t);
                    float wake = (1.0 - smoothstep(front - 0.50, front + 0.02, rn)) * smoothstep(0.0, 0.12, appear) * (1.0 - settle);
                    emis += mix(brightTeam, coreLight, 0.45) * ht * wake * bodyMask * cellFade * 0.48;
                }

                // --- РЕГЕНЕРАЦИЯ: ячейка чуть светлеет и мягко пульсирует ---
                // healPhase приходит из state-текстуры (0..1 за HEAL_WAVE_TIME); пока HP
                // растёт, рендер плавно перезапускает цикл. Никаких волн, осколков и
                // вспышек удара — только ровное высветление и пульс яркости.
                if(active && !upgrading && healing > 0.5 && appear >= 0.995){
                    float ph = clamp(healPhase, 0.0, 1.0);
                    float pulse = healPulse(ph);
                    float hm = smoothstep(0.0, 0.08, edge) * cellFade;

                    // Лёгкое высветление тела ячейки (становится чуть светлее).
                    float lightA = bodyMask * cellFade * pulse * 0.055;
                    premult = mix(brightTeam, coreLight, 0.62) * lightA + premult * (1.0 - lightA);
                    alpha = lightA + alpha * (1.0 - lightA);

                    // Мягкое ровное свечение по телу, внутреннему краю и штриховке.
                    emis += mix(brightTeam, coreLight, 0.55) * bodyMask * hm * pulse * 0.080;
                    emis += mix(brightTeam, lineCol, 0.45) * exp(-edge / 0.16) * hm * pulse * 0.22;
                    emis += mix(lineCol, coreLight, 0.40) * hatchMask(rel, t) * hm * pulse * 0.075;
                    emis += lineCol * seamCore * cellFade * 0.055 * pulse;
                }

                // Повреждённая ячейка — тёплое золотисто-оранжевое дыхание.
                if(hpFrac < 0.40 && active){
                    float low = 1.0 - hpFrac / 0.40;
                    float flick = 0.65 + 0.35 * sin(t * 1.9 + id.x * 3.1 + id.y * 1.7);
                    emis += vec3(1.0, 0.42, 0.14) * low * flick * (0.050 * seam + 0.016 * bodyMask) * cellFade;
                    emis += vec3(1.0, 0.36, 0.12) * low * (0.06 * exp(-edge / 0.18)) * cellFade * flick;
                }
            }else if(!assembling){
                // Пусто. Тлеющие угли — только если ячейка была разрушена (tier>0).
                if(aux > 0.5 && tier > 0.5){
                    float ember = 0.55 + 0.45 * sin(t * 1.4 + id.x * 2.1 + id.y * 1.3);
                    emis += vec3(1.0, 0.42, 0.14) * seam * cellFade * (0.09 + 0.10 * ember);
                    float spark = smoothstep(0.78, 0.97, hash21(id + floor(t * 1.6)));
                    emis += vec3(1.0, 0.70, 0.34) * spark * bodyMask * cellFade * 0.08;
                }
            }

            // --- Восстановление/сборка (state 2): свечение по краю + штриховка + осколки ---
            if(assembling){
                float prog = clamp(aux, 0.0, 1.0);
                vec3 buildCol = mix(brightTeam, coreLight, 0.42);
                if(tier > 0.5) buildCol = mix(buildCol, vec3(0.99, 0.86, 1.0), 0.32);
                float scanY = mix(-0.84, 0.84, prog);
                float dy = (rel.y - scanY) / 0.13;
                float scan = exp(-dy * dy) * smoothstep(0.0, 0.06, edge);
                float built = (1.0 - smoothstep(scanY - 0.05, scanY + 0.05, rel.y)) * bodyMask;
                float shimmer = 0.82 + 0.18 * sin(t * 2.0 + rel.y * 3.0 + id.x * 1.3);

                float buildA = built * cellFade * (0.08 + 0.08 * prog);
                premult = buildCol * buildA + premult * (1.0 - buildA);
                alpha = buildA + alpha * (1.0 - buildA);

                // Штриховка внутри собираемой ячейки.
                float htS = hatchMask(rel, t);
                emis += buildCol * htS * bodyMask * cellFade * (0.24 + 0.14 * prog) * shimmer;

                // Свечение по краю (внутренний контур + яркий шов) и скан-линия.
                float edgeGlowS = exp(-edge / 0.16) * bodyMask * cellFade;
                emis += mix(buildCol, coreLight, 0.35) * edgeGlowS * (0.22 + 0.20 * prog) * shimmer;
                emis += coreLight * cellFade * (0.06 * built + 0.78 * scan) * (0.72 + 0.28 * shimmer);
                emis += lineCol * seamCore * cellFade * (0.52 + 0.34 * prog);
                emis += lineCol * seamGlow * cellFade * (0.18 + 0.12 * prog);

                // Поднимающиеся светящиеся осколки-ромбики внутри гекса.
                for(int j = 0; j < 2; j++){
                    float fj = float(j);
                    float sph = fract(t * 0.78 + hash21(id + fj * 5.3 + 1.7) + fj * 0.5);
                    vec2 sp = vec2((hash21(id + fj * 3.1 + 9.0) - 0.5) * 0.82, mix(-0.76, 0.76, sph));
                    vec2 dr2 = rel - sp;
                    float dia = exp(-(abs(dr2.x) + abs(dr2.y)) / 0.075);
                    emis += coreLight * dia * built * sin(sph * PI) * (0.34 + 0.30 * prog);
                }
            }

            // --- Апгрейд активной ячейки (state 3): плавный сиренево-белый каскад ---
            // Огибающие mid/edgeEnv равны 0 на старте и в конце, поэтому состояние
            // переключается без рывка; после завершения ExoRenderer включает
            // мягкий пульс регенерации (плавное «оседание» апгрейда).
            if(upgrading){
                float prog = clamp(aux, 0.0, 1.0);
                float easeU = prog * prog * (3.0 - 2.0 * prog);
                float mid = sin(prog * PI);
                float edgeEnv = smoothstep(0.0, 0.10, prog) * (1.0 - smoothstep(0.88, 1.0, prog));
                vec3 upCol = mix(coreLight, vec3(1.0, 0.93, 1.0), 0.55);

                // Основной мягкий скан сверху вниз + догоняющий след.
                float scanY = mix(0.88, -0.88, easeU);
                float dy = (rel.y - scanY) / 0.15;
                float scanU = exp(-dy * dy) * smoothstep(0.0, 0.07, edge);
                float echoY = mix(0.88, -0.88, clamp(easeU - 0.12, 0.0, 1.0));
                float dy2 = (rel.y - echoY) / 0.11;
                float scanEcho = exp(-dy2 * dy2) * smoothstep(0.0, 0.07, edge) * 0.45 * smoothstep(0.08, 0.25, prog);
                float built = (1.0 - smoothstep(scanY - 0.06, scanY + 0.06, rel.y));

                // Тёплое тело ячейки: проявляется к середине апгрейда и плавно гаснет к концу.
                float warmA = bodyMask * cellFade * (0.05 + 0.10 * mid) * (0.40 + 0.60 * built);
                warmA = clamp(warmA, 0.0, 0.26);
                premult = upCol * warmA + premult * (1.0 - warmA);
                alpha = warmA + alpha * (1.0 - warmA);

                float gp = 0.5 + 0.5 * sin(t * 2.2 + rel.y * 2.4 + id.x + id.y * 0.7);
                float htG = hatchMask(rel, t);
                emis += upCol * cellFade * ((0.95 * scanU + 0.50 * scanEcho) * (0.65 + 0.35 * mid)
                    + htG * bodyMask * 0.26 * (0.35 + 0.65 * mid)
                    + seamCore * edgeEnv * (0.55 + 0.30 * gp)
                    + seamGlow * edgeEnv * 0.35
                    + bodyMask * 0.028 * mid * gp);
                float edgeGlowU = exp(-edge / 0.18) * bodyMask * cellFade;
                emis += mix(upCol, coreLight, 0.45) * edgeGlowU * edgeEnv * (0.30 + 0.25 * gp);
            }

            // --- УДАР: сочная вспышка + звёздные лучи + осколки СТРОГО внутри одного гекса ---
            for(int i = 0; i < 4; i++){
                float age = u_hitAge[i];
                float str = u_hitStr[i];
                if(age > 0.001 && age < HIT_LIFE && str > 0.01){
                    vec2 hid = hexCellId(u_hitPos[i]);
                    if(abs(hid.x - id.x) < 0.1 && abs(hid.y - id.y) < 0.1){
                        float life = clamp(age / HIT_LIFE, 0.0, 1.0);
                        float fade = pow(1.0 - life, 1.7);
                        float hm = smoothstep(0.0, 0.07, edge) * cellFade;
                        // Мягкий отклик ячейки: яркость растёт с уроном (0.56 → 1.35).
                        float glowOnly = clamp(u_hitGlow[i], 0.0, 1.0);
                        float gain = mix(HIT_DIM, 1.35, clamp(u_hitBright[i], 0.0, 1.0))
                            * mix(1.0, 1.85, glowOnly);
                        // Отклик самой ячейки: мягкая штриховка и подсветка края гекса.
                        float htI = hatchMask(rel, t);
                        emis += mix(lineCol, coreLight, 0.35) * htI * hm * fade * str * gain * mix(0.16, 0.22, glowOnly);
                        float hitEdge = exp(-edge / 0.15) * hm * fade * str * gain * mix(0.40, 0.62, glowOnly);
                        emis += mix(brightTeam, coreLight, 0.40) * hitEdge;
                        // Ненаправленный урон (glowOnly=1): ровная мягкая заливка ячейки,
                        // чтобы щит подсветился без вспышки-анимации и частиц.
                        emis += mix(brightTeam, coreLight, 0.50) * bodyMask * hm * fade * str * gain * glowOnly * 0.16;
                    }
                }
            }
        }
    }

    // ======================================================================
    // 3. КРОМКА КУПОЛА: «ДЫХАНИЕ» КОНТУРА (цикл 3.4 с) + МЯГКИЕ КОЛЬЦА
    // ======================================================================
    float rimK = 0.86 + 0.20 * hpGlobal;
    // Плавная синусоида 0..1 с периодом 3.4 с: яркость и толщина внешнего обода.
    float rimBr = 0.5 + 0.5 * sin(t * 1.8480);
    float coreRim = exp(-abs(dr) / max(1.5 * px, 0.0046 + 0.0028 * rimBr));
    vec3 rimWhite = mix(coreLight, vec3(1.0, 0.94, 1.0), 0.55);
    vec3 rimCoreCol = mix(lineCol, rimWhite, 0.42);
    // Насыщенный розово-фиолетовый ореол снаружи (как на референсе).
    vec3 rimPink = mix(brightTeam, vec3(1.0, 0.40, 0.84), 0.70);
    // Чёткая яркая бело-сиреневая кромка (не выбеленная) + мягкое сиреневое свечение.
    emis += rimCoreCol * coreRim * arcAA * (0.60 + 0.11 * rimBr) * rimK;
    emis += mix(brightTeam, coreLight, 0.45) * innerRim * arcAA * (0.16 + 0.05 * rimBr) * rimK;
    emis += rimPink * outerHalo * arcAA * (0.44 + 0.08 * rimBr) * rimK;
    // Широкий мягкий ореол-свечение (bloom) снаружи и лёгкое внутреннее свечение.
    emis += mix(brightTeam, lineCol, 0.50) * outerBloom * arcAA * (0.16 + 0.04 * rimBr) * rimK;
    emis += mix(brightTeam, coreLight, 0.40) * innerBloom * arcAA * 0.055 * rimK;

    // Тонкие статичные концентрические кольца у кромки (едва заметные).
    float rimRing2 = exp(-abs(s - 0.962) / 0.0040);
    float rimRing3 = exp(-abs(s - 0.922) / 0.0032);
    emis += lineCol * (rimRing2 * 0.08 + rimRing3 * 0.045) * arcAA * rimK;

    // Радиальные стенки частичного сектора: такая же яркая кромка + внутреннее
    // свечение + наружный ореол/bloom, как по внешнему радиусу. Сектор выглядит
    // завершённой фигурой, а не «вырезанным куском»; эффекты равномерны по краям.
    if(span < 359.5){
        float wallRimD = max(1.7 * px, 0.0052 + 0.0032 * rimBr);
        float wallInside = smoothstep(-arcHalfAA, arcHalfAA, arcGlowD);
        float wallOutside = 1.0 - wallInside;
        float wallOutD = max(-arcGlowD, 0.0);
        float wallInD = max(arcGlowD, 0.0);
        // Не выходим за внешний радиус формы (уголки стенок сходятся с ободом).
        float wallShapeK = 1.0 - smoothstep(1.0, 1.045, s);
        float wallEdge = exp(-abs(signedArcD) / wallRimD) * wallShapeK;
        float wallInner = exp(-wallInD / 0.064) * wallInside * inside;
        float wallHalo = exp(-wallOutD / 0.028) * wallOutside * (1.0 - smoothstep(0.022, 0.050, wallOutD)) * wallShapeK;
        float wallBloom = exp(-wallOutD / 0.070) * wallOutside * (1.0 - smoothstep(0.050, 0.095, wallOutD)) * wallShapeK;
        emis += rimCoreCol * wallEdge * (0.60 + 0.11 * rimBr) * rimK;
        emis += mix(brightTeam, coreLight, 0.45) * wallInner * (0.16 + 0.05 * rimBr) * rimK;
        emis += rimPink * wallHalo * (0.44 + 0.08 * rimBr) * rimK;
        emis += mix(brightTeam, lineCol, 0.50) * wallBloom * (0.16 + 0.04 * rimBr) * rimK;
        emis += mix(brightTeam, coreLight, 0.40) * exp(-wallInD / 0.140) * wallInside * inside * 0.055 * rimK;
    }

    // ======================================================================
    // 4. ТИХИЕ ИСКРЫ ПО КРОМКЕ: редкие мелкие золотистые частицы, плавно
    //    дрейфующие вдоль границы купола; каждая видна лишь малую часть цикла.
    // ======================================================================
    float sparkWhite = 1.0;
    for(int k = 0; k < 12; k++){
        float fk = float(k);
        float h1 = hash11(fk * 5.31 + 1.37);
        float h2 = hash11(fk * 9.73 + 4.11);
        float h3 = hash11(fk * 3.11 + 7.73);
        float dir = (mod(fk, 2.0) < 0.5) ? 1.0 : -1.0;
        float angS = h1 * 6.2831853 + t * (0.045 + 0.040 * h2) * dir;
        // Мелкие точки-искринки рассыпаны у кромки и чуть внутри неё.
        float sS = 0.900 + 0.082 * h3 + 0.005 * sin(t * 0.55 + fk * 1.9);
        vec2 dirv = vec2(cos(angS), sin(angS));
        float bound;
        if(u_shape < 0.5){
            bound = 1.0;
        }else if(u_shape < 1.5){
            float nrm = floor((angS - PI / 6.0) / (PI / 3.0) + 0.5) * (PI / 3.0) + PI / 6.0;
            bound = 0.8660254 / max(0.2, cos(angS - nrm));
        }else{
            bound = 0.70710678 / max(0.2, max(abs(dirv.x), abs(dirv.y)));
        }
        vec2 sp = dirv * bound * sS;
        vec2 d = p - sp;
        float dd = dot(d, d);
        // Мягкое мерцание: часть искр видна почти всегда, часть — вспыхивает.
        float tw = 0.5 + 0.5 * sin(t * (0.46 + 0.34 * h1) + fk * 2.7);
        tw = smoothstep(0.40 + 0.20 * h2, 0.90, tw);
        tw *= tw;
        float sz = max(1.25 * px, 0.0026) * (0.75 + 0.55 * h2);
        float core = exp(-dd / (sz * sz));
        float glow = exp(-dd / (sz * sz * 12.0));
        vec3 sparkCol = mix(coreLight, vec3(1.0, 0.97, 1.0), 0.50 * sparkWhite);
        emis += sparkCol * (core * 1.00 + glow * 0.22) * (0.35 + 0.65 * tw) * inBody * arcAA;
    }

    // ======================================================================
    // 5. (Боковые стенки частичного сектора рисуются в секции 3 той же кромкой.)
    // ======================================================================

    // ======================================================================
    // КРУГОВЫХ ВОЛН/КОЛЕЦ НЕТ: волна апгрейда (u_progress), импульс действия
    // (u_actionPulse) и радиальные кольцевые пульсации в состояниях
    // boost/fuel/heat/throttle/glitch убраны полностью. Ниже — только
    // равномерное (без радиальных колец) изменение оттенка/яркости.
    // ======================================================================

    // ======================================================================
    // 10. РАЗГОН ЯДРА (равномерный холодный оттенок, без колец)
    // ======================================================================
    if(u_boost > 0.01){
        float bp = 0.5 + 0.5 * sin(t * 1.6);
        emis += vec3(0.45, 0.85, 1.0) * u_boost * inBody * arcAA * (0.012 * (0.25 + 0.75 * fres) + 0.032 * bp * fres);
    }

    // ======================================================================
    // 11. ОТТЕНОК ТОПЛИВА (равномерный, без колец)
    // ======================================================================
    if(u_fuel > 1.5){
        float fuelK = u_fuel > 2.5 ? 1.0 : 0.6;
        float fp = 0.5 + 0.5 * sin(t * 1.25);
        vec3 fcol = u_fuel > 2.5 ? vec3(1.0, 0.82, 0.42) : vec3(0.68, 0.50, 1.0);
        emis += fcol * fuelK * fp * inBody * arcAA * (0.010 + 0.018 * fres);
    }

    // ======================================================================
    // 12. НАГРЕВ КУПОЛА (равномерное тёплое дыхание, без колец)
    // ======================================================================
    if(u_domeHeat > 0.01){
        float hh = smoothstep(0.32, 1.0, u_domeHeat);
        float heatPulse = 0.72 + 0.28 * sin(t * 1.8);
        emis += vec3(1.0, 0.40, 0.12) * hh * heatPulse * (0.018 * inBody + 0.085 * innerRim + 0.060 * outerHalo) * arcAA;
    }

    // ======================================================================
    // 13. ПЕРЕГРЕВ/ТРОТТЛИНГ (равномерное тёплое свечение, без колец)
    // ======================================================================
    if(u_throttle > 0.01){
        float th = clamp(u_throttle, 0.0, 1.0);
        float fl = 0.72 + 0.28 * sin(t * 1.9);
        emis += vec3(1.0, 0.40, 0.12) * th * fl * (0.065 * innerRim + 0.050 * outerHalo) * arcAA;
    }

    // ======================================================================
    // 14. НЕДАВНИЙ УРОН (равномерное мерцание, без колец)
    // ======================================================================
    if(u_glitch > 0.02){
        float g = clamp(u_glitch, 0.0, 1.0);
        float fl = 0.5 + 0.5 * sin(t * 3.6);
        emis += vec3(1.0, 0.50, 0.20) * g * fl * 0.040 * (innerRim + outerHalo) * arcAA;
    }

    // ======================================================================
    // ФИНАЛЬНАЯ КОМПОНОВКА: straight alpha для Blending.normal
    // ======================================================================
    emis = max(emis, vec3(0.0));
    float peak = max(emis.r, max(emis.g, emis.b));
    if(peak < 0.0025 && alpha < 0.004) discard;

    if(u_throttle > 0.01){
        float th = clamp(u_throttle, 0.0, 1.0);
        vec3 warm = premult * vec3(1.06, 0.78, 0.58) + vec3(0.020, 0.007, 0.003) * (alpha + 0.20);
        premult = mix(premult, warm, th * 0.34);
    }

    vec3 P = premult + emis;
    // Для normal-blend straight alpha: alpha = max(фоновая плёнка, пик яркости P),
    // тогда outRgb = P/outA <= 1 и оттенок не выбеливается делением.
    float pMax = max(P.r, max(P.g, P.b));
    float outA = max(clamp(alpha, 0.0, 1.0), clamp(pMax, 0.0, 1.0));
    outA = clamp(outA, 0.0, 1.0);
    if(outA < 0.004) discard;

    vec3 outRgb = clamp(P / outA, 0.0, 1.0);
    gl_FragColor = vec4(outRgb, outA);
}
