package exogenesis.world;

import arc.Core;
import arc.graphics.Blending;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Mathf;
import arc.struct.EnumSet;
import arc.util.Time;
import exogenesis.ExoBalance;
import exogenesis.ExoConfig;
import exogenesis.ExoMod;
import exogenesis.shield.ExoInterceptor;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.ShieldCluster;
import exogenesis.shield.ShieldShape;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.gen.Building;
import mindustry.graphics.Pal;
import mindustry.type.Category;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.blocks.ExplosionShield;
import mindustry.world.meta.BlockFlag;
import mindustry.world.meta.BlockGroup;

/**
 * Расширение ядра: дополнительное ядро в кластере.
 * Нужно для поддержки уровня (N ядер/расширений = макс. уровень N).
 */
public class ShieldCoreExtension extends Block{
    public ShieldCoreExtension(String name){
        super(name);
        size = 2;
        health = 1700;
        armor = 2f;
        hasItems = false;
        update = true;
        solid = true;
        sync = true;
        configurable = false;
        rotate = false;
        group = BlockGroup.projectors;
        flags = EnumSet.of(BlockFlag.shield);
        requirements(Category.defense, ItemStack.with(
            Items.copper, 160,
            Items.lead, 120,
            Items.silicon, 90,
            Items.titanium, 70
        ));
        alwaysUnlocked = true;
    }

    public class ShieldCoreExtensionBuild extends Building implements ExplosionShield{
        public transient ShieldCluster cluster;

        @Override
        public boolean absorbExplosion(float x, float y, float radius){
            return ExoInterceptor.absorbExplosionTeam(team, x, y, radius);
        }

        @Override
        public void draw(){
            super.draw();
            if(Vars.headless) return;
            if(cluster != null && cluster.initialized && cluster.online){
                Color color = team.color;
                float t = Time.time * 0.001f;
                float pulse = 0.45f + 0.25f * (float)Math.sin(t * 1.8f + tile.x * 0.7f + tile.y * 0.5f);
                Draw.blend(Blending.additive);
                Draw.color(color, 0.3f + 0.2f * pulse);
                Draw.rect("partition-shield-shield-core-extension-glow", x, y);
                // Центральный узел расширения (светлый оттенок цвета команды, без белого).
                float coreSize = 5f + 2f * pulse;
                Color lite = color.cpy().lerp(Color.white, 0.32f);
                Draw.color(color, 0.85f + 0.15f * pulse);
                Fill.circle(x, y, coreSize);
                Draw.color(lite, 0.45f + 0.28f * pulse);
                Fill.circle(x, y, coreSize * 0.45f);
                // Вращающиеся кольца.
                Draw.color(color, 0.30f + 0.20f * pulse);
                Lines.stroke(1.6f);
                for(int k = 0; k < 3; k++){
                    float a = t * (1.4f + k * 0.7f) + k * 100f;
                    float r = 6f + k * 3f;
                    Lines.arc(x, y, r, 0.35f, a * 57.29578f, 10);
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
