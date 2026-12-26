package exogenesis.shield;

import arc.math.Angles;
import arc.math.Mathf;
import arc.math.geom.Position;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Log;
import exogenesis.ExoBalance;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import mindustry.Vars;
import mindustry.ctype.Content;
import mindustry.entities.Damage;
import mindustry.entities.Effect;
import mindustry.entities.bullet.BulletType;
import mindustry.entities.bullet.ContinuousBulletType;
import mindustry.entities.bullet.ContinuousFlameBulletType;
import mindustry.entities.bullet.ContinuousLaserBulletType;
import mindustry.entities.bullet.ExplosionBulletType;
import mindustry.entities.bullet.LaserBulletType;
import mindustry.entities.bullet.LightningBulletType;
import mindustry.entities.bullet.PointBulletType;
import mindustry.entities.bullet.PointLaserBulletType;
import mindustry.entities.bullet.RailBulletType;
import mindustry.entities.bullet.SapBulletType;
import mindustry.entities.bullet.ShrapnelBulletType;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Bullet;
import mindustry.gen.Groups;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.world.Block;
import mindustry.world.blocks.defense.turrets.ContinuousLiquidTurret;
import mindustry.world.blocks.defense.turrets.ContinuousTurret;
import mindustry.world.blocks.defense.turrets.ItemTurret;
import mindustry.world.blocks.defense.turrets.LiquidTurret;
import mindustry.world.blocks.defense.turrets.PayloadAmmoTurret;
import mindustry.world.blocks.defense.turrets.PowerTurret;

/**
 * Перехватчик снарядов/лучей/взрывов щитом купола.
 * Пули оборачиваются в подклассы BulletType, которые проверяют пересечение
 * с активными сегментами щита и поглощают урон.
 */
public final class ExoInterceptor{
    private static final float[] cuts = new float[64];
    private static final int HIT_NONE = 0;

    private static ShieldCluster hitCluster;
    private static int hitIndex = -1;
    private static float hitX;
    private static float hitY;
    private static float hitT;

    private static boolean installed = false;
    private static final IdentityHashMap<BulletType, BulletType> wrapCache = new IdentityHashMap<>();

    private ExoInterceptor(){}

    /**
     * Находит первое активное пересечение отрезка (px,py)+(dx,dy)*t, t in [0,1]
     * с оболочкой купола. Если len2 ~ 0 — проверяет точку внутри сферы.
     */
    private static float shapeF(ShieldCluster cluster, float rx, float ry, float radius){
        return cluster.shape.normalizedRadius(rx, ry, radius) - 1f;
    }

    /** Точка пересечения f(t)=0 на отрезке [t0,t1] (f(t0)>0, f(t1)<=0). */
    private static float bisectEntry(ShieldCluster cluster, float rx, float ry, float dx, float dy, float radius, float t0, float t1){
        float lo = t0, hi = t1;
        for(int i = 0; i < 22; i++){
            float mid = (lo + hi) * 0.5f;
            if(shapeF(cluster, rx + dx * mid, ry + dy * mid, radius) > 0f) lo = mid;
            else hi = mid;
        }
        return (lo + hi) * 0.5f;
    }

    private static float bisectExit(ShieldCluster cluster, float rx, float ry, float dx, float dy, float radius, float t0, float t1){
        float lo = t0, hi = t1;
        for(int i = 0; i < 22; i++){
            float mid = (lo + hi) * 0.5f;
            if(shapeF(cluster, rx + dx * mid, ry + dy * mid, radius) <= 0f) lo = mid;
            else hi = mid;
        }
        return (lo + hi) * 0.5f;
    }

