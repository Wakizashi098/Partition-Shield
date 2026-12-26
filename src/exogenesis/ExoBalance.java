package exogenesis;

import arc.graphics.Color;
import exogenesis.shield.ShieldShape;
import mindustry.content.Items;
import mindustry.content.Liquids;
import mindustry.type.Item;
import mindustry.type.Liquid;

/**
 * Баланс Partition Shield.
 *
 *  - Щит состоит из крупных pointy-top гексагональных ячеек (радиус 2 тайла = 16 px),
 *    обрезанных формой купола и угловым сектором. HP ячейки масштабируется долей её площади.
 *  - Радиус купола уровня L = 5 * L тайлов (L1=5, L10=50).
 *  - HP целой ячейки плавно растёт от 50 (L1) до 5000 (L10): 50 * 100^((L-1)/9);
 *    с учётом обрезки L1-круг даёт ~378 HP.
 *  - Ядро команды: 8 куполов + 2 за расширение (макс. 26), питание 250 + 250*сумма уровней.
 *  - Тепло/охлаждение ядра и купола, топливо, реле и проекторы — см. константы ниже.
 */
public final class ExoBalance{
    private ExoBalance(){}

    public static final int MAX_LEVEL = 10;
    public static final float TILE = 8f;

    // ---- Крупные гексагональные ячейки (pointy-top, радиус 2 тайла) ----
    /** Радиус описанной окружности ячейки в тайлах (2 тайла = 16 px). */
    public static final float HEX_RADIUS_TILES = 2f;
    /** Радиус описанной окружности ячейки в пикселях мира. */
    public static final float HEX_RADIUS_PX = TILE * HEX_RADIUS_TILES;
    /** Полная высота гекса (2 радиуса) — масштаб для эффектов/отрисовки. */
    public static final float CELL_PX = HEX_RADIUS_PX * 2f;
    /** Радиус вписанной окружности гекса (апофема). */
    public static final float HEX_INRADIUS = HEX_RADIUS_PX * 0.8660254f;
    /** Площадь целой гексагональной ячейки. */
    public static final double HEX_FULL_AREA = 1.5 * Math.sqrt(3.0) * HEX_RADIUS_PX * HEX_RADIUS_PX;
    /** Минимальная доля площади, при которой ячейка считается покрытой. */
    public static final float COVER_EPS = 1e-6f;

    // ---- Геометрия купола ----
    /** Базовый радиус L1 в тайлах. */
    public static final double BASE_RADIUS_TILES = 5.0;
    /** Радиус = 5 * L (L1=5, L2=10, ... L10=50). */
    public static final double RADIUS_STEP_TILES = 5.0;
    public static final double COMPACT_BASE_TILES = 3.0;
    public static final double COMPACT_STEP_TILES = 2.0;
    public static final float MAX_RADIUS_TILES = 400f;

    /** HP целой (необрезанной) ячейки на L1. */
    public static final double BASE_HP = 50.0;
    /** HP целой (необрезанной) ячейки на L10. */
    public static final double MAX_HP = 5000.0;
    /**
     * Плавный геометрический рост HP за уровень: от 50 (L1) до 5000 (L10) за 9 шагов,
     * множитель 100^(1/9) ≈ 1.6681 (L2≈83.4, L5≈387.1, L10=5000).
     */
    public static final double HP_MULT = Math.pow(MAX_HP / BASE_HP, 1.0 / (MAX_LEVEL - 1));
    /** Новый/починенный/строящийся сегмент имеет 10% прочности. */
    public static final float INITIAL_HP_FRAC = 0.10f;

    // ---- Дуга (угловая зона) ----
    public static final int ARC_STEP_DEG = 45;
    public static final int ARC_STEPS = 8; // 360 / 45

    // ---- Установка ----
    /** T1: уровни 1-3, T2: до 6, T3: до 10. */
    public static final int[] TIER_LEVEL_CAP = {0, 3, 6, 10};
    public static final float[] TIER_SPEED_MULT = {0f, 1.0f, 1.15f, 1.3f};
    public static final float[] TIER_POWER_USE = {0f, 1.5f, 6.0f, 13.5f}; // обычная энергия/тик
    /** Период запуска части проектором: T1=3с, T2=2с, T3=1с. */
    public static final float[] TIER_PERIOD_SEC = {0f, 3.0f, 2.0f, 1.0f};
    public static final float PROJECTOR_ATTACH_INTERVAL = 1.0f; // deprecated, kept for compat
    public static final int MAX_STARTS_PER_TICK = 8;

