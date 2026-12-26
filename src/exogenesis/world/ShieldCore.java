package exogenesis.world;

import arc.Core;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.graphics.g2d.TextureRegion;
import arc.math.Mathf;
import arc.struct.EnumSet;
import arc.util.Time;
import arc.util.io.Reads;
import arc.util.io.Writes;
import exogenesis.ExoBalance;
import exogenesis.ExoMod;
import exogenesis.shield.ExoInterceptor;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.ShieldCluster;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Groups;
import mindustry.type.Category;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.ui.Bar;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.ExplosionShield;
import mindustry.world.meta.BlockFlag;
import mindustry.world.meta.BlockGroup;
import mindustry.world.meta.Stat;
import mindustry.world.meta.StatUnit;

/**
 * Ядро щитов Partition Shield (габарит 6x6, одно на команду).
 *
 * Может стоять где угодно и не передаёт энергию куполам физически: оно лишь
 * поддерживает до 8 куполов (+2 за каждое расширение в цепочке, максимум 10 уровней = 26 куполов),
 * потребляет обычную энергию 250 + 250 * (сумма уровней всех поддерживаемых куполов) в секунду
 * и выделяет 100 * (сумма уровней) тепла в секунду. Теплоёмкость 10 000;
 * SuperCooledCryogen охлаждает ядро нелинейно: 25 * L^0.95 ед./с (1 ед. = 5 тепла;
 * 1 уровень = 25/с, 64 уровня ≈ 1300/с). Жидкость расходуется только когда ядру
 * действительно нужно отводить тепло (нет траты впустую при нулевом нагреве).
 * Нагрев 65–75% даёт x1.3 к регенерации и сборке сегментов, выше 75% эффективность плавно падает до 0.
 */
public class ShieldCore extends Block{
    public int widthTiles = 6;
    public int heightTiles = 6;

    public ShieldCore(String name){
        super(name);
        size = 6;
        health = 3400;
        armor = 4f;
        hasItems = false;
        hasPower = true;
        hasLiquids = true;
        liquidCapacity = ExoBalance.CORE_LIQUID_CAPACITY;
        update = true;
        solid = true;
        sync = true;
        configurable = false;
        rotate = false;
        group = BlockGroup.projectors;
        flags = EnumSet.of(BlockFlag.shield);
        // Динамическое потребление обычной энергии: (250 + 250 * сумма уровней куполов) / 60 за тик.
        consumePowerDynamic(ExoBalance.CORE_POWER_BASE / 60f, (Building b) ->
            b instanceof ShieldCoreBuild c ? c.requestedPowerNow() : ExoBalance.CORE_POWER_BASE / 60f);
        requirements(Category.defense, ItemStack.with(
            Items.copper, 300,
            Items.lead, 220,
            Items.silicon, 180,
            Items.titanium, 140,
            Items.metaglass, 80
        ));
        alwaysUnlocked = true;
    }

    @Override
    public boolean canPlaceOn(Tile tile, Team team, int rotation){
        if(team == null) return false;
        for(Building b : Groups.build){
            if(b instanceof ShieldCoreBuild core && core.team == team && core.isValid()){
                return false;
            }
        }
        return true;
    }

    @Override
    public void setStats(){
        super.setStats();
        stats.add(Stat.size, widthTiles + "x" + heightTiles);
        ExoMod.addInfo(stats, "shield-core", 4);
    }

    @Override
    public void setBars(){
        super.setBars();
        addBar("exo-core-heat", (ShieldCoreBuild b) -> new Bar(
            () -> "Core heat " + Math.round(b.heatFrac() * 100f) + "%",
            () -> Color.valueOf("5fd0ff").lerp(Color.valueOf("ff7a3c"), b.heatFrac()),
            b::heatFrac
        ));
        addLiquidBar(ExoMod.superCooledCryogen);
    }

    public class ShieldCoreBuild extends Building implements ExplosionShield{
        public transient ShieldCluster cluster;
        /** Сохранённое тепло ядра 0..10000. */
        public float heat = 0f;
        /** Суммарный уровень поддерживаемых куполов (задаётся менеджером каждый тик). */
        public int teamDomeLevels = 0;
        public float teamDomeLimit = 0f;
        public float lastHeatPerSec = 0f;
        public float lastCoolingPerSec = 0f;
        public float lastCoolantUsedPerSec = 0f;
        public float cachedHeatMult = 1f;
        /** Количество подключённых расширений (задаётся менеджером). */
        public int extensionCount = 0;

        @Override
        public boolean acceptLiquid(Building source, Liquid liquid){
            return liquid == ExoMod.superCooledCryogen && liquids != null && liquids.get(liquid) < liquidCapacity - 0.001f;
        }

        @Override
        public boolean absorbExplosion(float x, float y, float radius){
            return ExoInterceptor.absorbExplosionTeam(team, x, y, radius);
        }

        public float heatFrac(){
            return Mathf.clamp(heat / ExoBalance.CORE_HEAT_CAPACITY, 0f, 1f);
        }