    private static boolean pickInCluster(ShieldCluster cluster, float px, float py, float dx, float dy, float len2){
        float radius = cluster.radiusPx();
        if(radius <= 0.01f) return false;

        float rx = px - cluster.x;
        float ry = py - cluster.y;

        if(len2 < 1e-5f){
            if(shapeF(cluster, rx, ry, radius) > 0f) return false;
            int idx = cluster.cellIndexAt(px, py);
            if(idx < 0 || !cluster.segs[idx].hittable()) return false;
            hitIndex = idx;
            hitX = px;
            hitY = py;
            hitT = 0f;
            return true;
        }

        // Ищем вход/выход луча через радиальную границу формы (учитывает круг, шестиугольник и квадрат).
        float tEnter = -1f, tExit = -1f;
        float prevT = 0f;
        float prevF = shapeF(cluster, rx, ry, radius);
        int samples = 32;
        for(int i = 1; i <= samples; i++){
            float t = i / (float)samples;
            float f = shapeF(cluster, rx + dx * t, ry + dy * t, radius);
            if(tEnter < 0f && prevF > 0f && f <= 0f) tEnter = bisectEntry(cluster, rx, ry, dx, dy, radius, prevT, t);
            if(tExit < 0f && prevF <= 0f && f > 0f) tExit = bisectExit(cluster, rx, ry, dx, dy, radius, prevT, t);
            prevT = t;
            prevF = f;
        }
        if(tEnter < 0f){
            if(prevF <= 0f) tEnter = 0f;
            else return false;
        }
        if(tExit < 0f) tExit = 1f;
        if(tExit <= tEnter + 1e-7f) return false;

        // Идём вдоль отрезка внутри формы, проверяя гексагональные ячейки сетки.
        float totalLen = (float)Math.sqrt(len2) * (tExit - tEnter);
        float stepLen = Math.max(0.75f, ExoBalance.CELL_PX * 0.22f);
        int steps = Math.min(640, Math.max(4, (int)(totalLen / stepLen) + 2));
        int lastIdx = -1;
        for(int i = 0; i <= steps; i++){
            float tt = (i == steps) ? (tExit - 1e-6f) : (tEnter + (tExit - tEnter) * i / (float)steps);
            float wx = px + dx * tt;
            float wy = py + dy * tt;
            int idx = cluster.cellIndexAt(wx, wy);
            if(idx < 0 || idx == lastIdx) continue;
            lastIdx = idx;
            if(cluster.segs[idx].hittable()){
                hitIndex = idx;
                hitX = wx;
                hitY = wy;
                hitT = tt;
                return true;
            }
        }
        return false;
    }

    /** Пускает луч из (x1,y1) в (x2,y2) и ищет ближайший вражеский онлайн-щит. */
    public static boolean rayPick(Team team, float x1, float y1, float x2, float y2){
        if(Vars.net.client()) return false;
        Seq<ShieldCluster> list = ExoShieldManager.clusters;
        if(list.size == 0) return false;

        float dx = x2 - x1;
        float dy = y2 - y1;
        float len2 = dx * dx + dy * dy;

        ShieldCluster best = null;
        int bestIdx = -1;
        float bestT = Float.MAX_VALUE;
        float bestX = 0f, bestY = 0f;

        for(int i = 0; i < list.size; i++){
            ShieldCluster c = list.get(i);
            if(c == null || !c.isOnlineForIntercept()) continue;
            if(team != null && c.team == team) continue;
            if(!pickInCluster(c, x1, y1, dx, dy, len2)) continue;
            if(!(hitT < bestT)) continue;
            bestT = hitT;
            best = c;
            bestIdx = hitIndex;
            bestX = hitX;
            bestY = hitY;
            if(bestT <= 0f) break;
        }

        if(best == null) return false;
        hitCluster = best;
        hitIndex = bestIdx;
        hitX = bestX;
        hitY = bestY;
        hitT = bestT;
        return true;
    }

    private static float applyShieldDamage(ShieldCluster cluster, int idx, float damage){
        return applyShieldDamage(cluster, idx, damage, hitX, hitY);
    }

    private static float applyShieldDamage(ShieldCluster cluster, int idx, float damage, float hx, float hy){
        if(cluster == null || idx < 0 || idx >= cluster.segs.length) return 0f;
        return cluster.damageSegment(idx, Math.max(0f, damage), hx, hy);
    }

