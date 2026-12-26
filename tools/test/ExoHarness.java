import arc.Core;
import arc.Events;
import arc.files.Fi;
import arc.struct.Seq;
import arc.util.Time;
import arc.util.io.Reads;
import arc.util.io.Writes;
import exogenesis.ExoBalance;
import exogenesis.ExoConfig;
import exogenesis.ExoMod;
import exogenesis.render.ExoRenderer;
import exogenesis.shield.DomeSnapshot;
import exogenesis.shield.ExoFx;
import exogenesis.shield.ExoInterceptor;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.Segment;
import exogenesis.shield.ShieldCluster;
import exogenesis.shield.ShieldShape;
import exogenesis.world.ShieldCooler;
import exogenesis.world.ShieldCore;
import exogenesis.world.ShieldCoreExtension;
import exogenesis.world.ShieldEnergyRelay;
import exogenesis.world.ShieldProjector;
import exogenesis.world.ShieldTemplateProjector;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.Liquids;
import mindustry.content.UnitTypes;
import mindustry.entities.bullet.BasicBulletType;
import mindustry.entities.bullet.BulletType;
import mindustry.entities.bullet.LaserBulletType;
import mindustry.entities.bullet.ContinuousBulletType;
import mindustry.entities.bullet.RailBulletType;
import mindustry.entities.bullet.ShrapnelBulletType;
import mindustry.game.EventType.Trigger;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Bullet;
import mindustry.gen.Entityc;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.maps.Map;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.defense.turrets.ItemTurret;
import mindustry.world.blocks.defense.turrets.PowerTurret;
import mindustry.world.blocks.sandbox.LiquidSource;
import mindustry.world.consumers.Consume;
import mindustry.world.consumers.ConsumeLiquid;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Method;

import static mindustry.Vars.*;

/**
 * Headless functional tests for Project Exogenesis (v4 design:
 * dynamic 2x2-tile dome cells per shape/radius/arc, one core per team, chained extensions,
 * dome support limit, regular power economy, dome fuel/no-fuel offline, dome & core heat,
 * partial arcs, relay impulse delay, DomeSnapshot v4 persistence).
 * Loaded inside the mod's own class loader by ExoBoot.
 */
public class ExoHarness{
    public static Map testMap;
    public static int passCount = 0, failCount = 0;
    static int bx, by;
    static final Team TEAM = Team.sharded;
    static final Team ENEMY = Team.crux;
    static final float DT = 0.05f;
    static final float FAST_DT = 0.1f;

    // Auto-feed switches for the shared template projectors (set in bootWorld, overridden per test).
    static boolean autoFeedCharge = true;
    static boolean autoFeedCoolant = true;
    static Item autoFuel = Items.thorium;

    static Method instantMethod;

    static{
        try{
            instantMethod = ExoInterceptor.class.getDeclaredMethod("tryInstantSegment",
                Team.class, float.class, float.class, float.class, float.class, float.class);
            instantMethod.setAccessible(true);
        }catch(Exception ex){
            System.out.println("    reflection init failed: " + ex);
        }
    }

    static void check(boolean cond, String msg){
        if(cond){
            passCount++;
            System.out.println("  [PASS] " + msg);
        }else{
            failCount++;
            System.out.println("  [FAIL] " + msg);
        }
    }

    static void section(String name){
        System.out.println("== " + name + " ==");
    }

    static void bootWorld(){
        Time.setDeltaProvider(() -> DT * 60f);
        logic.reset();
        world.loadMap(testMap);
        logic.play();
        state.rules.limitMapArea = false;
        state.rules.waves = false;
        ExoShieldManager.reset();
        autoFeedCharge = true;
        autoFeedCoolant = true;
        autoFuel = Items.thorium;
        ExoConfig.setMode(ExoConfig.RadiusMode.raw);
        bx = world.width() / 2;
        by = world.height() / 2;
    }

    static void refillTemplates(boolean charge, boolean coolant, Item fuel){
        if(!charge && !coolant && fuel == null) return;
        for(int i = 0; i < Groups.build.size(); i++){
            Building b = Groups.build.index(i);
            if(!(b instanceof ShieldTemplateProjector.ShieldTemplateProjectorBuild t)) continue;
            if(charge){
                t.templateCharge = ExoBalance.TEMPLATE_POWER_CAPACITY;
                t.chargeTarget = ExoBalance.TEMPLATE_POWER_CAPACITY;
            }
            if(coolant && t.liquids != null && ExoMod.superCooledCryogen != null){
                t.liquids.set(ExoMod.superCooledCryogen, ExoBalance.TEMPLATE_LIQUID_CAPACITY);
            }
            if(fuel != null && t.items != null){
                t.items.set(Items.coal, 0);
                t.items.set(Items.thorium, 0);
                t.items.set(Items.surgeAlloy, 0);
                t.items.set(fuel, ExoBalance.TEMPLATE_ITEM_CAPACITY);
            }
        }
        if(coolant && ExoMod.superCooledCryogen != null){
            for(int i = 0; i < Groups.build.size(); i++){
                Building b = Groups.build.index(i);
                if(b instanceof ShieldCore.ShieldCoreBuild core && core.liquids != null && core.isValid()){
                    core.liquids.set(ExoMod.superCooledCryogen, ExoBalance.CORE_LIQUID_CAPACITY);
                }
                // Feed coolant to projectors so they don't overheat (cryofluid = 1.0 heat/unit)
                if(b instanceof ShieldProjector.ShieldProjectorBuild p && p.liquids != null){
                    p.liquids.set(Liquids.cryofluid, ExoBalance.PROJECTOR_HEAT_CAPACITY);
                }
            }
        }
    }

    static void step(float dtSec){
        refillTemplates(autoFeedCharge, autoFeedCoolant, autoFuel);
        Time.setDeltaProvider(() -> dtSec * 60f);
        Time.update();
        Events.fire(Trigger.update);
        Groups.powerGraph.update();
        Groups.build.update();
        Groups.bullet.update();
    }

    static void run(float seconds){
        int n = Math.max(1, Math.round(seconds / DT));
        for(int i = 0; i < n; i++) step(DT);
    }

    /** Fast-forward for long assembly/upgrade waits; still runs every system each step. */
    static void runFast(float seconds){
        int n = Math.max(1, Math.round(seconds / FAST_DT));
        for(int i = 0; i < n; i++) step(FAST_DT);
    }

    /** Steps until the cluster reaches the target level, stopping immediately on completion. */
    static boolean runUntilLevel(ShieldCluster c, int target, float maxSeconds, float dt){
        int n = Math.max(1, Math.round(maxSeconds / dt));
        for(int i = 0; i < n; i++){
            step(dt);
            ShieldCluster cur = cluster();
            if(cur != null && cur.level >= target) return true;
        }
        return false;
    }

    /** All currently covered cells are built, unbroken and idle at >= lvl. */
    static boolean allTier(ShieldCluster c, int lvl){
        if(c == null) return false;
        for(Segment s : c.segs){
            if(s.tierLevel < lvl || s.broken || s.assembling) return false;
        }
        return true;
    }

    /** Steps until the dome reaches target level with every cell of the expanded grid filled at that tier and idle. */
    static boolean runUntilCoveredLevel(ShieldCluster c, int target, float maxSeconds, float dt){
        int n = Math.max(1, Math.round(maxSeconds / dt));
        for(int i = 0; i < n; i++){
            step(dt);
            ShieldCluster cur = cluster();
            if(cur != null && cur.level == target && cur.upgradeTo == 0 && cur.brokenCount == 0 && cur.assemblingCount == 0
                && cur.activeCount == cur.coveredCount && allTier(cur, target)) return true;
        }
        return false;
    }

    static void clearRect(int tx, int ty, int w, int h){
        int x0 = Math.max(0, tx), y0 = Math.max(0, ty);
        int x1 = Math.min(world.width(), tx + w), y1 = Math.min(world.height(), ty + h);
        for(int x = x0; x < x1; x++){
            for(int y = y0; y < y1; y++){
                Tile t = world.tile(x, y);
                if(t != null && (t.build != null || t.block() == null || t.block() != Blocks.air)){
                    t.setBlock(Blocks.air, Team.derelict, 0);
                }
            }
        }
    }

    static void placeLiquidSource(int tx, int ty, mindustry.type.Liquid liquid){
        world.tile(tx, ty).setBlock(Blocks.liquidSource, TEAM, 0);
        if(world.tile(tx, ty).build instanceof LiquidSource.LiquidSourceBuild ls){
            ls.configureAny(liquid);
        }
    }

    static void placeRouter(int tx, int ty){
        world.tile(tx, ty).setBlock(Blocks.liquidRouter, TEAM, 0);
    }

    static ShieldCluster cluster(){
        return ExoShieldManager.clusters.size > 0 ? ExoShieldManager.clusters.get(0) : null;
    }