    // ---- Сборка/ремонт ----
    public static final float DEPLOY_TIME = 0.40f;
    public static final float REPAIR_TIME = 1.0f;
    public static final float TIME_PER_LEVEL = 0.05f;

    // ---- Регенерация ----
    /** L1 = 1%/с, L2 = 2%/с, ... L10 = 10%/с от максимума HP. */
    public static final float REGEN_FRAC_PER_LEVEL = 0.01f;
    /** 1 HP регенерации стоит 2 обычной энергии из буфера шаблона. */
    public static final float REGEN_ENERGY_PER_HP = 2f;
    /** После 3 с без урона регенерация ускоряется x3. */
    public static final float REGEN_CALM_TIME = 3.0f;
    public static final float REGEN_CALM_MULT = 3.0f;
    /** Длительность мягкого визуального появления ячейки после установки/ремонта (с). */
    public static final float CELL_FADE_IN_TIME = 1.6f;
    /**
     * Период мягкого пульса визуальной регенерации ячейки (с): ячейка чуть светлеет
     * и плавно пульсирует. Пока HP растёт, цикл плавно повторяется (без волн/частиц).
     */
    public static final float HEAL_WAVE_TIME = 0.55f;

    // ---- Ядро ----
    public static final int CORE_BASE_DOMES = 8;
    public static final int CORE_DOMES_PER_UPGRADE = 2;
    public static final int MAX_CORE_LEVEL = 10;
    public static final int MAX_CORE_EXTENSIONS = MAX_CORE_LEVEL - 1;
    public static final float CORE_POWER_BASE = 250f;
    public static final float CORE_POWER_PER_DOME_LEVEL = 250f;
    public static final float CORE_EXTENSION_POWER = 250f;
    public static final float CORE_HEAT_CAPACITY = 10_000f;
    public static final float CORE_HEAT_BASE = 0f;
    public static final float CORE_HEAT_PER_DOME_LEVEL = 100f;
    public static final float CORE_COOLANT_PER_LEVEL = 25f;
    /**
     * Показатель степени нелинейного расхода охлаждения ядра:
     * need = 25 * totalDomeLevels^0.95 (1 ур. = 25/с, 64 ур. ≈ 1300/с вместо 1600/с).
     */
    public static final float CORE_COOLANT_EXPONENT = 0.95f;
    /** 1 SuperCooledCryogen снимает 5 тепла. */
    public static final float COOLANT_HEAT_REMOVAL = 5f;
    public static final float CORE_HEAT_BOOST_START = 0.65f;
    public static final float CORE_HEAT_BOOST_END = 0.75f;
    public static final float CORE_HEAT_BOOST = 1.3f;
    public static final float CORE_LIQUID_CAPACITY = 60f;

    // ---- Проектор шаблона ----
    public static final float TEMPLATE_ZONE_TILES = 10f;
    public static final float RELAY_ZONE_TILES = 10f;
    public static final float TEMPLATE_ZONE_PX = TEMPLATE_ZONE_TILES * TILE;
    public static final float RELAY_ZONE_PX = RELAY_ZONE_TILES * TILE;
    public static final float TEMPLATE_INSTALL_COST = 25f;
    public static final float TEMPLATE_CHARGE_RATE = 1_000_000f;
    public static final float TEMPLATE_POWER_CAPACITY = 10_000f;
    /**
     * Охлад на одну часть: 5 ед. SuperCooledCryogen (25 тепла). Раньше было 25 ед./125 тепла
     * «залпом»: бак не успевал пополняться, и купол почти сразу уходил в перегрев.
     * Теперь часть берёт из бака до 5 ед. (сколько есть — столько и снимает тепла),
     * а пока купол горячий, шаблон дополнительно плавно тянет охлад из бака.
     */
    public static final float TEMPLATE_COOLANT_PER_PIECE = 5f;
    public static final float TEMPLATE_COOLANT_COOLING = TEMPLATE_COOLANT_PER_PIECE * COOLANT_HEAT_REMOVAL;
    public static final float TEMPLATE_HEAT_PER_PIECE = TEMPLATE_COOLANT_PER_PIECE * COOLANT_HEAT_REMOVAL;
    public static final float TEMPLATE_HEAT_CAPACITY = 1000f;
    /** Пассивное рассеивание тепла куполом, тепла/с (было 1/с — купол грелся слишком быстро). */
    public static final float TEMPLATE_PASSIVE_COOLING = 8f;
    /** Максимальный расход охлада из бака шаблона на непрерывное охлаждение горячего купола, ед./с. */
    public static final float TEMPLATE_COOLANT_DRAIN_PER_SEC = 40f;
    public static final float IMPULSE_DELAY_PER_TILE = 0.1f;
    public static final int TEMPLATE_ITEM_CAPACITY = 80;
    /** Ёмкость бака охлада шаблона (было 60 — мало для ровной подачи). */
    public static final float TEMPLATE_LIQUID_CAPACITY = 120f;