    private static void neutralizeInstant(Bullet bullet){
        bullet.hit = true;
        bullet.absorbed = true;
        bullet.frags = Math.max(bullet.frags, 1);
        if(bullet.vel != null) bullet.vel.setZero();
        bullet.keepAlive = false;
        bullet.time = bullet.lifetime + 1f;
    }

    static boolean tryInstantAngle(Team team, float x, float y, float rotation, float length, float damage, boolean laser){
        if(length <= 0f) return false;
        float ex = x + Angles.trnsx(rotation, length);
        float ey = y + Angles.trnsy(rotation, length);
        return tryInstantSegment(team, x, y, ex, ey, damage, laser);
    }

    static boolean tryInstantSegment(Team team, float x1, float y1, float x2, float y2, float damage, boolean laser){
        if(!rayPick(team, x1, y1, x2, y2)) return false;
        applyShieldDamage(hitCluster, hitIndex, damage);
        // Визуальный эффект перехвата (только визуал, урон уже применён выше).
        // Радиус по формуле урона: 4..10 тайлов (32..80 px), потолок — 10 тайлов.
        float size = hitFlashSizeFor(hitCluster, hitIndex, damage);
        if(laser) ExoFx.interceptLaser(hitX, hitY, size, hitCluster.team.color);
        else ExoFx.intercept(hitX, hitY, size, hitCluster.team.color, false);
        return true;
    }

    /** Радиус мягкой вспышки перехвата (px мира) по доле урона от maxHp сегмента: 32..80 px (4..10 тайлов). */
    private static float hitFlashSizeFor(ShieldCluster cluster, int idx, float damage){
        if(cluster == null || idx < 0 || idx >= cluster.segs.length) return exogenesis.render.ExoRenderer.HIT_RADIUS_MIN_PX;
        float maxHp = cluster.segs[idx].maxHp;
        return exogenesis.render.ExoRenderer.hitRadiusPx(maxHp > 0f ? damage / maxHp : 1f);
    }

    /**
     * Взрыв снаряда ровно в точке попадания в щит: splash-урон гасится сегментами щита
     * (как обычный взрыв по щиту), не проходя внутрь купола.
     */
    private static void detonateAtShield(Bullet bullet, float hx, float hy){
        if(bullet == null || bullet.type == null) return;
        BulletType type = bullet.type;
        if(type.splashDamage <= 0f || type.splashDamageRadius <= 0f) return;
        float splash = type.splashDamage * bullet.damageMultiplier();
        if(splash <= 0f) return;
        if(absorbBlast(bullet.team, hx, hy, type.splashDamageRadius, splash)) return;
        boolean hadAbsorbed = bullet.absorbed;
        bullet.absorbed = false;
        try{
            type.createSplashDamage(bullet, hx, hy);
        }catch(Throwable ignored){
        }finally{
            bullet.absorbed = hadAbsorbed;
        }
    }

    /** Обратная совместимость: старый 6-параметрический вызов (не лазер). */
    static boolean tryInstantSegment(Team team, float x1, float y1, float x2, float y2, float damage){
        return tryInstantSegment(team, x1, y1, x2, y2, damage, false);
    }

    static boolean tryContinuousLine(Bullet bullet, ContinuousBulletType type){
        if(type == null || Vars.net.client()) return false;
        float len = type.currentLength(bullet);
        if(len <= 0f){
            bullet.fdata = -1f;
            return false;
        }
        float ex = bullet.x + Angles.trnsx(bullet.rotation(), len);
        float ey = bullet.y + Angles.trnsy(bullet.rotation(), len);
        if(!rayPick(bullet.team, bullet.x, bullet.y, ex, ey)){
            bullet.fdata = -1f;
            return false;
        }
        float dmg = bullet.damage;
        if(type.timescaleDamage && bullet.owner instanceof Building b){
            dmg *= b.timeScale();
        }
        applyShieldDamage(hitCluster, hitIndex, dmg, hitX, hitY);
        // Луч останавливается на щите: сохраняем дистанцию для обрезки отрисовки.
        bullet.fdata = Math.max(0f, Mathf.dst(bullet.x, bullet.y, hitX, hitY));
        // Визуальный эффект перехвата лазера.
        float size = Math.max(6f, dmg * 1.5f);
        ExoFx.interceptLaser(hitX, hitY, size, hitCluster.team.color);
        return true;
    }

