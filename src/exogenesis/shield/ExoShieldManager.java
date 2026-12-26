package exogenesis.shield;

import arc.graphics.Color;
import arc.math.Mathf;
import arc.struct.ObjectMap;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import exogenesis.ExoBalance;
import exogenesis.render.ExoRenderer;
import exogenesis.world.ShieldCooler;
import exogenesis.world.ShieldCore;
import exogenesis.world.ShieldCoreExtension;
import exogenesis.world.ShieldEnergyRelay;
import exogenesis.world.ShieldProjector;
import exogenesis.world.ShieldTemplateProjector;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Groups;

/**
 * Менеджер щитовых куполов (v5: динамическая сетка крупных гексагональных ячеек,
 * обрезанных формой купола и угловым сектором).
 *
 * Один купол = один проектор шаблона. Ядро одно на команду; оно может стоять где угодно
 * и не обязано находиться в зоне купола. Расширения ядра, образующие цепочку от ядра,
 * повышают уровень ядра (до 10) и лимит поддерживаемых куполов (8 + 2 за уровень).
 *
 * Реле подключаются к ближайшему шаблону или цепочкой к другому реле, расширяют зону
 * купола на 10 тайлов и передают импульсы установки от проекторов к шаблону с задержкой
 * 0.1 с за тайл по цепочке. Проекторы и охладители привязываются к ближайшей зоне
 * (базовая зона шаблона или зона подключённого реле).
 */
public class ExoShieldManager{
    public static final Seq<ShieldCluster> clusters = new Seq<>();
    private static final Seq<ShieldCluster> previous = new Seq<>();
    private static final Seq<ShieldCluster> usedOld = new Seq<>();
    private static final Seq<Building> queue = new Seq<>();
    private static final ObjectSet<Building> seen = new ObjectSet<>();
    private static final ObjectMap<Team, TeamCore> teamCores = new ObjectMap<>();

    private static class OldCell{
        boolean active;
        float hp;
        int state;
    }
    private static final ObjectMap<Long, OldCell> oldCells = new ObjectMap<>();

    private ExoShieldManager(){}

    /** Команда: каноническое ядро, уровень ядра, лимит куполов и список куполов. */
    public static final class TeamCore{
        public Team team;
        public ShieldCore.ShieldCoreBuild core;
        public int coreKey;
        public int extensionCount;
        public int coreLevel = 1;
        public int domeLimit = ExoBalance.CORE_BASE_DOMES;
        public final Seq<ShieldCluster> clusters = new Seq<>();
        public int supportedDomeCount = 0;
    }

    private static final class Bind{
        ShieldCluster cluster;
        ShieldEnergyRelay.ShieldEnergyRelayBuild relay;
        float tiles;
        float d2;
        boolean base;
    }

    public static void reset(){
        clusters.clear();
        previous.clear();
        usedOld.clear();
        queue.clear();
        seen.clear();
        teamCores.clear();
        oldCells.clear();
        ExoFx.clear();
    }

    public static ShieldCluster clusterOf(ShieldCore.ShieldCoreBuild core){
        if(core == null) return null;
        if(core.cluster != null && clusters.contains(core.cluster, true)) return core.cluster;
        return null;
    }

    public static TeamCore teamCore(Team team){
        return team == null ? null : teamCores.get(team);
    }

    private static int tileKey(Building b){
        if(b == null || b.tile == null) return Integer.MAX_VALUE;
        int worldW = Vars.world == null ? 1 : Vars.world.width();
        return b.tile.x + b.tile.y * worldW;
    }

    private static boolean valid(Team team, Building b){
        return b != null && b.isValid() && b.team == team;
    }

    public static void tick(boolean server, float dtSec, float dtTicks){
        rebuild(server);
        if(server){
            applyTeamState(dtSec);
            for(int i = 0; i < clusters.size; i++){
                ShieldCluster c = clusters.get(i);
                if(c != null) c.updateServer(dtSec, dtTicks);
            }
        }else{
            float decay = Math.max(0f, 1f - dtSec * 1.5f);
            for(int i = 0; i < clusters.size; i++){
                ShieldCluster c = clusters.get(i);
                if(c == null) continue;
                applyClient(c);
                c.recentDamage *= decay;
                if(c.recentDamage < 0.01f) c.recentDamage = 0f;
            }
        }
    }