    // ---- Топливо ----
    public static final int FUEL_NONE = 0;
    public static final int FUEL_COAL = 1;
    public static final int FUEL_THORIUM = 2;
    public static final int FUEL_KINETIC = 3;
    /** 1 предмет/с за уровень щита, пока щит существует. */
    public static final float FUEL_PER_LEVEL_SEC = 1f;
    public static final float[] FUEL_HP_MULT = {1f, 0.5f, 1f, 1.5f};
    public static final float[] FUEL_REGEN_MULT = {1f, 0.2f, 1f, 1.5f};

    // ---- Охладитель ----
    public static final float COOLER_CRYO_USE = 1.0f;
    public static final float COOLER_OUTPUT_RATE = 1.0f;
    public static final float COOLER_POWER_USE = 0.6f;
    public static final float COOLER_COOLING_EQUIVALENT = COOLER_OUTPUT_RATE * 60f * COOLANT_HEAT_REMOVAL;

    // ---- Проектор щита: жидкости/перегрев ----
    public static final boolean PROJECTOR_HAS_LIQUIDS = true;
    public static final float PROJECTOR_OVERHEAT_THRESHOLD = 0.85f;
    public static final float PROJECTOR_OVERHEAT_HYSTERESIS = 0.75f;
    public static final float PROJECTOR_HEAT_CAPACITY = 500f;
    /**
     * Тепло/с, выделяемое проектором ТОЛЬКО пока он реально материализует сегмент
     * (в простое проектор не греется). 4 < пассивного охлаждения 5/с, поэтому даже
     * при непрерывной сборке/ремонте проектор не перегревается и успевает ставить
     * щиты одновременно с остальными; жидкости лишь ускоряют сброс тепла.
     */
    public static final float PROJECTOR_HEAT_GEN_PER_SEC = 4f;
    public static final float PROJECTOR_PASSIVE_COOLING = 5f;

    /** Тепло/с, снимаемое единицей жидкости (вода 0.1, криоген 1.0, SuperCooledCryogen 5.0). */
    public static float projectorCoolingPerLiquid(Liquid liquid){
        if(liquid == null) return 0f;
        if(liquid == Liquids.water) return 0.1f;
        if(liquid == Liquids.cryofluid) return 1.0f;
        if(liquid == ExoMod.superCooledCryogen) return 5.0f;
        return 0.1f;
    }

    public static int clampLevel(int level){
        return level < 1 ? 1 : Math.min(level, MAX_LEVEL);
    }

    public static int clampCoreLevel(int level){
        return level < 1 ? 1 : Math.min(level, MAX_CORE_LEVEL);
    }

    public static int clampTier(int tier){
        return tier < 1 ? 1 : Math.min(tier, 3);
    }

    public static int coreLevelFromExtensions(int extensions){
        return clampCoreLevel(1 + Math.max(0, extensions));
    }

    public static int coreDomeCapacity(int coreLevel){
        return CORE_BASE_DOMES + CORE_DOMES_PER_UPGRADE * (clampCoreLevel(coreLevel) - 1);
    }

    public static float corePowerPerSec(int totalDomeLevels){
        return CORE_POWER_BASE + CORE_POWER_PER_DOME_LEVEL * Math.max(0, totalDomeLevels);
    }

    public static float corePowerPerSec(int totalDomeLevels, int extensionCount){
        return CORE_POWER_BASE + CORE_POWER_PER_DOME_LEVEL * Math.max(0, totalDomeLevels) + CORE_EXTENSION_POWER * Math.max(0, extensionCount);
    }

