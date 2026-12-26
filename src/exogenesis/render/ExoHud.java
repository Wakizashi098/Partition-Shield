package exogenesis.render;

import arc.Core;
import arc.func.Prov;
import arc.scene.event.Touchable;
import arc.scene.ui.Label;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import exogenesis.ExoBalance;
import exogenesis.ExoConfig;
import exogenesis.ExoMod;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.Segment;
import exogenesis.shield.ShieldCluster;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.ui.Styles;

/**
 * Компактная HUD-панель Partition Shield (левый верхний угол).
 * Показывает по куполам: уровень/апгрейд, сегменты, прочность, тепло купола,
 * топливо, поддержку ядром (dome N/limit), нагрев/эффективность ядра и статус.
 */
public final class ExoHud{
    private ExoHud(){}

    private static final int MAX_CLUSTERS = 4;

    private static Table root;
    private static Table panel;
    private static Label body;
    private static final Seq<ShieldCluster> ordered = new Seq<>();
    private static final StringBuilder sb = new StringBuilder(512);

    public static void reset(){
        // Панель переживает смену мира; текст обновляется в update.
    }

    public static void init(){
        if(Vars.headless || Vars.ui == null || Vars.ui.hudGroup == null) return;
        if(root != null && root.hasParent()) return;

        try{
            root = new Table();
            root.setFillParent(true);
            root.top().left();
            root.touchable = Touchable.disabled;

            panel = new Table();
            panel.margin(8f);
            panel.touchable = Touchable.disabled;
            // Полностью прозрачный фон — никаких чёрных полей
            panel.background(null);

            body = new Label(new Prov<CharSequence>(){
                @Override
                public CharSequence get(){
                    return buildText();
                }
            });
            body.setStyle(Styles.defaultLabel);
            body.touchable = Touchable.disabled;

            panel.add(body).left().top();
            root.add(panel).top().left().padTop(64f).padLeft(8f);

            root.visible(new arc.func.Boolp(){
                @Override
                public boolean get(){
                    return ExoConfig.hudEnabled()
                        && Vars.state != null && Vars.state.isGame()
                        && ExoShieldManager.clusters.size > 0;
                }
            });

            Vars.ui.hudGroup.addChild(root);
        }catch(Throwable t){
            root = null;
            panel = null;
            body = null;
        }
    }

    private static CharSequence buildText(){
        sb.setLength(0);
        sb.append("[accent]PARTITION SHIELD[] [lightgray]// SHIELD DOMES[]\n");
        sb.append("[gray]radius:[] ").append(ExoConfig.describe()).append('\n');

        ordered.clear();
        Seq<ShieldCluster> list = ExoShieldManager.clusters;
        Team localTeam = Vars.player != null ? Vars.player.team() : null;

        for(int pass = 0; pass < 2 && ordered.size < MAX_CLUSTERS; pass++){
            for(int i = 0; i < list.size && ordered.size < MAX_CLUSTERS; i++){
                ShieldCluster c = list.get(i);
                if(c == null) continue;
                boolean mine = localTeam != null && c.team == localTeam;
                if((pass == 0) == mine) ordered.add(c);
            }
        }

        if(ordered.size == 0){
            sb.append("[gray]no shield domes detected[]");
            return sb;
        }

        for(int i = 0; i < ordered.size; i++){
            ShieldCluster c = ordered.get(i);
            appendCluster(sb, i, c);
            if(i < ordered.size - 1) sb.append('\n');
        }
        return sb;
    }