    private static int countConnectedExtensions(ShieldCore.ShieldCoreBuild core){
        queue.clear();
        seen.clear();
        Seq<Building> prox = core.proximity;
        if(prox != null){
            for(int i = 0; i < prox.size; i++){
                Building nb = prox.get(i);
                if(nb instanceof ShieldCoreExtension.ShieldCoreExtensionBuild && valid(core.team, nb) && !seen.contains(nb)){
                    seen.add(nb);
                    queue.add(nb);
                }
            }
        }
        for(int qi = 0; qi < queue.size; qi++){
            Building ext = queue.get(qi);
            Seq<Building> p2 = ext.proximity;
            if(p2 == null) continue;
            for(int i = 0; i < p2.size; i++){
                Building nb = p2.get(i);
                if(nb instanceof ShieldCoreExtension.ShieldCoreExtensionBuild && valid(core.team, nb) && !seen.contains(nb)){
                    seen.add(nb);
                    queue.add(nb);
                }
            }
        }
        return queue.size;
    }

    private static void rebuild(boolean server){
        previous.clear();
        previous.addAll(clusters);
        clusters.clear();
        usedOld.clear();
        teamCores.clear();

        // 0) Сброс транзиентных привязок у зданий.
        for(Building b : Groups.build){
            if(b instanceof ShieldEnergyRelay.ShieldEnergyRelayBuild r){
                r.cluster = null;
                r.linkParent = null;
                r.linked = false;
                r.chainTiles = 0f;
            }else if(b instanceof ShieldTemplateProjector.ShieldTemplateProjectorBuild t){
                t.cluster = null;
            }else if(b instanceof ShieldProjector.ShieldProjectorBuild p){
                p.cluster = null;
                p.impulseDelaySec = 0f;
                p.impulseDelayTiles = 0f;
                p.impulsePath = null;
            }else if(b instanceof ShieldCooler.ShieldCoolerBuild c){
                c.cluster = null;
            }else if(b instanceof ShieldCore.ShieldCoreBuild core){
                core.cluster = null;
            }else if(b instanceof ShieldCoreExtension.ShieldCoreExtensionBuild ext){
                ext.cluster = null;
            }
        }

        // 1) Ядро команды: одно на команду (при дублях — с меньшим ключом тайла).
        ObjectMap<Team, TeamCore> found = new ObjectMap<>();
        for(Building b : Groups.build){
            if(!(b instanceof ShieldCore.ShieldCoreBuild core) || !core.isValid()) continue;
            Team team = core.team;
            int key = tileKey(core);
            TeamCore old = found.get(team);
            if(old == null || key < old.coreKey){
                TeamCore tc = new TeamCore();
                tc.team = team;
                tc.core = core;
                tc.coreKey = key;
                found.put(team, tc);
            }
        }
        for(ObjectMap.Entry<Team, TeamCore> e : found.entries()){
            TeamCore tc = e.value;
            tc.extensionCount = Math.min(ExoBalance.MAX_CORE_EXTENSIONS, countConnectedExtensions(tc.core));
            tc.coreLevel = ExoBalance.coreLevelFromExtensions(tc.extensionCount);
            tc.domeLimit = ExoBalance.coreDomeCapacity(tc.coreLevel);
            teamCores.put(e.key, tc);
        }

        // 2) Купола: по одному кластеру на каждый валидный проектор шаблона.
        Seq<ShieldTemplateProjector.ShieldTemplateProjectorBuild> templates = new Seq<>();
        for(Building b : Groups.build){
            if(!(b instanceof ShieldTemplateProjector.ShieldTemplateProjectorBuild t) || !t.isValid()) continue;
            templates.add(t);
            ShieldCluster cluster = createClusterForTemplate(t);
            clusters.add(cluster);
        }

        // 3) Реле: прямое подключение к ближайшему шаблону, затем цепочка к подключённым реле.
        Seq<ShieldEnergyRelay.ShieldEnergyRelayBuild> unassigned = new Seq<>();
        Seq<ShieldEnergyRelay.ShieldEnergyRelayBuild> assigned = new Seq<>();
        for(Building b : Groups.build){
            if(b instanceof ShieldEnergyRelay.ShieldEnergyRelayBuild r && r.isValid()) unassigned.add(r);
        }

        float relayRange2 = ExoBalance.RELAY_ZONE_PX * ExoBalance.RELAY_ZONE_PX;
        for(int i = unassigned.size - 1; i >= 0; i--){
            ShieldEnergyRelay.ShieldEnergyRelayBuild r = unassigned.get(i);
            ShieldTemplateProjector.ShieldTemplateProjectorBuild bestT = null;
            float bestD2 = Float.MAX_VALUE;
            for(int t = 0; t < templates.size; t++){
                ShieldTemplateProjector.ShieldTemplateProjectorBuild cand = templates.get(t);
                if(cand.team != r.team) continue;
                float d2 = Mathf.dst2(r.x, r.y, cand.x, cand.y);
                if(d2 <= relayRange2 && d2 < bestD2){
                    bestD2 = d2;
                    bestT = cand;
                }
            }
            if(bestT != null && bestT.cluster != null){
                ShieldCluster cl = bestT.cluster;
                r.cluster = cl;
                r.linkParent = bestT;
                r.linked = true;
                r.chainTiles = (float)Math.sqrt(bestD2) / ExoBalance.TILE;
                cl.relays.add(r);
                assigned.add(r);
                unassigned.remove(i);
            }
        }

        boolean changed = true;
        int guard = 0;
        while(changed && guard++ < 128){
            changed = false;
            for(int i = unassigned.size - 1; i >= 0; i--){
                ShieldEnergyRelay.ShieldEnergyRelayBuild r = unassigned.get(i);
                ShieldEnergyRelay.ShieldEnergyRelayBuild bestParent = null;
                float bestD2 = Float.MAX_VALUE;
                for(int a = 0; a < assigned.size; a++){
                    ShieldEnergyRelay.ShieldEnergyRelayBuild other = assigned.get(a);
                    if(other == null || !other.isValid() || other.team != r.team) continue;
                    float d2 = Mathf.dst2(r.x, r.y, other.x, other.y);
                    if(d2 <= relayRange2 && d2 < bestD2){
                        bestD2 = d2;
                        bestParent = other;
                    }
                }
                if(bestParent == null || bestParent.cluster == null) continue;
                ShieldCluster cl = bestParent.cluster;
                r.cluster = cl;
                r.linkParent = bestParent;
                r.linked = true;
                r.chainTiles = bestParent.chainTiles + (float)Math.sqrt(bestD2) / ExoBalance.TILE;
                cl.relays.add(r);
                assigned.add(r);
                unassigned.remove(i);
                changed = true;
            }
        }

        // 4) Сводные параметры серверных куполов будут заданы в applyTeamState.

        // 5) Привязка проекторов к зоне купола (базовая зона шаблона или зона реле).
        for(Building b : Groups.build){
            if(!(b instanceof ShieldProjector.ShieldProjectorBuild p) || !p.isValid()) continue;
            Bind bind = findProjectorBinding(p.team, p.x, p.y);
            if(bind == null || bind.cluster == null) continue;
            p.cluster = bind.cluster;
            p.impulseDelayTiles = bind.tiles;
            p.impulseDelaySec = bind.tiles * ExoBalance.IMPULSE_DELAY_PER_TILE;
            if(bind.relay != null){
                p.impulsePath = buildImpulsePath(p, bind.relay, bind.cluster.templateAnchor);
            }else{
                p.impulsePath = null;
            }
            bind.cluster.projectors.add(p);
        }

        // 6) Привязка охладителей к ближайшей зоне купола (для HUD/визуала).
        for(Building b : Groups.build){
            if(!(b instanceof ShieldCooler.ShieldCoolerBuild c) || !c.isValid()) continue;
            ShieldCluster best = null;
            float bestD2 = Float.MAX_VALUE;
            for(int i = 0; i < clusters.size; i++){
                ShieldCluster cl = clusters.get(i);
                if(cl == null || cl.team != c.team || cl.templateAnchor == null || !cl.templateAnchor.isValid()) continue;
                float d2 = Mathf.dst2(c.x, c.y, cl.x, cl.y);
                if(d2 <= ExoBalance.TEMPLATE_ZONE_PX * ExoBalance.TEMPLATE_ZONE_PX && d2 < bestD2){
                    bestD2 = d2;
                    best = cl;
                }
                for(int r = 0; r < cl.relays.size; r++){
                    ShieldEnergyRelay.ShieldEnergyRelayBuild relay = cl.relays.get(r);
                    if(relay == null || !relay.isValid()) continue;
                    float rd2 = Mathf.dst2(c.x, c.y, relay.x, relay.y);
                    if(rd2 <= relayRange2 && rd2 < bestD2){
                        bestD2 = rd2;
                        best = cl;
                    }
                }
            }
            if(best != null){
                c.cluster = best;
                best.coolers.add(c);
            }
        }

        int links = 0;
        for(int i = 0; i < assigned.size; i++){
            ShieldEnergyRelay.ShieldEnergyRelayBuild r = assigned.get(i);
            if(r != null && r.linked && r.cluster != null && r.linkParent != null && r.linkParent.isValid()) links++;
        }
        ExoFx.relayLinks = links;

        // 7) Ядро и расширения получают кластер команды для визуальной обратной связи
        // (на сервере core.cluster затем уточняется в applyTeamState по отсортированному списку).
        bindTeamVisuals();
    }