    static boolean tryPointLaser(Bullet bullet, PointLaserBulletType type){
        if(type == null || Vars.net.client()) return false;
        if(!rayPick(bullet.team, bullet.x, bullet.y, bullet.aimX, bullet.aimY)){
            bullet.fdata = -1f;
            return false;
        }
        applyShieldDamage(hitCluster, hitIndex, bullet.damage, hitX, hitY);
        bullet.fdata = Math.max(0f, Mathf.dst(bullet.x, bullet.y, hitX, hitY));
        // Визуальный эффект перехвата точечного лазера.
        float size = Math.max(6f, bullet.damage * 1.5f);
        ExoFx.interceptLaser(hitX, hitY, size, hitCluster.team.color);
        return true;
    }

    /** Взрыв внутри купола: гасится внешним кольцом в секторе точки взрыва (любой онлайн-купол команды). */
    public static boolean absorbExplosionTeam(Team team, float x, float y, float radius){
        Seq<ShieldCluster> list = ExoShieldManager.clusters;
        boolean any = false;
        for(int i = 0; i < list.size; i++){
            ShieldCluster c = list.get(i);
            if(c == null || c.team != team) continue;
            if(absorbExplosion(c, x, y, radius)) any = true;
        }
        return any;
    }

    /** Взрыв внутри купола: гасится самой внешней покрытой ячейкой на луче от центра через точку взрыва. */
    public static boolean absorbExplosion(ShieldCluster cluster, float x, float y, float radius){
        if(cluster == null || !cluster.isOnlineForIntercept() || radius <= 0f) return false;
        float cr = cluster.radiusPx();
        if(cr <= 0.01f) return false;

        float dx = x - cluster.x;
        float dy = y - cluster.y;
        float d2 = dx * dx + dy * dy;
        if(d2 >= cr * cr) return false;
        float ang = d2 < 1e-4f ? 0f : (float)Math.atan2(dy, dx);
        float boundary = cluster.shape.boundaryRadius(ang, cr);
        float dist = (float)Math.sqrt(d2);
        if(dist >= boundary) return false;
        // Точка взрыва должна лежать в покрытой ячейке (учитывает форму, дугу и центр).
        if(cluster.cellIndexAt(x, y) < 0) return false;

        float ux = dist < 0.001f ? 1f : dx / dist;
        float uy = dist < 0.001f ? 0f : dy / dist;
        int idx = -1;
        float step = Math.max(0.75f, ExoBalance.CELL_PX * 0.25f);
        for(float r = Math.max(0f, boundary - 0.5f); ; r -= step){
            float rr = Math.max(0f, r);
            idx = cluster.cellIndexAt(cluster.x + ux * rr, cluster.y + uy * rr);
            if(idx >= 0 || rr <= 0f) break;
        }
        if(idx < 0 || !cluster.segs[idx].hittable()) return false;

        // Взрыв — ненаправленный урон: только мягкая подсветка задетых ячеек купола, без частиц.
        float dealt = cluster.damageSegment(idx, radius);
        if(dealt > 0f){
            cluster.recomputeStats();
            return true;
        }
        return false;
    }

    private static float blastReach(ShieldCluster c){
        return Math.max(8f, c.radiusPx() * 0.15f);
    }

    private static int blastHitCount(ShieldCluster c, float x, float y, float radius){
        float cr = c.radiusPx();
        float rr = radius + blastReach(c);
        float rr2 = rr * rr;
        if(Mathf.dst2(x, y, c.x, c.y) > (cr + rr) * (cr + rr)) return 0;
        int count = 0;
        for(Segment s : c.segs){
            if(!s.hittable()) continue;
            float sx = c.segmentX(s), sy = c.segmentY(s);
            if(Mathf.dst2(x, y, sx, sy) <= rr2) count++;
        }
        return count;
    }