    public static float coreHeatPerSec(int totalDomeLevels){
        return CORE_HEAT_BASE + CORE_HEAT_PER_DOME_LEVEL * Math.max(0, totalDomeLevels);
    }

    /**
     * Требуемый расход SuperCooledCryogen ядром (ед./с): нелинейно от суммарного уровня куполов.
     * 25 * L^0.95: 1 ур. = 25/с, 8 ур. ≈ 180/с, 64 ур. ≈ 1300/с, 260 ур. ≈ 4925/с.
     * Реально жидкость тратится только при наличии тепла (см. ShieldCore.updateHeat).
     */
    public static float coreCoolantPerSec(int totalDomeLevels){
        int lv = Math.max(0, totalDomeLevels);
        if(lv <= 0) return 0f;
        return CORE_COOLANT_PER_LEVEL * (float)Math.pow(lv, CORE_COOLANT_EXPONENT);
    }

    /** Эффективность ядра от нагрева: <65% = 1, 65..75% = 1.3, >75% линейно падает до 0 на 100%. */
    public static float coreHeatEfficiency(float heatFrac){
        float f = Math.max(0f, Math.min(1f, heatFrac));
        if(f < CORE_HEAT_BOOST_START) return 1f;
        if(f <= CORE_HEAT_BOOST_END) return CORE_HEAT_BOOST;
        return CORE_HEAT_BOOST * Math.max(0f, 1f - (f - CORE_HEAT_BOOST_END) / (1f - CORE_HEAT_BOOST_END));
    }

    /** HP целой ячейки: плавный рост 50 (L1) -> 5000 (L10), 50 * 100^((L-1)/9). */
    public static float hp(int level){
        level = clampLevel(level);
        return (float)(BASE_HP * Math.pow(MAX_HP / BASE_HP, (level - 1) / (double)(MAX_LEVEL - 1)));
    }

    public static double rawRadiusTiles(int level){
        level = clampLevel(level);
        return BASE_RADIUS_TILES + RADIUS_STEP_TILES * (level - 1);
    }

    public static double compactRadiusTiles(int level){
        level = clampLevel(level);
        return COMPACT_BASE_TILES + COMPACT_STEP_TILES * (level - 1);
    }

    public static int tierLevelCap(int tier){
        tier = Math.max(0, Math.min(tier, 3));
        return TIER_LEVEL_CAP[tier];
    }

    public static float tierPowerUse(int tier){
        return TIER_POWER_USE[clampTier(tier)];
    }

    public static float tierSpeed(int tier){
        return TIER_SPEED_MULT[clampTier(tier)];
    }

    public static float regenFracPerSec(int level){
        return REGEN_FRAC_PER_LEVEL * clampLevel(level);
    }

    /** Кулдаун восстановления сломанного сегмента: 1.0с на L1, 0.9с на L2, ... 0.1с на L10. */
    public static float rebuildCooldown(int level){
        return 1.0f - 0.1f * (clampLevel(level) - 1);
    }

    public static float fuelHpMult(int fuelKind){
        return FUEL_HP_MULT[Math.max(0, Math.min(3, fuelKind))];
    }

    public static float fuelRegenMult(int fuelKind){
        return FUEL_REGEN_MULT[Math.max(0, Math.min(3, fuelKind))];
    }

    public static int fuelKindOf(Item item){
        if(item == null) return FUEL_NONE;
        if(item == Items.surgeAlloy) return FUEL_KINETIC;
        if(item == Items.thorium) return FUEL_THORIUM;
        if(item == Items.coal) return FUEL_COAL;
        return FUEL_NONE;
    }

    public static Item fuelItem(int fuelKind){
        return switch(fuelKind){
            case FUEL_COAL -> Items.coal;
            case FUEL_THORIUM -> Items.thorium;
            case FUEL_KINETIC -> Items.surgeAlloy;
            default -> null;
        };
    }

    public static String fuelName(int fuelKind){
        return switch(fuelKind){
            case FUEL_COAL -> "Coal";
            case FUEL_THORIUM -> "Thorium";
            case FUEL_KINETIC -> "Kinetic Alloy";
            default -> "None";
        };
    }

