package exogenesis.shield;

import arc.graphics.Color;
import arc.math.Mathf;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.io.Writes;
import exogenesis.ExoBalance;
import exogenesis.ExoConfig;
import exogenesis.ExoMod;
import exogenesis.render.ExoRenderer;
import exogenesis.world.ShieldCooler;
import exogenesis.world.ShieldCore;
import exogenesis.world.ShieldEnergyRelay;
import exogenesis.world.ShieldProjector;
import exogenesis.world.ShieldTemplateProjector;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.type.Item;

/**
 * Состояние одного купола (одного проектора шаблона): динамическая сетка крупных
 * pointy-top гексагональных сегментов (радиус 2 тайла), обрезанных формой купола
 * и угловым сектором; тепло шаблона, топливо, нагрев ядра команды,
 * сборка/ремонт/апгрейд и блокировка юнитов.
 *
 * Баланс: число сегментов вычисляется из радиуса/формы/угла; HP сегмента
 * масштабируется долей площади ячейки внутри купола; ядро одно на команду,
 * реле расширяют зону и передают импульсы с задержкой 0.1 с/тайл.
 */
public class ShieldCluster{
    public int id;
    public Team team = Team.derelict;

    /** Основной (и единственный) якорь купола — проектор шаблона. */
    public ShieldTemplateProjector.ShieldTemplateProjectorBuild templateAnchor;
    /** Каноническое ядро команды (может быть где угодно; null если ядра нет). */
    public ShieldCore.ShieldCoreBuild coreAnchor;

    public final Seq<ShieldEnergyRelay.ShieldEnergyRelayBuild> relays = new Seq<>();
    public final Seq<ShieldProjector.ShieldProjectorBuild> projectors = new Seq<>();
    public final Seq<ShieldCooler.ShieldCoolerBuild> coolers = new Seq<>();

    public float x, y;

    /** Форма купола. */
    public ShieldShape shape = ShieldShape.circle;
    /** Угловая зона: старт (0..7 шагов по 45°) и ширина (1..8 шагов). */
    public int arcStartStep = 0;
    public int arcSpanSteps = ExoBalance.ARC_STEPS;

    /** Покрытые гексагональные ячейки в детерминированном порядке (r, затем q). */
    public Segment[] segs = new Segment[0];
    /** Таблица «axial (q,r) -> индекс в segs»; -1 = ячейка не покрыта. */
    private int[] grid = new int[0];
    private int gridHalf = 0;
    private int gridSize = 0;
    private float gridRadius = -1f;
    private ShieldShape gridShape = null;
    private int gridArcStart = -1, gridArcSpan = -1;
    /** Увеличивается при каждом перестроении сетки (для рендера). */
    public int gridVersion = 0;

    public int level = 1;
    public int upgradeTo = 0;
    public boolean initialized = false;
    public boolean online = false;
    /** Поддерживается ли купол ядром (в пределах лимита куполов). */
    public boolean supported = false;
    /** Порядковый номер купола команды (для лимита). */
    public int domeIndex = -1;

    // ---- Ядро ----
    public int coreLevel = 0;
    public int domeLimit = 0;
    public int teamDomeLevels = 0;
    public boolean corePowered = false;
    /** Доля нагрева ядра 0..1 и его множитель эффективности (0..1.3). */
    public float coreHeatFrac = 0f;
    public float coreHeatMult = 0f;

    // ---- Тепло шаблона (купола) ----
    /** Тепло купола 0..1000. */
    public float heat = 0f;

    // ---- Топливо ----
    /** Текущий лучший вид топлива в шаблоне (0 = нет). */
    public int fuelKind = ExoBalance.FUEL_NONE;
    /** Последний применённый множитель HP/регена (когда топливо кончилось, HP не растёт само). */
    public float activeHpMult = 1f;
    public float activeRegenMult = 1f;
    public float fuelAccumulator = 0f;
    public int fuelConsumedTotal = 0;

    // ---- Сводка ----
    public int projectorCount = 0;
    public int poweredProjectorCount = 0;
    public int templateCount = 0;
    public int towerTierCap = 0;
    public int coveredCount = 0;
    public int activeCount = 0;
    public int brokenCount = 0;
    public int assemblingCount = 0;
    public int impulseCount = 0;
    public float lastImpulseDelay = 0f;
    public int maxActiveTier = 0;
    public int relayWorkingCount = 0;
    public int relayOffCount = 0;
    public int relayOverheatCount = 0;

    public float recentDamage = 0f;
    public float syncedRadiusTiles = 5f;
    public int appliedVersion = -1;

    /** Счётчики/состояние блокировки вражеских юнитов (для тестов и эффектов). */
    public int unitBlockCount = 0;
    public float lastRepulseX = 0f, lastRepulseY = 0f;
    /** Троттлинг визуального эффекта отталкивания (не чаще ~7 раз/с). */
    private float repulseFxTimer = 0f;
    public float lastHitX = 0f, lastHitY = 0f;

    private float[] regenBuf = new float[0];

    /** Предыдущее состояние онлайн (для обнаружения перехода активации/деактивации). */
    private boolean wasOnline = false;

    private int rr = 0;

    public ShieldCluster(){
        rebuildGrid((float)ExoBalance.BASE_RADIUS_TILES * ExoBalance.TILE);
        brokenCount = segs.length;
    }

    public static long cellKey(int gx, int gy){
        return ((long)gx << 32) ^ (gy & 0xffffffffL);
    }

    public float radiusPx(){
        if(Vars.net.client()){
            return Math.max(1f, syncedRadiusTiles) * ExoBalance.TILE;
        }
        return ExoConfig.radiusPx(level);
    }

    /** Базовая зона шаблона (без реле). */
    public boolean inBaseTemplateZone(float wx, float wy){
        if(templateAnchor == null || !templateAnchor.isValid() || templateAnchor.team != team) return false;
        return Mathf.dst2(wx, wy, templateAnchor.x, templateAnchor.y) <= ExoBalance.TEMPLATE_ZONE_PX * ExoBalance.TEMPLATE_ZONE_PX;
    }