    private static float blastApply(ShieldCluster c, float x, float y, float radius, float perSeg){
        float cr = c.radiusPx();
        float rr = radius + blastReach(c);
        float rr2 = rr * rr;
        if(Mathf.dst2(x, y, c.x, c.y) > (cr + rr) * (cr + rr)) return 0f;
        float local = 0f;
        for(int idx = 0; idx < c.segs.length; idx++){
            Segment s = c.segs[idx];
            if(!s.hittable()) continue;
            float sx = c.segmentX(s), sy = c.segmentY(s);
            if(Mathf.dst2(x, y, sx, sy) > rr2) continue;
            // Splash-урон распределяется по площади (не направленный удар): ячейки
            // только подсвечиваются, без вспышек-анимаций и частиц.
            local += c.damageSegment(idx, perSeg);
        }
        return local;
    }

    /** Распределяет урон взрыва между всеми активными сегментами в радиусе. */
    public static boolean absorbBlast(Team team, float x, float y, float radius, float damage){
        if(Vars.net.client() || radius <= 0f || damage <= 0f) return false;
        Seq<ShieldCluster> list = ExoShieldManager.clusters;
        if(list.size == 0) return false;

        int hitSegs = 0;
        for(int i = 0; i < list.size; i++){
            ShieldCluster c = list.get(i);
            if(c == null || !c.isOnlineForIntercept()) continue;
            if(team != null && c.team == team) continue;
            hitSegs += blastHitCount(c, x, y, radius);
        }
        if(hitSegs == 0) return false;

        float perSeg = damage / hitSegs;
        float total = 0f;
        for(int i = 0; i < list.size; i++){
            ShieldCluster c = list.get(i);
            if(c == null || !c.isOnlineForIntercept()) continue;
            if(team != null && c.team == team) continue;
            float local = blastApply(c, x, y, radius, perSeg);
            total += local;
            if(local > 0f){
                c.recomputeStats();
                // Ненаправленный splash: без частиц/вспышек — задетые ячейки подсвечивает купол.
            }
        }
        return total > 0f || hitSegs > 0;
    }

    /** Серверный перехват обычных физических пуль. */
    public static void handleTickServer(float dtSec, float dtTicks){
        installWrappers();
        if(Vars.net.client()) return;

        int n = Groups.bullet.size();
        for(int i = n - 1; i >= 0; i--){
            Bullet bullet = Groups.bullet.index(i);
            if(bullet == null || bullet.type == null) continue;
            if(bullet.type instanceof ExoWrapped || bullet.type instanceof ContinuousBulletType || bullet.type instanceof PointLaserBulletType) continue;
            if(bullet.absorbed || bullet.hit || bullet.time > bullet.lifetime) continue;
            float dmg = bullet.damage * bullet.type.shieldDamageMultiplier;
            if(dmg <= 0f) continue;
            float t = bullet.justSpawned ? 0f : dtTicks;
            float ex = bullet.x + bullet.vel.x * t;
            float ey = bullet.y + bullet.vel.y * t;
            if(!rayPick(bullet.team, bullet.x, bullet.y, ex, ey)) continue;
            float hx = hitX, hy = hitY;
            applyShieldDamage(hitCluster, hitIndex, dmg, hx, hy);
            // Взрывающиеся снаряды детонируют в точке удара о щит (взрыв гасится щитом).
            detonateAtShield(bullet, hx, hy);
            neutralizeInstant(bullet);
            // Визуальный эффект перехвата снаряда (радиус по урону, максимум 10 тайлов).
            float size = hitFlashSizeFor(hitCluster, hitIndex, dmg);
            ExoFx.intercept(hx, hy, size, hitCluster.team.color, false);
        }
    }