    public static float deployTime(int level, int tier){
        return (float)(DEPLOY_TIME * (1.0 + TIME_PER_LEVEL * (clampLevel(level) - 1)) / tierSpeed(tier));
    }

    public static float repairTime(int level, int tier){
        return (float)(REPAIR_TIME * (1.0 + TIME_PER_LEVEL * (clampLevel(level) - 1)) / tierSpeed(tier));
    }

    /**
     * Яркость цвета щита по доле HP: 0 (чёрный) при HP <= 10%, плавно 0..1 к 100%.
     */
    public static float healthBrightness(float hpFrac){
        float f = Math.max(0f, Math.min(1f, hpFrac));
        if(f <= 0.10f) return 0f;
        return (f - 0.10f) / 0.90f;
    }

    /**
     * Цвет щита по прочности: чёрный ниже 10% HP и плавное осветление к цвету команды выше 10%.
     * Результат пишется в out (alpha = 1).
     */
    public static Color shieldHealthColor(Color team, float hpFrac, Color out){
        float k = healthBrightness(hpFrac);
        Color t = team == null ? Color.white : team;
        if(out == null) out = new Color();
        out.set(t.r * k, t.g * k, t.b * k, 1f);
        return out;
    }

    // ------------------------------------------------------------------ гексагональная геометрия

    public static float mod360(float deg){
        float d = deg % 360f;
        return d < 0f ? d + 360f : d;
    }

    public static long cellKey(int q, int r){
        return ((long)q << 32) ^ (r & 0xffffffffL);
    }

    public static int cellQ(long key){
        return (int)(key >> 32);
    }

    public static int cellR(long key){
        return (int)key;
    }

    /** Мировое смещение центра ячейки (axial q, r) от центра купола по X. */
    public static float hexCenterX(int q, int r){
        return 1.7320508f * HEX_RADIUS_PX * (q + r * 0.5f);
    }

    public static float hexCenterY(int q, int r){
        return 1.5f * HEX_RADIUS_PX * r;
    }

    /** Полуширина квадратной таблицы (q, r) для сканирования купола радиуса radiusPx. */
    public static int gridHalfForRadius(float radiusPx){
        float reach = Math.max(0f, radiusPx) + HEX_RADIUS_PX;
        double maxQ = reach / HEX_RADIUS_PX * (1.0 / Math.sqrt(3.0) + 1.0 / 3.0);
        return Math.max(1, (int)Math.ceil(maxQ - 1e-5));
    }

    /** Ближайшая гексагональная ячейка (axial q,r) для точки (dx,dy) относительно центра купола. */
    public static long pixelToCellKey(float dx, float dy){
        float q = (0.57735027f * dx - 0.33333334f * dy) / HEX_RADIUS_PX;
        float r = (0.6666667f * dy) / HEX_RADIUS_PX;
        float s = -q - r;
        int rq = Math.round(q), rr = Math.round(r), rs = Math.round(s);
        float dq = Math.abs(rq - q), dr = Math.abs(rr - r), ds = Math.abs(rs - s);
        if(dq > dr && dq > ds){
            rq = -rr - rs;
        }else if(dr > ds){
            rr = -rq - rs;
        }
        return cellKey(rq, rr);
    }

    /** Точка (dx,dy) относительно центра купола лежит в угловом секторе [startStep*45°, +spanSteps*45°). */
    public static boolean pointInArc(float dx, float dy, int startStep, int spanSteps){
        int span = Math.max(1, Math.min(ARC_STEPS, spanSteps));
        if(span >= ARC_STEPS) return true;
        if(dx * dx + dy * dy < 1e-8f) return true;
        float deg = (float)Math.toDegrees(Math.atan2(dy, dx));
        float startDeg = mod360(Math.floorMod(startStep, ARC_STEPS) * (float)ARC_STEP_DEG);
        float rel = mod360(deg - startDeg);
        return rel < span * (float)ARC_STEP_DEG - 0.0001f;
    }

    /** Центр ячейки (q,r) лежит внутри формы купола радиуса radiusPx. */
    public static boolean cellInShape(ShieldShape shape, int q, int r, float radiusPx){
        if(radiusPx <= 0f) return false;
        ShieldShape s = shape == null ? ShieldShape.circle : shape;
        float cx = hexCenterX(q, r), cy = hexCenterY(q, r);
        return s.normalizedRadius(cx, cy, radiusPx) <= 1.0001f;
    }

