package exogenesis;

import arc.Core;
import arc.Events;
import arc.graphics.Color;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.CommandHandler;
import arc.util.Time;
import exogenesis.render.ExoHud;
import exogenesis.render.ExoRenderer;
import exogenesis.shield.ExoFx;
import exogenesis.shield.ExoInterceptor;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.ShieldCluster;
import exogenesis.shield.ShieldShape;
import exogenesis.world.ShieldCooler;
import exogenesis.world.ShieldCore;
import exogenesis.world.ShieldCoreExtension;
import exogenesis.world.ShieldEnergyRelay;
import exogenesis.world.ShieldProjector;
import exogenesis.world.ShieldTemplateProjector;
import mindustry.Vars;
import mindustry.game.EventType.ClientLoadEvent;
import mindustry.game.EventType.DisposeEvent;
import mindustry.game.EventType.ResetEvent;
import mindustry.game.EventType.Trigger;
import mindustry.game.EventType.WorldLoadEvent;
import mindustry.gen.Player;
import mindustry.mod.Mod;
import mindustry.type.Liquid;
import mindustry.world.meta.Stat;
import mindustry.world.meta.Stats;

import java.util.Locale;

/**
 * Главный класс мода Partition Shield.
 *
 * loadContent() — создаёт предмет и блоки (имена без префикса; Mindustry сам добавляет "partition-shield-").
 * init()        — вешает хуки тика/отрисовки, оборачивает пули перехватчиком, поднимает HUD и команды.
 */
public class ExoMod extends Mod{
    /** Акцентный цвет мода (HUD, бары, подсветка). */
    public static Color colorAccent = Color.valueOf("5fd0ff");

    // Ссылки на контент (для команд, тестов и HUD).
    public static Liquid superCooledCryogen;
    public static ShieldCore shieldCore;
    public static ShieldCoreExtension shieldCoreExtension;
    public static ShieldCooler shieldCooler;
    public static ShieldEnergyRelay shieldEnergyRelay;
    public static ShieldTemplateProjector shieldTemplateProjector;
    public static ShieldProjector shieldProjectorT1, shieldProjectorT2, shieldProjectorT3;

    /**
     * Adds localized info lines from the bundle ({@code partition-shield.info.<key>.<n>})
     * to the block stats table, one per row.
     */
    public static void addInfo(Stats stats, String key, int lines){
        stats.add(Stat.booster, table -> {
            table.row();
            for(int i = 1; i <= lines; i++){
                String text = Core.bundle == null ? "" : Core.bundle.get("partition-shield.info." + key + "." + i, "");
                if(text == null || text.isEmpty()) continue;
                table.add(text).left().padBottom(2f).row();
            }
        });
    }

    @Override
    public void loadContent(){
        superCooledCryogen = new Liquid("supercooled-cryogen"){{
            color = Color.valueOf("8fe6ff");
            barColor = Color.valueOf("b8f4ff");
            coolant = true;
            temperature = 0.15f;
            heatCapacity = 2.5f;
            viscosity = 0.35f;
            flammability = 0f;
            explosiveness = 0f;
            alwaysUnlocked = true;
        }};

        shieldCore = new ShieldCore("shield-core");
        shieldCoreExtension = new ShieldCoreExtension("shield-core-extension");
        shieldCooler = new ShieldCooler("shield-cooler");
        shieldEnergyRelay = new ShieldEnergyRelay("shield-energy-relay");
        shieldTemplateProjector = new ShieldTemplateProjector("shield-template-projector");
        shieldProjectorT1 = new ShieldProjector("shield-projector-t1", 1, 2);
        shieldProjectorT2 = new ShieldProjector("shield-projector-t2", 2, 3);
        shieldProjectorT3 = new ShieldProjector("shield-projector-t3", 3, 3);
    }