    /**
     * Привязывает ядро и его расширения к кластеру своей команды (только для отрисовки/состояний).
     * Работает и на клиенте, где applyTeamState не вызывается: без этого ядро и расширения
     * не знали бы об онлайн-состоянии купола и не подсвечивались.
     */
    private static void bindTeamVisuals(){
        for(int i = 0; i < clusters.size; i++){
            ShieldCluster c = clusters.get(i);
            if(c == null) continue;
            TeamCore tc = teamCores.get(c.team);
            if(tc != null && tc.core != null && tc.core.isValid() && tc.core.cluster == null){
                tc.core.cluster = c;
            }
        }
        for(Building b : Groups.build){
            if(!(b instanceof ShieldCoreExtension.ShieldCoreExtensionBuild ext) || !ext.isValid()) continue;
            TeamCore tc = teamCores.get(ext.team);
            if(tc != null && tc.core != null){
                ext.cluster = tc.core.cluster;
                if(ext.cluster != null) continue;
            }
            for(int i = 0; i < clusters.size; i++){
                ShieldCluster c = clusters.get(i);
                if(c != null && c.team == ext.team){
                    ext.cluster = c;
                    break;
                }
            }
        }
    }

    private static ShieldCluster createClusterForTemplate(ShieldTemplateProjector.ShieldTemplateProjectorBuild t){
        ShieldCluster cluster = null;
        for(int i = 0; i < previous.size; i++){
            ShieldCluster old = previous.get(i);
            if(old == null || usedOld.contains(old, true)) continue;
            if(old.templateAnchor == t){
                cluster = old;
                break;
            }
        }
        if(cluster == null){
            cluster = new ShieldCluster();
            cluster.team = t.team;
            cluster.templateAnchor = t;
            cluster.x = t.x;
            cluster.y = t.y;
            if(t.syncedDome != null){
                cluster.applySnapshotData(t.syncedDome);
                cluster.appliedVersion = t.domeVersion;
            }else{
                cluster.initFresh();
                cluster.appliedVersion = -1;
            }
        }else{
            usedOld.add(cluster);
            cluster.relays.clear();
            cluster.projectors.clear();
            cluster.coolers.clear();
        }
        cluster.team = t.team;
        cluster.templateAnchor = t;
        cluster.x = t.x;
        cluster.y = t.y;
        cluster.templateCount = 1;
        t.cluster = cluster;
        return cluster;
    }

