package exogenesis.world;

import arc.Core;
import arc.graphics.Blending;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Mathf;
import arc.util.Time;
import arc.util.io.Reads;
import arc.util.io.Writes;
import exogenesis.ExoBalance;
import exogenesis.ExoConfig;
import exogenesis.ExoMod;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.ShieldCluster;
import exogenesis.shield.ShieldShape;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.content.Liquids;
import mindustry.gen.Building;
import mindustry.graphics.Pal;
import mindustry.type.Category;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.world.Block;
import mindustry.world.meta.BlockGroup;
import mindustry.world.meta.Stat;
import mindustry.world.meta.StatUnit;

/**
 * Проектор щита (3 тира) — установщик сегментов купола. Потребляет обычную энергию,
 * запускает сегменты со своим периодом; каждый запуск оплачивает проектор шаблона
 * (25 энергии + до 5 SuperCooledCryogen или +25 тепла). Тир ограничивает максимальный
 * уровень сегмента: T1 -> 1..3, T2 -> 1..6, T3 -> 1..10.
 *
 * Проектор должен находиться в зоне проектора шаблона (10 тайлов) или в зоне реле,
 * подключённого цепочкой к этому шаблону. Если проектор вне базовой зоны, импульс идёт
 * по цепочке реле с задержкой 0.1 с за тайл.
 */
public class ShieldProjector extends Block{
    public final int tier;
    public final int maxDomeLevel;
    public final float powerUse;

    public ShieldProjector(String name, int tier, int size){
        super(name);
        this.tier = Math.max(1, Math.min(3, tier));
        maxDomeLevel = ExoBalance.tierLevelCap(this.tier);
        powerUse = ExoBalance.tierPowerUse(this.tier);
        this.size = size;
        health = 300 + 220 * this.tier;
        armor = 1 + this.tier;
        hasItems = false;
        hasPower = true;
        hasLiquids = ExoBalance.PROJECTOR_HAS_LIQUIDS;
        liquidCapacity = ExoBalance.PROJECTOR_HEAT_CAPACITY;
        update = true;
        solid = true;
        sync = true;
        configurable = false;
        saveConfig = false;
        rotate = false;
        group = BlockGroup.projectors;
        consumePower(powerUse);

        ItemStack[] reqs;
        switch(this.tier){
            case 1 -> reqs = ItemStack.with(
                Items.copper, 120,
                Items.lead, 100,
                Items.silicon, 70,
                Items.titanium, 60
            );
            case 2 -> reqs = ItemStack.with(
                Items.copper, 240,
                Items.lead, 200,
                Items.silicon, 180,
                Items.titanium, 160,
                Items.metaglass, 100,
                Items.plastanium, 60
            );
            default -> reqs = ItemStack.with(
                Items.copper, 420,
                Items.lead, 320,
                Items.silicon, 340,
                Items.titanium, 300,
                Items.metaglass, 220,
                Items.plastanium, 160,
                Items.surgeAlloy, 100
            );
        }
        requirements(Category.defense, reqs);
        alwaysUnlocked = true;
    }

    @Override
    public void setStats(){
        super.setStats();
        ExoMod.addInfo(stats, "shield-projector", 6);
    }

    @Override
    public void drawPlace(int x, int y, int rotation, boolean valid){
        super.drawPlace(x, y, rotation, valid);
        if(Vars.headless) return;

        float cx = x * Vars.tilesize + offset;
        float cy = y * Vars.tilesize + offset;

        ShieldCluster best = null;
        ShieldShape shape = ShieldShape.circle;
        int arcStart = 0, arcSpan = ExoBalance.ARC_STEPS;
        float bestDst = Float.MAX_VALUE;
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster c = ExoShieldManager.clusters.get(i);
            if(c == null || !c.initialized) continue;
            if(Vars.player != null && c.team != Vars.player.team()) continue;
            float d2 = Mathf.dst2(cx, cy, c.x, c.y);
            if(d2 < bestDst){
                bestDst = d2;
                best = c;
            }
        }