    /** Точка внутри зоны какого-либо подключённого к куполу реле. */
    public boolean inRelayZone(float wx, float wy){
        for(int i = 0; i < relays.size; i++){
            ShieldEnergyRelay.ShieldEnergyRelayBuild r = relays.get(i);
            if(r == null || !r.isValid()) continue;
            if(Mathf.dst2(wx, wy, r.x, r.y) <= ExoBalance.RELAY_ZONE_PX * ExoBalance.RELAY_ZONE_PX) return true;
        }
        return false;
    }

    /** Точка внутри зоны купола (базовая зона шаблона + зоны его реле). */
    public boolean inZone(float wx, float wy){
        return inBaseTemplateZone(wx, wy) || inRelayZone(wx, wy);
    }

    // ------------------------------------------------------------------ сетка гексагональных ячеек

    public int gridHalf(){
        return gridHalf;
    }

    /** Индекс сегмента по axial-координатам (q,r); -1 если ячейка вне сетки/не покрыта. */
    public int gridIndex(int q, int r){
        if(gridSize <= 0) return -1;
        int ix = q + gridHalf, iy = r + gridHalf;
        if(ix < 0 || iy < 0 || ix >= gridSize || iy >= gridSize) return -1;
        return grid[iy * gridSize + ix];
    }

    public boolean coversCell(int q, int r){
        return gridIndex(q, r) >= 0;
    }

    public float segmentX(Segment s){
        return x + ExoBalance.hexCenterX(s.q, s.r);
    }

    public float segmentY(Segment s){
        return y + ExoBalance.hexCenterY(s.q, s.r);
    }

    /** Индекс сегмента для мировой точки; -1 вне купола, вне дуги или в непокрытой ячейке. */
    public int cellIndexAt(float wx, float wy){
        float dx = wx - x, dy = wy - y;
        float radius = radiusPx();
        float norm = shape.normalizedRadius(dx, dy, radius);
        if(norm < 0f || norm > 1.0001f) return -1;
        if(!ExoBalance.pointInArc(dx, dy, arcStartStep, arcSpanSteps)) return -1;
        long key = ExoBalance.pixelToCellKey(dx, dy);
        return gridIndex(ExoBalance.cellQ(key), ExoBalance.cellR(key));
    }

    private void rebuildGrid(float radius){
        int half = ExoBalance.gridHalfForRadius(radius);
        int size = half * 2 + 1;
        int[] nextGrid = new int[size * size];
        java.util.Arrays.fill(nextGrid, -1);

        ObjectMap<Long, Segment> old = new ObjectMap<>(Math.max(1, segs.length));
        for(Segment s : segs) old.put(cellKey(s.q, s.r), s);

        Seq<Segment> list = new Seq<>();
        for(int r = -half; r <= half; r++){
            for(int q = -half; q <= half; q++){
                float frac = ExoBalance.cellAreaFraction(shape, radius, q, r, arcStartStep, arcSpanSteps);
                if(frac <= ExoBalance.COVER_EPS) continue;
                Segment s = old.get(cellKey(q, r));
                if(s == null){
                    s = new Segment(list.size, q, r);
                    s.areaFraction = frac;
                }else{
                    s.index = list.size;
                    boolean fracChanged = Math.abs(s.areaFraction - frac) > 1e-6f;
                    s.areaFraction = frac;
                    if(fracChanged && s.tierLevel > 0){
                        // Форма/радиус/дуга изменились — пересчитываем максимум HP по новой доле площади.
                        float hpFrac = s.maxHp > 0f ? Mathf.clamp(s.hp / s.maxHp) : 0f;
                        s.maxHp = segmentMaxHp(s, s.tierLevel);
                        s.hp = s.maxHp * hpFrac;
                    }
                }
                list.add(s);
                nextGrid[(r + half) * size + (q + half)] = s.index;
            }
        }

        segs = list.toArray(Segment.class);
        grid = nextGrid;
        gridHalf = half;
        gridSize = size;
        gridRadius = radius;
        gridShape = shape;
        gridArcStart = arcStartStep;
        gridArcSpan = arcSpanSteps;
        coveredCount = segs.length;
        gridVersion++;
    }

    /**
     * Максимальный уровень, до которого купол может апгрейдиться: минимум из тира
     * проекторов и уровня ядра команды (0 — ядра нет, апгрейды запрещены).
     */
    public int upgradeLevelCap(){
        int byCore = Math.max(0, coreLevel);
        return Math.min(ExoBalance.MAX_LEVEL, Math.min(Math.max(0, towerTierCap), byCore));
    }

    public boolean isOnlineForIntercept(){
        return initialized && online && !Vars.net.client();
    }

    public boolean fueled(){
        return online && fuelKind != ExoBalance.FUEL_NONE;
    }

    /** Можно ли сейчас устанавливать/ремонтировать/регенерировать сегменты. */
    public boolean operational(){
        return online && fuelKind != ExoBalance.FUEL_NONE && coreHeatMult > 0.0001f;
    }

    public float glitchAmount(){
        float denom = Math.max(1f, ExoBalance.hp(level) * 6f);
        return Mathf.clamp(recentDamage / denom, 0f, 1f);
    }

    public float integrity(){
        return coveredCount <= 0 ? 0f : activeCount / (float)coveredCount;
    }

    /** Актуализирует сетку под текущие радиус/форму/дугу. */
    public void updateCoverage(){
        float radius = radiusPx();
        if(gridSize <= 0 || Math.abs(radius - gridRadius) > 0.0001f
            || gridShape != shape || gridArcStart != arcStartStep || gridArcSpan != arcSpanSteps){
            rebuildGrid(radius);
        }
        coveredCount = segs.length;
    }

    /** Меняет форму/угловую зону; сегменты вне новой зоны удаляются из сетки. */
    public void applyConfig(ShieldShape sh, int startStep, int spanSteps){
        ShieldShape ns = sh == null ? ShieldShape.circle : sh;
        int nsStart = Math.floorMod(startStep, ExoBalance.ARC_STEPS);
        int nsSpan = Math.max(1, Math.min(ExoBalance.ARC_STEPS, spanSteps));
        boolean changed = ns != shape || nsStart != arcStartStep || nsSpan != arcSpanSteps;
        shape = ns;
        arcStartStep = nsStart;
        arcSpanSteps = nsSpan;
        if(changed) normalizeToArc();
        else updateCoverage();
    }

    public void normalizeToArc(){
        updateCoverage();
        recomputeStats();
    }

