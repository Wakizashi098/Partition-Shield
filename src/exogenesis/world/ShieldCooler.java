package exogenesis.world;

import arc.Core;
import arc.graphics.Blending;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Mathf;
import arc.util.Time;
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
import mindustry.ui.Bar;
import mindustry.world.Block;
import mindustry.world.meta.BlockGroup;
import mindustry.world.meta.Stat;
import mindustry.world.meta.StatUnit;

/**
 * Охладитель щита: потребляет обычную энергию и криоген (Liquids.cryofluid) через
 * жидкостные трубы и производит SuperCooledCryogen для ядра и проекторов шаблона.
 */
public class ShieldCooler extends Block{
    public ShieldCooler(String name){
        super(name);
        size = 2;
        health = 600;
        armor = 1f;
        hasPower = true;
        hasLiquids = true;
        outputsLiquid = true;
        liquidCapacity = 40f;
        update = true;
        solid = true;
        configurable = false;
        rotate = false;
        group = BlockGroup.projectors;
        consumePower(ExoBalance.COOLER_POWER_USE);
        consumeLiquid(Liquids.cryofluid, ExoBalance.COOLER_CRYO_USE);
        requirements(Category.defense, ItemStack.with(
            Items.copper, 120,
            Items.lead, 100,
            Items.metaglass, 60,
            Items.titanium, 60
        ));
        alwaysUnlocked = true;
    }

    @Override
    public void setStats(){
        super.setStats();
        ExoMod.addInfo(stats, "shield-cooler", 3);
    }

    @Override
    public void setBars(){
        super.setBars();
        addBar("exo-cooling", (ShieldCoolerBuild shieldCoolerBuild) -> new Bar(
            () -> "Coolant output " + (int)(shieldCoolerBuild.efficiency * ExoBalance.COOLER_OUTPUT_RATE * 60f) + "/s",
            () -> Color.valueOf("5fd7ff"),
            () -> shieldCoolerBuild.efficiency
        ));
        addLiquidBar(ExoMod.superCooledCryogen);
    }

    public class ShieldCoolerBuild extends Building{
        public transient ShieldCluster cluster;

        @Override
        public boolean acceptLiquid(Building source, mindustry.type.Liquid liquid){
            // Только криоген на вход; SuperCooledCryogen — наш выход, его не принимаем обратно.
            return liquid == Liquids.cryofluid && liquids != null && liquids.get(liquid) < liquidCapacity - 0.001f;
        }

        @Override
        public void updateTile(){
            if(ExoMod.superCooledCryogen == null || liquids == null) return;
            if(efficiency > 0.001f){
                float produced = ExoBalance.COOLER_OUTPUT_RATE * edelta();
                if(produced > 0f){
                    float space = liquidCapacity - liquids.get(ExoMod.superCooledCryogen);
                    if(space > 0f){
                        handleLiquid(this, ExoMod.superCooledCryogen, Math.min(space, produced));
                    }
                }
                // Выталкиваем SuperCooledCryogen в соседние трубы/роутеры/потребители.
                dumpLiquid(ExoMod.superCooledCryogen);
                // Выходной буфер не должен занимать всю ёмкость и блокировать вход криогена:
                // избыток при переполненной сети сбрасывается.
                float keep = Math.max(1f, liquidCapacity * 0.5f);
                float excess = liquids.get(ExoMod.superCooledCryogen) - keep;
                if(excess > 0f) liquids.remove(ExoMod.superCooledCryogen, excess);
            }else{
                dumpLiquid(ExoMod.superCooledCryogen);
            }
        }

        @Override
        public void draw(){
            super.draw();
            if(Vars.headless) return;
            if(cluster != null && cluster.initialized && cluster.online && efficiency > 0.01f){
                Color color = team.color;
                float t = Time.time * 0.001f;
                float pulse = 0.5f + 0.3f * (float)Math.sin(t * 2.0f + tile.x * 0.7f + tile.y * 0.5f);
                float sz = size * Vars.tilesize;
                Draw.blend(Blending.additive);
                // Холодное свечение охладителя.
                Draw.color(Color.valueOf("5fd7ff"), 0.3f + 0.2f * pulse);
                Fill.circle(x, y, sz * 0.35f);
                Draw.color(Color.valueOf("5fd7ff"), 0.6f + 0.4f * pulse);
                Lines.stroke(1.5f);
                Lines.circle(x, y, sz * 0.28f * (0.9f + 0.1f * pulse));
                // Центральный криогенный узел (без белого ядра — холодный голубой тон).
                Draw.color(Color.valueOf("a8ecff"), 0.55f + 0.25f * pulse);
                Fill.circle(x, y, sz * 0.12f);
                Draw.color(color, 0.5f + 0.3f * pulse);
                Fill.circle(x, y, sz * 0.08f);
                // Движение жидкости: бегущие точки по кругу.
                Draw.color(Color.valueOf("8fe6ff"), 0.5f + 0.3f * pulse);
                for(int k = 0; k < 4; k++){
                    float a = (t * 2.0f + k * 1.570796f) * 57.29578f;
                    float r = sz * 0.22f;
                    float px = x + Mathf.cosDeg(a) * r;
                    float py = y + Mathf.sinDeg(a) * r;
                    Draw.color(Color.valueOf("8fe6ff"), 0.6f + 0.4f * Mathf.sin(t * 4f + k));
                    Fill.circle(px, py, 1.5f + 0.5f * pulse);
                }
                Draw.blend(Blending.normal);
                Draw.color();
            }
        }
    }

    @Override
    public void drawPlace(int x, int y, int rotation, boolean valid){
        super.drawPlace(x, y, rotation, valid);
        if(Vars.headless) return;
        float cx = x * Vars.tilesize + offset;
        float cy = y * Vars.tilesize + offset;

        // Show nearest dome radius
        ShieldCluster best = null;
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

        if(best != null){
            float radiusPx = best.radiusPx();
            Color color = valid ? (best.inZone(cx, cy) ? best.team.color : Color.valueOf("ffd37f")) : Pal.remove;
            float stroke = Math.max(1.5f, radiusPx * 0.012f);
            if(best.arcSpanSteps >= ExoBalance.ARC_STEPS){
                best.shape.drawOutline(best.x, best.y, radiusPx, stroke, color);
            }else{
                Draw.color(color, 0.25f);
                Lines.stroke(1.0f);
                best.shape.drawOutline(best.x, best.y, radiusPx, 1.0f, color);
                best.shape.drawArcOutline(best.x, best.y, radiusPx, best.arcStartStep * ExoBalance.ARC_STEP_DEG, best.arcSpanSteps * ExoBalance.ARC_STEP_DEG, stroke, color);
            }
            Draw.color(color, 0.35f);
            Lines.stroke(1f);
            Lines.circle(best.x, best.y, radiusPx * 0.5f);
            Lines.circle(best.x, best.y, radiusPx * 0.25f);
            Draw.color();
            drawPlaceText(Core.bundle.format("partition-shield.place.preview", best.shape.displayName, Math.round(radiusPx / Vars.tilesize)), x, y, valid);
        }
    }
}
