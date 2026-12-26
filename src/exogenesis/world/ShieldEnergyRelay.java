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
import exogenesis.ExoMod;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.ShieldCluster;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.gen.Building;
import mindustry.graphics.Pal;
import mindustry.type.Category;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.meta.Stat;
import mindustry.world.meta.StatUnit;

/**
 * Реле щита: подключается к проектору шаблона (или к другому реле цепочкой)
 * и расширяет зону купола на ExoBalance.RELAY_ZONE_PX, позволяя ставить проекторы,
 * охладители и шаблон дальше от якоря. Передаёт импульсы установки по цепочке
 * с задержкой 0.1 с/тайл.
 *
 * Визуальные состояния:
 *  - WORKING: голубая электрическая дуга к родителю и пульсирующий голубой узел;
 *  - OFF: тусклый серый контур без дуги (реле не подключено или купол не в сети);
 *  - OVERHEAT: оранжево-красная нестабильная дуга и горящий узел (перегрев купола/ядра).
 */
public class ShieldEnergyRelay extends Block{
    public static final int STATE_OFF = 0;
    public static final int STATE_WORKING = 1;
    public static final int STATE_OVERHEAT = 2;

    private static final Color WORK_GLOW = Color.valueOf("3aa8ff");
    private static final Color WORK_CORE = Color.valueOf("a6e2ff");
    private static final Color OFF_GLOW = Color.valueOf("737d8a");
    private static final Color HOT_GLOW = Color.valueOf("ff6a3c");
    private static final Color HOT_CORE = Color.valueOf("ffc27a");

    public ShieldEnergyRelay(String name){
        super(name);
        size = 1;
        health = 160;
        armor = 0f;
        hasPower = false;
        update = true;
        destructible = true;
        solid = true;
        configurable = false;
        rotate = false;
        requirements(Category.defense, ItemStack.with(
            Items.copper, 20,
            Items.lead, 20
        ));
        alwaysUnlocked = true;
    }

    @Override
    public void setStats(){
        super.setStats();
        stats.add(Stat.range, ExoBalance.RELAY_ZONE_TILES, StatUnit.blocks);
        ExoMod.addInfo(stats, "shield-energy-relay", 4);
    }

    /** Визуальное/логическое состояние реле по его привязке к куполу. */
    public static int stateOf(ShieldEnergyRelayBuild r){
        if(r == null || r.cluster == null || !r.cluster.initialized) return STATE_OFF;
        if(!r.linked || r.linkParent == null || !r.linkParent.isValid()) return STATE_OFF;
        ShieldCluster c = r.cluster;
        if(!c.online) return STATE_OFF;
        float domeHeat = c.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY;
        if(c.coreHeatFrac >= ExoBalance.CORE_HEAT_BOOST_END || c.coreHeatMult <= 0.0001f
            || domeHeat >= ExoBalance.PROJECTOR_OVERHEAT_HYSTERESIS){
            return STATE_OVERHEAT;
        }
        return STATE_WORKING;
    }

    public class ShieldEnergyRelayBuild extends Building{
        public transient ShieldCluster cluster;
        /** Родительский узел цепочки: проектор шаблона или предыдущее реле. */
        public transient Building linkParent;
        public boolean linked = false;
        /** Суммарная длина пути по цепочке от этого реле до проектора шаблона, в тайлах. */
        public float chainTiles = 0f;

        public boolean connected(){
            return cluster != null && cluster.initialized;
        }

        public int state(){
            return stateOf(this);
        }

        public boolean working(){
            return state() == STATE_WORKING;
        }

        public boolean overheatedLink(){
            return state() == STATE_OVERHEAT;
        }

        /** Рисует электрическую дугу к родителю в цвете состояния (без больших пульсирующих полей). */
        private void drawElectricLink(float x1, float y1, float x2, float y2, float t, float phase,
                                      Color glow, Color core, boolean hot){
            float dx = x2 - x1, dy = y2 - y1;
            float len = (float)Math.sqrt(dx * dx + dy * dy);
            if(len < 1f) return;
            float nx = -dy / len, ny = dx / len;
            float amp = Math.min(4.6f, 1.1f + len * 0.018f) * (hot ? 1.25f : 1f);
            float speed = hot ? 1.7f : 1f;

            // Мягкое свечение дуги.
            float flick = hot ? (0.18f + 0.10f * Mathf.sin(t * 13.0f + phase) * Mathf.sin(t * 7.3f + phase * 2f))
                : (0.20f + 0.06f * Mathf.sin(t * 2.6f + phase));
            Draw.color(glow, Mathf.clamp(flick));
            Lines.stroke(hot ? 4.0f : 3.4f);
            drawBolt(x1, y1, dx, dy, nx, ny, len, t * speed, amp, phase, 1.0f);

            // Яркая тонкая жила.
            Draw.color(core, hot ? (0.78f + 0.20f * Mathf.sin(t * 15.0f + phase * 1.7f))
                : (0.82f + 0.12f * Mathf.sin(t * 3.1f + phase * 1.7f)));
            Lines.stroke(1.25f);
            drawBolt(x1, y1, dx, dy, nx, ny, len, t * speed * 1.35f, amp * 0.62f, phase + 2.3f, 1.0f);

            // Бегущие импульсы энергии (в цвете состояния, без белых точек).
            for(int k = 0; k < 2; k++){
                float p = (t * speed * 0.42f + k * 0.5f + phase * 0.07f) % 1f;
                float px = x1 + dx * p;
                float py = y1 + dy * p;
                float fade = Mathf.sin(p * Mathf.PI);
                Draw.color(core, (hot ? 0.55f : 0.48f) * fade);
                Fill.circle(px, py, (hot ? 2.0f : 1.7f) + 0.8f * fade);
            }
        }