    /** Сервер: распределяет поддержку куполов лимитом ядра и обновляет тепло/охлаждение ядра. */
    private static void applyTeamState(float dtSec){
        for(ObjectMap.Entry<Team, TeamCore> e : teamCores.entries()){
            e.value.clusters.clear();
            e.value.supportedDomeCount = 0;
        }
        for(int i = 0; i < clusters.size; i++){
            ShieldCluster c = clusters.get(i);
            if(c == null) continue;
            TeamCore tc = teamCores.get(c.team);
            if(tc == null){
                c.coreAnchor = null;
                c.coreLevel = 0;
                c.domeLimit = 0;
                c.supported = false;
                c.domeIndex = -1;
                c.teamDomeLevels = 0;
                continue;
            }
            c.coreAnchor = tc.core;
            c.coreLevel = tc.coreLevel;
            c.domeLimit = tc.domeLimit;
            tc.clusters.add(c);
        }
        for(ObjectMap.Entry<Team, TeamCore> e : teamCores.entries()){
            TeamCore tc = e.value;
            tc.clusters.sort((a, b) -> Integer.compare(tileKey(a.templateAnchor), tileKey(b.templateAnchor)));
            int totalLevels = 0;
            int supportedCount = 0;
            for(int i = 0; i < tc.clusters.size; i++){
                ShieldCluster c = tc.clusters.get(i);
                c.domeIndex = i;
                c.supported = i < tc.domeLimit;
                c.coreLevel = tc.coreLevel;
                c.domeLimit = tc.domeLimit;
                if(c.supported){
                    supportedCount++;
                    totalLevels += Math.max(1, c.level);
                }
            }
            for(int i = 0; i < tc.clusters.size; i++){
                tc.clusters.get(i).teamDomeLevels = totalLevels;
            }
            tc.supportedDomeCount = supportedCount;
            tc.core.teamDomeLevels = totalLevels;
            tc.core.teamDomeLimit = tc.domeLimit;
            tc.core.extensionCount = tc.extensionCount;
            tc.core.cluster = tc.clusters.size > 0 ? tc.clusters.get(0) : null;
            tc.core.updateHeat(dtSec);
        }
        // Расширения визуально следуют за актуальным (поддерживаемым) кластером своего ядра.
        for(Building b : Groups.build){
            if(b instanceof ShieldCoreExtension.ShieldCoreExtensionBuild ext && ext.isValid()){
                TeamCore tc = teamCores.get(ext.team);
                ext.cluster = (tc != null && tc.core != null) ? tc.core.cluster : null;
            }
        }
    }