    /** Центр ячейки (q,r) лежит в угловом секторе. */
    public static boolean cellInArc(int q, int r, int startStep, int spanSteps){
        return pointInArc(hexCenterX(q, r), hexCenterY(q, r), startStep, spanSteps);
    }

    /** Ячейка (q,r) имеет ненулевую площадь внутри формы/сектора. */
    public static boolean cellCovered(ShieldShape shape, float radiusPx, int q, int r, int startStep, int spanSteps){
        return cellAreaFraction(shape, radiusPx, q, r, startStep, spanSteps) > COVER_EPS;
    }

    /**
     * Доля площади гексагональной ячейки (q,r), попадающая в форму купола и угловой сектор.
     * Результат 0..1; HP сегмента = hp(level) * fuelHpMult * эта доля.
     */
    public static float cellAreaFraction(ShieldShape shape, float radiusPx, int q, int r, int startStep, int spanSteps){
        ShieldShape sh = shape == null ? ShieldShape.circle : shape;
        float radius = Math.max(0f, radiusPx);
        if(radius <= 0f) return 0f;
        int start = Math.floorMod(startStep, ARC_STEPS);
        int span = Math.max(1, Math.min(ARC_STEPS, spanSteps));

        float cx = hexCenterX(q, r), cy = hexCenterY(q, r);
        float dist = (float)Math.sqrt(cx * cx + cy * cy);
        // Все формы лежат в круге радиуса R, а ячейка — в круге радиуса HEX_RADIUS_PX вокруг центра.
        if(dist - HEX_RADIUS_PX >= radius - 1e-5f) return 0f;

        float[] hex = new float[12];
        for(int k = 0; k < 6; k++){
            float a = (float)Math.toRadians(30.0 + 60.0 * k);
            hex[k * 2] = cx + HEX_RADIUS_PX * (float)Math.cos(a);
            hex[k * 2 + 1] = cy + HEX_RADIUS_PX * (float)Math.sin(a);
        }

        // Быстрый случай: вся ячейка внутри формы (и сектора, если сектор выпуклый <= 180°).
        boolean allShape = true;
        for(int k = 0; k < 6; k++){
            if(sh.normalizedRadius(hex[k * 2], hex[k * 2 + 1], radius) > 1.0001f){
                allShape = false;
                break;
            }
        }
        if(allShape){
            if(span >= ARC_STEPS) return 1f;
            if(span <= ARC_STEPS / 2){
                boolean allArc = true;
                for(int k = 0; k < 6; k++){
                    if(!pointInArc(hex[k * 2], hex[k * 2 + 1], start, span)){
                        allArc = false;
                        break;
                    }
                }
                if(allArc) return 1f;
            }
        }

        float[] clipped = clipConvex(hex, shapePolygon(sh, radius));
        if(clipped.length < 6) return 0f;
        double area = Math.abs(polygonArea(clipped));
        if(span < ARC_STEPS){
            float startDeg = start * (float)ARC_STEP_DEG;
            float spanDeg = span * (float)ARC_STEP_DEG;
            if(span <= ARC_STEPS / 2){
                float[] wedge = clipWedge(clipped, startDeg, spanDeg);
                area = wedge.length < 6 ? 0.0 : Math.abs(polygonArea(wedge));
            }else{
                // Дополнение к сектору — выпуклый клин <= 135°; вычитаем его площадь.
                float[] comp = clipWedge(clipped, startDeg + spanDeg, 360f - spanDeg);
                double compArea = comp.length < 6 ? 0.0 : Math.abs(polygonArea(comp));
                area = Math.max(0.0, area - compArea);
            }
        }
        return (float)Math.max(0.0, Math.min(1.0, area / HEX_FULL_AREA));
    }

    /** Количество покрытых гексагональных ячеек (детерминированный порядок: r, затем q). */
    public static int coveredCellCount(ShieldShape shape, float radiusPx, int startStep, int spanSteps){
        int half = gridHalfForRadius(radiusPx);
        int n = 0;
        for(int r = -half; r <= half; r++){
            for(int q = -half; q <= half; q++){
                if(cellAreaFraction(shape, radiusPx, q, r, startStep, spanSteps) > COVER_EPS) n++;
            }
        }
        return n;
    }