    public void resetFresh(){
        for(Segment s : segs) s.resetFresh();
        initialized = false;
        online = false;
        wasOnline = false;
        supported = false;
        level = 1;
        upgradeTo = 0;
        heat = 0f;
        fuelKind = ExoBalance.FUEL_NONE;
        activeHpMult = 1f;
        activeRegenMult = 1f;
        fuelAccumulator = 0f;
        fuelConsumedTotal = 0;
        coreHeatFrac = 0f;
        coreHeatMult = 0f;
        corePowered = false;
        recentDamage = 0f;
        maxActiveTier = 0;
        rr = 0;
        updateCoverage();
        recomputeStats();
    }

    public void initFresh(){
        for(Segment s : segs) s.resetFresh();
        initialized = true;
        online = false;
        wasOnline = false;
        level = 1;
        upgradeTo = 0;
        heat = 0f;
        fuelKind = ExoBalance.FUEL_NONE;
        activeHpMult = 1f;
        activeRegenMult = 1f;
        fuelAccumulator = 0f;
        fuelConsumedTotal = 0;
        recentDamage = 0f;
        maxActiveTier = 0;
        rr = 0;
        updateCoverage();
        recomputeStats();
    }

    // ------------------------------------------------------------------ прогресс уровня

    public boolean levelComplete(){
        for(Segment s : segs){
            if(s.broken || s.assembling || s.tierLevel < level) return false;
        }
        return true;
    }

    public void cancelUpgrade(){
        if(upgradeTo <= 0) return;
        upgradeTo = 0;
        for(Segment s : segs){
            if(s.assembling && s.assemblyKind == Segment.KIND_DEPLOY && s.tierLevel > 0 && s.assemblyLevel > level){
                s.assembling = false;
                s.assemble = 0f;
                s.assemblyKind = Segment.KIND_NONE;
                s.impulseDelay = 0f;
            }
        }
    }

    private void checkUpgradeComplete(){
        if(upgradeTo <= 0) return;
        for(Segment s : segs){
            if(s.broken || s.assembling || s.tierLevel < upgradeTo) return;
        }
        if(upgradeTo > level){
            int oldLevel = level;
            level = upgradeTo;
            // Сохраняем HP фракцию существующих сегментов, обновляем их tierLevel и maxHp
            for(Segment s : segs){
                if(s.tierLevel > 0 && !s.broken){
                    float hpFrac = s.hpFrac();
                    s.tierLevel = level;
                    s.maxHp = segmentMaxHp(s, level);
                    s.hp = s.maxHp * hpFrac; // сохраняем долю HP
                }
            }
            updateCoverage(); // радиус вырос: ячейки пересчитываются/добавляются, HP масштабируется по доле площади
            // Круговые кольца при завершении апгрейда убраны полностью.
        }
        upgradeTo = 0;
    }

    // ------------------------------------------------------------------ топливо

    public int bestFuelPresent(){
        if(templateAnchor == null || templateAnchor.items == null) return ExoBalance.FUEL_NONE;
        if(templateAnchor.items.get(Items.surgeAlloy) > 0) return ExoBalance.FUEL_KINETIC;
        if(templateAnchor.items.get(Items.thorium) > 0) return ExoBalance.FUEL_THORIUM;
        if(templateAnchor.items.get(Items.coal) > 0) return ExoBalance.FUEL_COAL;
        return ExoBalance.FUEL_NONE;
    }

    /** Пересчитывает текущий вид топлива и множители; при смене топлива масштабирует HP сегментов. */
    public void refreshFuel(){
        int next = bestFuelPresent();
        fuelKind = next;
        if(next != ExoBalance.FUEL_NONE){
            activeRegenMult = ExoBalance.fuelRegenMult(next);
            float newHp = ExoBalance.fuelHpMult(next);
            if(Math.abs(newHp - activeHpMult) > 1e-4f){
                activeHpMult = newHp;
                rescaleSegmentsHp();
            }
        }
    }

    private void rescaleSegmentsHp(){
        for(Segment s : segs){
            if(s.tierLevel <= 0) continue;
            float frac = s.maxHp > 0f ? Mathf.clamp(s.hp / s.maxHp) : 0f;
            s.maxHp = segmentMaxHp(s, s.tierLevel);
            s.hp = Math.min(s.maxHp, s.maxHp * frac);
        }
    }

    /** HP целой (необрезанной) ячейки уровня с учётом множителя топлива. */
    public float fullCellMaxHp(int tierLevel){
        if(tierLevel <= 0) return 0f;
        return ExoBalance.hp(tierLevel) * activeHpMult;
    }

    /** Максимальная HP сегмента: HP целой ячейки, умноженная на долю её площади внутри купола. */
    public float segmentMaxHp(Segment s, int tierLevel){
        return fullCellMaxHp(tierLevel) * (s == null ? 0f : s.areaFraction);
    }

    /** Средняя максимальная HP сегмента уровня (по текущей сетке) — для HUD/справки. */
    public float averageSegmentMaxHp(int tierLevel){
        if(segs.length == 0) return fullCellMaxHp(tierLevel);
        float sum = 0f;
        for(Segment s : segs) sum += fullCellMaxHp(tierLevel) * s.areaFraction;
        return sum / segs.length;
    }

    /** Расход топлива: 1 предмет/с за уровень щита, пока щит существует (есть активные сегменты). */
    private void consumeFuel(float dtSec){
        if(templateAnchor == null || templateAnchor.items == null) return;
        if(!online || fuelKind == ExoBalance.FUEL_NONE || activeCount <= 0){
            return;
        }
        fuelAccumulator += dtSec * level * ExoBalance.FUEL_PER_LEVEL_SEC;
        int guard = 0;
        while(fuelAccumulator >= 1f && guard++ < 64){
            Item item = ExoBalance.fuelItem(fuelKind);
            if(item == null){
                fuelAccumulator = 0f;
                break;
            }
            if(templateAnchor.items.get(item) > 0){
                templateAnchor.items.remove(item, 1);
                fuelConsumedTotal++;
                fuelAccumulator -= 1f;
                if(templateAnchor.items.get(item) <= 0){
                    refreshFuel();
                    if(fuelKind == ExoBalance.FUEL_NONE){
                        fuelAccumulator = 0f;
                        break;
                    }
                }
            }else{
                refreshFuel();
                if(fuelKind == ExoBalance.FUEL_NONE){
                    fuelAccumulator = 0f;
                    break;
                }
            }
        }
        if(fuelAccumulator < 0f) fuelAccumulator = 0f;
    }