        public float heatMult(){
            return ExoBalance.coreHeatEfficiency(heatFrac());
        }

        /** Запрос энергии на текущий тик (PowerGraph), ед./тик. */
        public float requestedPowerNow(){
            return ExoBalance.corePowerPerSec(teamDomeLevels, extensionCount) / 60f;
        }

        /**
         * Серверный расчёт нагрева/охлаждения ядра за кадр.
         * Охлаждение расходуется только на реально имеющееся тепло (текущее + выделенное за кадр):
         * при нулевом нагреве и отсутствии генерации жидкость не тратится впустую.
         */
        public void updateHeat(float dtSec){
            if(dtSec <= 0f) dtSec = 1f / 60f;
            int lv = Math.max(0, teamDomeLevels);
            float gen = ExoBalance.coreHeatPerSec(lv);
            float need = ExoBalance.coreCoolantPerSec(lv);
            float genHeat = gen * dtSec;
            float used = 0f;
            if(need > 0f && liquids != null && ExoMod.superCooledCryogen != null){
                float avail = liquids.get(ExoMod.superCooledCryogen);
                // Нельзя «охладить» больше тепла, чем есть сейчас + сколько выделилось за кадр.
                float useful = Math.max(0f, (heat + genHeat) / ExoBalance.COOLANT_HEAT_REMOVAL);
                float take = Math.min(avail, Math.min(need * dtSec, useful));
                if(take > 0f){
                    liquids.remove(ExoMod.superCooledCryogen, take);
                    used = take;
                }
            }
            float cool = (used / dtSec) * ExoBalance.COOLANT_HEAT_REMOVAL;
            heat = Mathf.clamp(heat + (gen - cool) * dtSec, 0f, ExoBalance.CORE_HEAT_CAPACITY);
            if(Float.isNaN(heat)) heat = 0f;
            lastHeatPerSec = gen;
            lastCoolingPerSec = cool;
            lastCoolantUsedPerSec = used / dtSec;
            cachedHeatMult = ExoBalance.coreHeatEfficiency(heatFrac());
        }

        @Override
        public void draw(){
            float dw = widthTiles * Vars.tilesize, dh = heightTiles * Vars.tilesize;
            Draw.rect(region, x, y, dw, dh);
            TextureRegion teamRegion = Core.atlas.find("partition-shield-shield-core-team");
            if(teamRegion != null && teamRegion.found()){
                Draw.color(team.color, 0.85f);
                Draw.rect(teamRegion, x, y, dw, dh);
                Draw.color();
            }
            float hf = heatFrac();
            float t = Time.time * 0.001f;
            float pulse = 0.5f + 0.3f * (float)Math.sin(t * 2.0f);
            // Ядро всегда подсвечивается цветом команды при работе.
            if(cluster != null && cluster.initialized && cluster.online){
                Draw.color(team.color, 0.45f + 0.25f * pulse);
                Draw.rect("partition-shield-shield-core-glow", x, y, dw, dh);
                // Центральный пульсирующий узел ядра (светлый оттенок цвета команды, без белого).
                float corePulse = dw * (0.18f + 0.08f * pulse);
                Color lite = team.color.cpy().lerp(Color.white, 0.35f);
                Draw.color(lite, 0.62f + 0.26f * pulse);
                Fill.circle(x + dw * 0.5f, y + dh * 0.5f, corePulse);
                Draw.color(team.color, 0.5f + 0.3f * pulse);
                Fill.circle(x + dw * 0.5f, y + dh * 0.5f, corePulse * 0.55f);
                // Энергетические кольца вокруг ядра.
                Draw.color(team.color, 0.3f + 0.2f * pulse);
                Lines.stroke(2f);
                for(int k = 0; k < 3; k++){
                    float r = dw * (0.30f + k * 0.12f);
                    float a = t * (1.2f + k * 0.6f) * 57.29578f + k * 120f;
                    Lines.arc(x + dw * 0.5f, y + dh * 0.5f, r, 0.35f, a, 10);
                }
            }
            if(hf > 0.60f){
                // Тёплое свечение при высоком нагреве.
                Draw.color(Color.valueOf("ff7a3c"), 0.20f + 0.35f * Mathf.sin(Time.time * 0.06f));
                Draw.rect("partition-shield-shield-core-glow", x, y, dw, dh);
            }
            Draw.color();
        }

        @Override
        public byte version(){
            return 1;
        }

        @Override
        public void write(Writes write){
            super.write(write);
            write.f(heat);
        }

        @Override
        public void read(Reads read, byte revision){
            super.read(read, revision);
            if(revision >= 1){
                heat = read.f();
                if(Float.isNaN(heat) || Float.isInfinite(heat)) heat = 0f;
                heat = Mathf.clamp(heat, 0f, ExoBalance.CORE_HEAT_CAPACITY);
                cachedHeatMult = ExoBalance.coreHeatEfficiency(heatFrac());
            }
        }
    }
}
