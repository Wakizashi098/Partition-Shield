package exogenesis;

import arc.Core;

/** Настройки баланса (режим радиуса, HUD). Хранятся в Core.settings и переживают перезапуск. */
public final class ExoConfig{
    private ExoConfig(){}

    public enum RadiusMode{
        /** 5 * L — плавная прогрессия (L1=5, L10=50 тайлов, по умолчанию). */
        raw,
        /** min(raw, cap) — ограничение радиуса сверху (по умолчанию 250 тайлов). */
        capped,
        /** 3 + 2*(L-1) — компактная прогрессия (L10 = 21 тайл). */
        compact
    }

    public static final String KEY_MODE = "exo-radius-mode";
    public static final String KEY_CAP = "exo-radius-cap-tiles";
    public static final String KEY_HUD = "exo-hud-enabled";
    public static final float DEFAULT_CAP_TILES = 250f;

    public static RadiusMode mode(){
        try{
            String s = Core.settings == null ? "raw" : Core.settings.getString(KEY_MODE, "raw");
            return RadiusMode.valueOf(s);
        }catch(Throwable t){
            return RadiusMode.raw;
        }
    }

    public static void setMode(RadiusMode mode){
        if(Core.settings == null) return;
        Core.settings.put(KEY_MODE, (mode == null ? RadiusMode.raw : mode).name());
        Core.settings.forceSave();
    }

    public static float capTiles(){
        try{
            float cap = Math.max(5f, Core.settings == null ? DEFAULT_CAP_TILES : Core.settings.getFloat(KEY_CAP, DEFAULT_CAP_TILES));
            return Math.min(ExoBalance.MAX_RADIUS_TILES, cap);
        }catch(Throwable t){
            return DEFAULT_CAP_TILES;
        }
    }

    public static void setCap(float tiles){
        if(Core.settings == null) return;
        Core.settings.put(KEY_CAP, Math.max(5f, Math.min(ExoBalance.MAX_RADIUS_TILES, tiles)));
        Core.settings.forceSave();
    }

    public static boolean hudEnabled(){
        try{
            return Core.settings == null || Core.settings.getBool(KEY_HUD, true);
        }catch(Throwable t){
            return true;
        }
    }

    public static void setHud(boolean enabled){
        if(Core.settings == null) return;
        Core.settings.put(KEY_HUD, enabled);
    }

    public static float radiusTiles(int level){
        float raw = (float)ExoBalance.rawRadiusTiles(level);
        switch(mode()){
            case capped:
                return Math.min(raw, capTiles());
            case compact:
                return (float)ExoBalance.compactRadiusTiles(level);
            default:
                return raw;
        }
    }

    public static float radiusPx(int level){
        return radiusTiles(level) * ExoBalance.TILE;
    }

    public static String describe(){
        switch(mode()){
            case capped:
                return "capped(" + fmt(capTiles()) + " tiles)";
            case compact:
                return "compact(3+2*(L-1))";
            default:
                return "raw(5*L)";
        }
    }

    private static String fmt(float v){
        if(Math.abs(v - Math.round(v)) < 0.01f) return Integer.toString(Math.round(v));
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}
