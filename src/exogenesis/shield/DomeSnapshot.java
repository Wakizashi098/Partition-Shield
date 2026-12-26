package exogenesis.shield;

import arc.util.io.Reads;
import arc.util.io.Writes;
import exogenesis.ExoBalance;

/** Компактный снимок состояния одного купола (синхронизация клиента и сохранение в проекторе шаблона). */
public class DomeSnapshot{
    public static final int MARKER = 0x45; // 'E'
    public static final int FORMAT_VERSION = 5;

    public static final int FLAG_INITIALIZED = 1;
    public static final int FLAG_ONLINE = 2;
    public static final int FLAG_SUPPORTED = 4;
    public static final int FLAG_CORE_POWERED = 8;
    public static final int FLAG_FUELED = 16;

    public int level = 1, upgradeTo = 0;
    public int flags = 0;

    public int shapeId = 0;
    /** Начало сектора в шагах по 45 градусов (0..7). */
    public int arcStartStep = 0;
    /** Ширина щита в шагах по 45 градусов (1..8, 8 = полный круг). */
    public int arcSpanSteps = 8;

    public int fuelKind = ExoBalance.FUEL_NONE;
    public float templateHeat = 0f;
    public float coreHeatFrac = 0f;
    public float coreHeatMult = 0f;
    public float radiusTiles = 5f;
    public int teamDomeLevels = 0;
    public int coreLevel = 0;
    public int domeLimit = 0;

    /** Динамические массивы по покрытым гексагональным ячейкам (порядок: axial r, затем q). */
    public int[] segState = new int[0];
    public int[] segHp = new int[0];
    public int[] segProg = new int[0];
    public int[] segDelay = new int[0];

    public int coveredCount(){
        return ExoBalance.coveredCellCount(shape(), radiusTiles * ExoBalance.TILE, arcStartStep, arcSpanSteps);
    }

    public void write(Writes w){
        w.b(FORMAT_VERSION);
        w.b(level & 0xFF);
        w.b(upgradeTo & 0xFF);
        w.b(flags & 0xFF);
        w.b(shapeId & 0xFF);
        w.b(arcStartStep & 0xFF);
        w.b(arcSpanSteps & 0xFF);
        w.b(fuelKind & 0xFF);
        w.f(templateHeat);
        w.f(coreHeatFrac);
        w.f(coreHeatMult);
        w.f(radiusTiles);
        w.s(Math.max(-30000, Math.min(30000, teamDomeLevels)));
        w.b(coreLevel & 0xFF);
        w.b(Math.min(255, domeLimit) & 0xFF);
        int n = segState.length;
        for(int i = 0; i < n; i++){
            w.b(segState[i] & 0xFF);
            w.b(segHp[i] & 0xFF);
            w.b(segProg[i] & 0xFF);
            w.b(segDelay[i] & 0xFF);
        }
    }

    public void read(Reads r){
        int ver = r.ub();
        if(ver != FORMAT_VERSION){
            flags = 0;
            segState = new int[0];
            segHp = new int[0];
            segProg = new int[0];
            segDelay = new int[0];
            return;
        }
        level = Math.max(1, Math.min(ExoBalance.MAX_LEVEL, r.ub()));
        upgradeTo = Math.max(0, Math.min(ExoBalance.MAX_LEVEL, r.ub()));
        flags = r.ub();
        shapeId = ShieldShape.byId(r.ub()).id;
        arcStartStep = Math.floorMod(r.ub(), ExoBalance.ARC_STEPS);
        arcSpanSteps = Math.max(1, Math.min(ExoBalance.ARC_STEPS, r.ub()));
        fuelKind = Math.max(0, Math.min(3, r.ub()));
        templateHeat = sanitize(r.f(), 0f, ExoBalance.TEMPLATE_HEAT_CAPACITY);
        coreHeatFrac = sanitize(r.f(), 0f, 1f);
        coreHeatMult = sanitize(r.f(), 0f, 2f);
        radiusTiles = sanitize(r.f(), 1f, ExoBalance.MAX_RADIUS_TILES);
        teamDomeLevels = Math.max(0, r.s());
        coreLevel = Math.max(0, Math.min(ExoBalance.MAX_CORE_LEVEL, r.ub()));
        domeLimit = Math.max(0, r.ub());
        int n = coveredCount();
        segState = new int[n];
        segHp = new int[n];
        segProg = new int[n];
        segDelay = new int[n];
        for(int i = 0; i < n; i++){
            segState[i] = r.ub();
            segHp[i] = r.ub();
            segProg[i] = r.ub();
            segDelay[i] = r.ub();
        }
        if(level <= 0) level = 1;
    }

    private static float sanitize(float v, float min, float max){
        if(Float.isNaN(v) || Float.isInfinite(v)) return min;
        return Math.max(min, Math.min(max, v));
    }

    public boolean initialized(){ return (flags & FLAG_INITIALIZED) != 0; }
    public boolean online(){ return (flags & FLAG_ONLINE) != 0; }
    public boolean supported(){ return (flags & FLAG_SUPPORTED) != 0; }
    public boolean corePowered(){ return (flags & FLAG_CORE_POWERED) != 0; }
    public boolean fueled(){ return (flags & FLAG_FUELED) != 0; }
    public ShieldShape shape(){ return ShieldShape.byId(shapeId); }
    public void shape(ShieldShape shape){ shapeId = (shape == null ? ShieldShape.circle.id : shape.id); }
}