    // ------------------------------------------------------------------ серверный тик

    public void updateServer(float dtSec, float dtTicks){
        if(!initialized) initFresh();

        // Синхронизация конфигурации купола с проектором шаблона.
        if(templateAnchor != null && templateAnchor.isValid()){
            applyConfig(templateAnchor.shape, templateAnchor.arcStartStep, templateAnchor.arcSpanSteps);
        }

        templateCount = 0;
        if(templateAnchor != null && templateAnchor.isValid()) templateCount = 1;

        // Ядро команды должно быть живым и запитанным.
        corePowered = coreAnchor != null && coreAnchor.isValid() && coreAnchor.efficiency > 0.01f;
        if(coreAnchor != null && coreAnchor.isValid()){
            coreHeatFrac = coreAnchor.heatFrac();
            coreHeatMult = coreAnchor.heatMult();
        }else{
            coreHeatFrac = 0f;
            coreHeatMult = 0f;
        }

        // Проекторы: тикаем кулдауны и считаем запитанные/охлаждённые и максимальный доступный тир.
        for(int i = 0; i < projectors.size; i++){
            ShieldProjector.ShieldProjectorBuild p = projectors.get(i);
            if(p != null && p.installCooldown > 0f){
                p.installCooldown = Math.max(0f, p.installCooldown - dtSec);
            }
        }
        int maxTier = 0;
        poweredProjectorCount = 0;
        for(int i = 0; i < projectors.size; i++){
            ShieldProjector.ShieldProjectorBuild p = projectors.get(i);
            if(p == null || !p.isValid() || p.efficiency <= 0.01f) continue;
            if(p.overheated()) continue; // перегретый проектор не работает
            poweredProjectorCount++;
            if(p.tier() > maxTier) maxTier = p.tier();
            p.cluster = this;
        }
        projectorCount = projectors.size;
        towerTierCap = maxTier > 0 ? ExoBalance.tierLevelCap(maxTier) : 0;

        // Топливо: приоритет лучшему виду; множители всегда применяются.
        refreshFuel();

        online = initialized && supported && templateCount > 0 && corePowered
            && fuelKind != ExoBalance.FUEL_NONE && templateAnchor != null;

        // Пассивное охлаждение купола и ограничение 0..1000.
        heat = Mathf.clamp(heat - ExoBalance.TEMPLATE_PASSIVE_COOLING * dtSec, 0f, ExoBalance.TEMPLATE_HEAT_CAPACITY);
        if(Float.isNaN(heat)) heat = 0f;

        // Плавное охлаждение горячего купола охладом из бака шаблона: пока heat > 0,
        // шаблон тянет SuperCooledCryogen из бака (до TEMPLATE_COOLANT_DRAIN_PER_SEC ед./с,
        // 1 ед. = COOLANT_HEAT_REMOVAL тепла). Так жидкость расходуется ровно по мере
        // поступления из труб, а не «залпами» по 25 ед. за часть.
        coolFromTemplateCoolant(dtSec);

        // Расход топлива (когда щит существует).
        consumeFuel(dtSec);
        if(fuelKind == ExoBalance.FUEL_NONE) online = false;

        // Круговые волны активации/деактивации купола убраны полностью (только визуал).
        wasOnline = online;

        // Апгрейд ограничен и тиром проекторов, и уровнем ядра команды (1 + расширения).
        int levelCap = upgradeLevelCap();
        if(upgradeTo > 0 && (upgradeTo > levelCap || !online)) cancelUpgrade();

        // Авто-апгрейд при полном покрытии текущего уровня.
        if(online && fuelKind != ExoBalance.FUEL_NONE && upgradeTo <= 0
            && level < ExoBalance.MAX_LEVEL && level < levelCap && levelComplete()){
            upgradeTo = level + 1;
            // Не перестраиваем сетку — просто флаг upgradeTo; новые ячейки появятся при переходе
            // (круговое кольцо на старте апгрейда убрано полностью).
        }

        // Кулдаун восстановления разрушенных сегментов (1.0с L1 ... 0.1с L10).
        for(Segment s : segs){
            if(s.rebuildTimer > 0f) s.rebuildTimer = Math.max(0f, s.rebuildTimer - dtSec);
        }

        // Прогресс сборки/ремонта/апгрейда (с учётом разгона от нагрева ядра).
        if(online){
            float speed = Math.max(0f, coreHeatMult);
            for(Segment s : segs){
                if(!s.assembling) continue;
                if(s.impulseDelay > 0f){
                    s.impulseDelay = Math.max(0f, s.impulseDelay - dtSec);
                    continue;
                }
                if(speed <= 0.0001f) continue;
                s.assemble += dtSec * speed / Math.max(0.05f, s.assemblyTime);
                if(s.assemble >= 1f) completeAssembly(s);
            }
            checkUpgradeComplete();
        }

        // Запуск новых сегментов / ремонта / апгрейда.
        // Каждый проектор независимо: свой таймер (attachPeriod), свой охлаждаемый цикл.
        boolean canBuild = online && fuelKind != ExoBalance.FUEL_NONE && coreHeatMult > 0.0001f && templateCount > 0;
        if(canBuild){
            int targetLevel = upgradeTo > 0 ? upgradeTo : level;
            // Сначала чиним пробоины (уже имеющие tierLevel > 0)
            for(int i = 0; i < segs.length; i++){
                Segment s = segs[i];
                if(s.broken && s.tierLevel > 0 && !s.assembling && s.rebuildTimer <= 0f){
                    tryStartAnyProjector(s, true, targetLevel);
                }
            }
            // Потом деплой новых и апгрейд существующих
            for(int i = 0; i < segs.length; i++){
                Segment s = segs[i];
                if(s.assembling) continue;
                boolean needsDeploy = s.tierLevel == 0 && s.rebuildTimer <= 0f && !s.constructing();
                boolean needsUpgrade = !s.broken && s.tierLevel > 0 && s.tierLevel < targetLevel;
                if(needsDeploy || needsUpgrade){
                    tryStartAnyProjector(s, false, targetLevel);
                }
            }
        }

        // Регенерация: L%/с от максимума, x3 после 3 с без урона, множители топлива и ядра.
        // Потребляет энергию из буфера шаблона: 1 HP = 2 энергии. Буфер пополняется из сети
        // через requestCharge -> requestedPowerNow (chargeTarget >= стоимости регенерации за тик),
        // поэтому при нехватке энергии HP растёт только на реально доступную часть.
        if(online && fuelKind != ExoBalance.FUEL_NONE && templateAnchor != null && templateAnchor.isValid()){
            float coreMult = Math.max(0f, coreHeatMult);
            float fuelRegen = ExoBalance.fuelRegenMult(fuelKind);
            int n = segs.length;
            if(regenBuf.length < n) regenBuf = new float[n];
            double totalCost = 0.0;
            for(int i = 0; i < n; i++){
                Segment s = segs[i];
                regenBuf[i] = 0f;
                if(!s.active()) continue;
                s.calmTimer += dtSec;
                if(coreMult <= 0.0001f || fuelRegen <= 0.0001f) continue;
                if(s.hp >= s.maxHp) continue;
                float fracSec = ExoBalance.regenFracPerSec(s.tierLevel) * fuelRegen * coreMult;
                if(s.calmTimer >= ExoBalance.REGEN_CALM_TIME) fracSec *= ExoBalance.REGEN_CALM_MULT;
                float hpGain = Math.min(s.maxHp - s.hp, s.maxHp * fracSec * dtSec);
                if(hpGain <= 0f) continue;
                regenBuf[i] = hpGain;
                totalCost += hpGain * ExoBalance.REGEN_ENERGY_PER_HP;
            }
            if(totalCost > 0.0){
                // Целевой заряд буфера — стоимость регенерации за текущий тик (в пределах ёмкости):
                // buffer refill идёт через сеть (PowerGraph) и точно покрывает потраченную энергию.
                double wantTarget = Math.min(ExoBalance.TEMPLATE_POWER_CAPACITY, totalCost);
                if(templateAnchor.chargeTarget < wantTarget - 1e-6) templateAnchor.requestCharge(wantTarget);

                double available = Math.max(0.0, templateAnchor.templateCharge);
                double scale = available >= totalCost ? 1.0 : (totalCost > 0.0 ? available / totalCost : 0.0);
                double spent = 0.0;
                for(int i = 0; i < n && scale > 0.0; i++){
                    float nominal = regenBuf[i];
                    if(nominal <= 0f) continue;
                    Segment s = segs[i];
                    float hpGain = (float)(nominal * scale);
                    if(hpGain <= 0f) continue;
                    s.hp = Math.min(s.maxHp, s.hp + hpGain);
                    spent += hpGain * ExoBalance.REGEN_ENERGY_PER_HP;
                    // Визуал регенерации рисует шейдер купола по флагу healing (ExoRenderer):
                    // ячейка чуть светлеет и мягко пульсирует (без волн, осколков и
                    // анимации удара). ExoFx.regen здесь НЕ вызывается: покадровый спам
                    // сотнями ячеек давал яркие «розетки» из наложенных колец/вспышек.
                }
                if(spent > 0.0){
                    templateAnchor.templateCharge = Math.max(0.0, templateAnchor.templateCharge - spent);
                    if(templateAnchor.templateCharge < 1e-9) templateAnchor.templateCharge = 0.0;
                }
            }
        }

        recentDamage *= Math.max(0f, 1f - dtSec * 1.5f);
        if(recentDamage < 0.01f) recentDamage = 0f;

        handleUnits(dtSec);
        recomputeStats();
    }