    private static Bind findProjectorBinding(Team team, float x, float y){
        Bind best = null;
        float templateRange2 = ExoBalance.TEMPLATE_ZONE_PX * ExoBalance.TEMPLATE_ZONE_PX;
        float relayRange2 = ExoBalance.RELAY_ZONE_PX * ExoBalance.RELAY_ZONE_PX;
        for(int i = 0; i < clusters.size; i++){
            ShieldCluster c = clusters.get(i);
            if(c == null || c.team != team || c.templateAnchor == null || !c.templateAnchor.isValid()) continue;
            float dT2 = Mathf.dst2(x, y, c.x, c.y);
            if(dT2 <= templateRange2){
                if(best == null || !best.base || dT2 < best.d2){
                    Bind b = new Bind();
                    b.cluster = c;
                    b.relay = null;
                    b.tiles = 0f;
                    b.d2 = dT2;
                    b.base = true;
                    best = b;
                }
                continue;
            }
            for(int r = 0; r < c.relays.size; r++){
                ShieldEnergyRelay.ShieldEnergyRelayBuild relay = c.relays.get(r);
                if(relay == null || !relay.isValid()) continue;
                float d2 = Mathf.dst2(x, y, relay.x, relay.y);
                if(d2 > relayRange2) continue;
                float tiles = relay.chainTiles + (float)Math.sqrt(d2) / ExoBalance.TILE;
                if(best == null || (!best.base && tiles < best.tiles - 1e-4f)){
                    Bind b = new Bind();
                    b.cluster = c;
                    b.relay = relay;
                    b.tiles = tiles;
                    b.d2 = d2;
                    b.base = false;
                    best = b;
                }
            }
        }
        return best;
    }