    private static void appendCluster(StringBuilder b, int index, ShieldCluster c){
        int lvl = c.level;
        int next = c.upgradeTo;

        b.append("\n[white]#").append(index).append("[] [").append(teamHex(c)).append("]").append(c.team.name).append("[] ");
        b.append("[white]L").append(lvl);
        if(next > 0){
            float pct = upgradeProgress(c);
            b.append("[] [yellow]-> L").append(next).append(" (").append(Math.round(pct * 100f)).append("%)[]");
        }else if(lvl >= ExoBalance.MAX_LEVEL){
            b.append("[] [stat]MAX[]");
        }
        b.append(' ').append(statusTag(c)).append('\n');

        b.append("  [gray]segs:[] [green]").append(c.activeCount).append("[]/[white]").append(c.coveredCount);
        if(c.brokenCount > 0) b.append(" [scarlet]broken ").append(c.brokenCount).append("[]");
        if(c.assemblingCount > 0) b.append(" [accent]asm ").append(c.assemblingCount).append("[]");
        if(c.arcSpanSteps < ExoBalance.ARC_STEPS){
            b.append(" [gray]arc:[] ").append(c.arcStartStep * ExoBalance.ARC_STEP_DEG).append("°+")
                .append(c.arcSpanSteps * ExoBalance.ARC_STEP_DEG).append("°");
        }
        b.append('\n');

        double hpCur = 0, hpMax = 0;
        for(Segment s : c.segs){
            if(s.tierLevel > 0 && !s.broken && s.maxHp > 0f){
                hpMax += s.maxHp;
                hpCur += Math.min(s.hp, s.maxHp);
            }
        }
        float integrity = hpMax > 0 ? (float)(hpCur / hpMax) : 0f;
        b.append("  [gray]integrity:[] ").append(Math.round(integrity * 100f)).append("% [gray](")
            .append(ExoMod.fmtNum((float)hpCur)).append(" / ").append(ExoMod.fmtNum((float)hpMax)).append(")[]");
        b.append(" [gray]hp/seg:[] ").append(ExoMod.fmtNum(c.averageSegmentMaxHp(Math.max(1, lvl)))).append('\n');

        float domeHeat = MathfClamp(c.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY);
        b.append("  [gray]dome heat:[] [").append(domeHeat > 0.8f ? "orange" : "white").append("]")
            .append(Math.round(c.heat)).append("[]/").append((int)ExoBalance.TEMPLATE_HEAT_CAPACITY)
            .append(" [gray]fuel:[] [").append(fuelColor(c.fuelKind)).append("]").append(ExoBalance.fuelName(c.fuelKind)).append("[]");
        if(c.fuelKind != ExoBalance.FUEL_NONE){
            b.append(" [gray]x").append(fmt1(ExoBalance.fuelHpMult(c.fuelKind))).append("HP/x")
                .append(fmt1(ExoBalance.fuelRegenMult(c.fuelKind))).append("reg[]");
        }
        b.append('\n');

        b.append("  [gray]core:[] L").append(Math.max(1, c.coreLevel))
            .append(" [gray]dome:[] ").append(c.domeIndex + 1).append('/').append(c.domeLimit)
            .append(" [gray]heat:[] ").append(Math.round(c.coreHeatFrac * 100f)).append("%");
        if(c.coreHeatMult > 1.001f) b.append(" [accent]BOOST x").append(fmt1(c.coreHeatMult)).append("[]");
        else if(c.coreHeatMult < 0.999f) b.append(" [orange]eff x").append(fmt1(c.coreHeatMult)).append("[]");
        else b.append(" [green]x1.0[]");
        b.append(" [gray]corePower:[] ").append(c.corePowered ? "[green]OK[]" : "[scarlet]NO[]").append('\n');

        b.append("  [gray]shape:[] ").append(c.shape.displayName)
            .append(" [gray]proj:[] ").append(c.projectorCount).append('/').append(c.projectors.size)
            .append(" [gray]relays:[] ").append(c.relays.size);
        if(c.relays.size > 0){
            b.append("[gray]([][green]").append(c.relayWorkingCount).append("[]/[orange]").append(c.relayOverheatCount)
                .append("[]/[gray]").append(c.relayOffCount).append("[])");
        }
        b.append(" [gray]T").append(c.towerTierCap).append("[gray]/L").append(c.upgradeLevelCap())
            .append(" [gray]coolers:[] ").append(c.coolers.size)
            .append(" [gray]lastImpulse:[] ").append(fmt2(c.lastImpulseDelay)).append("s");
    }

    private static float MathfClamp(float v){
        return v < 0f ? 0f : Math.min(1f, v);
    }

    private static String fuelColor(int kind){
        return kind == ExoBalance.FUEL_KINETIC ? "gold" : (kind == ExoBalance.FUEL_THORIUM ? "accent" : (kind == ExoBalance.FUEL_COAL ? "orange" : "gray"));
    }

    private static float upgradeProgress(ShieldCluster c){
        if(c.upgradeTo <= 0) return 0f;
        float sum = 0f;
        int covered = 0;
        for(Segment s : c.segs){
            covered++;
            if(s.broken) continue;
            if(s.tierLevel >= c.upgradeTo && !s.upgrading()){
                sum += 1f;
            }else if(s.upgrading() && s.assemblyLevel >= c.upgradeTo){
                sum += Math.min(1f, Math.max(0f, s.assemble));
            }
        }
        return covered <= 0 ? 0f : Math.min(1f, sum / covered);
    }

    private static String statusTag(ShieldCluster c){
        if(!c.initialized || c.domeLimit <= 0) return "[scarlet][NO CORE][]";
        if(!c.supported) return "[scarlet][UNSUPPORTED][]";
        if(!c.corePowered) return "[orange][NO POWER][]";
        if(c.fuelKind == ExoBalance.FUEL_NONE) return "[orange][NO FUEL][]";
        if(!c.online) return "[scarlet][OFFLINE][]";
        if(c.coreHeatMult <= 0.0001f) return "[red][CORE OVERHEAT][]";
        if(c.coreHeatMult > 1.001f) return "[accent][BOOSTED][]";
        return "[green][ONLINE][]";
    }

    private static String teamHex(ShieldCluster c){
        try{
            return c.team.color.toString();
        }catch(Throwable t){
            return "ffffff";
        }
    }

    private static String fmt1(float v){
        if(Float.isNaN(v) || Float.isInfinite(v)) return "0";
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    private static String fmt2(float v){
        if(Float.isNaN(v) || Float.isInfinite(v)) return "0";
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }
}