    private static float[] shapePolygon(ShieldShape shape, float radius){
        switch(shape){
            case hexagon -> {
                float[] p = new float[12];
                for(int i = 0; i < 6; i++){
                    float a = (float)(i * Math.PI / 3.0);
                    p[i * 2] = radius * (float)Math.cos(a);
                    p[i * 2 + 1] = radius * (float)Math.sin(a);
                }
                return p;
            }
            case square -> {
                float k = radius * 0.70710678f;
                return new float[]{-k, -k, k, -k, k, k, -k, k};
            }
            default -> {
                // Круг аппроксимируется 720-угольником (совпадает с прототипом геометрии).
                int n = 720;
                float[] p = new float[n * 2];
                for(int i = 0; i < n; i++){
                    double a = (Math.PI * 2.0 * i) / n;
                    p[i * 2] = radius * (float)Math.cos(a);
                    p[i * 2 + 1] = radius * (float)Math.sin(a);
                }
                return p;
            }
        }
    }

    /** Отсечение выпуклого многоугольника poly выпуклым многоугольником clip (вершины против часовой стрелки). */
    private static float[] clipConvex(float[] poly, float[] clip){
        float[] cur = poly;
        int cn = clip.length / 2;
        for(int i = 0; i < cn; i++){
            int j = (i + 1) % cn;
            cur = clipHalfPlane(cur, clip[i * 2], clip[i * 2 + 1], clip[j * 2], clip[j * 2 + 1]);
            if(cur.length < 6) return new float[0];
        }
        return cur;
    }

    /** Оставляет часть выпуклого многоугольника слева от направленного ребра a->b. */
    private static float[] clipHalfPlane(float[] poly, float ax, float ay, float bx, float by){
        int n = poly.length / 2;
        if(n < 3) return new float[0];
        float ex = bx - ax, ey = by - ay;
        boolean allIn = true, anyIn = false;
        for(int i = 0; i < n; i++){
            float d = ex * (poly[i * 2 + 1] - ay) - ey * (poly[i * 2] - ax);
            if(d >= -1e-5f) anyIn = true;
            else allIn = false;
        }
        if(allIn) return poly;
        if(!anyIn) return new float[0];

        float[] out = new float[(n + 2) * 2];
        int m = 0;
        float px = poly[(n - 1) * 2], py = poly[(n - 1) * 2 + 1];
        float pd = ex * (py - ay) - ey * (px - ax);
        boolean pin = pd >= -1e-5f;
        for(int i = 0; i < n; i++){
            float qx = poly[i * 2], qy = poly[i * 2 + 1];
            float qd = ex * (qy - ay) - ey * (qx - ax);
            boolean qin = qd >= -1e-5f;
            if(pin != qin){
                float denom = pd - qd;
                if(Math.abs(denom) > 1e-12f){
                    float t = pd / denom;
                    out[m * 2] = px + (qx - px) * t;
                    out[m * 2 + 1] = py + (qy - py) * t;
                    m++;
                }
            }
            if(qin){
                out[m * 2] = qx;
                out[m * 2 + 1] = qy;
                m++;
            }
            px = qx;
            py = qy;
            pd = qd;
            pin = qin;
        }
        return java.util.Arrays.copyOf(out, m * 2);
    }

    /** Отсечение выпуклого многоугольника угловым сектором [startDeg, startDeg + spanDeg], spanDeg <= 180°. */
    private static float[] clipWedge(float[] poly, float startDeg, float spanDeg){
        float a = startDeg * (float)Math.toRadians(1.0);
        float b = (startDeg + spanDeg) * (float)Math.toRadians(1.0);
        float ax = (float)Math.cos(a), ay = (float)Math.sin(a);
        float bx = (float)Math.cos(b), by = (float)Math.sin(b);
        float[] p = clipHalfPlane(poly, 0f, 0f, ax, ay);
        if(p.length < 6) return p;
        return clipHalfPlane(p, 0f, 0f, -bx, -by);
    }

    private static double polygonArea(float[] poly){
        int n = poly.length / 2;
        double s = 0.0;
        for(int i = 0; i < n; i++){
            int j = (i + 1) % n;
            s += (double)poly[i * 2] * poly[j * 2 + 1] - (double)poly[j * 2] * poly[i * 2 + 1];
        }
        return s * 0.5;
    }
}