        float radiusPx;
        float px, py;
        Color color;
        if(best != null){
            shape = best.shape;
            arcStart = best.arcStartStep;
            arcSpan = best.arcSpanSteps;
            radiusPx = best.radiusPx();
            px = best.x;
            py = best.y;
            boolean inZone = best.inZone(cx, cy);
            color = valid ? (inZone ? best.team.color : Color.valueOf("ffd37f")) : Pal.remove;
        }else{
            radiusPx = ExoConfig.radiusPx(1);
            px = cx;
            py = cy;
            color = valid ? Pal.accent : Pal.remove;
        }
        float stroke = Math.max(1.5f, radiusPx * 0.012f);
        if(arcSpan >= ExoBalance.ARC_STEPS){
            shape.drawOutline(px, py, radiusPx, stroke, color);
        }else{
            Draw.color(color, 0.25f);
            Lines.stroke(1.0f);
            shape.drawOutline(px, py, radiusPx, 1.0f, color);
            shape.drawArcOutline(px, py, radiusPx, arcStart * ExoBalance.ARC_STEP_DEG, arcSpan * ExoBalance.ARC_STEP_DEG, stroke, color);
        }
        Draw.color(color, 0.35f);
        Lines.stroke(1f);
        Lines.circle(px, py, radiusPx * 0.5f);
        Lines.circle(px, py, radiusPx * 0.25f);
        Draw.color();
        drawPlaceText(Core.bundle.format("partition-shield.place.preview", shape.displayName, Math.round(radiusPx / Vars.tilesize)), x, y, valid);
    }

    public class ShieldProjectorBuild extends Building{
        public transient ShieldCluster cluster;
        /** Секунд до следующего запуска сегмента (зависит от тира: T1=3с, T2=2с, T3=1с). */
        public float installCooldown = 0f;
        public int installedPieces = 0;
        /** Накопленное тепло проектора. */
        public float heat = 0f;
        /** Защёлка перегрева: включается на 85% тепла, снимается только после остывания до 75%. */
        public boolean overheatLatch = false;
        /** Последняя использованная жидкость для охлаждения (для статов/визуала). */
        public Liquid lastCoolant = null;
        /** Оставшееся время активной материализации сегмента (с): тепло идёт только в работе. */
        public float workTimer = 0f;

        // ---- Привязка к куполу (заполняется менеджером при пересборке) ----
        /** Задержка импульса до шаблона, с (0 если проектор в базовой зоне шаблона). */
        public float impulseDelaySec = 0f;
        /** Длина пути по цепочке в тайлах. */
        public float impulseDelayTiles = 0f;
        /** Путь импульса: [проектор, реле..., шаблон] (для визуала); null = прямая. */
        public transient Building[] impulsePath = null;

        public int tier(){
            return ShieldProjector.this.tier;
        }

        public float heatFrac(){
            return Mathf.clamp(heat / ExoBalance.PROJECTOR_HEAT_CAPACITY, 0f, 1f);
        }

        /** Перегрев с гистерезисом: порог включения 85%, выключения — 75% тепла. */
        public boolean overheated(){
            return overheatLatch || heatFrac() >= ExoBalance.PROJECTOR_OVERHEAT_THRESHOLD;
        }

        /** Обновляет защёлку перегрева после изменения тепла. */
        public void updateOverheatLatch(){
            float frac = heatFrac();
            if(!overheatLatch){
                if(frac >= ExoBalance.PROJECTOR_OVERHEAT_THRESHOLD) overheatLatch = true;
            }else if(frac <= ExoBalance.PROJECTOR_OVERHEAT_HYSTERESIS){
                overheatLatch = false;
            }
        }

        @Override
        public boolean acceptLiquid(Building source, Liquid liquid){
            return ExoBalance.projectorCoolingPerLiquid(liquid) > 0f && liquids != null && liquids.get(liquid) < liquidCapacity - 0.001f;
        }

        /**
         * Непрерывное охлаждение проектора доступными жидкостями за dtSec.
         * Использует лучшую доступную жидкость; за тик расходуется не более available*dtSec
         * (не более 100% запаса в секунду), снимая coolingPerLiquid тепла за единицу.
         * @return снятое тепло за этот шаг.
         */
        public float coolWithLiquids(float dtSec){
            if(liquids == null || dtSec <= 0f) return 0f;
            // Используем лучшую доступную жидкость (перебираем известные охлаждающие жидкости)
            Liquid best = null;
            float bestCool = 0f;
            Liquid[] known = {Liquids.water, Liquids.cryofluid, ExoMod.superCooledCryogen};
            for(Liquid l : known){
                if(l == null) continue;
                float have = liquids.get(l);
                if(have <= 0.0001f) continue;
                float cool = ExoBalance.projectorCoolingPerLiquid(l);
                if(cool > bestCool){
                    bestCool = cool;
                    best = l;
                }
            }
            if(best != null && bestCool > 0f && heat > 0f){
                float avail = liquids.get(best);
                float maxTake = Math.min(avail, avail * dtSec);
                float needTake = heat / bestCool;
                float take = Math.min(maxTake, needTake);
                if(take > 0f){
                    liquids.remove(best, take);
                    float cooled = Math.min(heat, take * bestCool);
                    heat = Math.max(0f, heat - cooled);
                    lastCoolant = best;
                    return cooled;
                }
            }
            return 0f;
        }

        /** Отмечает начало материализации сегмента этим проектором (длительность сборки, с). */
        public void startWork(float seconds){
            workTimer = Math.max(workTimer, Math.max(0f, seconds));
        }

        /** Нагревается во время активной работы (powered). В простое тепло не выделяется. */
        public void generateHeat(float dtSec){
            if(efficiency > 0.001f && dtSec > 0f){
                heat = Math.min(ExoBalance.PROJECTOR_HEAT_CAPACITY, heat + ExoBalance.PROJECTOR_HEAT_GEN_PER_SEC * dtSec);
            }
        }

        /** Пассивное рассеивание тепла. */
        public void passiveCool(float dtSec){
            heat = Math.max(0f, heat - ExoBalance.PROJECTOR_PASSIVE_COOLING * dtSec);
        }

        /** Период генерации/сборки для этого тира. */
        public float attachPeriod(){
            return ExoBalance.TIER_PERIOD_SEC[tier()];
        }

        @Override
        public void write(Writes write){
            super.write(write);
            write.f(heat);
            write.bool(overheatLatch);
        }

        @Override
        public void read(Reads read, byte revision){
            super.read(read, revision);
            if(revision >= 1){
                heat = read.f();
                if(Float.isNaN(heat) || Float.isInfinite(heat)) heat = 0f;
                heat = Mathf.clamp(heat, 0f, ExoBalance.PROJECTOR_HEAT_CAPACITY);
            }
            if(revision >= 2){
                overheatLatch = read.bool();
            }else{
                overheatLatch = heatFrac() >= ExoBalance.PROJECTOR_OVERHEAT_THRESHOLD;
            }
            updateOverheatLatch();
        }

        @Override
        public byte version(){
            return 2;
        }

        @Override
        public void draw(){
            super.draw();
            if(cluster != null && cluster.initialized && cluster.online){
                if(Vars.headless) return;
                Color color = team.color;
                Color lite = color.cpy().lerp(Color.white, 0.30f);
                float t = Time.time * 0.001f;
                float pulse = 0.42f + 0.20f * (float)Math.sin(t * 2.2f + tile.x * 0.7f + tile.y * 0.5f);
                Draw.blend(Blending.additive);
                Draw.color(color, pulse);
                Draw.rect("partition-shield-shield-projector-glow-" + ShieldProjector.this.tier, x, y);
                // Ядро проектора: пульсирующий центральный узел в цвете команды (без белого).
                float coreSize = 3f + 2f * pulse;
                Draw.color(color, 0.85f + 0.15f * pulse);
                Fill.circle(x, y, coreSize);
                Draw.color(lite, 0.45f + 0.30f * pulse);
                Fill.circle(x, y, coreSize * 0.45f);
                // Вращающиеся энергетические кольца вокруг ядра.
                Draw.color(color, 0.28f + 0.18f * pulse);
                Lines.stroke(1.6f);
                for(int k = 0; k < 3; k++){
                    float a = t * (1.5f + k * 0.8f) + k * 120f;
                    float r = 5f + k * 3f;
                    Lines.arc(x, y, r, 0.35f, a * 57.29578f, 10);
                }
                // Проекционный луч к якорю купола (проектору шаблона).
                Draw.color(color, 0.22f + 0.12f * (float)Math.sin(t * 1.8f + tile.x));
                Lines.stroke(1.5f);
                Lines.line(x, y, cluster.x, cluster.y);
                for(int k = 0; k < 2; k++){
                    float p = ((t * 0.45f + k * 0.5f + tile.x * 0.03f) % 1f);
                    float px = Mathf.lerp(x, cluster.x, p);
                    float py = Mathf.lerp(y, cluster.y, p);
                    float fade = Mathf.sin(p * Mathf.PI);
                    Draw.color(lite, 0.35f * fade);
                    Lines.stroke(2.2f * fade + 0.4f);
                    Lines.line(px, py, Mathf.lerp(x, cluster.x, Math.min(1f, p + 0.06f)), Mathf.lerp(y, cluster.y, Math.min(1f, p + 0.06f)));
                }
                // Если есть цепочка реле — подсветить путь импульса.
                if(impulsePath != null && impulsePath.length >= 2){
                    Draw.color(color, 0.25f + 0.20f * pulse);
                    Lines.stroke(1.2f);
                    for(int i = 0; i + 1 < impulsePath.length; i++){
                        Building a = impulsePath[i], b = impulsePath[i + 1];
                        if(a != null && b != null) Lines.line(a.x, a.y, b.x, b.y);
                    }
                }
                // Индикатор готовности/задержки: маленький огонёк у проектора.
                float ready = installCooldown <= 0.001f ? 1f : 0.35f;
                Draw.color(lite, 0.75f * ready);
                Fill.circle(x, y, 2.4f + 0.8f * pulse);
                // Тепловой индикатор
                float hf = heatFrac();
                if(hf > 0.3f){
                    Draw.color(Color.valueOf("ff7a3c"), 0.2f + 0.5f * hf * pulse);
                    Fill.circle(x, y, 3f + 4f * hf);
                }
                Draw.blend(Blending.normal);
                Draw.color();
                Lines.stroke(1f);
            }
        }

        @Override
        public void updateTile(){
            super.updateTile();
            float dtSec = edelta();
            if(dtSec <= 0f) dtSec = 1f / 60f;
            passiveCool(dtSec);
            if(efficiency > 0.001f){
                // Тепло выделяется только пока проектор реально собирает сегмент,
                // а не всё время, пока он запитан: иначе он перегревался раньше,
                // чем успевал поставить щиты одновременно с другими проекторами.
                if(workTimer > 0f){
                    float work = Math.min(workTimer, dtSec);
                    workTimer = Math.max(0f, workTimer - dtSec);
                    generateHeat(work);
                }
                coolWithLiquids(dtSec);
            }else{
                workTimer = 0f;
            }
            updateOverheatLatch();
        }
    }
}