        private void drawBolt(float x1, float y1, float dx, float dy, float nx, float ny, float len,
                              float t, float amp, float phase, float strength){
            int segs = len < 40f ? 4 : (len < 140f ? 7 : 11);
            float px = x1, py = y1;
            for(int s = 1; s <= segs; s++){
                float f = s / (float)segs;
                float off = 0f;
                if(s < segs){
                    float env = Mathf.sin(f * Mathf.PI);
                    off = Mathf.sin(t * (4.2f + s * 0.31f) + s * 2.37f + phase) * amp * env * strength
                        + Mathf.sin(t * 9.1f + s * 5.13f + phase * 0.7f) * amp * 0.35f * env * strength;
                }
                float qx = x1 + dx * f + nx * off;
                float qy = y1 + dy * f + ny * off;
                Lines.line(px, py, qx, qy);
                px = qx;
                py = qy;
            }
        }

        private void drawNode(float t, float phase, int state){
            Color glow = state == STATE_WORKING ? WORK_GLOW : (state == STATE_OVERHEAT ? HOT_GLOW : OFF_GLOW);
            Color core = state == STATE_WORKING ? WORK_CORE : (state == STATE_OVERHEAT ? HOT_CORE : OFF_GLOW);
            if(state == STATE_WORKING){
                float pulse = 0.55f + 0.45f * Mathf.sin(t * 2.8f + phase);
                Draw.color(glow, 0.16f + 0.08f * pulse);
                Fill.circle(x, y, 7.5f);
                Draw.color(core, 0.70f + 0.25f * pulse);
                Fill.circle(x, y, 2.1f);
                Draw.color(glow, 0.55f);
                Lines.stroke(1.1f);
                Lines.circle(x, y, 4.4f + 0.5f * pulse);
            }else if(state == STATE_OVERHEAT){
                float pulse = 0.55f + 0.45f * Math.abs(Mathf.sin(t * 6.5f + phase));
                // Горячее свечение узла.
                Draw.color(glow, 0.20f + 0.14f * pulse);
                Fill.circle(x, y, 8.5f + 1.5f * pulse);
                Draw.color(core, 0.75f + 0.22f * pulse);
                Fill.circle(x, y, 2.4f);
                // Дрожащие предупреждающие дуги вокруг узла.
                Draw.color(glow, 0.65f + 0.30f * pulse);
                Lines.stroke(1.5f);
                Lines.circle(x, y, 5.2f + 0.7f * pulse);
                Lines.stroke(1.3f);
                for(int k = 0; k < 2; k++){
                    float a = t * (140f + k * 90f) + phase * 40f + k * 180f;
                    Lines.arc(x, y, 7.4f, 0.28f, a, 7);
                }
            }else{
                // Неподключённое реле или купол не в сети — тусклый серый контур.
                Draw.color(glow, 0.30f);
                Lines.stroke(1.0f);
                Lines.circle(x, y, 5f);
                Draw.color(glow, 0.22f);
                Lines.stroke(1.2f);
                Lines.line(x - 2.6f, y - 2.6f, x + 2.6f, y + 2.6f);
                Lines.line(x - 2.6f, y + 2.6f, x + 2.6f, y - 2.6f);
            }
        }

        @Override
        public void draw(){
            super.draw();
            Building parent = linkParent;
            int state = state();
            float t = Time.time * 0.001f;
            float phase = tile.x * 0.71f + tile.y * 0.53f;

            Draw.blend(Blending.additive);
            if(state != STATE_OFF && parent != null && parent.isValid()){
                boolean hot = state == STATE_OVERHEAT;
                drawElectricLink(x, y, parent.x, parent.y, t, phase,
                    hot ? HOT_GLOW : WORK_GLOW, hot ? HOT_CORE : WORK_CORE, hot);
            }
            drawNode(t, phase, state);
            Draw.blend(Blending.normal);
            Draw.color();
            Lines.stroke(1f);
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