    /**
     * Подменяет типы боеприпасов турелей и юнитов на обёртки, перехватывающие
     * урон щитом. Вызывается один раз после загрузки контента.
     */
    public static synchronized void installWrappers(){
        if(installed) return;
        installed = true;
        try{
            if(Vars.content == null) return;
            wrapCache.clear();

            for(Block block : Vars.content.blocks()){
                if(block instanceof ItemTurret turret){
                    wrapMap(turret.ammoTypes);
                }
                if(block instanceof LiquidTurret turret){
                    wrapMap(turret.ammoTypes);
                }
                if(block instanceof ContinuousLiquidTurret turret){
                    wrapMap(turret.ammoTypes);
                }
                if(block instanceof PayloadAmmoTurret turret){
                    wrapMap(turret.ammoTypes);
                }
                if(block instanceof PowerTurret turret){
                    turret.shootType = wrap(turret.shootType);
                }
                if(block instanceof ContinuousTurret turret){
                    turret.shootType = wrap(turret.shootType);
                }
            }

            for(UnitType unit : Vars.content.units()){
                if(unit.weapons == null) continue;
                for(Weapon weapon : unit.weapons){
                    if(weapon == null) continue;
                    weapon.bullet = wrap(weapon.bullet);
                }
            }

            Log.info("[Partition Shield] Interceptor wrappers installed: @ bullet type(s)", wrapCache.size());
        }catch(Throwable t){
            Log.err("[Partition Shield] Failed to install interceptor wrappers", t);
        }finally{
            wrapCache.clear();
        }
    }

    private static <K> void wrapMap(ObjectMap<K, BulletType> map){
        if(map == null || map.size == 0) return;
        // Arc ObjectMap.entries() отдаёт копию Entry, поэтому запись entry.value не меняет map.
        // Сначала собираем ключи, затем пишем обёртки обратно через put().
        Seq<K> keys = new Seq<>();
        for(K key : map.keys()) keys.add(key);
        for(int i = 0; i < keys.size; i++){
            K key = keys.get(i);
            BulletType old = map.get(key);
            BulletType wrapped = wrap(old);
            if(wrapped != old) map.put(key, wrapped);
        }
    }

    private static BulletType wrap(BulletType type){
        if(type == null) return null;
        if(type instanceof ExoWrapped) return type;
        if(!isWrapTarget(type)) return type;

        BulletType cached = wrapCache.get(type);
        if(cached != null) return cached;

        BulletType wrapped;
        if(type instanceof ContinuousLaserBulletType){
            wrapped = new ExoContinuousLaserBulletType();
        }else if(type instanceof ContinuousFlameBulletType){
            wrapped = new ExoContinuousFlameBulletType();
        }else if(type instanceof ContinuousBulletType){
            wrapped = new ExoContinuousBulletType();
        }else if(type instanceof PointLaserBulletType){
            wrapped = new ExoPointLaserBulletType();
        }else if(type instanceof LaserBulletType){
            wrapped = new ExoLaserBulletType();
        }else if(type instanceof ShrapnelBulletType){
            wrapped = new ExoShrapnelBulletType();
        }else if(type instanceof RailBulletType){
            wrapped = new ExoRailBulletType();
        }else if(type instanceof LightningBulletType){
            wrapped = new ExoLightningBulletType();
        }else if(type instanceof SapBulletType){
            wrapped = new ExoSapBulletType();
        }else if(type instanceof PointBulletType){
            wrapped = new ExoPointBulletType();
        }else if(type instanceof ExplosionBulletType){
            wrapped = new ExoExplosionBulletType();
        }else{
            return type;
        }

        wrapCache.put(type, wrapped);
        copyFields(type, wrapped);
        wrapped.fragBullet = wrap(type.fragBullet);
        wrapped.intervalBullet = wrap(type.intervalBullet);

        if(type.spawnBullets != null && type.spawnBullets.size > 0){
            Seq<BulletType> spawn = new Seq<>(type.spawnBullets.size);
            for(int i = 0; i < type.spawnBullets.size; i++){
                spawn.add(wrap(type.spawnBullets.get(i)));
            }
            wrapped.spawnBullets = spawn;
        }else{
            wrapped.spawnBullets = new Seq<>();
        }

        if(type.lightningType != null){
            wrapped.lightningType = wrap(type.lightningType);
        }
        return wrapped;
    }