    static ShieldCluster clusterAt(float x, float y){
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster c = ExoShieldManager.clusters.get(i);
            if(c != null && Math.abs(c.x - x) < 0.5f && Math.abs(c.y - y) < 0.5f) return c;
        }
        return null;
    }

    static boolean hasLiquidConsumer(Block b, mindustry.type.Liquid liquid){
        if(b == null) return false;
        for(Consume c : b.consumers){
            if(c instanceof ConsumeLiquid cl && cl.liquid == liquid) return true;
        }
        return false;
    }

    static boolean hasPowerConsumer(Block b){
        return b != null && b.hasPower && b.consPower != null;
    }

    static ShieldCore.ShieldCoreBuild coreAt(int tx, int ty){
        return world.tile(tx, ty).build instanceof ShieldCore.ShieldCoreBuild c ? c : null;
    }

    static ShieldTemplateProjector.ShieldTemplateProjectorBuild templateAt(int tx, int ty){
        return world.tile(tx, ty).build instanceof ShieldTemplateProjector.ShieldTemplateProjectorBuild t ? t : null;
    }

    static ShieldProjector.ShieldProjectorBuild projectorAt(int tx, int ty){
        return world.tile(tx, ty).build instanceof ShieldProjector.ShieldProjectorBuild p ? p : null;
    }

    static ShieldEnergyRelay.ShieldEnergyRelayBuild relayAt(int tx, int ty){
        return world.tile(tx, ty).build instanceof ShieldEnergyRelay.ShieldEnergyRelayBuild r ? r : null;
    }

    static ShieldCooler.ShieldCoolerBuild coolerAt(int tx, int ty){
        return world.tile(tx, ty).build instanceof ShieldCooler.ShieldCoolerBuild c ? c : null;
    }

    static void setFuel(ShieldTemplateProjector.ShieldTemplateProjectorBuild t, Item item, int amount){
        if(t == null || t.items == null) return;
        t.items.set(Items.coal, 0);
        t.items.set(Items.thorium, 0);
        t.items.set(Items.surgeAlloy, 0);
        if(item != null) t.items.set(item, amount);
    }

    static int countTier(ShieldCluster c, int lvl){
        int n = 0;
        for(Segment s : c.segs) if(s.tierLevel >= lvl && !s.broken) n++;
        return n;
    }

    static void resetSegs(ShieldCluster c){
        for(Segment s : c.segs) s.resetFresh();
        c.recomputeStats();
    }

    static Segment cell(ShieldCluster c, int gx, int gy){
        int idx = c.gridIndex(gx, gy);
        return idx >= 0 ? c.segs[idx] : null;
    }

    /** Deterministic index of cell (tx,ty) in a snapshot grid with the given geometry (-1 if uncovered). */
    static int snapshotCellIndex(ShieldShape shape, float radiusPx, int startStep, int spanSteps, int tx, int ty){
        int half = ExoBalance.gridHalfForRadius(radiusPx);
        int idx = 0;
        for(int gy = -half; gy <= half; gy++){
            for(int gx = -half; gx <= half; gx++){
                if(!ExoBalance.cellCovered(shape, radiusPx, gx, gy, startStep, spanSteps)) continue;
                if(gx == tx && gy == ty) return idx;
                idx++;
            }
        }
        return -1;
    }

    /** Directly fills every covered segment to the given level at full HP. */
    static void fillSegs(ShieldCluster c, int lvl){
        for(Segment s : c.segs){
            s.tierLevel = lvl;
            s.maxHp = c.segmentMaxHp(s, lvl);
            s.hp = s.maxHp;
            s.broken = false;
            s.assembling = false;
            s.assemble = 0f;
            s.assemblyKind = Segment.KIND_NONE;
            s.assemblyLevel = lvl;
            s.impulseDelay = 0f;
            s.calmTimer = 0f;
            s.rebuildTimer = 0f;
        }
        c.recomputeStats();
    }

    static boolean instantHit(float x1, float y1, float x2, float y2, float damage){
        if(instantMethod == null) return false;
        try{
            return (Boolean)instantMethod.invoke(null, ENEMY, x1, y1, x2, y2, damage);
        }catch(Exception ex){
            System.out.println("    reflection failed: " + ex);
            return false;
        }
    }

    static float hitDistanceFromCenter(ShieldCluster c){
        float dx = c.lastHitX - c.x, dy = c.lastHitY - c.y;
        return (float)Math.sqrt(dx * dx + dy * dy);
    }

    static float distTiles(float x1, float y1, float x2, float y2){
        return (float)Math.sqrt((x1 - x2) * (x1 - x2) + (y1 - y2) * (y1 - y2)) / ExoBalance.TILE;
    }

    static void dumpCluster(String tag, ShieldCluster c){
        if(c == null){
            System.out.println("    [" + tag + "] cluster=null");
            return;
        }
        int[] tiers = new int[11];
        int broken = 0, asm = 0;
        for(Segment s : c.segs){
            tiers[Math.max(0, Math.min(10, s.tierLevel))]++;
            if(s.broken) broken++;
            if(s.assembling) asm++;
        }
        System.out.println("    [" + tag + "] L" + c.level + "->" + c.upgradeTo + " coreL" + c.coreLevel
            + " domeIdx=" + c.domeIndex + "/" + c.domeLimit + " supported=" + c.supported
            + " teamLevels=" + c.teamDomeLevels + " tierCap=" + c.towerTierCap
            + " proj=" + c.projectors.size + " poweredProj=" + c.poweredProjectorCount + " relays=" + c.relays.size
            + " active=" + c.activeCount + "/" + c.coveredCount + " broken=" + c.brokenCount + " asm=" + asm
            + " fuel=" + c.fuelKind + " heat=" + c.heat + " coreHeat=" + c.coreHeatFrac + " x" + c.coreHeatMult
            + " tiers[0..5]=" + tiers[0] + "," + tiers[1] + "," + tiers[2] + "," + tiers[3] + "," + tiers[4] + "," + tiers[5]
            + " shape=" + c.shape + " arc=" + c.arcStartStep + "+" + c.arcSpanSteps + " online=" + c.online);
    }

    /** Main L1 rig: core, template (+power), one T1 projector (+power). */
    /** Places a creative power source and runs Mindustry's normal auto-link pass for it. */
    static void placePower(int tx, int ty){
        Tile t = world.tile(tx, ty);
        t.setBlock(Blocks.powerSource, TEAM, 0);
        if(t.build instanceof mindustry.world.blocks.power.PowerNode.PowerNodeBuild node){
            node.placed();
        }
    }

    static void placeMainRig(){
        clearRect(bx - 16, by - 12, 36, 26);
        world.tile(bx, by).setBlock(ExoMod.shieldCore, TEAM, 0);
        world.tile(bx - 1, by - 5).setBlock(ExoMod.shieldTemplateProjector, TEAM, 0);
        placePower(bx + 3, by - 5);
        world.tile(bx + 4, by + 2).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);
        placePower(bx + 6, by + 2);
    }

    static void placeExtraT1Projectors(){
        world.tile(bx + 4, by - 4).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);
        placePower(bx + 6, by - 4);
        world.tile(bx + 6, by - 1).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);
        placePower(bx + 8, by - 1);
        world.tile(bx + 2, by + 4).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);
        placePower(bx + 1, by + 5);
    }

    /** Places up to 9 chained core extensions next to the canonical core to raise the core level. */
    static void placeCoreExtensions(int count){
        int n = Math.max(0, Math.min(9, count));
        for(int k = 0; k < n; k++){
            int tx = (k < 5) ? (bx - 4 - 2 * k) : (bx - 4 - 2 * (k - 5));
            int ty = (k < 5) ? (by - 2) : (by - 4);
            if(world.tile(tx, ty).block() != ExoMod.shieldCoreExtension){
                world.tile(tx, ty).setBlock(ExoMod.shieldCoreExtension, TEAM, 0);
            }
        }
    }

    static void runTests(){
        testContent();
        testConfigAndBalance();
        testShapesAndArcsInMath();
        testMainRigAndUpgrades();
        testHeatAndCooling();
        testFuel();
        testPartialArcAndProjectorTiers();
        testRelays();
        testInterceptionUnitsAndRegen();
        testSupportLimitAndExtensions();
        testUniqueCoreAndPersistence();
        testRealWeaponInterception();
        testConstructionAndCooldown();
    }

    // ------------------------------------------------------------------ content & metadata

    static void testContent(){
        section("content & localization");
        Block[] all = {
            ExoMod.shieldCore, ExoMod.shieldCoreExtension, ExoMod.shieldCooler, ExoMod.shieldEnergyRelay,
            ExoMod.shieldTemplateProjector, ExoMod.shieldProjectorT1, ExoMod.shieldProjectorT2, ExoMod.shieldProjectorT3
        };
        boolean allRegistered = true;
        for(Block b : all){
            if(b == null || !b.name.startsWith("partition-shield-") || content.block(b.name) != b) allRegistered = false;
        }
        check(allRegistered, "all 8 blocks registered with partition-shield- prefix");
        check(ExoMod.superCooledCryogen != null && content.liquid(ExoMod.superCooledCryogen.name) == ExoMod.superCooledCryogen,
            "SuperCooledCryogen liquid registered");
        check(ExoMod.superCooledCryogen != null && ExoMod.superCooledCryogen != Liquids.cryofluid,
            "SuperCooledCryogen is separate from cryofluid");

        boolean oldBlocksFound = false, partFound = false;
        for(Block b : content.blocks()){
            if(b == null || b.name == null) continue;
            if(b.name.contains("shield-energy-generator") || b.name.contains("shield-energy-battery")) oldBlocksFound = true;
            if(b.name.contains("shield-part")) partFound = true;
        }
        check(!oldBlocksFound, "Shield Energy Generator and Battery removed from content");
        check(!partFound, "shield-part storage block removed from content");
        boolean partItemFound = false;
        for(Item it : content.items()){
            if(it != null && it.name != null && it.name.contains("shield-part")) partItemFound = true;
        }
        check(!partItemFound, "shield-part item removed from content");

        check("Shield Core".equals(ExoMod.shieldCore.localizedName), "bundle name resolved: '" + ExoMod.shieldCore.localizedName + "'");
        check(ExoMod.shieldCore.size == 6 && ExoMod.shieldCore.widthTiles == 6 && ExoMod.shieldCore.heightTiles == 6,
            "shield core 6x6 metadata (size=" + ExoMod.shieldCore.size + ", " + ExoMod.shieldCore.widthTiles + "x" + ExoMod.shieldCore.heightTiles + ")");
        check(hasPowerConsumer(ExoMod.shieldCore) && ExoMod.shieldCore.consPower instanceof mindustry.world.consumers.ConsumePowerDynamic,
            "shield core has dynamic regular-power consumer (ConsumePowerDynamic, base " + ExoBalance.CORE_POWER_BASE + "/s)");
        check(ExoMod.shieldCore.hasLiquids && ExoMod.shieldCore.liquidCapacity == ExoBalance.CORE_LIQUID_CAPACITY
                && !hasLiquidConsumer(ExoMod.shieldCore, ExoMod.superCooledCryogen),
            "shield core has liquid buffer (coolant handled dynamically, not as a vanilla consumer)");
        check(ExoMod.shieldTemplateProjector.hasPower && ExoMod.shieldTemplateProjector.hasLiquids && ExoMod.shieldTemplateProjector.hasItems
                && ExoMod.shieldTemplateProjector.itemCapacity == ExoBalance.TEMPLATE_ITEM_CAPACITY
                && ExoMod.shieldTemplateProjector.liquidCapacity == (int)ExoBalance.TEMPLATE_LIQUID_CAPACITY,
            "template projector stores regular power charge, 80 fuel items and 120 coolant");
        check(hasPowerConsumer(ExoMod.shieldTemplateProjector), "template projector uses regular power (dynamic charge consumer)");
        check(!hasLiquidConsumer(ExoMod.shieldTemplateProjector, ExoMod.superCooledCryogen),
            "template coolant is paid per piece by payPiece(), not a continuous vanilla consumer");
        check(hasLiquidConsumer(ExoMod.shieldCooler, Liquids.cryofluid) && !hasLiquidConsumer(ExoMod.shieldCooler, ExoMod.superCooledCryogen),
            "cooler consumes cryofluid and does not consume SuperCooledCryogen as input");
        check(ExoMod.shieldProjectorT1 != null && !ExoMod.shieldProjectorT1.hasItems && ExoMod.shieldProjectorT1.hasLiquids
                && hasPowerConsumer(ExoMod.shieldProjectorT1),
            "projectors use regular power and accept liquids for cooling");
        check(hasPowerConsumer(ExoMod.shieldProjectorT2) && hasPowerConsumer(ExoMod.shieldProjectorT3),
            "T2 and T3 projectors use regular power");
        check(Math.abs(ExoMod.shieldProjectorT1.consPower.usage * 60f - 90f) < 0.05f
                && Math.abs(ExoMod.shieldProjectorT2.consPower.usage * 60f - 360f) < 0.05f
                && Math.abs(ExoMod.shieldProjectorT3.consPower.usage * 60f - 810f) < 0.05f,
            "projector power use = 90/360/810 regular power/sec for T1/T2/T3");
        check(ExoMod.shieldProjectorT1.maxDomeLevel == 3 && ExoMod.shieldProjectorT2.maxDomeLevel == 6
                && ExoMod.shieldProjectorT3.maxDomeLevel == 10,
            "projector tier level caps = 3/6/10");
        check(!ExoMod.shieldEnergyRelay.hasPower && !ExoMod.shieldEnergyRelay.hasLiquids && !ExoMod.shieldCoreExtension.hasPower,
            "relay and core extension are not vanilla power nodes");
        check(!ExoMod.shieldCore.configurable && !ExoMod.shieldTemplateProjector.configurable == false,
            "template projector is configurable; core is not");

        // Target Mindustry version and mod metadata.
        check(mindustry.core.Version.isAtLeast("160.9"), "runtime Mindustry " + mindustry.core.Version.buildString() + " >= 160.9");
        var exoLoaded = mods.list().first();
        var exoMeta = exoLoaded.meta;
        check("160.9".equals(exoMeta.minGameVersion) && "1.3.0".equals(exoMeta.version) && mindustry.core.Version.isAtLeast(exoMeta.minGameVersion),
            "mod metadata targets 160.9+ (version=" + exoMeta.version + ", minGameVersion=" + exoMeta.minGameVersion + ")");
        check(!exoLoaded.isOutdated(),
            "mod is not marked outdated (minMajor " + exoMeta.getMinMajor() + " >= minJavaModGameVersion " + minJavaModGameVersion + ")");

        // Shaders live at jar root in shaders/ and must be resolvable via mod FileTree.
        Fi vsh = tree.get("shaders/exo-dome.vert");
        Fi fsh = tree.get("shaders/exo-dome.frag");
        boolean shaderFiles = vsh.exists() && fsh.exists();
        check(shaderFiles, "mod shaders resolvable via Vars.tree (shaders/exo-dome.vert/.frag)");
        String vtxt = shaderFiles ? vsh.readString() : "";
        String ftxt = shaderFiles ? fsh.readString() : "";
        check(vtxt.contains("attribute vec2 a_position") && vtxt.contains("u_quadSize") && vtxt.contains("u_projTrans"),
            "vertex shader matches renderer attribute (vec2) & uniforms");
        check(ftxt.contains("uniform sampler2D u_state") && ftxt.contains("vec4 cellAt(") && ftxt.contains("texture2D(u_state")
                && !ftxt.contains("u_seg["),
            "fragment shader samples the dynamic per-cell state texture via cellAt()");
        check(ftxt.contains("uniform float u_shape") && ftxt.contains("shapeR(")
                && ftxt.contains("uniform float u_online") && ftxt.contains("if(u_online < 0.5) discard")
                && !ftxt.contains("u_hdr"),
            "fragment shader supports shape mask and online gating (no HDR blowout / offline hologram)");
        check(ftxt.contains("uniform float u_arcStart") && ftxt.contains("uniform float u_arcSpan")
                && ftxt.contains("uniform float u_boost") && ftxt.contains("uniform float u_domeHeat")
                && ftxt.contains("uniform float u_fuel"),
            "fragment shader has arc/boost/heat/fuel uniforms");
        check(ftxt.contains("uniform float u_cell") && ftxt.contains("uniform float u_gridHalf")
                && ftxt.contains("uniform float u_gridSize"),
            "fragment shader has dynamic 2x2-cell grid uniforms");
        check(ftxt.contains("healthColor") && ftxt.contains("coreRim")
                && ftxt.contains("innerRim") && ftxt.contains("discard"),
            "fragment shader v4: HP-based shell, bright rim/halo and ember hole edges");
        check(ftxt.contains("healPulse(") && ftxt.contains("healPhase")
                && !ftxt.contains("cellHexWave(") && !ftxt.contains("hexDist(") && !ftxt.contains("sp2Pos")
                && !ftxt.contains("fract(t * 0.90 + cellHash"),
            "fragment shader draws a soft regeneration pulse (slightly brighter cell, no damage-style wave/shards) from the state phase");
        check(ftxt.contains("outerBloom") && ftxt.contains("seamBloom")
                && ftxt.contains("warmA") && ftxt.contains("frontHaloA") && ftxt.contains("scanEcho"),
            "fragment shader v10: richer glow/bloom and seamless upgrade/appearance envelopes");
        check(ftxt.contains("HIT_LIFE = 2.5") && ftxt.contains("HIT_DIM = 0.56")
                && ftxt.contains("uniform float u_hitBright[4]") && ftxt.contains("uniform float u_hitGlow[4]")
                && ftxt.contains("cloudFbm(") && !ftxt.contains("amberTint("),
            "fragment shader v13: cloud fill, damage-scaled per-cell hit response 2.5s (x2 speed) and brighter no-particle glow for non-directional damage");
        Fi hitSh = tree.get("shaders/exo-hit.frag");
        boolean hitShaderFile = hitSh.exists();
        String htxt = hitShaderFile ? hitSh.readString() : "";
        check(hitShaderFile && htxt.contains("HIT_LIFE = 2.5") && htxt.contains("pSpread")
                && htxt.contains("for(int k = 0; k < 14; k++)") && htxt.contains("uniform float u_strength")
                && htxt.contains("uniform vec2 u_dir") && htxt.contains("uniform float u_age")
                && htxt.contains("fadeAll = 1.0 - smoothstep(0.52, 1.0, ph)")
                && htxt.contains("hotCore") && htxt.contains("gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0)"),
            "additive hit shader exo-hit.frag (v13): lens/star/halo + 14 needle shards, 2.5s life (x2 speed), smooth fade-out via fadeAll");

        String[] sprites = {
            "shield-cooler", "shield-core-extension-team", "shield-core-extension", "shield-core-glow",
            "shield-core-team", "shield-core", "shield-energy-relay", "shield-projector-glow-1",
            "shield-projector-glow-2", "shield-projector-glow-3", "shield-projector-t1-team", "shield-projector-t1",
            "shield-projector-t2-team", "shield-projector-t2", "shield-projector-t3-team", "shield-projector-t3",
            "shield-template-projector"
        };
        int spriteOk = 0;
        java.util.Set<String> jarEntries = new java.util.HashSet<>();
        try(java.util.zip.ZipFile zf = new java.util.zip.ZipFile(exoLoaded.file.file())){
            var en = zf.entries();
            while(en.hasMoreElements()) jarEntries.add(en.nextElement().getName());
        }catch(Exception ex){
            System.out.println("    sprite jar scan failed: " + ex);
        }
        for(String s : sprites){
            if(jarEntries.contains("sprites/blocks/" + s + ".png")) spriteOk++;
        }
        check(spriteOk == sprites.length, "all " + sprites.length + " v3 vanilla-style block sprites present (" + spriteOk + ")");
        check(!jarEntries.contains("sprites/blocks/shield-energy-generator.png")
                && !jarEntries.contains("sprites/blocks/shield-energy-battery.png"),
            "removed generator/battery sprites are not packaged");
    }

    // ------------------------------------------------------------------ config & balance

    static void testConfigAndBalance(){
        section("radius config & describe()");
        ExoConfig.setMode(ExoConfig.RadiusMode.raw);
        check(Math.abs(ExoConfig.radiusTiles(1) - 5f) < 0.01f, "raw L1 = 5 tiles");
        check(Math.abs(ExoConfig.radiusTiles(2) - 10f) < 0.01f, "raw L2 = 10 tiles");
        check(Math.abs(ExoConfig.radiusTiles(10) - 50f) < 0.01f, "raw L10 = 50 tiles");
        check(ExoConfig.describe().equals("raw(5*L)"), "describe() reports raw(5*L): " + ExoConfig.describe());
        ExoConfig.setCap(35f);
        ExoConfig.setMode(ExoConfig.RadiusMode.capped);
        check(Math.abs(ExoConfig.radiusTiles(1) - 5f) < 0.01f && Math.abs(ExoConfig.radiusTiles(6) - 30f) < 0.01f
                && Math.abs(ExoConfig.radiusTiles(7) - 35f) < 0.01f && Math.abs(ExoConfig.radiusTiles(10) - 35f) < 0.01f,
            "capped mode min(5L, cap=35): L1=5, L6=30, L7=35, L10=35");
        check(ExoConfig.describe().equals("capped(35 tiles)"), "describe() reports capped(35 tiles): " + ExoConfig.describe());
        ExoConfig.setCap(ExoConfig.DEFAULT_CAP_TILES);
        check(Math.abs(ExoConfig.radiusTiles(10) - 50f) < 0.01f, "default cap 250 does not truncate 5L (L10=50)");
        ExoConfig.setMode(ExoConfig.RadiusMode.compact);
        check(Math.abs(ExoConfig.radiusTiles(1) - 3f) < 0.01f && Math.abs(ExoConfig.radiusTiles(2) - 5f) < 0.01f
                && Math.abs(ExoConfig.radiusTiles(10) - 21f) < 0.01f,
            "compact mode 3+2*(L-1): L1=3, L2=5, L10=21");
        check(ExoConfig.describe().equals("compact(3+2*(L-1))"), "describe() reports compact(3+2*(L-1)): " + ExoConfig.describe());
        ExoConfig.setMode(ExoConfig.RadiusMode.raw);

        section("balance table (v5)");
        check(Math.abs(ExoBalance.hp(1) - 50f) < 0.001f, "hp L1 = 50 per full cell");
        check(Math.abs(ExoBalance.hp(10) - 5000f) < 0.01f, "hp L10 = 5000 per full cell");
        boolean hpSmooth = true;
        float prevHp = 0f;
        for(int lv = 1; lv <= 10; lv++){
            float want = (float)(50.0 * Math.pow(100.0, (lv - 1) / 9.0));
            float got = ExoBalance.hp(lv);
            if(Math.abs(got - want) > 0.01f || got <= prevHp) hpSmooth = false;
            prevHp = got;
        }
        check(hpSmooth && Math.abs(ExoBalance.HP_MULT - Math.pow(100.0, 1.0 / 9.0)) < 1e-6
                && ExoBalance.hp(0) == ExoBalance.hp(1) && ExoBalance.hp(99) == ExoBalance.hp(10),
            "hp grows smoothly and monotonically 50 -> 5000 as 50 * 100^((L-1)/9): L2=" + ExoBalance.hp(2)
                + ", L5=" + ExoBalance.hp(5) + ", L9=" + ExoBalance.hp(9) + " (HP_MULT=" + ExoBalance.HP_MULT + ")");
        check(ExoBalance.HEX_RADIUS_TILES == 2f && ExoBalance.CELL_PX == 32f && ExoBalance.gridHalfForRadius(40f) == 4
                && ExoBalance.gridHalfForRadius(400f) == 24,
            "dynamic hex grid (r=2 tiles=16px): CELL_PX=32, gridHalf(40px)=4, gridHalf(400px)=24");
        check(ExoBalance.coveredCellCount(ShieldShape.circle, 40f, 0, 8) == 13
                && ExoBalance.coveredCellCount(ShieldShape.circle, 80f, 0, 8) == 37
                && ExoBalance.coveredCellCount(ShieldShape.circle, 120f, 0, 8) == 85
                && ExoBalance.coveredCellCount(ShieldShape.circle, 400f, 0, 8) == 817,
            "circle cell counts from geometry: L1=13, L2=37, L3=85, L10=817");
        check(ExoBalance.coveredCellCount(ShieldShape.hexagon, 40f, 0, 8) == 13
                && ExoBalance.coveredCellCount(ShieldShape.square, 40f, 0, 8) == 11,
            "L1 shape-dependent cell counts: hexagon=13, square=11");
        check(ExoBalance.tierLevelCap(0) == 0 && ExoBalance.tierLevelCap(1) == 3 && ExoBalance.tierLevelCap(2) == 6
                && ExoBalance.tierLevelCap(3) == 10, "projector tier caps = 0/3/6/10");
        check(Math.abs(ExoBalance.deployTime(1, 1) - 0.40f) < 1e-4f && Math.abs(ExoBalance.repairTime(1, 1) - 1.00f) < 1e-4f,
            "deploy/repair times = 0.40/1.00 s base (T1, L1, mult 1)");
        check(Math.abs(ExoBalance.regenFracPerSec(1) - 0.01f) < 1e-6f && Math.abs(ExoBalance.regenFracPerSec(10) - 0.10f) < 1e-6f,
            "regen = L% of max HP per second (L1=1%/s, L10=10%/s)");
        check(Math.abs(ExoBalance.INITIAL_HP_FRAC - 0.10f) < 1e-6f && ExoBalance.REGEN_CALM_TIME == 3f
                && ExoBalance.REGEN_CALM_MULT == 3f, "new/constructing segment starts at 10% HP; calm regen x3 after 3 s");
        boolean cdOk = true;
        for(int lv = 1; lv <= 10; lv++){
            float want = 1.0f - 0.1f * (lv - 1);
            if(Math.abs(ExoBalance.rebuildCooldown(lv) - want) > 1e-5f) cdOk = false;
        }
        check(cdOk && Math.abs(ExoBalance.rebuildCooldown(1) - 1.0f) < 1e-5f && Math.abs(ExoBalance.rebuildCooldown(10) - 0.1f) < 1e-5f,
            "broken segment rebuild cooldown = 1.0s L1, 0.9s L2 ... 0.1s L10");
        check(Math.abs(ExoRenderer.hitFlashScale(0f) - 1f) < 1e-5f
                && Math.abs(ExoRenderer.hitRadiusPx(0f) - 32f) < 1e-4f
                && Math.abs(ExoRenderer.hitRadiusPx(0.25f) - 56f) < 1e-3f
                && Math.abs(ExoRenderer.hitRadiusPx(1.0f) - 80f) < 1e-4f && Math.abs(ExoRenderer.hitRadiusPx(5.0f) - 80f) < 1e-4f
                && ExoRenderer.hitRadiusPx(0.04f) > ExoRenderer.hitRadiusPx(0f)
                && ExoRenderer.hitRadiusPx(0.6f) > ExoRenderer.hitRadiusPx(0.25f)
                && ExoRenderer.hitBrightness(0f) < ExoRenderer.hitBrightness(0.25f)
                && ExoRenderer.hitBrightness(0.25f) < ExoRenderer.hitBrightness(1f)
                && Math.abs(ExoRenderer.hitBrightness(1f) - ExoRenderer.HIT_BRIGHT_MAX) < 1e-5f
                && Math.abs(ExoRenderer.hitBrightness(5f) - ExoRenderer.HIT_BRIGHT_MAX) < 1e-5f,
            "hit effect brightness/radius grow with damage fraction (sqrt curve) and cap at 10 tiles = 80 px at 100%+ HP");
        check(Math.abs(ExoRenderer.HIT_ANIM_TIME - 2.5f) < 1e-5f && Math.abs(ExoRenderer.HIT_RADIUS_MAX_PX - 80f) < 1e-5f
                && Math.abs(ExoRenderer.HIT_MAX_TILES - 10f) < 1e-5f
                && Math.abs(ExoRenderer.HIT_RADIUS_MIN_PX - 32f) < 1e-5f
                && Math.abs(ExoRenderer.HIT_SIZE_MAX - ExoRenderer.HIT_RADIUS_MAX_PX / ExoRenderer.HIT_RADIUS_MIN_PX) < 1e-5f
                && Math.abs(ExoRenderer.HIT_SIZE_MAX - 2.5f) < 1e-5f,
            "hit animation lasts 2.5s (x2 speed of 5s) and spans 4..10 tiles (32..80 px, size x1..x2.5): minimal hit = full reference-sized lens");
        check(Math.abs(ExoRenderer.hitGlowGain(0f) - ExoRenderer.HIT_GLOW_MIN) < 1e-5f
                && Math.abs(ExoRenderer.hitGlowGain(1f) - ExoRenderer.HIT_GLOW_MAX) < 1e-5f
                && Math.abs(ExoRenderer.hitGlowGain(5f) - ExoRenderer.HIT_GLOW_MAX) < 1e-5f
                && ExoRenderer.hitGlowGain(0.5f) > ExoRenderer.hitGlowGain(0.2f)
                && ExoRenderer.hitGlowGain(0.2f) > ExoRenderer.hitGlowGain(0f)
                && ExoRenderer.HIT_GLOW_MIN >= 0.85f && ExoRenderer.HIT_GLOW_MAX >= 1.3f,
            "additive hit glow gain is convex, grows with damage factor, floor >= 0.85 (even weak hits glow), peaks >= 1.3 at 100% HP");
        // Шквальный огонь по одной точке склеивается в один слот и НАКАПЛИВАЕТ урон
        // (радиус/яркость растут до 100% HP), а разные точки заполняют все MAX_HITS слотов.
        try{
            var fAge = ExoRenderer.class.getDeclaredField("hitAge");
            var fSize = ExoRenderer.class.getDeclaredField("hitSize");
            var fDmg = ExoRenderer.class.getDeclaredField("hitDmg");
            var fBright = ExoRenderer.class.getDeclaredField("hitBright");
            var fFull = ExoRenderer.class.getDeclaredField("hitFull");
            fAge.setAccessible(true); fSize.setAccessible(true); fDmg.setAccessible(true);
            fBright.setAccessible(true); fFull.setAccessible(true);

            ExoRenderer.reset();
            for(int i = 0; i < 48; i++) ExoRenderer.registerHit(100f + (i % 4) * 3f, 200f + (i % 3) * 2f, 1f, 1f, null);
            float[] ages = (float[])fAge.get(null);
            int active = 0;
            for(float a : ages) if(a > 0f) active++;

            // 4 попадания по 25% HP в одну точку → накоплено 100% → максимальный радиус/яркость.
            ExoRenderer.reset();
            float oneScale = ExoRenderer.hitFlashScale(0.25f);
            ExoRenderer.registerHit(500f, 600f, 0.5f, oneScale, null);
            float rad1 = ((float[])fSize.get(null))[0];
            float dmg1 = ((float[])fDmg.get(null))[0];
            float br1 = ((float[])fBright.get(null))[0];
            for(int i = 0; i < 3; i++) ExoRenderer.registerHit(500f, 600f, 0.5f, oneScale, null);
            float rad4 = ((float[])fSize.get(null))[0];
            float dmg4 = ((float[])fDmg.get(null))[0];
            float br4 = ((float[])fBright.get(null))[0];
            for(int i = 0; i < 4; i++) ExoRenderer.registerHit(500f, 600f, 1f, oneScale, null);
            float radCap = ((float[])fSize.get(null))[0];
            float dmgCap = ((float[])fDmg.get(null))[0];
            float brCap = ((float[])fBright.get(null))[0];
            int activeSame = 0;
            for(float a : ((float[])fAge.get(null))) if(a > 0f) activeSame++;
            boolean accumOk = activeSame == 1 && Math.abs(dmg1 - 0.25f) < 0.002f
                && Math.abs(rad1 - 56f) < 0.15f && Math.abs(br1 - 0.5f) < 0.01f
                && Math.abs(dmg4 - 1f) < 0.002f && Math.abs(rad4 - 80f) < 0.05f && Math.abs(br4 - 1f) < 0.01f
                && rad4 > rad1 + 20f && br4 > br1 + 0.4f
                && Math.abs(dmgCap - 1f) < 0.002f && Math.abs(radCap - 80f) < 0.05f && Math.abs(brCap - 1f) < 0.01f;

            // Ненаправленная подсветка без частиц: не сливается с прямым ударом в той же точке.
            ExoRenderer.reset();
            ExoRenderer.registerGlowHit(300f, 400f, 1f, 1f, null);
            ExoRenderer.registerHit(300f, 400f, 1f, 1f, null);
            boolean[] full = (boolean[])fFull.get(null);
            int glowSlots = 0, fullSlots = 0;
            for(int i = 0; i < ExoRenderer.MAX_HITS; i++){
                if(((float[])fAge.get(null))[i] <= 0f) continue;
                if(full[i]) fullSlots++; else glowSlots++;
            }
            // Отдельные далёкие точки заполняют все слоты без переполнения.
            ExoRenderer.reset();
            for(int i = 0; i < ExoRenderer.MAX_HITS + 7; i++) ExoRenderer.registerHit(i * 1000f, 0f, 1f, 1f, null);
            float[] ages2 = (float[])fAge.get(null);
            int active2 = 0;
            for(float a : ages2) if(a > 0f) active2++;
            ExoRenderer.reset();
            check(accumOk,
                "many weak projectiles at one point accumulate damage into one stronger hit (dmg " + dmg1 + "→" + dmg4
                    + ", radius " + rad1 + "→" + rad4 + " px, capped at 100% HP: dmg=" + dmgCap + ", radius=" + radCap + ")");
            check(glowSlots == 1 && fullSlots == 1,
                "non-directional glow hit stays dome-highlight-only (glow slots=" + glowSlots + ", full-animation slots=" + fullSlots + ")");
            check(ExoRenderer.MAX_HITS >= 12 && ExoRenderer.DOME_HIT_SLOTS == 4 && active == 1 && active2 == ExoRenderer.MAX_HITS,
                "rapid hits at one spot coalesce into 1 slot (active=" + active + "), distinct hits fill " + ExoRenderer.MAX_HITS + " slots (active=" + active2 + ")");
        }catch(Throwable t){
            ExoRenderer.reset();
            check(false, "hit slot coalescing/accumulation test failed: " + t);
        }
        check(ExoBalance.HEAL_WAVE_TIME > 0.2f && ExoBalance.HEAL_WAVE_TIME <= 0.7f,
            "regeneration visual pulse period is smooth and finite (HEAL_WAVE_TIME=" + ExoBalance.HEAL_WAVE_TIME + "s)");

        check(ExoBalance.coreDomeCapacity(1) == 8 && ExoBalance.coreDomeCapacity(2) == 10
                && ExoBalance.coreDomeCapacity(10) == 26, "core supports 8 base domes, +2 per extension (max 26)");
        check(ExoBalance.coreLevelFromExtensions(0) == 1 && ExoBalance.coreLevelFromExtensions(9) == 10
                && ExoBalance.coreLevelFromExtensions(15) == 10, "core level = 1 + extensions, capped at 10");
        check(Math.abs(ExoBalance.corePowerPerSec(0) - 250f) < 0.01f && Math.abs(ExoBalance.corePowerPerSec(1) - 500f) < 0.01f
                && Math.abs(ExoBalance.corePowerPerSec(2) - 750f) < 0.01f && Math.abs(ExoBalance.corePowerPerSec(10) - 2750f) < 0.01f,
            "core power = 250 + 250 * sum(dome levels) regular power/sec");
        float c2 = ExoBalance.coreCoolantPerSec(2);
        float c64 = ExoBalance.coreCoolantPerSec(64);
        check(Math.abs(ExoBalance.coreHeatPerSec(1) - 100f) < 0.01f && Math.abs(ExoBalance.coreHeatPerSec(2) - 200f) < 0.01f
                && Math.abs(ExoBalance.coreCoolantPerSec(1) - 25f) < 0.01f
                && Math.abs(c2 - 25f * (float)Math.pow(2.0, 0.95)) < 0.02f
                && c64 > 1000f && c64 < 1600f && Math.abs(c64 - 1300f) < 60f,
            "core heat = 100/s per dome level; coolant = 25 * L^0.95/s (L1=25, L2=" + c2 + ", 64 levels=" + c64 + ", >1000 & <1600)");
        check(ExoBalance.PROJECTOR_HEAT_GEN_PER_SEC < ExoBalance.PROJECTOR_PASSIVE_COOLING,
            "projector heat generation while working (" + ExoBalance.PROJECTOR_HEAT_GEN_PER_SEC
                + "/s) is below passive cooling (" + ExoBalance.PROJECTOR_PASSIVE_COOLING + "/s) -> no overheat during simultaneous placement");
        check(ExoBalance.CORE_HEAT_CAPACITY == 10000f && ExoBalance.COOLANT_HEAT_REMOVAL == 5f,
            "core heat capacity 10000, 1 coolant removes 5 heat");
        float[] heatPts = {0f, 0.5f, 0.65f, 0.70f, 0.75f, 0.80f, 0.90f, 1.0f};
        float[] heatExp = {1f, 1f, 1.3f, 1.3f, 1.3f, 1.04f, 0.52f, 0f};
        boolean heatOk = true;
        for(int i = 0; i < heatPts.length; i++){
            float got = ExoBalance.coreHeatEfficiency(heatPts[i]);
            if(Math.abs(got - heatExp[i]) > 0.005f) heatOk = false;
        }
        check(heatOk, "core heat efficiency: <65% x1, 65-75% x1.3, 80% x1.04, 90% x0.52, 100% x0");

        check(ExoBalance.TEMPLATE_INSTALL_COST == 25f && ExoBalance.TEMPLATE_COOLANT_PER_PIECE == 5f
                && ExoBalance.TEMPLATE_HEAT_PER_PIECE == 25f && ExoBalance.TEMPLATE_HEAT_CAPACITY == 1000f
                && ExoBalance.TEMPLATE_PASSIVE_COOLING == 8f && ExoBalance.TEMPLATE_LIQUID_CAPACITY == 120f
                && ExoBalance.TEMPLATE_COOLANT_DRAIN_PER_SEC == 40f && ExoBalance.TEMPLATE_COOLANT_COOLING == 25f
                && ExoBalance.IMPULSE_DELAY_PER_TILE == 0.1f,
            "template cost 25 power + up to 5 coolant or +25 heat; heat cap 1000, passive cooling 8/s, buffer 120, drain 40/s; relay delay 0.1 s/tile");
        check(ExoBalance.TEMPLATE_ZONE_TILES == 10f && ExoBalance.RELAY_ZONE_TILES == 10f,
            "base template zone = relay zone = 10 tiles");
        check(ExoBalance.fuelKindOf(Items.coal) == ExoBalance.FUEL_COAL
                && ExoBalance.fuelKindOf(Items.thorium) == ExoBalance.FUEL_THORIUM
                && ExoBalance.fuelKindOf(Items.surgeAlloy) == ExoBalance.FUEL_KINETIC
                && ExoBalance.fuelKindOf(Items.copper) == ExoBalance.FUEL_NONE,
            "fuel items: coal / thorium / surge alloy (Kinetic Alloy)");
        check(Math.abs(ExoBalance.fuelHpMult(ExoBalance.FUEL_COAL) - 0.5f) < 1e-6f
                && Math.abs(ExoBalance.fuelHpMult(ExoBalance.FUEL_THORIUM) - 1f) < 1e-6f
                && Math.abs(ExoBalance.fuelHpMult(ExoBalance.FUEL_KINETIC) - 1.5f) < 1e-6f
                && Math.abs(ExoBalance.fuelRegenMult(ExoBalance.FUEL_COAL) - 0.2f) < 1e-6f
                && Math.abs(ExoBalance.fuelRegenMult(ExoBalance.FUEL_THORIUM) - 1f) < 1e-6f
                && Math.abs(ExoBalance.fuelRegenMult(ExoBalance.FUEL_KINETIC) - 1.5f) < 1e-6f,
            "fuel multipliers: coal x0.5 HP / x0.2 regen, thorium x1, kinetic x1.5 HP & regen");
        check(ExoBalance.FUEL_PER_LEVEL_SEC == 1f, "fuel burn = 1 item/sec per shield level while shield exists");
        check(ExoBalance.PROJECTOR_ATTACH_INTERVAL == 1f, "projector start interval = 1 s");
    }

    static void testShapesAndArcsInMath(){
        section("shapes & arc math");
        float R0 = 80f;
        check(Math.abs(ShieldShape.circle.boundaryRadius(0f, R0) - R0) < 0.001f
                && Math.abs(ShieldShape.circle.boundaryRadius(1.1f, R0) - R0) < 0.001f, "circle boundary = R in every direction");
        check(Math.abs(ShieldShape.hexagon.boundaryRadius((float)Math.PI / 6f, R0) - R0 * 0.8660254f) < 0.05f
                && Math.abs(ShieldShape.hexagon.boundaryRadius(0f, R0) - R0) < 0.05f,
            "hexagon boundary: flat at 30deg = 0.866R, vertex at 0deg = R");
        check(Math.abs(ShieldShape.square.boundaryRadius(0f, R0) - R0 * 0.70710678f) < 0.05f
                && Math.abs(ShieldShape.square.boundaryRadius((float)Math.PI / 4f, R0) - R0) < 0.05f,
            "square boundary: flat at 0deg = 0.707R, corner at 45deg = R");
        check(ShieldShape.byId(0) == ShieldShape.circle && ShieldShape.byId(1) == ShieldShape.hexagon && ShieldShape.byId(2) == ShieldShape.square
                && ShieldShape.byName("hex") == ShieldShape.hexagon && ShieldShape.byName("box") == ShieldShape.square,
            "shape id/name mapping");
        check(ExoBalance.coveredCellCount(ShieldShape.circle, 40f, 0, 1) == 4
                && ExoBalance.coveredCellCount(ShieldShape.circle, 40f, 0, 2) == 5
                && ExoBalance.coveredCellCount(ShieldShape.circle, 80f, 0, 1) == 9,
            "partial arcs cut the dynamic grid: L1 45°=4, L1 90°=5, L2 45°=9 cells");
        check(ExoBalance.cellCovered(ShieldShape.circle, 40f, 0, 0, 0, 1)
                && ExoBalance.cellCovered(ShieldShape.circle, 40f, 1, 0, 0, 1)
                && ExoBalance.cellCovered(ShieldShape.circle, 40f, 0, 1, 0, 1)
                && ExoBalance.cellCovered(ShieldShape.circle, 40f, 1, 1, 0, 1)
                && !ExoBalance.cellCovered(ShieldShape.circle, 40f, 2, 0, 0, 1)
                && !ExoBalance.cellCovered(ShieldShape.circle, 40f, 1, -1, 0, 1)
                && !ExoBalance.cellCovered(ShieldShape.circle, 40f, 0, 2, 0, 1),
            "45° arc covers cells (0,0),(1,0),(0,1),(1,1) at L1: origin always inside, cells by area overlap");
        check(ExoBalance.cellInArc(1, 0, 7, 2) && ExoBalance.cellInArc(2, -1, 7, 2) && ExoBalance.cellInArc(1, 1, 7, 2)
                && !ExoBalance.cellInArc(1, -1, 7, 2) && !ExoBalance.cellInArc(0, 1, 7, 2),
            "cellInArc wraps around 360° ([315°,45°) covers angle 0°/330°/30°, not 300°/60°)");
        check(ExoBalance.cellInShape(ShieldShape.circle, 1, 0, 40f) && !ExoBalance.cellInShape(ShieldShape.circle, 1, 1, 40f)
                && !ExoBalance.cellInShape(ShieldShape.circle, 2, 1, 40f),
            "cellInShape uses shape-normalized center radius <= 1 (circle L1: (1,0) inside, (1,1)/(2,1) outside)");
        check(ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(ShieldShape.square.id, 3, 5) == (2 | (3 << 2) | (5 << 5))
                && ShieldTemplateProjector.ShieldTemplateProjectorBuild.decodeShape(ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(2, 3, 5)) == ShieldShape.square
                && ShieldTemplateProjector.ShieldTemplateProjectorBuild.decodeStart(ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(2, 3, 5)) == 3
                && ShieldTemplateProjector.ShieldTemplateProjectorBuild.decodeSpan(ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(2, 3, 5)) == 5
                && ShieldTemplateProjector.ShieldTemplateProjectorBuild.decodeSpan(ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(0, 0, 0)) == 1,
            "template config encode/decode packs shape, arc start and span (clamped)");
    }

    // ------------------------------------------------------------------ main rig & upgrades

    static void testMainRigAndUpgrades(){
        section("L1 rig: template anchor, projector 1/sec, piece cost, 10% initial HP, auto-upgrade");
        bootWorld();
        placeMainRig();
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
        ShieldProjector.ShieldProjectorBuild p1 = projectorAt(bx + 4, by + 2);
        check(template != null && core != null && p1 != null, "core, template projector and T1 projector placed");

        run(0.5f);
        ShieldCluster c = cluster();
        check(c != null && c.templateAnchor == template && c.coreAnchor == core && template.cluster == c,
            "single cluster anchored at the template projector, core linked as team core");
        check(c != null && c.initialized && c.online && c.supported && c.corePowered && c.fuelKind == ExoBalance.FUEL_THORIUM
                && c.templateCount == 1 && c.projectors.size == 1,
            "cluster online: supported, core powered, thorium fuel, 1 template, 1 projector"
                + " (online=" + (c != null && c.online) + " corePower=" + (c != null && c.corePowered) + " fuel=" + (c == null ? -1 : c.fuelKind) + ")");
        check(c != null && Math.abs(c.x - template.x) < 0.01f && Math.abs(c.y - template.y) < 0.01f,
            "cluster center = template projector center");
        check(c != null && c.shape == ShieldShape.circle && c.arcStartStep == 0 && c.arcSpanSteps == 8 && c.coveredCount == 13,
            "default L1 dome: circle, full 360°, 13 covered hex 2-tile cells");
        check(c != null && Math.abs(c.radiusPx() - 40f) < 0.01f, "L1 radius = 5 tiles = 40 px: " + (c == null ? -1 : c.radiusPx()));
        check(c != null && Math.abs(core.requestedPowerNow() * 60f - 500f) < 1f,
            "core requests 250 + 250*1 = 500 regular power/sec at L1: " + (core.requestedPowerNow() * 60f));
        check(template.piecesInstalled == p1.installedPieces, "template paid for every piece started by the single projector: "
            + template.piecesInstalled + " vs " + p1.installedPieces);

        // Wait for the first completed segment and check its 5% starting HP.
        Segment first = null;
        for(int i = 0; i < 200 && first == null; i++){
            step(DT);
            c = cluster();
            if(c != null){
                for(Segment s : c.segs){
                    if(s.active()){
                        first = s;
                        break;
                    }
                }
            }
        }
        check(first != null && first.tierLevel == 1 && !first.broken, "first segment completed at tier 1");
        check(first != null && Math.abs(first.maxHp - (first == null ? 0f : c.fullCellMaxHp(1) * first.areaFraction)) < 0.01f
                && Math.abs(c.fullCellMaxHp(1) - 50f) < 0.001f,
            "L1 segment max HP = 50 * areaFraction: " + (first == null ? -1 : first.maxHp) + " (frac=" + (first == null ? -1 : first.areaFraction) + ")");
        check(first != null && first.hp <= first.maxHp * 0.115f && first.hp >= first.maxHp * 0.099f,
            "newly installed segment starts at ~10% HP: " + (first == null ? -1 : first.hp / first.maxHp * 100f) + "%");

        int piecesBefore = p1.installedPieces;
        double spentBefore = template.totalTemplatePowerSpent;
        run(5.0f);
        int pieceDelta = p1.installedPieces - piecesBefore;
        check(pieceDelta >= 1 && pieceDelta <= 3, "single T1 projector starts ~1 per 3s over 5s: +" + pieceDelta);
        check(Math.abs((template.totalTemplatePowerSpent - spentBefore) - pieceDelta * ExoBalance.TEMPLATE_INSTALL_COST) < 0.5,
            "template spends 25 regular power per started piece: +" + (template.totalTemplatePowerSpent - spentBefore) + " for " + pieceDelta);
        check(template.piecesInstalled == p1.installedPieces, "template paid for every started piece");

        // Add 3 more T1 projectors and wait for full L1 coverage.
        placeExtraT1Projectors();
        for(int i = 0; i < 2500; i++){
            step(DT);
            c = cluster();
            if(c != null && c.activeCount == c.coveredCount && c.coveredCount == 13) break;
        }
        check(c != null && c.coveredCount == 13 && c.level == 1 && c.upgradeTo == 0 && c.activeCount == 13 && c.brokenCount == 0
                && c.assemblingCount == 0 && countTier(c, 1) == 13,
            "full L1 dome deployed: 13/13 active tier-1 cells, level 1, nothing broken/assembling"
                + " (covered=" + (c == null ? -1 : c.coveredCount) + " active=" + (c == null ? -1 : c.activeCount)
                + " level=" + (c == null ? -1 : c.level) + " broken=" + (c == null ? -1 : c.brokenCount) + ")");
        check(c != null && c.projectors.size == 4 && c.poweredProjectorCount == 4,
            "4 T1 projectors powered (bound=" + (c == null ? -1 : c.projectors.size) + " powered=" + (c == null ? -1 : c.poweredProjectorCount) + ")");
        check(template.piecesInstalled == 13 && Math.abs(template.totalTemplatePowerSpent - 13.0 * 25.0) < 0.5,
            "13 pieces paid x25 = 325 regular power: spent=" + template.totalTemplatePowerSpent + " pieces=" + template.piecesInstalled);

        // Base core is level 1: upgrades above the core level must be blocked.
        run(1.0f);
        c = cluster();
        check(c != null && c.level == 1 && c.upgradeTo == 0 && c.upgradeLevelCap() == 1 && c.towerTierCap == 3,
            "base core (level 1) blocks dome upgrade above L1: upgradeTo=" + (c == null ? -1 : c.upgradeTo)
                + " cap=" + (c == null ? -1 : c.upgradeLevelCap()));
        check(template.piecesInstalled == 13, "no upgrade pieces started while core level is 1: " + template.piecesInstalled);

        // Two chained core extensions raise the core level to 3.
        placeCoreExtensions(2);
        step(DT);
        c = cluster();
        check(c != null && c.coreLevel == 3 && c.upgradeLevelCap() == 3,
            "2 chained core extensions raise core level to 3 (cap=" + (c == null ? -1 : c.upgradeLevelCap()) + ")");

        // Next tick triggers auto-upgrade while level < min(T1 cap 3, core level 3).
        step(DT);
        c = cluster();
        if(c != null && c.upgradeTo == 0 && c.level == 1) step(DT);
        c = cluster();
        check(c != null && c.upgradeTo == 2, "auto-upgrade to L2 started: upgradeTo=" + (c == null ? -1 : c.upgradeTo));

        check(runUntilCoveredLevel(c, 2, 120f, FAST_DT), "reached filled L2 dome within 120s");
        c = cluster();
        check(c != null && c.level == 2 && c.upgradeTo == 0 && c.coveredCount == 37 && c.activeCount == 37
                && c.brokenCount == 0 && c.assemblingCount == 0 && countTier(c, 2) == 37,
            "L2: all 37 covered cells active at tier 2");
        check(c != null && Math.abs(c.segs[0].maxHp - c.fullCellMaxHp(2) * c.segs[0].areaFraction) < 0.01f,
            "L2 segment max HP = " + ExoBalance.hp(2) + " * areaFraction: " + (c == null ? -1 : c.segs[0].maxHp));
        check(c != null && Math.abs(c.radiusPx() - 80f) < 0.01f, "L2 radius = 10 tiles = 80 px: " + (c == null ? -1 : c.radiusPx()));

        check(runUntilCoveredLevel(c, 3, 600f, FAST_DT), "reached filled L3 dome within 600s (T1 cap, 3s period)");
        c = cluster();
        check(c != null && c.level == 3 && c.upgradeTo == 0 && c.coveredCount == 85 && c.activeCount == 85
                && c.assemblingCount == 0 && countTier(c, 3) == 85,
            "L3: all 85 covered cells active at tier 3, upgradeTo=0");
        check(c != null && Math.abs(c.segs[0].maxHp - c.fullCellMaxHp(3) * c.segs[0].areaFraction) < 0.01f,
            "L3 segment max HP = " + ExoBalance.hp(3) + " * areaFraction: " + (c == null ? -1 : c.segs[0].maxHp));
        check(c != null && Math.abs(c.radiusPx() - 120f) < 0.01f, "L3 radius = 15 tiles = 120 px: " + (c == null ? -1 : c.radiusPx()));
        check(template.piecesInstalled == 135 && Math.abs(template.totalTemplatePowerSpent - 135.0 * 25.0) < 1.0,
            "3 levels paid 13+37+85=135 pieces x25 = 3375 spent: " + template.totalTemplatePowerSpent + " pieces=" + template.piecesInstalled);
        step(DT); // core load mirrors the supported dome levels on the following tick
        c = cluster();
        check(Math.abs(core.requestedPowerNow() * 60f - 1500f) < 2f,
            "core power at L3 with 2 extensions = 250 + 250*3 + 250*2 = 1500/s: " + (core.requestedPowerNow() * 60f)
                + " (teamDomeLevels=" + core.teamDomeLevels + ")");

        int piecesAtCap = template.piecesInstalled;
        run(2.0f);
        c = cluster();
        check(c != null && c.level == 3 && c.upgradeTo == 0 && template.piecesInstalled == piecesAtCap,
            "T1/core level cap stops further upgrading at L3 (pieces=" + template.piecesInstalled + ")");
        // Extra extensions raise core level, but the T1 projector cap still blocks L4.
        placeCoreExtensions(9);
        step(DT);
        run(1.0f);
        c = cluster();
        check(c != null && c.coreLevel == 10 && c.upgradeLevelCap() == 3 && c.level == 3 && c.upgradeTo == 0
                && template.piecesInstalled == piecesAtCap,
            "core level 10 with T1 projectors: cap stays 3 (upgradeTo=" + (c == null ? -1 : c.upgradeTo) + ")");
    }

    // ------------------------------------------------------------------ dome heat, coolant, charge, core heat, boost

    static void testHeatAndCooling(){
        section("template payment: 25 power + up to 5 coolant or +25 heat; partial coolant, continuous drain, heat cap, passive cooling");
        bootWorld();
        placeMainRig();
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
        ShieldProjector.ShieldProjectorBuild p1 = projectorAt(bx + 4, by + 2);
        // Remove the projector's power source so the first warm-up tick cannot start anything.
        clearRect(bx + 6, by + 2, 1, 1);
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        setFuel(template, Items.thorium, 80);
        template.liquids.set(ExoMod.superCooledCryogen, 0f);
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        run(0.15f);
        ShieldCluster c = cluster();
        check(c != null && c.initialized && c.online && template.piecesInstalled == 0,
            "cluster initialized/online via fuel + core power, no pieces started while projector unpowered");
        if(c != null){
            c.heat = 0f;
            template.templateCharge = 10000.0;
            template.chargeTarget = 10000.0;
        }
        template.liquids.set(ExoMod.superCooledCryogen, 0f);
        placePower(bx + 6, by + 2);
        for(int i = 0; i < 5 && template.piecesInstalled == 0; i++) step(DT);
        check(template.piecesInstalled == 1 && p1.installedPieces == 1, "powered projector starts one piece: pieces=" + template.piecesInstalled);
        check(Math.abs(template.templateCharge - 9975.0) < 0.01 && Math.abs(template.totalTemplatePowerSpent - 25.0) < 0.01,
            "piece cost 25 regular power: charge=" + template.templateCharge + " spent=" + template.totalTemplatePowerSpent);
        check(c != null && c.heat > 24.4f && c.heat < 25.5f, "without coolant a piece adds +25 dome heat: " + (c == null ? -1 : c.heat));
        boolean anyAsm = false;
        if(c != null) for(Segment s : c.segs) if(s.assembling) anyAsm = true;
        check(anyAsm, "segment assembly started together with payment");

        // Direct payPiece() checks on the live cluster.
        if(c != null){
            c.online = true;
            // 40 no-coolant payments fill the heat capacity to exactly 1000; next is rejected.
            template.templateCharge = 1100.0;
            template.chargeTarget = 1100.0;
            template.liquids.set(ExoMod.superCooledCryogen, 0f);
            c.heat = 0f;
            int pBefore = template.piecesInstalled;
            double sBefore = template.totalTemplatePowerSpent;
            boolean first40 = true;
            for(int i = 0; i < 40; i++){
                if(!c.payPiece()) first40 = false;
            }
            check(first40 && Math.abs(c.heat - 1000f) < 0.01f && Math.abs(template.templateCharge - 100.0) < 0.01
                    && template.piecesInstalled - pBefore == 40 && Math.abs((template.totalTemplatePowerSpent - sBefore) - 1000.0) < 0.01,
                "40 coolant-less pieces: +40x25=1000 heat, -40x25=1000 charge: heat=" + c.heat + " charge=" + template.templateCharge);
            boolean nextAtFull = c.payPiece();
            check(!nextAtFull && Math.abs(template.templateCharge - 100.0) < 0.01 && template.piecesInstalled - pBefore == 40,
                "at 1000 dome heat no new piece is placed (no charge deducted)");

            // Full coolant (5 units = 25 heat) pays the piece with zero net heat.
            template.liquids.set(ExoMod.superCooledCryogen, 5f);
            c.heat = 1000f;
            template.templateCharge = 1000.0;
            boolean coolPay = c.payPiece();
            check(coolPay && Math.abs(c.heat - 1000f) < 0.01f && template.liquids.get(ExoMod.superCooledCryogen) < 0.01f
                    && Math.abs(template.templateCharge - 975.0) < 0.01,
                "5 coolant covers 25 heat: piece adds no heat at 1000, spends 5 coolant, charge -25: heat=" + c.heat);

            template.liquids.set(ExoMod.superCooledCryogen, 60f);
            c.heat = 500f;
            template.templateCharge = 1000.0;
            boolean coolPay2 = c.payPiece();
            check(coolPay2 && Math.abs(c.heat - 500f) < 0.01f && Math.abs(template.liquids.get(ExoMod.superCooledCryogen) - 55f) < 0.01f,
                "coolant-paid piece adds no heat (500 stays 500) and spends 5 coolant (60->55)");

            // Partial coolant is consumed too: 2 units remove 10 of 25 heat -> +15 heat, 0 left.
            template.liquids.set(ExoMod.superCooledCryogen, 2f);
            c.heat = 100f;
            template.templateCharge = 1000.0;
            boolean partialPay = c.payPiece();
            check(partialPay && Math.abs(c.heat - 115f) < 0.01f && template.liquids.get(ExoMod.superCooledCryogen) < 0.01f,
                "partial coolant (2 units) removes 10 heat, piece adds remaining +15 (100->115), buffer emptied: heat=" + c.heat);

            template.liquids.set(ExoMod.superCooledCryogen, 0f);
            c.heat = 975f;
            template.templateCharge = 1000.0;
            boolean edgePay = c.payPiece();
            boolean edgeNext = c.payPiece();
            check(edgePay && Math.abs(c.heat - 1000f) < 0.01f && !edgeNext,
                "heat=975 without coolant allows exactly one last piece (to 1000), then blocks");

            template.liquids.set(ExoMod.superCooledCryogen, 0f);
            c.heat = 980f;
            template.templateCharge = 1000.0;
            double beforeBlocked = template.templateCharge;
            boolean blocked = c.payPiece();
            check(!blocked && Math.abs(template.templateCharge - beforeBlocked) < 0.01,
                "at heat=980 (>975) a coolant-less piece is rejected outright");

            // updateServer clamps heat into 0..1000.
            c.heat = 5000f;
            template.liquids.set(ExoMod.superCooledCryogen, 0f);
            step(DT);
            c = cluster();
            check(c != null && Math.abs(c.heat - 1000f) < 0.01f, "dome heat clamped at 1000 after tick: " + (c == null ? -1 : c.heat));
        }

        // Passive cooling 8/s, continuous coolant drain while hot, and clamping at 0, without any starts.
        bootWorld();
        placeMainRig();
        clearRect(bx + 4, by + 2, 3, 2); // remove projector and its power source
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        template = templateAt(bx - 1, by - 5);
        setFuel(template, Items.thorium, 80);
        run(0.15f);
        c = cluster();
        check(c != null && c.initialized, "heat-cooling rig cluster created");
        if(c != null){
            template.liquids.set(ExoMod.superCooledCryogen, 0f);
            c.heat = 500f;
            run(1.0f);
            c = cluster();
            check(c != null && Math.abs(c.heat - 492f) < 0.06f, "passive dome cooling = 8 heat/sec (500 -> ~492 in 1s): " + (c == null ? -1 : c.heat));
            c.heat = 0.02f;
            step(DT);
            c = cluster();
            check(c != null && c.heat == 0f, "passive cooling clamps dome heat at 0: " + (c == null ? -1 : c.heat));
            c.heat = 1400f;
            step(DT);
            c = cluster();
            check(c != null && c.heat <= 1000f, "ticked dome heat never exceeds 1000: " + (c == null ? -1 : c.heat));

            // Continuous coolant drain: hot dome + coolant in the template buffer -> coolant is
            // consumed smoothly at up to 40 units/s (5 heat each), without waiting for a new piece.
            template = templateAt(bx - 1, by - 5);
            template.liquids.set(ExoMod.superCooledCryogen, 60f);
            c.heat = 300f;
            run(1.0f);
            c = cluster();
            float liquidLeft = template.liquids.get(ExoMod.superCooledCryogen);
            check(c != null && Math.abs(c.heat - 92f) < 0.6f && Math.abs(liquidLeft - 20f) < 0.2f,
                "hot dome drains coolant continuously: 8 passive + 40 units x 5 = 200 heat (300 -> ~92), coolant 60 -> ~20: heat="
                    + (c == null ? -1 : c.heat) + " coolant=" + liquidLeft);
            // Drain never wastes coolant: only what is needed to reach 0 heat is taken.
            template.liquids.set(ExoMod.superCooledCryogen, 60f);
            c.heat = 10f;
            step(DT);
            c = cluster();
            float leftAfterSmall = template.liquids.get(ExoMod.superCooledCryogen);
            // Passive cooling takes 8*DT first (~0.13), the rest (~9.87) is drained at 5 heat/unit (~1.97 units).
            check(c != null && c.heat == 0f && leftAfterSmall >= 57.9f && leftAfterSmall <= 58.2f,
                "coolant drain stops at 0 heat without wasting liquid (only ~2 units needed for remaining ~9.9 heat): heat="
                    + (c == null ? -1 : c.heat) + " coolant=" + leftAfterSmall);
        }

        section("template charge flow: short buffer requests 25 power, starts on the following tick");
        bootWorld();
        placeMainRig();
        clearRect(bx + 6, by + 2, 1, 1); // projector power source removed for warm-up
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        template = templateAt(bx - 1, by - 5);
        setFuel(template, Items.thorium, 80);
        template.templateCharge = 0.0;
        template.chargeTarget = 0.0;
        template.liquids.set(ExoMod.superCooledCryogen, 0f);
        run(0.15f);
        c = cluster();
        check(c != null && template.piecesInstalled == 0 && template.templateCharge == 0.0,
            "empty template buffer, no piece before projector is powered");
        if(c != null) c.heat = 0f;
        placePower(bx + 6, by + 2);
        for(int i = 0; i < 5 && template.chargeTarget <= 0.01; i++) step(DT);
        check(template.piecesInstalled == 0 && Math.abs(template.chargeTarget - 25.0) < 0.01 && template.templateCharge >= 24.9,
            "short buffer requests 25 power and fills it before starting: target=" + template.chargeTarget + " charge=" + template.templateCharge);
        step(DT);
        check(template.piecesInstalled == 1 && template.templateCharge < 0.01 && template.chargeTarget < 0.01
                && cluster() != null && Math.abs(cluster().heat - 25f) < 0.6f,
            "next tick pays 25 power and starts a piece: pieces=" + template.piecesInstalled + " heat=" + (cluster() == null ? -1 : cluster().heat));

        section("core heat: 100/s per dome level, coolant 25*L^0.95/s (5 heat each, no waste at 0 heat), capacity 10000, efficiency curve");
        bootWorld();
        placeMainRig();
        clearRect(bx + 4, by + 2, 3, 2); // no projector: isolate core heat
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        template = templateAt(bx - 1, by - 5);
        core = coreAt(bx, by);
        setFuel(template, Items.thorium, 80);
        run(0.15f);
        c = cluster();
        check(c != null && c.teamDomeLevels == 1 && core.teamDomeLevels == 1,
            "team dome levels = 1 for one L1 dome (cluster=" + (c == null ? -1 : c.teamDomeLevels) + " core=" + core.teamDomeLevels + ")");
        core.heat = 0f;
        core.liquids.set(ExoMod.superCooledCryogen, 0f);
        step(0.1f);
        check(Math.abs(core.heat - 10f) < 0.01f && Math.abs(core.lastHeatPerSec - 100f) < 0.01f,
            "core generates 100 heat/sec for one L1 dome, no coolant: heat=" + core.heat + " rate=" + core.lastHeatPerSec);
        core.heat = 500f;
        core.liquids.set(ExoMod.superCooledCryogen, 60f);
        step(0.1f);
        check(Math.abs(core.heat - 497.5f) < 0.05f && Math.abs(core.liquids.get(ExoMod.superCooledCryogen) - 57.5f) < 0.05f
                && Math.abs(core.lastCoolingPerSec - 125f) < 0.05f && Math.abs(core.lastCoolantUsedPerSec - 25f) < 0.05f,
            "core coolant 25/s removes 125 heat/s: heat 500->" + core.heat + " coolant 60->" + core.liquids.get(ExoMod.superCooledCryogen));
        core.heat = 500f;
        core.liquids.set(ExoMod.superCooledCryogen, 1f);
        step(0.1f);
        check(Math.abs(core.heat - 505f) < 0.05f && core.liquids.get(ExoMod.superCooledCryogen) < 0.01f
                && Math.abs(core.lastCoolingPerSec - 50f) < 0.05f,
            "limited coolant scales cooling with available liquid (1 unit = 5 heat): heat=" + core.heat + " cooling=" + core.lastCoolingPerSec);
        core.heat = 9995f;
        core.liquids.set(ExoMod.superCooledCryogen, 0f);
        step(0.1f);
        check(core.heat <= 10000f && Math.abs(core.heat - 10000f) < 0.05f, "core heat clamps at 10000: " + core.heat);
        check(cluster() != null && Math.abs(cluster().coreHeatFrac - 1f) < 0.001f && cluster().coreHeatMult == 0f,
            "cluster sees core at 100% heat -> x0 efficiency");

        float[] heatTargets = {5000f, 6500f, 7000f, 7500f, 8000f, 9000f, 10000f};
        for(float ht : heatTargets){
            core.liquids.set(ExoMod.superCooledCryogen, 0f);
            core.heat = ht - 100f * DT;
            step(DT);
            c = cluster();
            float expected = ExoBalance.coreHeatEfficiency(ht / ExoBalance.CORE_HEAT_CAPACITY);
            check(c != null && Math.abs(c.coreHeatFrac - ht / ExoBalance.CORE_HEAT_CAPACITY) < 0.002f
                    && Math.abs(c.coreHeatMult - expected) < 0.003f,
                "core heat " + (int)(ht / 100f) + "% -> efficiency x" + expected + " (got x" + (c == null ? -1 : c.coreHeatMult) + ")");
        }
        // Core power for 2 total dome levels (750/s) and heat rate 200/s.
        c = cluster();
        if(c != null) c.level = 2;
        core.liquids.set(ExoMod.superCooledCryogen, 0f);
        core.heat = 0f;
        step(DT);
        check(Math.abs(core.requestedPowerNow() * 60f - 750f) < 1f,
            "core power for 2 total dome levels = 250 + 250*2 = 750/s: " + (core.requestedPowerNow() * 60f));
        check(Math.abs(core.lastHeatPerSec - 200f) < 0.01f, "core heat rate for 2 dome levels = 200/s: " + core.lastHeatPerSec);
        if(c != null) c.level = 1;

        section("core heat boost x1.3 assembly and regen, max HP unchanged");
        bootWorld();
        placeMainRig();
        autoFeedCharge = true;
        autoFeedCoolant = true;
        autoFuel = Items.thorium;
        core = coreAt(bx, by);
        // Let the first piece start.
        Segment asm = null;
        for(int i = 0; i < 6 && asm == null; i++){
            step(DT);
            c = cluster();
            if(c != null){
                for(Segment s : c.segs) if(s.assembling){
                    asm = s;
                    break;
                }
            }
        }
        check(asm != null && c != null && c.coreHeatMult > 0.99f, "projector started a segment at normal efficiency");
        if(asm != null && c != null){
            float baseTime = asm.assemblyTime;
            // Baseline heat 10% -> efficiency 1.
            asm.assemble = 0f;
            core.liquids.set(ExoMod.superCooledCryogen, 0f);
            core.heat = 1000f - 100f * DT;
            step(DT);
            float progBase = asm.assemble;
            float expectedBase = DT * 1.0f / Math.max(0.05f, baseTime);
            check(Math.abs(progBase - expectedBase) < 0.01f && Math.abs(c.coreHeatMult - 1f) < 0.001f,
                "normal efficiency assembly progress = dt/assemblyTime: " + progBase + " (expected " + expectedBase + ")");
            // Boost heat 70% -> efficiency 1.3.
            asm.assemble = 0f;
            core.liquids.set(ExoMod.superCooledCryogen, 0f);
            core.heat = 7000f - 100f * DT;
            step(DT);
            float progBoost = asm.assemble;
            check(Math.abs(c.coreHeatMult - 1.3f) < 0.002f && Math.abs(progBoost / Math.max(0.0001f, progBase) - 1.3f) < 0.03f,
                "70% core heat boosts assembly x1.3: ratio=" + (progBoost / Math.max(0.0001f, progBase)) + " mult=" + c.coreHeatMult);
            // Finish the segment while pinned in the boost window; HP remains the unboosted L1 value.
            for(int i = 0; i < 12 && asm.assembling; i++){
                core.liquids.set(ExoMod.superCooledCryogen, 0f);
                core.heat = 7000f - 100f * DT;
                step(DT);
            }
            check(!asm.assembling && asm.active() && Math.abs(asm.maxHp - ExoBalance.hp(1) * asm.areaFraction) < 0.01f && asm.tierLevel == 1,
                "boost never changes max HP: L1 segment maxHp=" + asm.maxHp + " (200*frac), while boost x" + c.coreHeatMult);
            check(asm.hp <= asm.maxHp * 0.12f && asm.hp >= asm.maxHp * 0.099f, "boosted completion still starts at 10% HP: " + asm.hp / asm.maxHp * 100f + "%");
        }

        // Regen boost: baseline vs boosted on an isolated dome with no projectors.
        bootWorld();
        placeMainRig();
        clearRect(bx + 4, by + 2, 3, 2);
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        template = templateAt(bx - 1, by - 5);
        core = coreAt(bx, by);
        setFuel(template, Items.thorium, 80);
        run(0.15f);
        c = cluster();
        if(c != null){
            c.level = 1;
            fillSegs(c, 1);
            Segment seg = c.segs[0];
            // Baseline 10% heat, calm >= 3s.
            seg.hp = seg.maxHp * 0.5f;
            seg.calmTimer = 5f;
            core.liquids.set(ExoMod.superCooledCryogen, 0f);
            core.heat = 1000f - 100f * DT;
            template.templateCharge = 10000.0;
            template.chargeTarget = 10000.0;
            step(DT);
            float gainBase = seg.hp - seg.maxHp * 0.5f;
            float expectedBase = seg.maxHp * ExoBalance.regenFracPerSec(1) * 1f * 1f * 3f * DT;
            check(Math.abs(c.coreHeatMult - 1f) < 0.001f && Math.abs(gainBase - expectedBase) < 0.02f,
                "normal regen (calm x3) = " + gainBase + " HP/tick (expected " + expectedBase + ")");
            // Boost 70% heat.
            seg.hp = seg.maxHp * 0.5f;
            seg.calmTimer = 5f;
            core.liquids.set(ExoMod.superCooledCryogen, 0f);
            core.heat = 7000f - 100f * DT;
            template.templateCharge = 10000.0;
            template.chargeTarget = 10000.0;
            step(DT);
            float gainBoost = seg.hp - seg.maxHp * 0.5f;
            check(Math.abs(c.coreHeatMult - 1.3f) < 0.002f && Math.abs(gainBoost / Math.max(0.0001f, gainBase) - 1.3f) < 0.03f,
                "70% core heat boosts regen x1.3: ratio=" + (gainBoost / Math.max(0.0001f, gainBase)) + " mult=" + c.coreHeatMult);
            check(Math.abs(seg.maxHp - ExoBalance.hp(1) * seg.areaFraction) < 0.01f,
                "regen boost does not alter segment max HP: " + seg.maxHp);
        }
    }

    // ------------------------------------------------------------------ fuel

    static void testFuel(){
        section("fuel: priority, burn rate, multipliers, no-fuel offline");
        bootWorld();
        placeMainRig();
        clearRect(bx + 4, by + 2, 3, 2); // isolate the dome from projectors
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
        setFuel(template, Items.coal, 80);
        template.liquids.set(ExoMod.superCooledCryogen, 0f);
        run(0.15f);
        ShieldCluster c = cluster();
        check(c != null && c.initialized && c.online && c.fuelKind == ExoBalance.FUEL_COAL,
            "coal present: cluster online, fuelKind=coal");
        if(c == null) return;
        fillSegs(c, 1);
        Segment seg = c.segs[0];
        float baseHp = ExoBalance.hp(1) * seg.areaFraction;
        check(c.fuelKind == ExoBalance.FUEL_COAL && Math.abs(c.activeHpMult - 0.5f) < 1e-6f
                && Math.abs(c.activeRegenMult - 0.2f) < 1e-6f,
            "coal multipliers active: HP x0.5, regen x0.2");
        check(Math.abs(seg.maxHp - baseHp * 0.5f) < 0.01f && Math.abs(seg.hp - seg.maxHp) < 0.01f,
            "coal halves L1 segment max HP: " + baseHp + " -> " + seg.maxHp);
        seg.hp = seg.maxHp * 0.5f;
        float coalHp0 = seg.hp;
        seg.calmTimer = 5f;
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        float gainCoal = seg.hp - coalHp0;
        float expectedCoal = seg.maxHp * ExoBalance.regenFracPerSec(1) * 0.2f * 1f * 3f * DT;
        check(Math.abs(gainCoal - expectedCoal) < 0.005f,
            "coal regen (calm x3) = " + gainCoal + " HP/tick (expected " + expectedCoal + ")");

        // Thorium x1: HP rescales preserving the damaged fraction.
        float coalFrac = seg.hp / seg.maxHp;
        setFuel(template, Items.thorium, 80);
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        check(c.fuelKind == ExoBalance.FUEL_THORIUM && Math.abs(c.activeHpMult - 1f) < 1e-6f
                && Math.abs(c.activeRegenMult - 1f) < 1e-6f,
            "thorium multipliers = x1 HP / x1 regen");
        check(Math.abs(seg.maxHp - baseHp) < 0.01f && Math.abs(seg.hp / seg.maxHp - coalFrac) < 0.01f,
            "switching coal -> thorium rescales max HP " + (baseHp * 0.5f) + " -> " + baseHp + " preserving HP fraction: hp=" + seg.hp);

        // Surge alloy (Kinetic Alloy) x1.5 HP and regen.
        float thorFrac = seg.hp / seg.maxHp;
        setFuel(template, Items.surgeAlloy, 80);
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        check(c.fuelKind == ExoBalance.FUEL_KINETIC && Math.abs(c.activeHpMult - 1.5f) < 1e-6f
                && Math.abs(c.activeRegenMult - 1.5f) < 1e-6f,
            "surge alloy = Kinetic Alloy: HP x1.5, regen x1.5");
        check(Math.abs(seg.maxHp - baseHp * 1.5f) < 0.01f && Math.abs(seg.hp / seg.maxHp - thorFrac) < 0.01f,
            "switching thorium -> kinetic rescales max HP " + baseHp + " -> " + (baseHp * 1.5f) + ": hp=" + seg.hp);
        seg.hp = seg.maxHp * 0.5f;
        float kinHp0 = seg.hp;
        seg.calmTimer = 5f;
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        float gainKin = seg.hp - kinHp0;
        float expectedKin = seg.maxHp * ExoBalance.regenFracPerSec(1) * 1.5f * 1f * 3f * DT;
        check(Math.abs(gainKin - expectedKin) < 0.01f,
            "kinetic regen (calm x3) = " + gainKin + " HP/tick (expected " + expectedKin + ")");

        // Fuel disappears: offline, no regen, no free heal/rescale; last multipliers stick.
        seg.hp = seg.maxHp * 0.2f;
        float hpNoFuel0 = seg.hp, maxNoFuel0 = seg.maxHp;
        seg.calmTimer = 5f;
        setFuel(template, null, 0);
        step(DT);
        check(!c.online && c.fuelKind == ExoBalance.FUEL_NONE && c.corePowered,
            "no fuel: dome offline (core still powered)");
        check(Math.abs(c.activeHpMult - 1.5f) < 1e-6f && Math.abs(c.activeRegenMult - 1.5f) < 1e-6f
                && Math.abs(seg.maxHp - maxNoFuel0) < 0.01f && Math.abs(seg.hp - hpNoFuel0) < 0.001f,
            "no fuel: no regeneration and no free rescale/heal (hp stays " + hpNoFuel0 + ", maxHp " + maxNoFuel0 + ")");
        float noFuelFrac = seg.hp / seg.maxHp;
        setFuel(template, Items.coal, 10);
        step(DT);
        check(c.online && c.fuelKind == ExoBalance.FUEL_COAL && Math.abs(seg.maxHp - baseHp * 0.5f) < 0.01f
                && Math.abs(seg.hp / seg.maxHp - noFuelFrac) < 0.01f,
            "refuel with coal rescales damaged segment preserving fraction: " + seg.hp + "/" + seg.maxHp);

        // Highest tier present wins.
        setFuel(template, Items.coal, 10);
        template.items.set(Items.thorium, 10);
        template.items.set(Items.surgeAlloy, 10);
        step(DT);
        check(c.fuelKind == ExoBalance.FUEL_KINETIC && Math.abs(seg.maxHp - baseHp * 1.5f) < 0.01f,
            "with coal + thorium + surge alloy present, kinetic wins");
        template.items.set(Items.surgeAlloy, 0);
        step(DT);
        check(c.fuelKind == ExoBalance.FUEL_THORIUM && Math.abs(seg.maxHp - baseHp) < 0.01f,
            "without surge alloy, thorium wins over coal");
        template.items.set(Items.thorium, 0);
        step(DT);
        check(c.fuelKind == ExoBalance.FUEL_COAL && Math.abs(seg.maxHp - baseHp * 0.5f) < 0.01f,
            "without thorium, coal is used");
        template.items.set(Items.coal, 0);
        step(DT);
        check(c.fuelKind == ExoBalance.FUEL_NONE && !c.online, "without any fuel, dome is offline");

        // Burn rate: 1 item/sec per shield level while a shield exists.
        setFuel(template, Items.thorium, 20);
        step(DT);
        fillSegs(c, 1);
        int beforeItems = (int)template.items.get(Items.thorium);
        int beforeConsumed = c.fuelConsumedTotal;
        c.fuelAccumulator = 0.9f;
        step(0.1f);
        check(template.items.get(Items.thorium) == beforeItems - 1 && c.fuelConsumedTotal == beforeConsumed + 1
                && c.fuelAccumulator < 0.01f,
            "L1 burns 1 item/sec: accumulator 0.9 + 0.1*1 -> consumes 1 item");
        c.level = 2;
        c.updateCoverage();
        fillSegs(c, 2);
        c.fuelAccumulator = 0.8f;
        beforeItems = (int)template.items.get(Items.thorium);
        beforeConsumed = c.fuelConsumedTotal;
        step(0.1f);
        boolean oneAtLevel2 = template.items.get(Items.thorium) == beforeItems - 1 && c.fuelConsumedTotal == beforeConsumed + 1
            && c.fuelAccumulator < 0.02f;
        step(0.1f);
        check(oneAtLevel2 && template.items.get(Items.thorium) == beforeItems - 1 && c.fuelAccumulator > 0.15f && c.fuelAccumulator < 0.25f,
            "L2 burns 2 items/sec (0.2/tick at 0.1s): one item at 0.8+0.2, then accumulator " + c.fuelAccumulator);

        // No fuel is burned when there is no active shield.
        resetSegs(c);
        setFuel(template, Items.thorium, 10);
        c.fuelAccumulator = 0.95f;
        step(0.1f);
        check(template.items.get(Items.thorium) == 10 && c.activeCount == 0,
            "fuel is not consumed while no shield segments exist (fuel=10)");
        fillSegs(c, 1);
        step(0.1f);
        check(template.items.get(Items.thorium) == 9 && c.fuelConsumedTotal >= beforeConsumed + 1,
            "once a shield exists the stored accumulator burns fuel: fuel=9");

        section("no fuel stops assembly");
        bootWorld();
        placeMainRig();
        autoFeedCharge = true;
        autoFeedCoolant = true;
        autoFuel = null;
        template = templateAt(bx - 1, by - 5);
        setFuel(template, Items.thorium, 80);
        Segment asm = null;
        for(int i = 0; i < 20 && asm == null; i++){
            step(DT);
            c = cluster();
            if(c != null){
                for(Segment s : c.segs) if(s.assembling){
                    asm = s;
                    break;
                }
            }
        }
        check(asm != null && c != null && c.online, "assembly started with fuel");
        if(asm != null && c != null){
            asm.assemble = 0.1f;
            float progBefore = asm.assemble;
            setFuel(template, null, 0);
            step(DT);
            check(!c.online && asm.assembling && Math.abs(asm.assemble - progBefore) < 0.0001f,
                "removing fuel pauses assembly progress (assemble stays " + asm.assemble + ")");
            setFuel(template, Items.thorium, 80);
            step(DT);
            check(c.online && asm.assemble > progBefore, "refuel resumes assembly (+" + (asm.assemble - progBefore) + ")");
        }
    }

    // ------------------------------------------------------------------ partial arc & projector tiers

    static void placeT2ProjectorCluster(){
        int[][] proj = {{bx + 6, by - 5}, {bx + 6, by - 1}, {bx + 5, by + 2}, {bx - 6, by + 2}};
        int[][] pow = {{bx + 8, by - 5}, {bx + 8, by - 1}, {bx + 7, by + 2}, {bx - 8, by + 2}};
        for(int i = 0; i < proj.length; i++){
            world.tile(proj[i][0], proj[i][1]).setBlock(ExoMod.shieldProjectorT2, TEAM, 0);
            placePower(pow[i][0], pow[i][1]);
        }
    }

    static void testPartialArcAndProjectorTiers(){
        section("partial arc config: 45° arc covers 4 dynamic 2x2 cells at L1, T2 projector, auto-upgrade");
        bootWorld();
        clearRect(bx - 18, by - 12, 40, 26);
        world.tile(bx, by).setBlock(ExoMod.shieldCore, TEAM, 0);
        world.tile(bx - 1, by - 5).setBlock(ExoMod.shieldTemplateProjector, TEAM, 0);
        placePower(bx + 3, by - 5);
        placeT2ProjectorCluster();
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        placeCoreExtensions(5); // core level 6 so the dome may upgrade up to L6
        template.configured(null, ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(ShieldShape.circle.id, 0, 1));
        check(template.shape == ShieldShape.circle && template.arcStartStep == 0 && template.arcSpanSteps == 1,
            "template configured via encoded config to 45° arc (span=1)");
        check(template.config() instanceof Integer code && code == ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(0, 0, 1),
            "template.config() returns packed shape/arc code: " + template.config());
        step(DT);
        ShieldCluster c = cluster();
        check(c != null && c.shape == ShieldShape.circle && c.arcStartStep == 0 && c.arcSpanSteps == 1
                && c.coveredCount == 4 && c.segs.length == 4,
            "cluster applies 45° arc: 4 covered 2x2 cells at L1 (got " + (c == null ? -1 : c.coveredCount) + ")");
        if(c != null){
            check(c.coversCell(0, 0) && c.coversCell(1, 0) && c.coversCell(0, 1) && c.coversCell(1, 1)
                    && !c.coversCell(2, 0) && !c.coversCell(1, -1) && !c.coversCell(-1, 0),
                "45° arc from 0° covers cells (0,0),(1,0),(0,1),(1,1) only (area overlap)");
        }
        step(DT); // power graph status reaches the projectors before the cluster tick that reads it
        c = cluster();
        check(c != null && c.towerTierCap == 6 && c.projectors.size == 4 && c.poweredProjectorCount == 4,
            "4 T2 projectors bound/powered: bound=" + (c == null ? -1 : c.projectors.size)
                + " powered=" + (c == null ? -1 : c.poweredProjectorCount) + " cap=" + (c == null ? -1 : c.towerTierCap));
        check(c != null && c.projectors.get(0).tier() == 2 && c.projectors.get(0).impulseDelaySec == 0f,
            "T2 projector inside base zone: tier 2, impulse delay 0");

        boolean fullArc = false;
        for(int i = 0; i < 900; i++){
            step(DT);
            c = cluster();
            if(c != null && c.coveredCount == 4 && c.activeCount == 4 && c.assemblingCount == 0) { fullArc = true; break; }
        }
        check(fullArc && c != null && c.coveredCount == 4 && c.activeCount == 4 && c.brokenCount == 0
                && countTier(c, 1) == 4 && c.level == 1 && c.upgradeTo == 0,
            "45° L1 dome fully deployed: 4/4 active tier-1 cells");
        check(c != null && !c.coversCell(-1, 0) && c.gridIndex(-1, 0) == -1
                && c.cellIndexAt(c.x + ExoBalance.CELL_PX * 0.2f, c.y - ExoBalance.CELL_PX * 0.5f) == -1,
            "cell (-1,0) outside the 45° arc is not part of the grid and resolves to no segment");
        check(template.piecesInstalled == 4 && Math.abs(template.totalTemplatePowerSpent - 4.0 * 25.0) < 0.5,
            "4 pieces paid x25 = 100 power: spent=" + template.totalTemplatePowerSpent + " pieces=" + template.piecesInstalled);

        boolean up2 = false;
        for(int i = 0; i < 10 && !up2; i++){
            step(DT);
            c = cluster();
            if(c != null && c.upgradeTo == 2) up2 = true;
        }
        check(up2, "auto-upgrade to L2 requested after partial dome is complete: upgradeTo=" + (c == null ? -1 : c.upgradeTo));
        check(runUntilCoveredLevel(c, 2, 60f, FAST_DT), "reached filled L2 on 45° arc within 60s");
        c = cluster();
        check(c != null && c.level == 2 && c.upgradeTo == 0 && countTier(c, 2) == 9 && c.activeCount == 9
                && c.coveredCount == 9 && c.brokenCount == 0,
            "L2 partial dome: 9/9 cells at tier 2");
        Segment l2seg = c == null ? null : c.segs[c.gridIndex(1, 0)];
        check(l2seg != null && Math.abs(l2seg.maxHp - ExoBalance.hp(2) * l2seg.areaFraction) < 0.01f
                && Math.abs(c.radiusPx() - 80f) < 0.01f,
            "L2 covered cell maxHp=" + ExoBalance.hp(2) + "*areaFraction (" + (l2seg == null ? -1 : l2seg.maxHp) + "), radius=80px");
        check(template.piecesInstalled == 13, "L2 upgrade paid 9 more pieces (total 4+9=13): " + template.piecesInstalled);

        // T2 cap = 6.
        c.level = 5;
        c.updateCoverage();
        fillSegs(c, 5);
        step(DT);
        c = cluster();
        check(c != null && c.coveredCount == 35 && c.upgradeTo == 6,
            "T2 projector allows upgrade to L6: covered=" + (c == null ? -1 : c.coveredCount) + " upgradeTo=" + (c == null ? -1 : c.upgradeTo));
        c.level = 6;
        c.updateCoverage();
        fillSegs(c, 6);
        step(DT);
        c = cluster();
        check(c != null && c.level == 6 && c.upgradeTo == 0, "T2 projector stops at level 6 (upgradeTo=0)");
        run(1.0f);
        c = cluster();
        check(c != null && c.level == 6 && c.upgradeTo == 0 && c.assemblingCount == 0,
            "level 6 stays capped for T2 (no further starts)");

        section("template config: shape switch keeps arc, number config changes shape/arc, arcs reset uncovered cells");
        template.configured(null, "hex");
        check(template.shape == ShieldShape.hexagon && template.arcStartStep == 0 && template.arcSpanSteps == 1,
            "string config 'hex' switches shape and preserves arc (0+1)");
        template.configured(null, ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(ShieldShape.square.id, 2, 2));
        check(template.shape == ShieldShape.square && template.arcStartStep == 2 && template.arcSpanSteps == 2,
            "number config switches to square, start=2 (90°), span=2 (90°)");
        step(DT);
        c = cluster();
        check(c != null && c.shape == ShieldShape.square && c.arcStartStep == 2 && c.arcSpanSteps == 2
                && c.coveredCount == 56 && c.segs.length == 56,
            "cluster switched to square 90° arc at L6: 56 covered cells (got " + (c == null ? -1 : c.coveredCount) + ")");
        if(c != null){
            check(c.coversCell(0, 0) && c.coversCell(-1, 1) && c.coversCell(-1, 0) && c.coversCell(-1, 2)
                    && !c.coversCell(0, 1) && !c.coversCell(1, 0) && !c.coversCell(0, -1),
                "90° arc from 90° covers near cells (0,0),(-1,1),(-1,0),(-1,2) and excludes angle 0°/270°");
            check(c.gridIndex(1, 0) == -1 && !c.coversCell(22, 1),
                "cells outside the new arc are removed from the grid");
            check(c.activeCount == 1 && c.brokenCount == 55 && c.activeCount + c.brokenCount == c.coveredCount,
                "counts limited to the 56 new covered cells: active=" + c.activeCount + " broken=" + c.brokenCount);
        }
        template.configured(null, ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(ShieldShape.circle.id, 0, 8));
        step(DT);
        c = cluster();
        check(c != null && c.shape == ShieldShape.circle && c.arcStartStep == 0 && c.arcSpanSteps == 8 && c.coveredCount == 313,
            "full config restored at L6: circle 360°, 313 covered cells (got " + (c == null ? -1 : c.coveredCount) + ")");
        if(c != null){
            check(c.gridIndex(1, 0) >= 0 && c.segs[c.gridIndex(1, 0)].tierLevel == 0 && c.segs[c.gridIndex(1, 0)].broken
                    && !c.segs[c.gridIndex(1, 0)].active(),
                "cell (1,0) removed by the square arc is recreated fresh when the full circle returns");
        }

        section("T1 cap = 3 and T3 cap = 10");
        bootWorld();
        placeMainRig();
        run(0.15f);
        c = cluster();
        ShieldProjector.ShieldProjectorBuild p1 = projectorAt(bx + 4, by + 2);
        check(c != null && p1 != null && p1.tier() == 1 && ExoMod.shieldProjectorT1.maxDomeLevel == 3 && c.towerTierCap == 3,
            "T1-only rig: tier 1, cap 3");
        placeCoreExtensions(2); // core level 3
        if(c != null){
            c.level = 2;
            c.updateCoverage();
            fillSegs(c, 2);
            step(DT);
            c = cluster();
            check(c != null && c.coveredCount == 37 && c.upgradeTo == 3,
                "T1 allows upgrade 2 -> 3: covered=" + (c == null ? -1 : c.coveredCount) + " upgradeTo=" + (c == null ? -1 : c.upgradeTo));
            c.level = 3;
            c.updateCoverage();
            fillSegs(c, 3);
            step(DT);
            c = cluster();
            check(c != null && c.coveredCount == 85 && c.level == 3 && c.upgradeTo == 0, "T1 stops at level 3");
            c.upgradeTo = 4;
            step(DT);
            c = cluster();
            check(c != null && c.upgradeTo == 0, "upgrade above T1 cap is canceled (upgradeTo=4 -> 0)");
        }

        bootWorld();
        clearRect(bx - 16, by - 12, 36, 26);
        world.tile(bx, by).setBlock(ExoMod.shieldCore, TEAM, 0);
        world.tile(bx - 1, by - 5).setBlock(ExoMod.shieldTemplateProjector, TEAM, 0);
        placePower(bx + 3, by - 5);
        world.tile(bx + 5, by - 4).setBlock(ExoMod.shieldProjectorT3, TEAM, 0);
        placePower(bx + 7, by - 4);
        placeCoreExtensions(9); // core level 10
        run(0.15f);
        c = cluster();
        ShieldProjector.ShieldProjectorBuild p3 = projectorAt(bx + 5, by - 4);
        check(c != null && p3 != null && p3.tier() == 3 && ExoMod.shieldProjectorT3.maxDomeLevel == 10
                && c.projectors.size == 1 && c.towerTierCap == 10,
            "T3 projector bound/powered: tier 3, cap 10");
        if(c != null){
            c.level = 9;
            c.updateCoverage();
            fillSegs(c, 9);
            step(DT);
            c = cluster();
            check(c != null && c.coveredCount == 661 && c.upgradeTo == 10,
                "T3 allows upgrade 9 -> 10: covered=" + (c == null ? -1 : c.coveredCount) + " upgradeTo=" + (c == null ? -1 : c.upgradeTo));
            c.level = 10;
            c.updateCoverage();
            fillSegs(c, 10);
            step(DT);
            c = cluster();
            check(c != null && c.coveredCount == 817 && c.level == 10 && c.upgradeTo == 0, "T3 reaches max level 10 and stops (upgradeTo=0)");
            check(Math.abs(ExoBalance.deployTime(10, 3) - (0.4f * 1.45f / 1.3f)) < 1e-4f
                    && Math.abs(ExoBalance.repairTime(10, 3) - (1.0f * 1.45f / 1.3f)) < 1e-4f,
                "T3 L10 deploy/repair times include tier speed and level time (repair base 1.0s)");
            run(1.0f);
            c = cluster();
            check(c != null && c.level == 10 && c.upgradeTo == 0 && c.assemblingCount == 0,
                "level 10 stays capped (no starts above max)");
        }
    }

    // ------------------------------------------------------------------ relays

    static void testRelays(){
        section("relays: chained zones, projector binding, impulse delay 0.1s/tile, base zone delay 0");
        bootWorld();
        clearRect(bx - 32, by - 26, 60, 40);
        world.tile(bx, by).setBlock(ExoMod.shieldCore, TEAM, 0);
        world.tile(bx - 1, by - 5).setBlock(ExoMod.shieldTemplateProjector, TEAM, 0);
        placePower(bx + 3, by - 5);
        // R1 links directly to the template; R2 chains off R1; R_far belongs to nothing.
        world.tile(bx, by - 10).setBlock(ExoMod.shieldEnergyRelay, TEAM, 0);
        world.tile(bx + 7, by - 12).setBlock(ExoMod.shieldEnergyRelay, TEAM, 0);
        world.tile(bx - 25, by - 20).setBlock(ExoMod.shieldEnergyRelay, TEAM, 0);
        // P0 inside base zone; P1 in R1 zone; P2 in R2 zone only; P_far outside everything.
        world.tile(bx + 4, by + 2).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);
        placePower(bx + 6, by + 2);
        world.tile(bx + 9, by - 11).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);
        placePower(bx + 11, by - 11);
        world.tile(bx + 15, by - 14).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);
        placePower(bx + 17, by - 14);
        world.tile(bx - 12, by - 10).setBlock(ExoMod.shieldProjectorT1, TEAM, 0);

        run(0.15f);
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        ShieldCluster c = cluster();
        ShieldEnergyRelay.ShieldEnergyRelayBuild r1 = relayAt(bx, by - 10);
        ShieldEnergyRelay.ShieldEnergyRelayBuild r2 = relayAt(bx + 7, by - 12);
        ShieldEnergyRelay.ShieldEnergyRelayBuild rFar = relayAt(bx - 25, by - 20);
        ShieldProjector.ShieldProjectorBuild p0 = projectorAt(bx + 4, by + 2);
        ShieldProjector.ShieldProjectorBuild p1 = projectorAt(bx + 9, by - 11);
        ShieldProjector.ShieldProjectorBuild p2 = projectorAt(bx + 15, by - 14);
        ShieldProjector.ShieldProjectorBuild pFar = projectorAt(bx - 12, by - 10);
        check(c != null && template != null && r1 != null && r2 != null && rFar != null
                && p0 != null && p1 != null && p2 != null && pFar != null,
            "relay rig placed (1 template, 3 relays, 4 projectors)");
        if(c == null || template == null || r1 == null || r2 == null || rFar == null
            || p0 == null || p1 == null || p2 == null || pFar == null) return;

        float r1Tiles = distTiles(r1.x, r1.y, template.x, template.y);
        float r2Tiles = r1Tiles + distTiles(r2.x, r2.y, r1.x, r1.y);
        float p1Tiles = r1Tiles + distTiles(p1.x, p1.y, r1.x, r1.y);
        float p2Tiles = r2Tiles + distTiles(p2.x, p2.y, r2.x, r2.y);

        check(r1.linked && r1.connected() && r1.cluster == c && r1.linkParent == template
                && Math.abs(r1.chainTiles - r1Tiles) < 0.001f,
            "R1 directly linked to template: chainTiles=" + r1.chainTiles + " (expected " + r1Tiles + ")");
        check(r2.linked && r2.cluster == c && r2.linkParent == r1
                && Math.abs(r2.chainTiles - r2Tiles) < 0.001f,
            "R2 chained through R1: chainTiles=" + r2.chainTiles + " (expected " + r2Tiles + ")");
        check(!rFar.linked && rFar.cluster == null && rFar.linkParent == null && rFar.chainTiles == 0f,
            "relay outside every zone stays unlinked");
        check(c.relays.size == 2 && ExoFx.relayLinks == 2, "cluster has 2 relays, ExoFx.relayLinks=" + ExoFx.relayLinks);

        check(p0.cluster == c && p0.impulseDelaySec == 0f && p0.impulseDelayTiles == 0f && p0.impulsePath == null,
            "P0 inside base template zone: direct impulse, delay 0, no relay path");
        check(p1.cluster == c && p1.impulsePath != null && p1.impulsePath.length == 3
                && p1.impulsePath[0] == p1 && p1.impulsePath[1] == r1 && p1.impulsePath[2] == template,
            "P1 path = [projector, R1, template]");
        check(Math.abs(p1.impulseDelayTiles - p1Tiles) < 0.001f
                && Math.abs(p1.impulseDelaySec - p1Tiles * ExoBalance.IMPULSE_DELAY_PER_TILE) < 0.0005f,
            "P1 impulse delay = (chain " + r1.chainTiles + " + " + (p1Tiles - r1.chainTiles) + ") tiles = "
                + p1.impulseDelaySec + "s at 0.1s/tile");
        check(p2.cluster == c && p2.impulsePath != null && p2.impulsePath.length == 4
                && p2.impulsePath[0] == p2 && p2.impulsePath[1] == r2 && p2.impulsePath[2] == r1 && p2.impulsePath[3] == template,
            "P2 path = [projector, R2, R1, template]");
        check(Math.abs(p2.impulseDelayTiles - p2Tiles) < 0.001f
                && Math.abs(p2.impulseDelaySec - p2Tiles * ExoBalance.IMPULSE_DELAY_PER_TILE) < 0.0005f,
            "P2 impulse delay = " + p2Tiles + " tiles = " + p2.impulseDelaySec + "s (not straight-line distance)");
        check(p2.impulseDelaySec > p1.impulseDelaySec && p1.impulseDelaySec > 0f,
            "deeper relay chain gives a longer delay: " + p1.impulseDelaySec + "s < " + p2.impulseDelaySec + "s");
        check(pFar.cluster == null && pFar.impulsePath == null && pFar.impulseDelaySec == 0f,
            "projector outside all dome/relay zones is not bound");
        check(c.projectors.size == 3 && c.poweredProjectorCount == 3,
            "3 projectors bound and powered (P_far unbound): bound=" + c.projectors.size + " powered=" + c.poweredProjectorCount);

        check(c.inBaseTemplateZone(template.x + 9.5f * 8f, template.y) && !c.inBaseTemplateZone(template.x + 10.5f * 8f, template.y),
            "base template zone radius = 10 tiles");
        check(c.inRelayZone(r1.x, r1.y) && c.inRelayZone(r2.x, r2.y) && !c.inRelayZone(r2.x + 10.5f * 8f, r2.y),
            "relay zone radius = 10 tiles around each linked relay");
        check(c.inZone(p0.x, p0.y) && c.inZone(p1.x, p1.y) && c.inZone(p2.x, p2.y) && !c.inZone(pFar.x, pFar.y),
            "dome zone = base template zone + linked relay zones");
        check(!c.inBaseTemplateZone(p1.x, p1.y) && !c.inBaseTemplateZone(p2.x, p2.y),
            "relay-based projectors lie outside the base template zone");

        // Impulse delay in the start/progress pipeline: reset and start one piece per projector.
        resetSegs(c);
        p0.installCooldown = 0f;
        p1.installCooldown = 0f;
        p2.installCooldown = 0f;
        int impBefore = c.impulseCount;
        step(DT);
        c = cluster();
        check(c != null && c.assemblingCount == 3 && c.impulseCount == impBefore + 3,
            "3 powered projectors start 3 pieces in one tick: asm=" + (c == null ? -1 : c.assemblingCount)
                + " impulses=+" + (c == null ? -1 : c.impulseCount - impBefore));
        Segment sBase = null, s1 = null, s2 = null;
        int got0 = 0, got1 = 0, got2 = 0;
        if(c != null){
            for(Segment s : c.segs){
                if(!s.assembling) continue;
                if(Math.abs(s.impulseDelay) < 1e-4f){ got0++; sBase = s; }
                else if(Math.abs(s.impulseDelay - p1.impulseDelaySec) < 1e-3f){ got1++; s1 = s; }
                else if(Math.abs(s.impulseDelay - p2.impulseDelaySec) < 1e-3f){ got2++; s2 = s; }
            }
        }
        check(got0 == 1 && got1 == 1 && got2 == 1,
            "started pieces carry their projector's delay: base=0, P1=" + p1.impulseDelaySec + "s, P2=" + p2.impulseDelaySec + "s");
        if(sBase != null && s1 != null && s2 != null){
            float baseProg0 = sBase.assemble;
            float d1 = s1.impulseDelay, prog1 = s1.assemble;
            float d2 = s2.impulseDelay, prog2 = s2.assemble;
            step(DT);
            c = cluster();
            check(sBase.assemble > baseProg0 + 1e-4f, "base-zone piece starts progressing right away: " + baseProg0 + " -> " + sBase.assemble);
            check(s1.assemble == prog1 && Math.abs(s1.impulseDelay - (d1 - DT)) < 1e-4f,
                "1-relay piece waits for impulse: delay " + d1 + " -> " + s1.impulseDelay + ", progress still " + s1.assemble);
            check(s2.assemble == prog2 && Math.abs(s2.impulseDelay - (d2 - DT)) < 1e-4f,
                "2-relay piece waits longer: delay " + d2 + " -> " + s2.impulseDelay + ", progress still " + s2.assemble);
            for(int i = 0; i < 200 && s1.impulseDelay > 0f; i++) step(DT);
            check(Math.abs(s1.impulseDelay) < 1e-4f && s1.assemble == 0f && s1.assembling,
                "when the impulse reaches 0 the piece is still pending at progress 0");
            step(DT);
            check(s1.assemble > 0f && s1.assembling, "piece begins assembling on the following tick: assemble=" + s1.assemble);
        }
    }

    // ------------------------------------------------------------------ interception, units, regen

    static void testInterceptionUnitsAndRegen(){
        section("interception: instant rays hit outer covered cell, broken cells let rays through, offline/friendly immune");
        bootWorld();
        placeMainRig();
        clearRect(bx + 4, by + 2, 3, 2); // isolate the dome from projectors
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
        setFuel(template, Items.thorium, 80);
        template.liquids.set(ExoMod.superCooledCryogen, 60f);
        run(0.15f);
        ShieldCluster c = cluster();
        check(c != null && c.initialized && c.online, "dome online with fuel and core power, no projectors");
        if(c == null) return;
        fillSegs(c, 1);
        float cx = c.x, cy = c.y;

        boolean hit = instantHit(cx + 60f, cy, cx - 60f, cy, 30f);
        Segment outer = cell(c, 1, 0);
        check(hit && outer != null, "instant ray from outside is intercepted");
        float outerMax = outer == null ? -1f : outer.maxHp;
        check(outer != null && Math.abs(outer.hp - (outerMax - 30f)) < 0.01f && !outer.broken && outer.active(),
            "outermost right cell (1,0) absorbs 30 damage: hp=" + (outer == null ? -1 : outer.hp) + "/" + outerMax);
        float hdx = c.lastHitX - cx, hdy = c.lastHitY - cy;
        check(hdx > 32f - 0.5f && hdx <= 40.5f && Math.abs(hdy) < 1.0f,
            "hit registered inside outer cell (1,0) near the right boundary: dx=" + hdx + "px dy=" + hdy + "px");
        check(hitDistanceFromCenter(c) >= 32f - 0.5f && hitDistanceFromCenter(c) <= 40.5f,
            "hit distance from center within outer cell radius band [32,40]px: " + hitDistanceFromCenter(c));
        Segment inner = cell(c, 0, 0);
        check(inner != null && Math.abs(inner.hp - inner.maxHp) < 0.01f, "inner cell (0,0) untouched by first hit");

        instantHit(cx + 60f, cy, cx - 60f, cy, 250f);
        check(outer.broken && !outer.active() && outer.hp == 0f && c.brokenCount == 1 && c.activeCount == 12,
            "overkill breaks outer cell: broken=" + outer.broken + " brokenCount=" + c.brokenCount + " active=" + c.activeCount);
        float innerMax = inner == null ? -1f : inner.maxHp;
        boolean hit2 = instantHit(cx + 60f, cy, cx - 60f, cy, 30f);
        check(hit2 && inner != null && Math.abs(inner.hp - (innerMax - 30f)) < 0.01f,
            "ray passes through the broken outer cell and hits inner cell (0,0): hp=" + (inner == null ? -1 : inner.hp) + "/" + innerMax);
        float d2 = hitDistanceFromCenter(c);
        check(d2 > 8f && d2 < 16f, "second hit lands at the inner cell (0,0) outer edge (~13.9px): " + d2);

        check(!ExoInterceptor.rayPick(TEAM, cx + 60f, cy, cx - 60f, cy), "friendly team rays are ignored");

        setFuel(template, null, 0);
        step(DT);
        c = cluster();
        check(c != null && !c.online, "no fuel -> dome offline");
        check(!ExoInterceptor.rayPick(ENEMY, cx + 60f, cy, cx - 60f, cy) && !instantHit(cx + 60f, cy, cx - 60f, cy, 30f),
            "offline dome intercepts nothing (rayPick=false, instant=false)");
        setFuel(template, Items.thorium, 80);
        step(DT);
        c = cluster();
        check(c != null && c.online && ExoInterceptor.rayPick(ENEMY, cx + 60f, cy, cx - 60f, cy),
            "refueled dome intercepts again");

        section("units: enemies inside active cells are pushed out smoothly, shield deals 0.1% of its HP; holes/offline/friendly let them through");
        fillSegs(c, 1);
        core = coreAt(bx, by);
        core.heat = 0f;
        float ux = cx + 10f, uy = cy;
        int uIdx = c.cellIndexAt(ux, uy);
        check(uIdx >= 0 && c.segs[uIdx].active(), "unit test cell resolved inside active dome: idx=" + uIdx
            + " q=" + c.segs[uIdx].q + " r=" + c.segs[uIdx].r);
        Segment uSeg = c.segs[uIdx];
        Unit u = UnitTypes.dagger.spawn(ENEMY, ux, uy);
        float uHp0 = u.health, uMax = u.maxHealth, segHp0 = uSeg.hp, segMax = uSeg.maxHp;
        float uHitSize = u.hitSize;
        u.vel.set(2f, -1f);
        int blocks0 = c.unitBlockCount, rep0 = ExoFx.repulseCount;
        float safeOut = 40f + Math.max(3f, uHitSize * 0.55f + 1f);
        step(DT);
        c = cluster();
        float uR1 = (float)Math.sqrt((u.x - cx) * (u.x - cx) + (u.y - cy) * (u.y - cy));
        check(c != null && c.unitBlockCount == blocks0 + 1 && ExoFx.repulseCount == rep0 + 1,
            "enemy inside the dome is blocked once: blocks=" + (c == null ? -1 : c.unitBlockCount) + " repulses=" + (ExoFx.repulseCount - rep0));
        check(uR1 > 10.5f && uR1 < safeOut - 1f,
            "first tick pushes smoothly, without teleport (r=" + uR1 + "px of safe " + safeOut + "px)");
        check(u.vel.x > 2f && u.health > 0f,
            "velocity eased outward instead of being zeroed (vel=" + u.vel.x + "," + u.vel.y + ")");
        check(c != null && Math.abs(c.lastRepulseX - u.x) < 0.01f && Math.abs(c.lastRepulseY - u.y) < 0.01f,
            "lastRepulseX/Y records the current push position");
        float unitExpected = Math.max(0.01f, segMax * 0.001f);
        float segExpected = Math.max(0.01f, uMax * 0.01f);
        check(Math.abs((uHp0 - u.health) - unitExpected) < 0.005f,
            "shield deals 0.1% of its HP to the blocked unit: " + (uHp0 - u.health) + " (expected " + unitExpected + ")");
        check(Math.abs((segHp0 - uSeg.hp) - segExpected) < 0.02f,
            "segment takes 1% of unit max HP: " + (segHp0 - uSeg.hp) + " (expected " + segExpected + ")");
        // Долгое выталкивание: несколько тиков с ограниченным шагом, пока юнит не окажется снаружи.
        float prevR = uR1, maxStep = 0f;
        int extraTicks = 0;
        for(int t = 0; t < 40; t++){
            step(DT);
            c = cluster();
            if(c == null) break;
            float rr = (float)Math.sqrt((u.x - cx) * (u.x - cx) + (u.y - cy) * (u.y - cy));
            maxStep = Math.max(maxStep, Math.abs(rr - prevR));
            prevR = rr;
            extraTicks++;
            if(rr >= safeOut - 0.05f) break;
        }
        check(prevR >= safeOut - 0.05f && extraTicks >= 2,
            "unit is eased outside over several ticks (ticks=" + extraTicks + ", r=" + prevR + ", safe=" + safeOut + ")");
        check(maxStep > 0f && maxStep <= 6.5f,
            "per-tick push is bounded — no teleport (max step=" + maxStep + "px)");
        check(u.health > 0f && (uHp0 - u.health) > unitExpected,
            "repeated contact keeps damaging the unit (hp=" + u.health + ")");
        u.remove();

        // offline: not pushed
        setFuel(template, null, 0);
        step(DT);
        c = cluster();
        check(c != null && !c.online, "offline before unit pass-through test");
        int blocksOffline = c.unitBlockCount;
        Unit u2 = UnitTypes.dagger.spawn(ENEMY, ux, uy);
        step(DT);
        check(u2.x == ux && u2.y == uy && c.unitBlockCount == blocksOffline && u2.health == u2.maxHealth,
            "offline dome does not block or damage an enemy inside it");
        u2.remove();

        // broken cell under unit: passes through
        setFuel(template, Items.thorium, 80);
        step(DT);
        c = cluster();
        fillSegs(c, 1);
        core.heat = 0f;
        int uIdx2 = c.cellIndexAt(ux, uy);
        Segment uSeg2 = c.segs[uIdx2];
        c.damageSegment(uIdx2, 10000f);
        check(uSeg2.broken && !uSeg2.active(), "cell under the unit is broken");
        int blocksBroken = c.unitBlockCount;
        Unit u3 = UnitTypes.dagger.spawn(ENEMY, ux, uy);
        float u3Hp = u3.health;
        step(DT);
        check(u3.x == ux && u3.y == uy && c.unitBlockCount == blocksBroken && u3.health == u3Hp,
            "enemy in a broken cell is not pushed, damaged, or damaging the dome");
        u3.remove();

        // friendly unit ignored
        fillSegs(c, 1);
        core.heat = 0f;
        int blocksSame = c.unitBlockCount;
        Unit u4 = UnitTypes.dagger.spawn(TEAM, ux, uy);
        step(DT);
        check(u4.x == ux && u4.y == uy && c.unitBlockCount == blocksSame && u4.health == u4.maxHealth,
            "same-team unit is never blocked by its own dome");
        u4.remove();

        section("regeneration: L%/s of max HP, x3 after 3s calm, reset on damage, clamp, broken/offline/zero-efficiency");
        c = cluster();
        core = coreAt(bx, by);
        check(c != null && c.online, "dome online before regeneration checks");
        if(c == null) return;
        fillSegs(c, 1);
        Segment s = cell(c, 0, 0);
        core.heat = 0f;
        s.hp = 20f;
        s.calmTimer = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        float gain1 = s.hp - 20f;
        float exp1 = s.maxHp * ExoBalance.regenFracPerSec(1) * DT;
        check(Math.abs(gain1 - exp1) < 0.003f && Math.abs(c.coreHeatMult - 1f) < 0.001f,
            "L1 regen = 1%/s of max HP (" + s.maxHp + ") while recently damaged: +" + gain1 + " HP/tick (expected " + exp1 + ")");

        s.hp = 20f;
        s.calmTimer = ExoBalance.REGEN_CALM_TIME;
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        float gainCalm = s.hp - 20f;
        float expCalm = exp1 * ExoBalance.REGEN_CALM_MULT;
        check(Math.abs(gainCalm - expCalm) < 0.005f && Math.abs(gainCalm / gain1 - 3f) < 0.05f,
            "after 3s without damage regen is x3: +" + gainCalm + " HP/tick (ratio x" + (gainCalm / gain1) + ")");

        float beforeDmg = s.hp;
        c.damageSegment(s.index, 5f);
        check(s.calmTimer == 0f && Math.abs((beforeDmg - s.hp) - 5f) < 1e-4f && s.active(),
            "damage of 5 HP resets calm timer to 0");
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        float hpAfterDmg = s.hp;
        step(DT);
        float gainAfterDmg = s.hp - hpAfterDmg;
        check(Math.abs(gainAfterDmg - exp1) < 0.003f,
            "after damage regen is back to normal rate: +" + gainAfterDmg + " HP/tick");

        s.hp = s.maxHp - 0.005f;
        s.calmTimer = 5f;
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        check(s.hp == s.maxHp, "regeneration clamps exactly at max HP: " + s.hp + "/" + s.maxHp);

        fillSegs(c, 2);
        Segment s2 = cell(c, 0, 0);
        check(Math.abs(s2.maxHp - ExoBalance.hp(2)) < 0.01f && Math.abs(s2.maxHp - 83.40503f) < 0.01f,
            "L2 center segment max HP = " + ExoBalance.hp(2) + "*1 = " + s2.maxHp);
        s2.hp = 30f;
        s2.calmTimer = 0f;
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        float gain2 = s2.hp - 30f;
        float exp2 = s2.maxHp * ExoBalance.regenFracPerSec(2) * DT;
        check(Math.abs(gain2 - exp2) < 0.005f, "L2 regen = 2%/s of " + s2.maxHp + " max HP: +" + gain2 + " HP/tick (expected " + exp2 + ")");

        fillSegs(c, 1);
        Segment sb = cell(c, 1, 0);
        sb.hp = 0f;
        sb.broken = true;
        sb.calmTimer = 0f;
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        step(DT);
        check(!sb.active() && sb.hp == 0f && sb.tierLevel == 1 && !sb.assembling,
            "broken segment does not regenerate and is not repaired without projectors: hp=" + sb.hp);

        fillSegs(c, 1);
        Segment so = cell(c, 0, 0);
        so.hp = 40f;
        so.calmTimer = 5f;
        core.heat = 0f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        setFuel(template, null, 0);
        step(DT);
        c = cluster();
        check(c != null && !c.online && so.hp == 40f, "offline dome does not regenerate: hp stays " + so.hp);

        setFuel(template, Items.thorium, 80);
        step(DT);
        c = cluster();
        check(c != null && c.online, "refueled dome online for zero-efficiency check");
        so.hp = 40f;
        so.calmTimer = 5f;
        template.templateCharge = 10000.0;
        template.chargeTarget = 10000.0;
        core.heat = ExoBalance.CORE_HEAT_CAPACITY;
        step(DT);
        check(c != null && Math.abs(c.coreHeatMult) < 1e-4f && so.hp == 40f,
            "core at 100% heat gives x0 efficiency and regeneration stops: mult=" + (c == null ? -1 : c.coreHeatMult) + " hp=" + so.hp);
        core.heat = 0f;
    }

    // ------------------------------------------------------------------ support limit, extensions, unique core

    static void testSupportLimitAndExtensions(){
        section("dome support limit: base core supports 8 domes; excess domes offline and excluded from core load");
        bootWorld();
        placeMainRig();
        run(0.15f);
        ShieldCluster c = null;
        ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
        ExoShieldManager.TeamCore tc = ExoShieldManager.teamCore(TEAM);
        check(core != null && tc != null && tc.core == core && tc.extensionCount == 0 && tc.coreLevel == 1 && tc.domeLimit == 8
                && ExoShieldManager.clusterOf(core) != null,
            "base core: level 1, 0 extensions, dome limit 8, linked to cluster");

        // A disconnected extension must be ignored.
        world.tile(bx + 12, by + 10).setBlock(ExoMod.shieldCoreExtension, TEAM, 0);
        step(DT);
        tc = ExoShieldManager.teamCore(TEAM);
        check(tc != null && tc.extensionCount == 0 && tc.coreLevel == 1 && tc.domeLimit == 8,
            "disconnected extension does not raise core level (ext=" + (tc == null ? -1 : tc.extensionCount) + ")");

        // 9 more templates -> 10 domes total, only the first 8 in tile order are supported.
        int[][] extra = {
            {bx + 4, by - 6}, {bx + 8, by - 6}, {bx + 12, by - 6}, {bx + 16, by - 6},
            {bx + 4, by - 10}, {bx + 8, by - 10}, {bx + 12, by - 10}, {bx + 16, by - 10},
            {bx + 4, by + 7}
        };
        for(int[] p : extra) world.tile(p[0], p[1]).setBlock(ExoMod.shieldTemplateProjector, TEAM, 0);
        step(DT);
        tc = ExoShieldManager.teamCore(TEAM);
        check(ExoShieldManager.clusters.size == 10 && tc != null && tc.domeLimit == 8 && tc.supportedDomeCount == 8,
            "10 template projectors -> 10 clusters, 8 supported (clusters=" + ExoShieldManager.clusters.size
                + " supported=" + (tc == null ? -1 : tc.supportedDomeCount) + ")");
        int supCount = 0, unsupCount = 0, badFlags = 0;
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster sc = ExoShieldManager.clusters.get(i);
            if(sc == null) continue;
            boolean shouldSupport = sc.domeIndex >= 0 && sc.domeIndex < 8;
            if(sc.supported != shouldSupport || sc.online != shouldSupport) badFlags++;
            if(sc.supported){ supCount++; if(sc.domeIndex >= 8 || !sc.online) badFlags++; }
            else { unsupCount++; if(sc.domeIndex < 8 || sc.online || sc.teamDomeLevels != 8) badFlags++; }
        }
        check(supCount == 8 && unsupCount == 2 && badFlags == 0,
            "domes with key-order index < 8 are supported+online; excess 2 are unsupported+offline (bad=" + badFlags + ")");
        check(tc != null && tc.clusters.size == 10, "team core tracks 10 clusters (incl. unsupported)");

        // Unsupported domes do not count toward teamDomeLevels / core power / core heat.
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster sc = ExoShieldManager.clusters.get(i);
            if(sc != null) sc.level = sc.domeIndex >= 8 ? 3 : 1;
        }
        step(DT);
        c = cluster();
        tc = ExoShieldManager.teamCore(TEAM);
        check(tc != null && tc.supportedDomeCount == 8 && core.teamDomeLevels == 8 && c != null && c.teamDomeLevels == 8,
            "unsupported L3 domes excluded: supported levels = 8 (core=" + core.teamDomeLevels + ", cluster=" + (c == null ? -1 : c.teamDomeLevels) + ")");
        check(Math.abs(core.requestedPowerNow() * 60f - 2250f) < 1f
                && Math.abs(core.lastHeatPerSec - 800f) < 0.01f,
            "core load for 8 dome levels: power=" + (core.requestedPowerNow() * 60f) + "/s (expected 2250), heat=" + core.lastHeatPerSec + "/s (expected 800)");

        // Raise one supported dome to L3 -> total supported levels = 7*1 + 3 = 10.
        ShieldCluster first = null, unsupported = null;
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster cc = ExoShieldManager.clusters.get(i);
            if(cc == null) continue;
            if(cc.domeIndex == 0) first = cc;
            if(cc.domeIndex == 9) unsupported = cc;
        }
        check(first != null && unsupported != null && unsupported.level == 3 && !unsupported.supported,
            "picked supported dome #0 and unsupported dome #9 (level 3)");
        if(first != null) first.level = 3;
        step(DT);
        int sumSupported = 0;
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster cc = ExoShieldManager.clusters.get(i);
            if(cc != null && cc.supported) sumSupported += Math.max(1, cc.level);
        }
        check(sumSupported == 10 && core.teamDomeLevels == 10,
            "supported dome levels sum to 10 (unsupported L3 ignored; naive all-cluster sum would be >10)");
        check(Math.abs(core.requestedPowerNow() * 60f - 2750f) < 1f && Math.abs(core.lastHeatPerSec - 1000f) < 0.01f,
            "core load scales with dome level: power=" + (core.requestedPowerNow() * 60f) + "/s (expected 2750), heat=" + core.lastHeatPerSec + "/s (expected 1000)");
        boolean allSeeTotal = true;
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster cc = ExoShieldManager.clusters.get(i);
            if(cc != null && cc.teamDomeLevels != 10) allSeeTotal = false;
        }
        check(allSeeTotal, "every cluster sees teamDomeLevels = 10");

        section("core extensions: 1 adjacent extension = +1 level = +2 dome limit, chain max 9");
        int[][] ext = new int[9][2];
        for(int k = 0; k < 5; k++){ ext[k][0] = bx - 4 - 2 * k; ext[k][1] = by - 2; }
        for(int k = 5; k < 9; k++){ ext[k][0] = bx - 4 - 2 * (k - 5); ext[k][1] = by - 4; }
        boolean chainOk = true;
        for(int k = 0; k < 9; k++){
            world.tile(ext[k][0], ext[k][1]).setBlock(ExoMod.shieldCoreExtension, TEAM, 0);
            step(DT);
            tc = ExoShieldManager.teamCore(TEAM);
            int wantLvl = 2 + k;
            int wantLimit = 8 + 2 * (k + 1);
            ShieldCluster cc = ExoShieldManager.clusters.size > 0 ? ExoShieldManager.clusters.get(0) : null;
            boolean ok = tc != null && tc.extensionCount == k + 1 && tc.coreLevel == wantLvl && tc.domeLimit == wantLimit
                && cc != null && cc.coreLevel == wantLvl && cc.domeLimit == wantLimit;
            if(!ok){
                chainOk = false;
                check(false, "extension " + (k + 1) + ": expected level " + wantLvl + " limit " + wantLimit
                    + " got ext=" + (tc == null ? -1 : tc.extensionCount) + " level=" + (tc == null ? -1 : tc.coreLevel)
                    + " limit=" + (tc == null ? -1 : tc.domeLimit));
            }
        }
        check(chainOk, "9 chained extensions step core level 2..10 and dome limit 10..26 (increments of +2)");
        tc = ExoShieldManager.teamCore(TEAM);
        check(tc != null && tc.coreLevel == 10 && tc.domeLimit == 26 && tc.supportedDomeCount == 10,
            "at core level 10 (limit 26) all 10 domes are supported: supported=" + (tc == null ? -1 : tc.supportedDomeCount));
        int sumAll = 0, supNow = 0, onlineNow = 0;
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster cc = ExoShieldManager.clusters.get(i);
            if(cc == null) continue;
            if(cc.supported){ supNow++; sumAll += Math.max(1, cc.level); }
            if(cc.online) onlineNow++;
        }
        // levels: dome #0 = 3, #8 = 3, #9 = 3, rest 1 -> 16
        check(supNow == 10 && onlineNow == 10 && sumAll == 16 && core.teamDomeLevels == 16,
            "previously unsupported domes join the load once limit rises: supported=" + supNow + " online=" + onlineNow
                + " levels=" + sumAll + " (expected 16)");
        check(Math.abs(core.requestedPowerNow() * 60f - (250f + 250f * 16f + 250f * 9f)) < 1f,
            "core power at 16 total dome levels + 9 extensions = 6500/s: " + (core.requestedPowerNow() * 60f));

        // 10th extension beyond the cap is ignored.
        world.tile(bx - 4, by - 6).setBlock(ExoMod.shieldCoreExtension, TEAM, 0);
        step(DT);
        tc = ExoShieldManager.teamCore(TEAM);
        check(tc != null && tc.extensionCount == 9 && tc.coreLevel == 10 && tc.domeLimit == 26,
            "10th extension clamped at 9 extensions / core level 10 / limit 26");

        // One core per team.
        check(!ExoMod.shieldCore.canPlaceOn(world.tile(bx - 8, by + 8), TEAM, 0),
            "cannot place a second core for the same team");
        check(ExoMod.shieldCore.canPlaceOn(world.tile(bx - 8, by + 8), ENEMY, 0),
            "another team can still place its own core");
    }

    // ------------------------------------------------------------------ serialization, snapshots, unique core

    static byte[] writeSnapBytes(DomeSnapshot s){
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Writes w = Writes.get(new DataOutputStream(bos));
        s.write(w);
        w.close();
        return bos.toByteArray();
    }

    static byte[] writeTemplateBytes(ShieldTemplateProjector.ShieldTemplateProjectorBuild t){
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Writes w = Writes.get(new DataOutputStream(bos));
        t.write(w);
        w.close();
        return bos.toByteArray();
    }

    static byte[] writeCoreBytes(ShieldCore.ShieldCoreBuild c){
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Writes w = Writes.get(new DataOutputStream(bos));
        c.write(w);
        w.close();
        return bos.toByteArray();
    }

    static byte[] writeFloatBytes(float v){
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Writes w = Writes.get(new DataOutputStream(bos));
        w.f(v);
        w.close();
        return bos.toByteArray();
    }

    static void testUniqueCoreAndPersistence(){
        section("DomeSnapshot v5 binary layout and roundtrip");
        ShieldCluster src = new ShieldCluster();
        src.team = TEAM;
        src.level = 7;
        src.upgradeTo = 8;
        src.initialized = true;
        src.online = true;
        src.supported = true;
        src.corePowered = true;
        src.fuelKind = ExoBalance.FUEL_KINETIC;
        src.shape = ShieldShape.hexagon;
        src.arcStartStep = 3;
        src.arcSpanSteps = 5;
        src.heat = 612.5f;
        src.coreHeatFrac = 0.7f;
        src.coreHeatMult = 1.3f;
        src.teamDomeLevels = 14;
        src.coreLevel = 4;
        src.domeLimit = 14;
        src.updateCoverage();
        int srcCount = src.coveredCount;
        Segment a = cell(src, 0, 0);
        Segment b = cell(src, -1, 1);
        Segment d = cell(src, -1, -1);
        check(srcCount == ExoBalance.coveredCellCount(ShieldShape.hexagon, 35f * ExoBalance.TILE, 3, 5)
                && srcCount == 217 && a != null && b != null && d != null,
            "L7 hexagon 225° arc from 135° covers 217 dynamic cells (a/b/d present)");
        a.tierLevel = 5; a.broken = false; a.assembling = false;
        a.maxHp = ExoBalance.hp(5); a.hp = a.maxHp * 0.4f; a.assemble = 0.4f; a.impulseDelay = 1.25f;
        b.tierLevel = 4; b.broken = true; b.assembling = false;
        b.maxHp = ExoBalance.hp(4); b.hp = 0f; b.assemble = 0.2f; b.impulseDelay = 0.5f;
        d.tierLevel = 0; d.broken = false; d.assembling = true;
        d.maxHp = 0f; d.hp = 0f; d.assemble = 0.6f; d.impulseDelay = 2.0f;

        DomeSnapshot snap = src.makeSnapshot();
        int allFlags = DomeSnapshot.FLAG_INITIALIZED | DomeSnapshot.FLAG_ONLINE | DomeSnapshot.FLAG_SUPPORTED
            | DomeSnapshot.FLAG_CORE_POWERED | DomeSnapshot.FLAG_FUELED;
        check(snap.level == 7 && snap.upgradeTo == 8 && snap.flags == allFlags && snap.shapeId == ShieldShape.hexagon.id
                && snap.arcStartStep == 3 && snap.arcSpanSteps == 5 && snap.fuelKind == ExoBalance.FUEL_KINETIC
                && Math.abs(snap.templateHeat - 612.5f) < 1e-4f && Math.abs(snap.coreHeatFrac - 0.7f) < 1e-6f
                && Math.abs(snap.coreHeatMult - 1.3f) < 1e-6f && Math.abs(snap.radiusTiles - 35f) < 1e-4f
                && snap.teamDomeLevels == 14 && snap.coreLevel == 4 && snap.domeLimit == 14,
            "makeSnapshot captures v5 header fields (flags=" + snap.flags + ", radius=" + snap.radiusTiles + ")");
        check(snap.segState.length == srcCount && snap.segState[a.index] == 5 && snap.segHp[a.index] == 102
                && snap.segProg[a.index] == 102 && snap.segDelay[a.index] == 25,
            "segment a packs state=5 hp=102 prog=102 delay=25 at dynamic index " + a.index);
        check(snap.segState[b.index] == (4 | 0x10) && snap.segHp[b.index] == 0
                && snap.segProg[b.index] == 51 && snap.segDelay[b.index] == 10,
            "broken segment b packs state=20 hp=0 prog=51 delay=10 at index " + b.index);
        check(snap.segState[d.index] == 0x20 && snap.segHp[d.index] == 0
                && snap.segProg[d.index] == 153 && snap.segDelay[d.index] == 40,
            "assembling empty segment d packs state=32 hp=0 prog=153 delay=40 at index " + d.index);

        byte[] bytes = writeSnapBytes(snap);
        int expectedLen = 28 + srcCount * 4;
        check(bytes.length == expectedLen && bytes.length == 896 && bytes[0] == DomeSnapshot.FORMAT_VERSION,
            "v5 snapshot = 28 + 4*217 = 896 bytes, version byte=" + (bytes[0] & 0xFF));
        DomeSnapshot copy = new DomeSnapshot();
        Reads r = Reads.get(new DataInputStream(new ByteArrayInputStream(bytes)));
        copy.read(r);
        r.close();
        boolean headSame = copy.level == snap.level && copy.upgradeTo == snap.upgradeTo && copy.flags == snap.flags
            && copy.shapeId == snap.shapeId && copy.arcStartStep == snap.arcStartStep && copy.arcSpanSteps == snap.arcSpanSteps
            && copy.fuelKind == snap.fuelKind && copy.templateHeat == snap.templateHeat && copy.coreHeatFrac == snap.coreHeatFrac
            && copy.coreHeatMult == snap.coreHeatMult && copy.radiusTiles == snap.radiusTiles
            && copy.teamDomeLevels == snap.teamDomeLevels && copy.coreLevel == snap.coreLevel && copy.domeLimit == snap.domeLimit;
        int mismatch = 0;
        if(copy.segState.length != srcCount) mismatch = -1;
        else for(int i = 0; i < srcCount; i++){
            if(copy.segState[i] != snap.segState[i] || copy.segHp[i] != snap.segHp[i]
                || copy.segProg[i] != snap.segProg[i] || copy.segDelay[i] != snap.segDelay[i]) mismatch++;
        }
        check(headSame && mismatch == 0 && copy.initialized() && copy.online() && copy.supported() && copy.corePowered() && copy.fueled()
                && copy.shape() == ShieldShape.hexagon,
            "snapshot roundtrips all header fields and 217 dynamic segment records (mismatches=" + mismatch + ")");

        byte[] badBytes = bytes.clone();
        badBytes[0] = 99;
        DomeSnapshot bad = new DomeSnapshot();
        bad.level = 5;
        bad.flags = allFlags;
        Reads rb = Reads.get(new DataInputStream(new ByteArrayInputStream(badBytes)));
        bad.read(rb);
        rb.close();
        check(bad.flags == 0 && bad.level == 5 && !bad.initialized(), "unknown snapshot version 99 is rejected (flags cleared, no body read)");

        byte[] oldBytes = bytes.clone();
        oldBytes[0] = 3;
        DomeSnapshot oldSnap = new DomeSnapshot();
        oldSnap.level = 6;
        oldSnap.flags = allFlags;
        Reads rold = Reads.get(new DataInputStream(new ByteArrayInputStream(oldBytes)));
        oldSnap.read(rold);
        rold.close();
        check(oldSnap.flags == 0 && oldSnap.level == 6 && !oldSnap.initialized() && oldSnap.segState.length == 0,
            "v3 snapshot version is rejected by v5 reader");

        DomeSnapshot raw = new DomeSnapshot();
        raw.level = 99; raw.upgradeTo = 99; raw.flags = 0xFF; raw.shapeId = 77;
        raw.arcStartStep = 9; raw.arcSpanSteps = 0; raw.fuelKind = 9;
        raw.templateHeat = 5000f; raw.coreHeatFrac = 2f; raw.coreHeatMult = 5f; raw.radiusTiles = 1f;
        raw.teamDomeLevels = -5; raw.coreLevel = 200; raw.domeLimit = 255;
        int rawN = raw.coveredCount();
        raw.segState = new int[rawN]; raw.segHp = new int[rawN]; raw.segProg = new int[rawN]; raw.segDelay = new int[rawN];
        raw.radiusTiles = 0f; // must sanitize to 1 tile on read
        byte[] rawBytes = writeSnapBytes(raw);
        DomeSnapshot clean = new DomeSnapshot();
        Reads rr = Reads.get(new DataInputStream(new ByteArrayInputStream(rawBytes)));
        clean.read(rr);
        rr.close();
        check(clean.level == 10 && clean.upgradeTo == 10 && clean.flags == 0xFF
                && clean.shapeId == ShieldShape.byId(77).id && clean.arcStartStep == 1 && clean.arcSpanSteps == 1
                && clean.fuelKind == 3 && clean.templateHeat == 1000f && clean.coreHeatFrac == 1f && clean.coreHeatMult == 2f
                && clean.radiusTiles == 1f && clean.teamDomeLevels == 0 && clean.coreLevel == 10 && clean.domeLimit == 255
                && clean.segState.length == rawN,
            "DomeSnapshot read sanitizes/clamps out-of-range values (radius 0->1, shape/arc/heat/etc.)");

        section("ShieldCore persistence: v1 heat, clamping, cached efficiency");
        bootWorld();
        placeMainRig();
        run(0.15f);
        ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
        check(core != null && ExoMod.shieldCore.newBuilding().version() == 1, "shield core version byte = 1");
        if(core != null){
            core.heat = 7500f;
            byte[] cb = writeCoreBytes(core);
            check(cb.length == 4, "core v1 write = 4 bytes (float heat): " + cb.length);
            ShieldCore.ShieldCoreBuild ccopy = ExoMod.shieldCore.new ShieldCoreBuild();
            Reads rc = Reads.get(new DataInputStream(new ByteArrayInputStream(cb)));
            ccopy.read(rc, (byte)1);
            rc.close();
            check(ccopy.heat == 7500f && Math.abs(ccopy.cachedHeatMult - ExoBalance.coreHeatEfficiency(0.75f)) < 1e-6f
                    && Math.abs(ccopy.cachedHeatMult - 1.3f) < 1e-6f,
                "core read restores heat=7500 with cached efficiency x1.3 (got x" + ccopy.cachedHeatMult + ")");
            ShieldCore.ShieldCoreBuild cover = ExoMod.shieldCore.new ShieldCoreBuild();
            Reads ro = Reads.get(new DataInputStream(new ByteArrayInputStream(writeFloatBytes(20000f))));
            cover.read(ro, (byte)1);
            ro.close();
            check(cover.heat == ExoBalance.CORE_HEAT_CAPACITY && cover.cachedHeatMult == 0f,
                "core read clamps heat 20000 -> 10000 and efficiency -> 0");
            ShieldCore.ShieldCoreBuild cnan = ExoMod.shieldCore.new ShieldCoreBuild();
            Reads rn = Reads.get(new DataInputStream(new ByteArrayInputStream(writeFloatBytes(Float.NaN))));
            cnan.read(rn, (byte)1);
            rn.close();
            check(cnan.heat == 0f && cnan.cachedHeatMult == 1f, "core read maps NaN heat to 0 with efficiency x1");
            ShieldCore.ShieldCoreBuild cn = ExoMod.shieldCore.new ShieldCoreBuild();
            Reads rn2 = Reads.get(new DataInputStream(new ByteArrayInputStream(writeFloatBytes(-50f))));
            cn.read(rn2, (byte)1);
            rn2.close();
            check(cn.heat == 0f && cn.cachedHeatMult == 1f, "core read clamps negative heat to 0");
            ShieldCore.ShieldCoreBuild cold = ExoMod.shieldCore.new ShieldCoreBuild();
            Reads r0 = Reads.get(new DataInputStream(new ByteArrayInputStream(new byte[0])));
            cold.read(r0, (byte)0);
            r0.close();
            check(cold.heat == 0f, "core revision 0 keeps default heat 0");
        }

        section("ShieldTemplateProjector v5 persistence: header + embedded dome snapshot marker");
        bootWorld();
        placeMainRig();
        clearRect(bx + 4, by + 2, 3, 2); // no projectors: nothing will start
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        core = coreAt(bx, by);
        setFuel(template, Items.thorium, 80);
        template.liquids.set(ExoMod.superCooledCryogen, 60f);
        template.applyConfig(ShieldShape.hexagon, 2, 6);
        run(0.15f);
        ShieldCluster c = cluster();
        check(template != null && template.version() == 5, "template block version = 5");
        check(c != null && c.initialized && c.online && c.shape == ShieldShape.hexagon && c.arcStartStep == 2 && c.arcSpanSteps == 6,
            "live cluster initialized with hexagon arc start=2 span=6");
        if(template == null || c == null) return;
        c.level = 2;
        c.upgradeTo = 3;
        fillSegs(c, 2);
        Segment hpSeg = cell(c, 0, 0);
        Segment brk = cell(c, -1, 1);
        Segment asm = cell(c, 1, 0);
        check(hpSeg != null && brk != null && asm != null, "template persistence fixture cells exist in hex L2 270° arc");
        if(hpSeg == null || brk == null || asm == null) return;
        hpSeg.hp = 40f;
        brk.hp = 0f;
        brk.broken = true;
        asm.assembling = true;
        asm.assemble = 0.4f;
        asm.impulseDelay = 1.25f;
        c.heat = 250f;
        c.recomputeStats();
        template.templateCharge = 1234.5;
        template.chargeTarget = 2000.0;
        template.totalTemplatePowerSpent = 5400.0;
        template.piecesInstalled = 216;

        DomeSnapshot exp = c.makeSnapshot();
        int segN = exp.segState.length;
        check(segN == 30, "hex L2 (R=80px) 270° arc has 30 covered dynamic cells (got " + segN + ")");
        byte[] tb = writeTemplateBytes(template);
        check(tb.length == 32 + 28 + 4 * segN && tb.length == 180,
            "template v5 write with initialized cluster = 32 header + (28 + 4*30) snapshot = 180 bytes: " + tb.length);
        check(tb[28] == ShieldShape.hexagon.id && tb[29] == 2 && tb[30] == 6 && tb[31] == DomeSnapshot.MARKER,
            "header tail: shape=" + (tb[28] & 0xFF) + " start=" + (tb[29] & 0xFF) + " span=" + (tb[30] & 0xFF) + " marker=" + (tb[31] & 0xFF));
        ShieldTemplateProjector.ShieldTemplateProjectorBuild tcopy = ExoMod.shieldTemplateProjector.new ShieldTemplateProjectorBuild();
        Reads rt = Reads.get(new DataInputStream(new ByteArrayInputStream(tb)));
        tcopy.read(rt, (byte)5);
        rt.close();
        check(tcopy.templateCharge == 1234.5 && tcopy.chargeTarget == 2000.0 && tcopy.totalTemplatePowerSpent == 5400.0
                && tcopy.piecesInstalled == 216,
            "template read restores charge/target/spent/pieces (charge=" + tcopy.templateCharge + " pieces=" + tcopy.piecesInstalled + ")");
        check(tcopy.shape == ShieldShape.hexagon && tcopy.arcStartStep == 2 && tcopy.arcSpanSteps == 6,
            "template read restores shape/arc");
        check(tcopy.syncedDome != null && tcopy.domeVersion == 1,
            "marker 0x45 loads dome snapshot and bumps domeVersion to 1 (ver=" + tcopy.domeVersion + ")");
        DomeSnapshot ds = tcopy.syncedDome;
        boolean dsHeadOk = ds != null && ds.level == exp.level && ds.upgradeTo == exp.upgradeTo && ds.flags == exp.flags
            && ds.shapeId == exp.shapeId && ds.arcStartStep == exp.arcStartStep && ds.arcSpanSteps == exp.arcSpanSteps
            && ds.fuelKind == exp.fuelKind && ds.templateHeat == exp.templateHeat && ds.coreHeatFrac == exp.coreHeatFrac
            && ds.coreHeatMult == exp.coreHeatMult && ds.radiusTiles == exp.radiusTiles && ds.teamDomeLevels == exp.teamDomeLevels
            && ds.coreLevel == exp.coreLevel && ds.domeLimit == exp.domeLimit && ds.segState.length == segN;
        int segMismatch = 0;
        if(ds != null && ds.segState.length == segN){
            for(int i = 0; i < segN; i++){
                if(ds.segState[i] != exp.segState[i] || ds.segHp[i] != exp.segHp[i]
                    || ds.segProg[i] != exp.segProg[i] || ds.segDelay[i] != exp.segDelay[i]) segMismatch++;
            }
        }
        check(dsHeadOk && segMismatch == 0 && Math.abs(ds.templateHeat - 250f) < 1e-4f,
            "embedded snapshot matches live cluster exactly (segMismatch=" + segMismatch + ", heat=" + (ds == null ? -1 : ds.templateHeat) + ")");
        tcopy.read(Reads.get(new DataInputStream(new ByteArrayInputStream(tb))), (byte)5);
        check(tcopy.domeVersion == 2, "reading again increments domeVersion to 2");

        ShieldTemplateProjector.ShieldTemplateProjectorBuild plain = ExoMod.shieldTemplateProjector.new ShieldTemplateProjectorBuild();
        plain.templateCharge = 50.0;
        plain.chargeTarget = 100.0;
        plain.totalTemplatePowerSpent = 25.0;
        plain.piecesInstalled = 1;
        plain.shape = ShieldShape.square;
        plain.arcStartStep = 1;
        plain.arcSpanSteps = 4;
        byte[] pb = writeTemplateBytes(plain);
        check(pb.length == 32 && pb[31] == 0,
            "template without initialized cluster writes 32-byte header with marker 0: " + pb.length + " marker=" + pb[31]);
        ShieldTemplateProjector.ShieldTemplateProjectorBuild pcopy = ExoMod.shieldTemplateProjector.new ShieldTemplateProjectorBuild();
        pcopy.read(Reads.get(new DataInputStream(new ByteArrayInputStream(pb))), (byte)5);
        check(pcopy.syncedDome == null && pcopy.domeVersion == 0 && pcopy.templateCharge == 50.0 && pcopy.chargeTarget == 100.0
                && pcopy.totalTemplatePowerSpent == 25.0 && pcopy.piecesInstalled == 1 && pcopy.shape == ShieldShape.square
                && pcopy.arcStartStep == 1 && pcopy.arcSpanSteps == 4,
            "template with marker 0: no snapshot, domeVersion stays 0, header intact");

        section("client snapshot apply: version bump applies DomeSnapshot to the reused cluster");
        DomeSnapshot ns = new DomeSnapshot();
        ns.level = 4;
        ns.upgradeTo = 5;
        ns.flags = DomeSnapshot.FLAG_INITIALIZED | DomeSnapshot.FLAG_ONLINE | DomeSnapshot.FLAG_SUPPORTED
            | DomeSnapshot.FLAG_CORE_POWERED | DomeSnapshot.FLAG_FUELED;
        ns.shape(ShieldShape.square);
        ns.arcStartStep = 0;
        ns.arcSpanSteps = 8;
        ns.fuelKind = ExoBalance.FUEL_KINETIC;
        ns.templateHeat = 321f;
        ns.coreHeatFrac = 0.7f;
        ns.coreHeatMult = 1.3f;
        ns.radiusTiles = 20f;
        ns.teamDomeLevels = 9;
        ns.coreLevel = 5;
        ns.domeLimit = 16;
        float sqRadius = 20f * ExoBalance.TILE;
        int dynN = ExoBalance.coveredCellCount(ShieldShape.square, sqRadius, 0, 8);
        check(dynN == 105, "square radius 20 tiles (160px) covers 105 dynamic cells (got " + dynN + ")");
        ns.segState = new int[dynN];
        ns.segHp = new int[dynN];
        ns.segProg = new int[dynN];
        ns.segDelay = new int[dynN];
        for(int i = 0; i < dynN; i++){
            ns.segState[i] = 4;
            ns.segHp[i] = 204;
            ns.segProg[i] = 0;
            ns.segDelay[i] = 0;
        }
        int brkIdx = snapshotCellIndex(ShieldShape.square, sqRadius, 0, 8, 2, 0);
        ns.segState[brkIdx] = 4 | 0x10;
        ns.segHp[brkIdx] = 0;
        int asmIdx = snapshotCellIndex(ShieldShape.square, sqRadius, 0, 8, -1, 0);
        ns.segState[asmIdx] = 4 | 0x20;
        ns.segHp[asmIdx] = 128;
        ns.segProg[asmIdx] = 128;
        ns.segDelay[asmIdx] = 20;
        int normIdx = snapshotCellIndex(ShieldShape.square, sqRadius, 0, 8, 3, 0);
        check(brkIdx == 54 && asmIdx == 51 && normIdx == 55,
            "square dynamic snapshot indices: broken (2,0)=" + brkIdx + " assembling (-1,0)=" + asmIdx + " normal (3,0)=" + normIdx);

        template.syncedDome = ns;
        template.domeVersion = 7;
        ExoShieldManager.tick(false, 0.05f, 3f);
        c = cluster();
        check(c != null && c.level == 4 && c.upgradeTo == 5 && c.initialized && c.online && c.supported && c.corePowered
                && c.fuelKind == ExoBalance.FUEL_KINETIC,
            "client applies snapshot: level=4 upgradeTo=5, initialized/online/supported/corePowered, kinetic fuel");
        check(c != null && c.shape == ShieldShape.square && c.arcStartStep == 0 && c.arcSpanSteps == 8
                && c.coveredCount == 105 && Math.abs(c.heat - 321f) < 1e-4f && Math.abs(c.coreHeatFrac - 0.7f) < 1e-5f
                && Math.abs(c.coreHeatMult - 1.3f) < 1e-5f && Math.abs(c.syncedRadiusTiles - 20f) < 1e-4f
                && c.teamDomeLevels == 9 && c.coreLevel == 5 && c.domeLimit == 16,
            "client cluster fields refreshed: square 360°, 105 cells, heat=321, core 70%/x1.3, radius=20 tiles, levels=9, core L5, limit 16");
        check(c != null && Math.abs(c.activeHpMult - 1.5f) < 1e-6f && Math.abs(c.activeRegenMult - 1.5f) < 1e-6f
                && c.appliedVersion == 7,
            "client derives kinetic multipliers x1.5/x1.5 and appliedVersion=7");
        if(c != null){
            Segment csB = c.segs[brkIdx];
            Segment csA = c.segs[asmIdx];
            Segment csN = c.segs[normIdx];
            float hp4 = ExoBalance.hp(4);
            check(csB.tierLevel == 4 && csB.broken && csB.hp == 0f && !csB.active() && csB.maxHp > 0f,
                "broken client segment restored: tier 4, broken, 0 HP");
            check(csA.tierLevel == 4 && csA.assembling && !csA.broken && Math.abs(csA.maxHp - hp4 * 1.5f) < 0.01f
                    && Math.abs(csA.hp - (128f / 255f) * csA.maxHp) < 0.05f
                    && Math.abs(csA.assemble - 128f / 255f) < 0.001f && Math.abs(csA.impulseDelay - 1.0f) < 0.001f
                    && csA.assemblyKind == Segment.KIND_DEPLOY,
                "assembling client segment restored: maxHp=" + csA.maxHp + " hpFrac=" + csA.hpFrac()
                    + " prog=" + csA.assemble + " delay=" + csA.impulseDelay);
            check(csN.tierLevel == 4 && csN.active() && Math.abs(csN.hpFrac() - 204f / 255f) < 0.003f,
                "normal client segment active at ~80% HP: " + csN.hpFrac());
            check(c.activeCount == 104 && c.brokenCount == 1 && c.assemblingCount == 1 && c.maxActiveTier == 4,
                "client stats recomputed: active=" + c.activeCount + " broken=" + c.brokenCount + " asm=" + c.assemblingCount + " maxTier=" + c.maxActiveTier);
        }
        c.heat = 123f;
        ExoShieldManager.tick(false, 0.05f, 3f);
        c = cluster();
        check(c != null && c.appliedVersion == 7 && c.level == 4 && Math.abs(c.heat - 123f) < 1e-4f,
            "same domeVersion is not re-applied (local heat 123 kept, level stays 4)");
        ns.level = 5;
        ns.templateHeat = 55f;
        ns.radiusTiles = 25f;
        template.domeVersion = 8;
        ExoShieldManager.tick(false, 0.05f, 3f);
        c = cluster();
        check(c != null && c.appliedVersion == 8 && c.level == 5 && Math.abs(c.heat - 55f) < 1e-4f
                && Math.abs(c.syncedRadiusTiles - 25f) < 1e-4f && Math.abs(c.radiusPx() - 200f) < 0.01f
                && c.coveredCount == 149,
            "bumped domeVersion 8 applies new snapshot: level 5, heat 55, radius 25 tiles/200px, 149 square cells");

        section("template config apply (shape/arc) updates the live cluster immediately");
        check(template.cluster == c, "template is bound to the live cluster");
        template.applyConfig(ShieldShape.hexagon, 1, 2);
        check(template.shape == ShieldShape.hexagon && template.arcStartStep == 1 && template.arcSpanSteps == 2,
            "template.applyConfig sets hexagon start=1 span=2");
        check(c != null && c.shape == ShieldShape.hexagon && c.arcStartStep == 1 && c.arcSpanSteps == 2
                && c.coveredCount == 52,
            "cluster switched immediately: hexagon 90° arc at L5 = 52 covered 2x2 cells (covered=" + (c == null ? -1 : c.coveredCount) + ")");
        if(c != null){
            check(c.gridIndex(2, 0) == -1 && c.cellIndexAt(c.x + 2 * ExoBalance.CELL_PX, c.y) == -1,
                "cell (2,0) outside the new 90° arc is removed from the grid");
            Segment kept = cell(c, 0, 0);
            Segment fresh = cell(c, 0, 7);
            check(kept != null && kept.tierLevel == 4 && kept.active(),
                "covered cell (0,0) keeps its tier-4 active state across rebuild");
            check(fresh != null && fresh.tierLevel == 0 && !fresh.active() && fresh.broken,
                "newly included hex cell (0,7) starts fresh/empty");
        }
        template.configured(null, ShieldTemplateProjector.ShieldTemplateProjectorBuild.encodeConfig(ShieldShape.circle.id, 0, 8));
        c = cluster();
        check(template.shape == ShieldShape.circle && template.arcStartStep == 0 && template.arcSpanSteps == 8
                && c != null && c.shape == ShieldShape.circle && c.arcStartStep == 0 && c.arcSpanSteps == 8 && c.coveredCount == 211,
            "encoded config restores circle 360° / 211 covered cells at L5 radius 200px");
        if(c != null){
            Segment recreated = cell(c, 2, 0);
            check(recreated != null && recreated.tierLevel == 0 && !recreated.active() && recreated.broken,
                "cell (2,0) removed by the hex arc is recreated fresh when the full circle returns");
        }
        template.configured(null, "square");
        c = cluster();
        check(template.shape == ShieldShape.square && template.arcStartStep == 0 && template.arcSpanSteps == 8
                && c != null && c.shape == ShieldShape.square && c.coveredCount == 149,
            "string config 'square' switches shape and preserves full arc on template and cluster (149 cells)");

        section("one core per team: canonical core = lowest tile key, fallback when removed");
        bootWorld();
        clearRect(bx - 24, by - 16, 56, 36);
        world.tile(bx, by).setBlock(ExoMod.shieldCore, TEAM, 0);
        world.tile(bx + 12, by).setBlock(ExoMod.shieldCore, TEAM, 0);
        step(DT);
        ShieldCore.ShieldCoreBuild core1 = coreAt(bx, by);
        ShieldCore.ShieldCoreBuild core2 = coreAt(bx + 12, by);
        ExoShieldManager.TeamCore tc = ExoShieldManager.teamCore(TEAM);
        check(core1 != null && core2 != null && core1 != core2, "two team cores placed directly for fallback test");
        check(tc != null && tc.core == core1 && tc.coreLevel == 1 && tc.domeLimit == 8,
            "canonical core is the lowest tile key (core1)");
        check(!ExoMod.shieldCore.canPlaceOn(world.tile(bx - 8, by), TEAM, 0)
                && ExoMod.shieldCore.canPlaceOn(world.tile(bx - 8, by), ENEMY, 0),
            "canPlaceOn rejects a second TEAM core but allows another team");

        world.tile(bx - 4, by - 2).setBlock(ExoMod.shieldCoreExtension, TEAM, 0);
        world.tile(bx + 16, by - 2).setBlock(ExoMod.shieldCoreExtension, TEAM, 0);
        step(DT);
        tc = ExoShieldManager.teamCore(TEAM);
        check(tc != null && tc.core == core1 && tc.extensionCount == 1 && tc.coreLevel == 2 && tc.domeLimit == 10,
            "only extensions connected to the canonical core count (1 -> level 2, limit 10)");

        world.tile(bx, by).setBlock(Blocks.air, Team.derelict, 0);
        step(DT);
        tc = ExoShieldManager.teamCore(TEAM);
        check(coreAt(bx, by) == null, "canonical core removed by setting its anchor tile to air");
        check(tc != null && tc.core == core2 && tc.extensionCount == 1 && tc.coreLevel == 2 && tc.domeLimit == 10,
            "remaining core becomes canonical and counts its own extension chain (level 2, limit 10)");
        check(!ExoMod.shieldCore.canPlaceOn(world.tile(bx, by), TEAM, 0), "second core still rejected while core2 exists");

        world.tile(bx + 12, by).setBlock(Blocks.air, Team.derelict, 0);
        step(DT);
        check(ExoShieldManager.teamCore(TEAM) == null && coreAt(bx + 12, by) == null
                && ExoMod.shieldCore.canPlaceOn(world.tile(bx, by), TEAM, 0),
            "after removing the last core the team has no core and may place a new one");
    }

    static float totalHp(ShieldCluster c){
        float s = 0f;
        for(Segment seg : c.segs) s += seg.hp;
        return s;
    }

    static void testRealWeaponInterception(){
        section("real weapons: Foreshadow/Fuse/Lancer/Meltdown and explosive bullets intercepted at shell");
        int wrappedAmmo = 0;
        for(Block blk : content.blocks()){
            if(blk instanceof ItemTurret t){
                for(BulletType bt : t.ammoTypes.values()){
                    if(bt.getClass().getName().contains("ExoInterceptor")) wrappedAmmo++;
                }
            }
        }
        check(wrappedAmmo > 0, "ItemTurret ammo maps are wrapped (wrapped ammo types=" + wrappedAmmo + ")");

        bootWorld();
        placeMainRig();
        clearRect(bx + 4, by + 2, 3, 2); // isolate the dome from projectors
        autoFeedCharge = false;
        autoFeedCoolant = false;
        autoFuel = null;
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
        setFuel(template, Items.thorium, 80);
        template.liquids.set(ExoMod.superCooledCryogen, 60f);
        run(0.15f);
        ShieldCluster c = cluster();
        check(c != null && c.initialized && c.online, "dome online for real-weapon interception");
        if(c == null) return;
        float cx = c.x, cy = c.y;

        // Ненаправленный урон (без точки контакта): только подсветка купола, без частиц.
        // Прямой удар с координатами — полная светящаяся анимация + частицы.
        fillSegs(c, 1);
        int ndIdx = c.cellIndexAt(cx + 3f, cy + 2f);
        if(ndIdx < 0) ndIdx = 0;
        Segment ndSeg = c.segs[ndIdx];
        float ndHp0 = ndSeg.hp;
        int ndSparks0 = ExoFx.sparkCount;
        c.damageSegment(ndIdx, 5f);
        check(ndHp0 - ndSeg.hp > 4.9f && ExoFx.sparkCount == ndSparks0,
            "non-directional shield damage lights the dome without any particles (sparks +" + (ExoFx.sparkCount - ndSparks0) + ")");
        float dirHp0 = ndSeg.hp;
        c.damageSegment(ndIdx, 5f, cx + 3f, cy + 2f);
        check(dirHp0 - ndSeg.hp > 4.9f && ExoFx.sparkCount - ndSparks0 >= 12,
            "direct shield hit at a contact point runs the glowing hit animation + particles (sparks +" + (ExoFx.sparkCount - ndSparks0) + ")");

        // --- Foreshadow (RailBulletType) ---
        BulletType rail = ((ItemTurret)Blocks.foreshadow).ammoTypes.values().toSeq().first();
        check(rail instanceof RailBulletType && rail.getClass().getName().contains("ExoInterceptor"),
            "Foreshadow rail ammo is wrapped: " + rail.getClass().getSimpleName());
        fillSegs(c, 1);
        c.recentDamage = 0f;
        Bullet br = rail.create(null, ENEMY, cx + 100f, cy, 180f);
        boolean railNeutral = br == null || br.hit || br.absorbed || !br.isAdded();
        // Запущенный штатный RailBulletType.init с обрезанной длиной оставляет трейл/вспышку
        // от дула до кромки щита: fdata > 0 и меньше полной длины луча (не 500).
        float railFull = ((RailBulletType)rail).length;
        boolean railVisible = br != null && br.fdata > 1f && br.fdata < railFull - 1f;
        check(railNeutral && railVisible && c.recentDamage > 100f,
            "Foreshadow rail is intercepted at the shell, neutralized, and its trail stays visible clipped at the shell (dmg="
                + c.recentDamage + ", clip=" + (br == null ? -1 : br.fdata) + "/" + railFull + ")");
        if(br != null && br.isAdded()) br.remove();

        // --- Fuse (ShrapnelBulletType) ---
        BulletType shrap = ((ItemTurret)Blocks.fuse).ammoTypes.values().toSeq().first();
        check(shrap instanceof ShrapnelBulletType && shrap.getClass().getName().contains("ExoInterceptor"),
            "Fuse shrapnel ammo is wrapped: " + shrap.getClass().getSimpleName());
        fillSegs(c, 1);
        c.recentDamage = 0f;
        Bullet bs = shrap.create(null, ENEMY, cx + 60f, cy, 180f);
        boolean shrapNeutral = bs == null || bs.hit || bs.absorbed || !bs.isAdded();
        check(shrapNeutral && c.recentDamage > 1f,
            "Fuse shrapnel shot is intercepted at the shell and neutralized (dmg=" + c.recentDamage + ")");
        if(bs != null && bs.isAdded()) bs.remove();

        // --- Lancer (LaserBulletType) ---
        BulletType lance = ((PowerTurret)Blocks.lancer).shootType;
        check(lance.getClass().getName().contains("ExoInterceptor"), "Lancer laser type is wrapped");
        fillSegs(c, 1);
        c.recentDamage = 0f;
        int sparksBeforeLance = ExoFx.sparkCount;
        Bullet bl = lance.create(null, ENEMY, cx + 60f, cy, 180f);
        boolean lanceKept = bl != null && bl.isAdded() && !bl.absorbed && bl.hit
            && bl.fdata > 5f && bl.fdata < ((LaserBulletType)lance).length * 0.5f;
        check(lanceKept && c.recentDamage > 10f,
            "Lancer shot is intercepted at the shell and its beam stays visible clipped there (dmg=" + c.recentDamage
                + ", clip=" + (bl == null ? -1 : bl.fdata) + ")");
        check(ExoFx.sparkCount - sparksBeforeLance >= 12,
            "shield damage spawns more hit particles (sparks +" + (ExoFx.sparkCount - sparksBeforeLance) + ")");
        if(bl != null && bl.isAdded()) bl.remove();

        // --- Meltdown (continuous laser) ---
        BulletType melt = ((PowerTurret)Blocks.meltdown).shootType;
        check(melt.getClass().getName().contains("ExoInterceptor"), "Meltdown laser type is wrapped");
        fillSegs(c, 1);
        c.recentDamage = 0f;
        Bullet bm = melt.create(null, ENEMY, cx + 60f, cy, 180f);
        for(int i = 0; i < 6; i++) step(DT);
        check(bm != null && c.recentDamage > 1f && bm.fdata >= 0f,
            "Meltdown beam is stopped at the shell and damages the dome (dmg=" + c.recentDamage + ", clip=" + (bm == null ? -1 : bm.fdata) + ")");
        if(bm != null && bm.isAdded()) bm.remove();

        // --- Explosive plain bullet: detonates at shield, splash absorbed, interior untouched ---
        // Контейнер в свободном месте внутри купола (сверху справа от 4x4 шаблона, не задевая его и ядро).
        Tile innerTile = world.tile(bx + 1, by - 8);
        innerTile.setBlock(Blocks.container, TEAM, 0);
        Building innerBuild = innerTile.build;
        float innerHp0 = innerBuild == null ? -1f : innerBuild.health;
        BasicBulletType boom = new BasicBulletType(4f, 12f);
        boom.splashDamage = 80f;
        boom.splashDamageRadius = 60f;
        boom.lifetime = 60f;
        fillSegs(c, 1);
        c.recentDamage = 0f;
        Bullet bb = boom.create(null, ENEMY, cx + 55f, cy, 180f);
        float boomDmg = 0f;
        for(int i = 0; i < 8 && bb.isAdded() && !bb.hit && !bb.absorbed; i++){
            step(DT);
            boomDmg = Math.max(boomDmg, c.recentDamage);
        }
        check(bb.absorbed && bb.hit && boomDmg > 40f,
            "explosive projectile detonates on the shield and is removed (dmg=" + boomDmg + ")");
        check(innerBuild != null && innerHp0 > 0f && innerBuild.health == innerHp0,
            "explosion splash is absorbed by the dome: interior building untouched (" + (innerBuild == null ? -1f : innerBuild.health) + "/" + innerHp0 + ")");
        if(bb.isAdded()) bb.remove();
    }

    static void testConstructionAndCooldown(){
        section("under-construction shield: hittable at 10% HP, rebuild cooldown blocks restart");
        bootWorld();
        placeMainRig();
        ShieldTemplateProjector.ShieldTemplateProjectorBuild template = templateAt(bx - 1, by - 5);
        ShieldCluster c = null;
        Segment asm = null;
        for(int i = 0; i < 20 && asm == null; i++){
            step(DT);
            c = cluster();
            if(c != null){
                for(Segment s : c.segs){
                    if(s.assembling){
                        asm = s;
                        break;
                    }
                }
            }
        }
        check(asm != null && c != null && asm.constructing() && asm.hittable(),
            "assembling empty segment is constructing and targetable");
        if(asm != null && c != null){
            float frac = asm.hp / asm.maxHp;
            check(Math.abs(frac - 0.10f) < 0.015f, "constructing segment has 10% HP: " + (frac * 100f) + "%");
            // Центр крайней частичной ячейки может лежать вне круга, поэтому ищем точку
            // внутри купола, принадлежащую именно этой строящейся ячейке, и стреляем снаружи.
            float sx = c.segmentX(asm), sy = c.segmentY(asm);
            float px = Float.NaN, py = Float.NaN;
            for(int k = 40; k >= 1; k--){
                float t = k / 40f;
                float tx = c.x + (sx - c.x) * t, ty = c.y + (sy - c.y) * t;
                if(c.cellIndexAt(tx, ty) == asm.index){ px = tx; py = ty; break; }
            }
            boolean found = !Float.isNaN(px);
            float rdx = sx - c.x, rdy = sy - c.y;
            float rl = (float)Math.sqrt(rdx * rdx + rdy * rdy);
            rdx = rl > 1e-3f ? rdx / rl : 1f;
            rdy = rl > 1e-3f ? rdy / rl : 0f;
            float startX = c.x + rdx * (c.radiusPx() + 30f), startY = c.y + rdy * (c.radiusPx() + 30f);
            boolean ray = found && ExoInterceptor.rayPick(ENEMY, startX, startY, px, py);
            check(ray, "rayPick hits a constructing segment");
            float hpBefore = asm.hp;
            boolean hit = found && instantHit(startX, startY, px, py, hpBefore * 0.4f);
            check(hit && Math.abs(asm.hp - hpBefore * 0.6f) < 0.05f && asm.assembling && asm.constructing() && asm.hittable(),
                "constructing segment takes damage and keeps building: hp=" + asm.hp + "/" + asm.maxHp);
            c.damageSegment(asm.index, 9999f, sx, sy);
            check(asm.broken && !asm.hittable() && !asm.active() && !asm.assembling
                    && asm.rebuildTimer > 0.9f && asm.rebuildTimer <= 1.0001f,
                "destroying constructing segment breaks it and sets L1 rebuild cooldown: " + asm.rebuildTimer + "s");
        }

        c = cluster();
        if(c != null){
            fillSegs(c, 1);
            ShieldCore.ShieldCoreBuild core = coreAt(bx, by);
            if(core != null) core.heat = 0f;
            Segment b = cell(c, 1, 0);
            c.damageSegment(b.index, 99999f, c.x + 36f, c.y);
            check(b.broken && Math.abs(b.rebuildTimer - 1.0f) < 1e-4f, "broken active L1 cell gets 1.0s rebuild cooldown: " + b.rebuildTimer);
            run(0.5f);
            c = cluster();
            b = c == null ? null : cell(c, 1, 0);
            check(c != null && b != null && b.broken && !b.assembling && b.rebuildTimer > 0.2f,
                "repair does not start during cooldown: timer=" + (b == null ? -1 : b.rebuildTimer) + "s, assembling=" + (b != null && b.assembling));
            boolean started = false;
            for(int i = 0; i < 80 && !started; i++){
                step(DT);
                c = cluster();
                Segment cur = c == null ? null : cell(c, 1, 0);
                if(cur != null && cur.assembling && cur.broken) started = true;
            }
            check(started, "after cooldown expires the broken cell starts repairing");

            // Завершение ремонта НЕ должно запускать анимацию удара/искры:
            // ячейка проявляется и затем мягко пульсирует регенерацией.
            if(started && c != null){
                Segment rep = cell(c, 1, 0);
                if(rep != null && rep.assembling){
                    rep.impulseDelay = 0f;
                    rep.assemblyTime = 0.05f;
                    rep.assemble = 0.999f;
                    ExoRenderer.reset();
                    int sparksBeforeRepair = ExoFx.sparkCount;
                    step(DT);
                    boolean anyFull = false;
                    try{
                        var fAge = ExoRenderer.class.getDeclaredField("hitAge");
                        var fFull = ExoRenderer.class.getDeclaredField("hitFull");
                        fAge.setAccessible(true); fFull.setAccessible(true);
                        float[] ages = (float[])fAge.get(null);
                        boolean[] full = (boolean[])fFull.get(null);
                        for(int i = 0; i < ExoRenderer.MAX_HITS; i++) if(ages[i] > 0f && full[i]) anyFull = true;
                    }catch(Throwable ignored){
                    }
                    check(rep.active() && ExoFx.sparkCount == sparksBeforeRepair && !anyFull,
                        "completed repair uses soft appearance/regeneration pulse, not the damage hit animation or sparks (sparks +"
                            + (ExoFx.sparkCount - sparksBeforeRepair) + ", fullHit=" + anyFull + ")");
                    ExoRenderer.reset();
                }
            }

            fillSegs(c, 2);
            Segment b2 = cell(c, 0, 0);
            c.damageSegment(b2.index, 99999f);
            check(b2.broken && Math.abs(b2.rebuildTimer - 0.9f) < 1e-4f, "broken L2 cell gets 0.9s rebuild cooldown: " + b2.rebuildTimer);
        }
    }

    // __APPEND_TESTS__
}