    @Override
    public void init(){
        ExoShieldManager.reset();
        ExoRenderer.reset();
        ExoHud.reset();

        Events.on(WorldLoadEvent.class, e -> {
            ExoShieldManager.reset();
            ExoRenderer.reset();
        });
        Events.on(ResetEvent.class, e -> {
            ExoShieldManager.reset();
            ExoFx.clear();
        });
        Events.on(DisposeEvent.class, e -> ExoRenderer.dispose());
        Events.on(ClientLoadEvent.class, e -> {
            if(!Vars.headless){
                ExoHud.init();
            }
        });

        Events.run(Trigger.update, ExoMod::update);
        Events.run(Trigger.draw, () -> {
            if(!Vars.headless){
                ExoRenderer.draw();
            }
        });

        if(!Vars.headless && Vars.ui != null && Vars.ui.hudGroup != null){
            ExoHud.init();
        }

        ExoInterceptor.installWrappers();
    }

    /** Главный тик логики (Trigger.update вызывается до обновления зданий и пуль). */
    private static void update(){
        if(Vars.state == null || !Vars.state.isGame() || Vars.world == null) return;

        boolean server = !Vars.net.client();
        float dtSec;
        float dtTicks;

        if(Vars.headless || Core.graphics == null){
            dtTicks = Math.max(0.0001f, Math.min(4f, Time.delta));
            dtSec = Math.max(0.0001f, Math.min(0.1f, Time.delta / 60f));
        }else{
            float d = Core.graphics.getDeltaTime();
            if(!(d > 0f) || Float.isNaN(d) || Float.isInfinite(d)) d = 1f / 60f;
            d = Math.min(d, 0.1f);
            dtSec = d;
            dtTicks = Math.max(0.0001f, Math.min(4f, d * 60f));
        }

        // 1) Кластеры: пересборка, серверная логика или клиентские снапшоты.
        ExoShieldManager.tick(server, dtSec, dtTicks);

        // 2) Сервер: перехват летящих пуль (мгновенные/непрерывные типы перехватываются обёртками).
        if(server){
            ExoInterceptor.handleTickServer(dtSec, dtTicks);
        }

        // 3) Визуальные эффекты (в SP сервер и клиент — один процесс, поэтому обновляем всегда).
        ExoFx.update(dtSec);
    }

    // ------------------------------------------------------------------ client commands