    private static boolean isWrapTarget(BulletType type){
        return type instanceof ContinuousLaserBulletType
            || type instanceof ContinuousFlameBulletType
            || type instanceof ContinuousBulletType
            || type instanceof PointLaserBulletType
            || type instanceof LaserBulletType
            || type instanceof ShrapnelBulletType
            || type instanceof RailBulletType
            || type instanceof LightningBulletType
            || type instanceof SapBulletType
            || type instanceof PointBulletType
            || type instanceof ExplosionBulletType;
    }

    private static void copyFields(Object src, Object dst){
        for(Class<?> clazz = src.getClass(); clazz != null && clazz != Object.class && clazz != Content.class; clazz = clazz.getSuperclass()){
            for(Field field : clazz.getDeclaredFields()){
                int mods = field.getModifiers();
                if(Modifier.isStatic(mods) || Modifier.isFinal(mods) || field.isSynthetic()) continue;
                try{
                    field.setAccessible(true);
                    field.set(dst, field.get(src));
                }catch(Throwable ignored){
                }
            }
        }
    }

    private interface ExoWrapped{
    }

    private static class ExoContinuousLaserBulletType extends ContinuousLaserBulletType implements ExoWrapped{
        @Override
        public void applyDamage(Bullet bullet){
            if(tryContinuousLine(bullet, this)) return;
            super.applyDamage(bullet);
        }

        @Override
        public void draw(Bullet b){
            float clip = b.fdata;
            if(clip > 0f && clip < length){
                float old = length;
                length = clip;
                super.draw(b);
                length = old;
                return;
            }
            super.draw(b);
        }
    }

    private static class ExoContinuousFlameBulletType extends ContinuousFlameBulletType implements ExoWrapped{
        @Override
        public void applyDamage(Bullet bullet){
            if(tryContinuousLine(bullet, this)) return;
            super.applyDamage(bullet);
        }

        @Override
        public void draw(Bullet b){
            float clip = b.fdata;
            if(clip > 0f && clip < length){
                float old = length;
                length = clip;
                super.draw(b);
                length = old;
                return;
            }
            super.draw(b);
        }
    }

    private static class ExoContinuousBulletType extends ContinuousBulletType implements ExoWrapped{
        @Override
        public void applyDamage(Bullet bullet){
            if(tryContinuousLine(bullet, this)) return;
            super.applyDamage(bullet);
        }
    }

    private static class ExoPointLaserBulletType extends PointLaserBulletType implements ExoWrapped{
        @Override
        public void draw(Bullet b){
            float clip = b.fdata;
            if(clip > 0f){
                float ax = b.aimX, ay = b.aimY;
                float dx = ax - b.x, dy = ay - b.y;
                float len = (float)Math.sqrt(dx * dx + dy * dy);
                if(len > clip){
                    float k = clip / len;
                    b.aimX = b.x + dx * k;
                    b.aimY = b.y + dy * k;
                }
                super.draw(b);
                b.aimX = ax;
                b.aimY = ay;
                return;
            }
            super.draw(b);
        }

        @Override
        public void update(Bullet bullet){
            updateTrail(bullet);
            updateTrailEffects(bullet);
            updateBulletInterval(bullet);
            if(bullet.timer.get(0, damageInterval) && !tryPointLaser(bullet, this)){
                Damage.collidePoint(bullet, bullet.team, hitEffect, bullet.aimX, bullet.aimY);
            }
            if(bullet.timer.get(1, beamEffectInterval)){
                beamEffect.at(bullet.aimX, bullet.aimY, beamEffectSize * bullet.fslope(), hitColor);
            }
            if(shake > 0f){
                Effect.shake(shake, shake, (Position)bullet);
            }
        }
    }

    private static class ExoLaserBulletType extends LaserBulletType implements ExoWrapped{
        @Override
        public void init(Bullet bullet){
            if(tryInstantAngle(bullet.team, bullet.x, bullet.y, bullet.rotation(), length, bullet.damage * shieldDamageMultiplier, true)){
                detonateAtShield(bullet, hitX, hitY);
                // Луч не пропадает целиком: оставляем пулю живой на её короткое время жизни,
                // но обрезаем длину отрисовки (fdata) до точки контакта со щитом и помечаем
                // hit, чтобы не нанести урон/не перехватить повторно. Внутрь купола луч не идёт.
                float clip = Math.max(1f, Mathf.dst(bullet.x, bullet.y, hitX, hitY));
                bullet.fdata = clip;
                bullet.hit = true;
                bullet.absorbed = false;
                bullet.keepAlive = false;
                if(bullet.vel != null) bullet.vel.setZero();
                return;
            }
            super.init(bullet);
        }
    }