    /** Пытается запустить сегмент на любом доступном проекторе (каждый со своим периодом). */
    private boolean tryStartAnyProjector(Segment s, boolean repair, int targetLevel){
        if(templateAnchor == null || !templateAnchor.isValid()) return false;
        int n = projectors.size;
        if(n == 0) return false;

        // Ищем проектор, у которого прошёл кулдаун (свой период) и он не перегрет
        for(int i = 0; i < n; i++){
            int pi = (rr + i) % n;
            ShieldProjector.ShieldProjectorBuild cand = projectors.get(pi);
            if(cand == null || !cand.isValid() || cand.efficiency <= 0.01f) continue;
            if(cand.overheated()) continue;
            if(cand.installCooldown > 0.0001f) continue;
            if(targetLevel > ExoBalance.tierLevelCap(cand.tier())) continue;
            // Оплата части
            if(!payPiece()) return false;

            cand.installCooldown = cand.attachPeriod(); // свой период по тиру
            cand.installedPieces++;

            s.assembling = true;
            s.assemblyKind = repair ? Segment.KIND_REPAIR : Segment.KIND_DEPLOY;
            s.assemblyLevel = targetLevel;
            s.assemblyTier = cand.tier();
            s.assemblyTime = repair ? ExoBalance.repairTime(targetLevel, cand.tier()) : ExoBalance.deployTime(targetLevel, cand.tier());
            // Строящийся/ремонтируемый сегмент уже можно бить: он сразу имеет 10% HP.
            if(!s.active()){
                s.maxHp = segmentMaxHp(s, targetLevel);
                s.hp = s.maxHp * ExoBalance.INITIAL_HP_FRAC;
            }
            s.assemble = 0f;
            s.impulseDelay = Math.max(0f, cand.impulseDelaySec);
            s.calmTimer = 0f;
            // Проектор греется только пока реально материализует сегмент.
            cand.startWork(s.assemblyTime);

            lastImpulseDelay = cand.impulseDelaySec;
            impulseCount++;
            emitImpulseFx(cand, s);

            float sx = segmentX(s), sy = segmentY(s);
            float cell = ExoBalance.CELL_PX;
            ExoFx.assemblyStart(cand.x, cand.y, sx, sy, cell, team.color, targetLevel > s.tierLevel || s.tierLevel > 0);
            if(cand.tier() >= 2) ExoFx.arc(cand.x, cand.y, sx, sy, 0.50f, 1.1f, team.color);
            ExoFx.arc(templateAnchor.x, templateAnchor.y, sx, sy, 0.34f, 1.0f, team.color);
            rr = (pi + 1) % n;
            return true;
        }
        return false;
    }