    @Override
    public void registerClientCommands(CommandHandler handler){
        handler.<Player>register("exo-radius", "<mode> [capTiles]", "Partition Shield: dome radius mode (raw|capped|compact)", (args, player) -> {
            String m = args[0].toLowerCase(Locale.ROOT);
            try{
                switch(m){
                    case "raw" -> ExoConfig.setMode(ExoConfig.RadiusMode.raw);
                    case "compact" -> ExoConfig.setMode(ExoConfig.RadiusMode.compact);
                    case "capped", "cap" -> {
                        ExoConfig.setMode(ExoConfig.RadiusMode.capped);
                        if(args.length > 1) ExoConfig.setCap(Float.parseFloat(args[1]));
                    }
                    default -> {
                        player.sendMessage("[scarlet]Partition Shield:[] unknown mode '" + m + "'. Usage: /exo-radius raw|capped|compact [capTiles]");
                        return;
                    }
                }
                player.sendMessage("[accent]Partition Shield:[] radius mode = [white]" + ExoConfig.describe()
                    + "[] (L1 = " + fmtRadius(1) + " tiles, L10 = " + fmtRadius(10) + " tiles)");
            }catch(Exception ex){
                player.sendMessage("[scarlet]Partition Shield:[] usage: /exo-radius raw|capped|compact [capTiles]");
            }
        });

        handler.<Player>register("exo-hud", "[on|off]", "Partition Shield: toggle shield HUD", (args, player) -> {
            boolean enable;
            if(args.length == 0){
                enable = !ExoConfig.hudEnabled();
            }else{
                enable = args[0].equalsIgnoreCase("on") || args[0].equalsIgnoreCase("true") || args[0].equalsIgnoreCase("1");
            }
            ExoConfig.setHud(enable);
            player.sendMessage("[accent]Partition Shield:[] HUD " + (enable ? "[green]ON" : "[scarlet]OFF"));
        });

        handler.<Player>register("exo-status", "", "Partition Shield: print shield cluster status", (args, player) -> {
            Seq<ShieldCluster> list = ExoShieldManager.clusters;
            if(list.size == 0){
                player.sendMessage("[accent]Partition Shield:[] no shield clusters in world.");
                return;
            }
            player.sendMessage("[accent]Partition Shield:[] clusters/domes: [white]" + list.size + "[] (radius: " + ExoConfig.describe() + ")");
            for(int i = 0; i < list.size && i < 8; i++){
                ShieldCluster c = list.get(i);
                if(c == null) continue;
                StringBuilder sb = new StringBuilder();
                sb.append("[white]#").append(i).append("[] team=").append(c.team.name)
                    .append(" L").append(c.level);
                if(c.upgradeTo > 0) sb.append("->L").append(c.upgradeTo);
                sb.append(" segs=").append(c.activeCount).append("/").append(c.coveredCount)
                    .append(" broken=").append(c.brokenCount)
                    .append(" asm=").append(c.assemblingCount)
                    .append(" dome=").append(c.domeIndex + 1).append("/").append(c.domeLimit)
                    .append(" coreL").append(c.coreLevel)
                    .append(" relays=").append(c.relays.size)
                    .append(" proj=").append(c.projectors.size)
                    .append(" corePower=").append(c.corePowered ? "OK" : "NO")
                    .append(" fuel=").append(ExoBalance.fuelName(c.fuelKind))
                    .append(" coreHeat=").append(Math.round(c.coreHeatFrac * 100f)).append("%")
                    .append(" x").append(String.format(Locale.ROOT, "%.2f", c.coreHeatMult))
                    .append(" domeHeat=").append(Math.round(c.heat)).append("/").append((int)ExoBalance.TEMPLATE_HEAT_CAPACITY)
                    .append(" arc=").append(c.arcStartStep * ExoBalance.ARC_STEP_DEG).append("+")
                    .append(c.arcSpanSteps * ExoBalance.ARC_STEP_DEG).append("deg")
                    .append(" shape=").append(c.shape.displayName)
                    .append(c.online ? " OK" : (c.supported ? " OFFLINE" : " UNSUPPORTED"));
                ShieldTemplateProjector.ShieldTemplateProjectorBuild tb = c.templateAnchor;
                if(tb != null){
                    sb.append(" tmplPower=").append(fmtNum((float)tb.templateCharge))
                        .append(" spent=").append(fmtNum((float)tb.totalTemplatePowerSpent));
                }
                player.sendMessage(sb.toString());
            }
        });

        handler.<Player>register("exo-shape", "<circle|hexagon|square>", "Partition Shield: set dome shape for your template projectors", (args, player) -> {
            ShieldShape shape = ShieldShape.byName(args[0]);
            int n = 0;
            for(int i = 0; i < ExoShieldManager.clusters.size; i++){
                ShieldCluster c = ExoShieldManager.clusters.get(i);
                if(c == null || (player != null && c.team != player.team())) continue;
                if(c.templateAnchor != null && c.templateAnchor.isValid()){
                    c.templateAnchor.applyConfig(shape, c.templateAnchor.arcStartStep, c.templateAnchor.arcSpanSteps);
                    c.templateAnchor.configured(null, c.templateAnchor.encodeConfig());
                }else{
                    c.applyConfig(shape, c.arcStartStep, c.arcSpanSteps);
                }
                n++;
            }
            player.sendMessage("[accent]Partition Shield:[] shape = [white]" + shape.displayName + "[] (" + n + " dome(s))");
        });
    }

    private static String fmtRadius(int level){
        float t = ExoConfig.radiusTiles(level);
        if(Math.abs(t - Math.round(t)) < 0.05f) return Integer.toString(Math.round(t));
        return String.format(Locale.ROOT, "%.1f", t);
    }

    public static String fmtNum(float v){
        if(Float.isNaN(v) || Float.isInfinite(v)) return "0";
        float a = Math.abs(v);
        if(a >= 1_000_000_000f) return String.format(Locale.ROOT, "%.2fB", v / 1_000_000_000f);
        if(a >= 1_000_000f) return String.format(Locale.ROOT, "%.2fM", v / 1_000_000f);
        if(a >= 1_000f) return String.format(Locale.ROOT, "%.1fK", v / 1_000f);
        return Integer.toString(Math.round(v));
    }
}