    private static class ExoShrapnelBulletType extends ShrapnelBulletType implements ExoWrapped{
        @Override
        public void init(Bullet bullet){
            if(tryInstantAngle(bullet.team, bullet.x, bullet.y, bullet.rotation(), length, bullet.damage * shieldDamageMultiplier, false)){
                detonateAtShield(bullet, hitX, hitY);
                neutralizeInstant(bullet);
                return;
            }
            super.init(bullet);
        }
    }

    private static class ExoRailBulletType extends RailBulletType implements ExoWrapped{
        @Override
        public void init(Bullet bullet){
            if(tryInstantAngle(bullet.team, bullet.x, bullet.y, bullet.rotation(), length, bullet.damage * shieldDamageMultiplier, false)){
                float hx = hitX, hy = hitY;
                detonateAtShield(bullet, hx, hy);
                // Выстрел-рельса (напр. «Знамение») НЕ должен пропадать целиком: обрезаем
                // его длину до точки контакта со щитом и даём штатному RailBulletType.init
                // разложить трейл/эффекты вдоль видимой части луча (от дула до щита) и
                // вспышку окончания на кромке щита. Внутрь купола луч не идёт, урон щиту
                // уже применён выше (tryInstantAngle).
                float full = length;
                float clip = Math.max(1f, Mathf.dst(bullet.x, bullet.y, hx, hy));
                length = Math.min(full, Math.max(1f, clip - 0.5f));
                try{
                    super.init(bullet);
                }finally{
                    length = full;
                }
                neutralizeInstant(bullet);
                return;
            }
            super.init(bullet);
        }
    }

    private static class ExoLightningBulletType extends LightningBulletType implements ExoWrapped{
        @Override
        public void init(Bullet bullet){
            float len = (lightningLength + lightningLengthRand * 0.5f) * 7.5f;
            if(tryInstantAngle(bullet.team, bullet.x, bullet.y, bullet.rotation(), len, bullet.damage * shieldDamageMultiplier, false)){
                detonateAtShield(bullet, hitX, hitY);
                neutralizeInstant(bullet);
                return;
            }
            super.init(bullet);
        }
    }

    private static class ExoSapBulletType extends SapBulletType implements ExoWrapped{
        @Override
        public void init(Bullet bullet){
            float len = length + lengthRand * 0.5f;
            if(tryInstantAngle(bullet.team, bullet.x, bullet.y, bullet.rotation(), len, bullet.damage * shieldDamageMultiplier, false)){
                detonateAtShield(bullet, hitX, hitY);
                neutralizeInstant(bullet);
                return;
            }
            super.init(bullet);
        }
    }

    private static class ExoPointBulletType extends PointBulletType implements ExoWrapped{
        @Override
        public void init(Bullet bullet){
            float ex = bullet.x + bullet.lifetime * bullet.vel.x;
            float ey = bullet.y + bullet.lifetime * bullet.vel.y;
            if(tryInstantSegment(bullet.team, bullet.x, bullet.y, ex, ey, bullet.damage * shieldDamageMultiplier, false)){
                detonateAtShield(bullet, hitX, hitY);
                neutralizeInstant(bullet);
                return;
            }
            super.init(bullet);
        }
    }

    private static class ExoExplosionBulletType extends ExplosionBulletType implements ExoWrapped{
        @Override
        public void createSplashDamage(Bullet bullet, float x, float y){
            float dmg = splashDamage * bullet.damageMultiplier();
            if(absorbBlast(bullet.team, x, y, splashDamageRadius, dmg)){
                return;
            }
            super.createSplashDamage(bullet, x, y);
        }
    }
}