    private boolean tryStart(Segment s, boolean repair, int targetLevel){
        // Deprecated: kept for compatibility, delegates to new logic
        return tryStartAnyProjector(s, repair, targetLevel);
    }

    private void emitImpulseFx(ShieldProjector.ShieldProjectorBuild p, Segment s){
        Building[] path = p.impulsePath;
        if(path != null && path.length >= 2){
            float[] pts = new float[path.length * 2];
            for(int i = 0; i < path.length; i++){
                Building b = path[i];
                pts[i * 2] = b.x;
                pts[i * 2 + 1] = b.y;
            }
            ExoFx.impulse(pts, Math.max(ExoFx.IMPULSE_MIN_LIFE, p.impulseDelaySec), team.color);
        }else{
            ExoFx.impulse(new float[]{p.x, p.y, templateAnchor.x, templateAnchor.y}, Math.max(ExoFx.IMPULSE_MIN_LIFE, p.impulseDelaySec), team.color);
        }
    }

    /**
     * Непрерывное охлаждение купола охладом из бака шаблона за dtSec:
     * расходует до TEMPLATE_COOLANT_DRAIN_PER_SEC ед./с (и не больше, чем нужно для снятия
     * текущего тепла). 1 ед. SuperCooledCryogen снимает COOLANT_HEAT_REMOVAL тепла.
     */
    private void coolFromTemplateCoolant(float dtSec){
        if(heat <= 0.01f || dtSec <= 0f) return;
        ShieldTemplateProjector.ShieldTemplateProjectorBuild t = templateAnchor;
        if(t == null || !t.isValid() || t.liquids == null || ExoMod.superCooledCryogen == null) return;
        float have = t.liquids.get(ExoMod.superCooledCryogen);
        if(have <= 0.0001f) return;
        float capByTime = ExoBalance.TEMPLATE_COOLANT_DRAIN_PER_SEC * dtSec;
        float capByHeat = heat / ExoBalance.COOLANT_HEAT_REMOVAL;
        float take = Math.min(have, Math.min(capByTime, capByHeat));
        if(take > 0.00005f){
            t.liquids.remove(ExoMod.superCooledCryogen, take);
            heat = Math.max(0f, heat - take * ExoBalance.COOLANT_HEAT_REMOVAL);
        }
    }

    /**
     * Оплата одной части щита шаблоном.
     * Часть добавляет TEMPLATE_HEAT_PER_PIECE тепла; охлад из бака (до TEMPLATE_COOLANT_PER_PIECE ед.,
     * сколько есть) сразу снимает 5 тепла за единицу — частичное наличие уже помогает, а не
     * «всё или ничего».
     * @return true если оплачено (и тепло/охлад обновлены), false если буфер не полон или тепло на максимуме.
     */
    public boolean payPiece(){
        ShieldTemplateProjector.ShieldTemplateProjectorBuild t = templateAnchor;
        if(t == null || !t.isValid() || !online) return false;
        float coolant = (t.liquids != null && ExoMod.superCooledCryogen != null)
            ? Math.min(ExoBalance.TEMPLATE_COOLANT_PER_PIECE, Math.max(0f, t.liquids.get(ExoMod.superCooledCryogen)))
            : 0f;
        float heatAdd = Math.max(0f, ExoBalance.TEMPLATE_HEAT_PER_PIECE - coolant * ExoBalance.COOLANT_HEAT_REMOVAL);
        // Если охлада не хватает и тепло уже упрётся в ёмкость — часть не ставится (заряд не тратится).
        if(heatAdd > 0.0001f && heat > ExoBalance.TEMPLATE_HEAT_CAPACITY - heatAdd + 0.001f){
            return false;
        }
        double cost = ExoBalance.TEMPLATE_INSTALL_COST;
        if(t.templateCharge + 1e-3 < cost){
            t.requestCharge(cost);
            return false;
        }
        t.templateCharge = Math.max(0.0, t.templateCharge - cost);
        t.totalTemplatePowerSpent += cost;
        t.piecesInstalled++;
        if(t.chargeTarget > t.templateCharge) t.chargeTarget = t.templateCharge;
        if(coolant > 0.0001f){
            t.liquids.remove(ExoMod.superCooledCryogen, coolant);
        }
        heat = Mathf.clamp(heat + heatAdd, 0f, ExoBalance.TEMPLATE_HEAT_CAPACITY);
        return true;
    }

    private void completeAssembly(Segment s){
        int lvl = Math.max(1, Math.min(ExoBalance.MAX_LEVEL, s.assemblyLevel));
        // Если сегмент строился/ремонтировался (а не апгрейдился), сохраняем оставшееся HP,
        // которое он мог потерять под обстрелом во время стройки.
        float keepFrac = (!s.active() && s.maxHp > 0f) ? Mathf.clamp(s.hp / s.maxHp) : -1f;
        s.tierLevel = lvl;
        s.maxHp = segmentMaxHp(s, lvl);
        s.hp = s.maxHp * (keepFrac >= 0f ? keepFrac : ExoBalance.INITIAL_HP_FRAC);
        s.broken = false;
        s.assembling = false;
        s.assemble = 0f;
        s.impulseDelay = 0f;
        s.calmTimer = 0f;
        s.rebuildTimer = 0f;
        s.assemblyKind = Segment.KIND_NONE;

        // Завершение установки/ремонта НЕ запускает анимацию удара и частицы:
        // ячейка плавно проявляется (renderFade), а затем при регенерации HP
        // мягко светлеет и пульсирует (флаг healing в state-текстуре купола).
    }

    public float damageSegment(int idx, float damage){
        return damageSegment(idx, damage, Float.NaN, Float.NaN);
    }