    private static Building[] buildImpulsePath(ShieldProjector.ShieldProjectorBuild p, ShieldEnergyRelay.ShieldEnergyRelayBuild relay,
                                               ShieldTemplateProjector.ShieldTemplateProjectorBuild template){
        Seq<Building> path = new Seq<>();
        path.add(p);
        Building cur = relay;
        int guard = 0;
        while(cur != null && cur != template && guard++ < 128){
            path.add(cur);
            if(cur instanceof ShieldEnergyRelay.ShieldEnergyRelayBuild r) cur = r.linkParent;
            else break;
        }
        if(template != null) path.add(template);
        return path.toArray(Building.class);
    }

    private static void applyClient(ShieldCluster cluster){
        ShieldTemplateProjector.ShieldTemplateProjectorBuild t = cluster.templateAnchor;
        if(t == null || t.syncedDome == null || t.domeVersion == cluster.appliedVersion) return;

        DomeSnapshot snapshot = t.syncedDome;
        boolean hadData = cluster.appliedVersion >= 0;
        int prevLevel = cluster.level;
        boolean prevOnline = cluster.online;
        boolean prevInitialized = cluster.initialized;

        oldCells.clear();
        for(Segment s : cluster.segs){
            OldCell o = new OldCell();
            o.active = s.active();
            o.hp = s.hpFrac();
            o.state = (Math.min(15, s.tierLevel) & 0x0F) | (s.broken ? 0x10 : 0) | (s.assembling ? 0x20 : 0);
            oldCells.put(ShieldCluster.cellKey(s.q, s.r), o);
        }

        cluster.applySnapshotData(snapshot);
        cluster.appliedVersion = t.domeVersion;
        if(!hadData) return;

        float radius = cluster.radiusPx();
        float cell = ExoBalance.CELL_PX;

        // Круговые кольца при апгрейде/включении/выключении купола убраны полностью.

        for(Segment s : cluster.segs){
            int q = s.q, r = s.r;
            OldCell old = oldCells.get(ShieldCluster.cellKey(q, r));
            boolean oldAct = old != null && old.active;
            float oldHp = old != null ? old.hp : 0f;
            int oldState = old != null ? old.state : 0;

            boolean active = s.active();
            boolean hole = !active && !s.assembling;
            float sx = cluster.segmentX(s), sy = cluster.segmentY(s);
            if(active && oldHp > s.hpFrac()){
                cluster.recentDamage += (oldHp - s.hpFrac()) * s.maxHp;
            }
            if(oldAct && !active){
                // Разрушение: случайные осколки + подсветка ячейки (без анимации удара).
                ExoFx.breakFx(sx, sy, cell, cluster.team.color);
                ExoRenderer.registerGlowHit(sx, sy, 0.9f, cluster.team.color);
                continue;
            }
            if(!oldAct && active){
                // Появилась/починена: плавное появление + мягкий пульс регенерации
                // рисует шейдер купола (renderFade / healing), без анимации удара и искр.
                continue;
            }
            if(active && oldHp - s.hpFrac() > 0.22f){
                // Синхронизация урона клиенту не знает точку удара (ненаправленный урон):
                // только подсветка ячейки купола, без частиц и анимации удара.
                ExoRenderer.registerGlowHit(sx, sy, 1f, cluster.team.color);
                continue;
            }
            if(oldAct || hole || !s.assembling || (oldState & 0x20) != 0) continue;
            ExoFx.arc(cluster.x, cluster.y, sx, sy, 0.35f, 1.4f, cluster.team.color);
        }
    }
}