    /** Наносит урон сегменту и запускает чистую вспышку удара ровно в точке попадания (если она известна). */
    public float damageSegment(int idx, float damage, float hitX, float hitY){
        if(idx < 0 || idx >= segs.length) return 0f;
        Segment s = segs[idx];
        boolean wasActive = s.active();
        boolean constructing = !wasActive && s.constructing();
        if(!wasActive && !constructing) return 0f;
        float real = Math.max(0f, damage);
        float maxHp = s.maxHp;
        s.hp -= real;
        s.calmTimer = 0f;
        recentDamage += real;

        // Размер вспышки зависит от доли урона: до 10% HP — базовый, выше растёт
        // пропорционально, при 100%+ урона за один удар — максимум x2 (+100% радиуса).
        float dmgFrac = maxHp > 0f ? real / maxHp : 1f;
        float flashScale = ExoRenderer.hitFlashScale(dmgFrac);
        // Частиц при получении урона больше: количество растёт вместе с размером вспышки.
        int sparks = 12 + Math.round(8f * flashScale);

        float sx = segmentX(s), sy = segmentY(s);
        // Направленный урон приходит с точкой контакта (прямое попадание снаряда/луча):
        // для него — полная светящаяся анимация удара и частицы. Без координат — 
        // ненаправленный урон (splash/взрыв/иное): только подсветка купола, без частиц.
        boolean directional = !Float.isNaN(hitX) && !Float.isNaN(hitY);
        float px = directional ? hitX : sx;
        float py = directional ? hitY : sy;
        lastHitX = px;
        lastHitY = py;
        float cell = ExoBalance.CELL_PX;
        if(s.hp <= 0f){
            s.hp = 0f;
            boolean wasBroken = s.broken;
            s.broken = true;
            if(wasActive && !wasBroken){
                brokenCount++;
                activeCount = Math.max(0, activeCount - 1);
            }
            if(s.assembling){
                s.assembling = false;
                s.assemble = 0f;
                s.impulseDelay = 0f;
                s.assemblyKind = Segment.KIND_NONE;
            }
            // Кулдаун восстановления: 1.0с на L1 ... 0.1с на L10 (для любого состояния сегмента).
            int lvl = s.tierLevel > 0 ? s.tierLevel : level;
            s.rebuildTimer = ExoBalance.rebuildCooldown(lvl);
            if(directional){
                // Осколки: ячейка разлетается на случайные светящиеся обломки (каждый раз разные).
                ExoFx.breakFx(sx, sy, cell, team.color);
                ExoFx.spark(sx, sy, sparks, team.color);
                // Вспышка удара строго внутри этого гекса (линза + ореол + частицы).
                ExoRenderer.registerHit(sx, sy, 0.9f, flashScale, team.color);
            }else{
                // Ненаправленный урон: без частиц/осколков и без анимации удара — только подсветка.
                ExoRenderer.registerGlowHit(sx, sy, 0.9f, flashScale, team.color);
            }
            return real;
        }
        if(directional){
            // Прямое попадание: вспышка шейдера купола в точке попадания + рой частиц.
            ExoFx.spark(px, py, sparks, team.color);
            ExoRenderer.registerHit(px, py, 1f, flashScale, team.color);
        }else{
            // Ненаправленный урон: только мягкая подсветка гекса купола, без частиц.
            ExoRenderer.registerGlowHit(px, py, 1f, flashScale, team.color);
        }
        return real;
    }

    public void setShape(ShieldShape shape){
        if(shape == null) return;
        if(this.shape != shape){
            this.shape = shape;
            recomputeStats();
        }
    }

    /**
     * Не даёт вражеским юнитам проходить сквозь активные ячейки щита. Юнит плавно
     * выталкивается наружу с ограниченной скоростью (без телепорта и без обнуления
     * импульса) и получает 0.1% максимального HP сегмента щита, который его блокирует;
     * сегмент щита получает 1% максимального HP юнита за касание. Пробоины, выключенный
     * щит и ячейки вне дуги проходимы.
     */
    public void handleUnits(float dtSec){
        if(!online || !initialized || Vars.net.client()) return;
        float radius = radiusPx();
        if(radius <= 0.5f) return;
        float dt = Mathf.clamp(dtSec, 0.0001f, 0.1f);
        repulseFxTimer = Math.max(0f, repulseFxTimer - dt);

        for(int i = Groups.unit.size() - 1; i >= 0; i--){
            Unit u = Groups.unit.index(i);
            if(u == null || !u.isValid() || u.dead() || u.team == team) continue;
            float dx = u.x - x, dy = u.y - y;
            float dist = (float)Math.sqrt(dx * dx + dy * dy);
            if(dist > radius * 1.5f) continue;

            float ang = dist < 0.001f ? 0f : (float)Math.atan2(dy, dx);
            float nx = Mathf.cos(ang), ny = Mathf.sin(ang);
            float boundary = shape.boundaryRadius(ang, radius);
            float clearance = Math.max(3f, u.hitSize * 0.55f + 1f);
            float safe = boundary + clearance;
            if(dist > safe + 0.01f) continue;

            int idx = cellIndexAt(u.x, u.y);
            if(idx < 0 && dist > boundary){
                // Юнит в зазоре сразу за кромкой (в пределах габарита): берём ячейку под кромкой.
                float rr = Math.max(0f, boundary - 1.5f);
                idx = cellIndexAt(x + nx * rr, y + ny * rr);
            }
            if(idx < 0 || !segs[idx].active()) continue;

            float overlap = safe - dist;
            if(overlap <= 0.001f) continue;

            Segment s = segs[idx];
            float hx = x + nx * boundary;
            float hy = y + ny * boundary;

            // Плавное отталкивание: шаг ограничен скоростью (px/с), без телепорта.
            float pushSpeed = Math.min(115f, 28f + overlap * 3.2f);
            float move = Math.min(overlap, pushSpeed * dt);
            u.x += nx * move;
            u.y += ny * move;
            // Мягко гасим встречную скорость и подталкиваем наружу, не обнуляя импульс.
            if(u.vel != null){
                float vn = u.vel.x * nx + u.vel.y * ny;
                float targetOut = Math.min(95f, 22f + overlap * 2.2f);
                float dv = Math.min(Math.max(0f, targetOut - vn), 260f * dt);
                if(dv > 0f){
                    u.vel.x += nx * dv;
                    u.vel.y += ny * dv;
                }
            }

            // Щит наносит юниту 0.1% от своего HP (max HP блокирующего сегмента).
            float unitDamage = Math.max(0.01f, s.maxHp * 0.001f);
            u.damage(unitDamage);
            // Сегмент щита получает 1% максимального HP юнита.
            float segDamage = Math.max(0.01f, u.maxHealth * 0.01f);
            damageSegment(idx, segDamage, hx, hy);

            unitBlockCount++;
            lastRepulseX = u.x;
            lastRepulseY = u.y;
            if(repulseFxTimer <= 0f){
                repulseFxTimer = 0.14f;
                ExoFx.repulse(hx, hy, Math.max(8f, boundary * 0.045f), team.color);
                ExoFx.spark(hx, hy, 8, team.color);
            }
        }
    }

    public void recomputeStats(){
        updateCoverage();
        int active = 0, broken = 0, asm = 0;
        int maxTier = 0;
        for(Segment s : segs){
            if(s.active()){
                active++;
                if(s.tierLevel > maxTier) maxTier = s.tierLevel;
            }else if(s.broken){
                broken++;
            }
            if(s.assembling) asm++;
        }
        activeCount = active;
        brokenCount = broken;
        assemblingCount = asm;
        maxActiveTier = maxTier;
        coveredCount = segs.length;

        int rw = 0, ro = 0, rh = 0;
        for(int i = 0; i < relays.size; i++){
            int st = ShieldEnergyRelay.stateOf(relays.get(i));
            if(st == ShieldEnergyRelay.STATE_WORKING) rw++;
            else if(st == ShieldEnergyRelay.STATE_OVERHEAT) rh++;
            else ro++;
        }
        relayWorkingCount = rw;
        relayOverheatCount = rh;
        relayOffCount = ro;
    }

    // ------------------------------------------------------------------ снапшоты/синхронизация

    public DomeSnapshot makeSnapshot(){
        updateCoverage();
        DomeSnapshot s = new DomeSnapshot();
        s.level = level;
        s.upgradeTo = upgradeTo;
        s.flags = (initialized ? DomeSnapshot.FLAG_INITIALIZED : 0)
            | (online ? DomeSnapshot.FLAG_ONLINE : 0)
            | (supported ? DomeSnapshot.FLAG_SUPPORTED : 0)
            | (corePowered ? DomeSnapshot.FLAG_CORE_POWERED : 0)
            | (fuelKind != ExoBalance.FUEL_NONE ? DomeSnapshot.FLAG_FUELED : 0);
        s.shape(shape);
        s.arcStartStep = arcStartStep;
        s.arcSpanSteps = arcSpanSteps;
        s.fuelKind = fuelKind;
        s.templateHeat = heat;
        s.coreHeatFrac = coreHeatFrac;
        s.coreHeatMult = coreHeatMult;
        s.radiusTiles = ExoConfig.radiusTiles(level);
        s.teamDomeLevels = teamDomeLevels;
        s.coreLevel = coreLevel;
        s.domeLimit = domeLimit;
        int n = segs.length;
        s.segState = new int[n];
        s.segHp = new int[n];
        s.segProg = new int[n];
        s.segDelay = new int[n];
        for(int i = 0; i < n; i++){
            Segment seg = segs[i];
            s.segState[i] = (Math.min(15, seg.tierLevel) & 0x0F) | (seg.broken ? 0x10 : 0) | (seg.assembling ? 0x20 : 0);
            s.segHp[i] = seg.tierLevel > 0 && !seg.broken ? Math.min(255, Math.round(Mathf.clamp(seg.hpFrac()) * 255f)) : 0;
            s.segProg[i] = Math.min(255, Math.round(Mathf.clamp(seg.assemble) * 255f));
            s.segDelay[i] = Math.min(255, Math.round(Mathf.clamp(seg.impulseDelay * 20f, 0f, 255f)));
        }
        return s;
    }

    public void applySnapshotData(DomeSnapshot s){
        level = Math.max(1, Math.min(ExoBalance.MAX_LEVEL, s.level));
        upgradeTo = Math.max(0, Math.min(ExoBalance.MAX_LEVEL, s.upgradeTo));
        initialized = s.initialized();
        online = s.online();
        supported = s.supported();
        corePowered = s.corePowered();
        shape = s.shape();
        arcStartStep = Math.floorMod(s.arcStartStep, ExoBalance.ARC_STEPS);
        arcSpanSteps = Math.max(1, Math.min(ExoBalance.ARC_STEPS, s.arcSpanSteps));
        heat = Mathf.clamp(s.templateHeat, 0f, ExoBalance.TEMPLATE_HEAT_CAPACITY);
        coreHeatFrac = s.coreHeatFrac;
        coreHeatMult = s.coreHeatMult;
        fuelKind = Math.max(0, Math.min(3, s.fuelKind));
        boolean validRadius = s.radiusTiles > 0f && !Float.isNaN(s.radiusTiles) && !Float.isInfinite(s.radiusTiles);
        if(validRadius) syncedRadiusTiles = s.radiusTiles;
        teamDomeLevels = s.teamDomeLevels;
        coreLevel = s.coreLevel;
        domeLimit = s.domeLimit;
        activeHpMult = fuelKind != ExoBalance.FUEL_NONE ? ExoBalance.fuelHpMult(fuelKind) : 1f;
        activeRegenMult = fuelKind != ExoBalance.FUEL_NONE ? ExoBalance.fuelRegenMult(fuelKind) : 1f;

        // Сетка строится ровно по геометрии снимка, чтобы индексы совпали с массивами снимка.
        rebuildGrid(Math.max(1f, syncedRadiusTiles) * ExoBalance.TILE);
        for(int i = 0; i < segs.length; i++){
            Segment seg = segs[i];
            int st = i < s.segState.length ? s.segState[i] : 0;
            int hpB = i < s.segHp.length ? s.segHp[i] : 0;
            int progB = i < s.segProg.length ? s.segProg[i] : 0;
            int delayB = i < s.segDelay.length ? s.segDelay[i] : 0;
            int tier = Math.min(ExoBalance.MAX_LEVEL, st & 0x0F);
            boolean broken = (st & 0x10) != 0;
            boolean assembling = (st & 0x20) != 0;
            seg.tierLevel = tier;
            seg.broken = broken;
            seg.assembling = assembling;
            seg.maxHp = tier > 0 ? segmentMaxHp(seg, tier) : 0f;
            seg.hp = (tier > 0 && !broken) ? (hpB / 255f) * seg.maxHp : 0f;
            seg.assemble = progB / 255f;
            seg.impulseDelay = delayB / 20f;
            seg.rebuildTimer = 0f;
            seg.assemblyKind = !assembling ? Segment.KIND_NONE
                : ((tier > 0 && !broken) ? Segment.KIND_DEPLOY : Segment.KIND_REPAIR);
        }
        recomputeStats();
    }
}
