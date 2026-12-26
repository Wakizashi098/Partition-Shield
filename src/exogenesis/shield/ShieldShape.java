package exogenesis.shield;

import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Lines;
import arc.math.Mathf;

/**
 * Форма купола щита. Геометрия задаётся радиальной границей:
 * для любого угла boundaryRadius() возвращает расстояние от центра до кромки.
 * Это позволяет одной формулой описывать кольца/сектора, выбор сегмента,
 * превью установки и маску в шейдере.
 */
public enum ShieldShape{
    circle("Circle", 0),
    hexagon("Hexagon", 1),
    square("Square", 2);

    public final String displayName;
    public final int id;

    ShieldShape(String displayName, int id){
        this.displayName = displayName;
        this.id = id;
    }

    public static ShieldShape byId(int id){
        return switch(id & 3){
            case 1 -> hexagon;
            case 2 -> square;
            default -> circle;
        };
    }

    public static ShieldShape byName(String name){
        if(name == null) return circle;
        String n = name.trim().toLowerCase(java.util.Locale.ROOT);
        return switch(n){
            case "hex", "hexagon" -> hexagon;
            case "square", "box" -> square;
            default -> circle;
        };
    }

    /** Расстояние от центра до кромки вдоль угла angle (радианы). */
    public float boundaryRadius(float angle, float radius){
        if(radius <= 0f) return 0f;
        switch(this){
            case hexagon -> {
                // Ближайшая нормаль к грани: 30, 90, 150, ...
                float normal = (float)Math.round((angle - Mathf.PI / 6f) / (Mathf.PI / 3f)) * (Mathf.PI / 3f) + Mathf.PI / 6f;
                float theta = angle - normal;
                float c = Mathf.cos(theta);
                return radius * 0.8660254f / Math.max(0.2f, c);
            }
            case square -> {
                // Вписанный квадрат: половина стороны R/sqrt(2), углы на окружности радиуса R.
                float c = Math.max(Math.abs(Mathf.cos(angle)), Math.abs(Mathf.sin(angle)));
                return radius * 0.70710678f / Math.max(0.2f, c);
            }
            default -> {
                return radius;
            }
        }
    }

    /** Нормированный радиус: 0 в центре, 1 на кромке, >1 снаружи. */
    public float normalizedRadius(float dx, float dy, float radius){
        if(radius <= 0f) return Float.MAX_VALUE;
        float d = (float)Math.sqrt(dx * dx + dy * dy);
        if(d < 0.0001f) return 0f;
        float ang = (float)Math.atan2(dy, dx);
        return d / Math.max(0.0001f, boundaryRadius(ang, radius));
    }

    public boolean contains(float dx, float dy, float radius){
        return normalizedRadius(dx, dy, radius) <= 1f;
    }

    /**
     * Рисует контур углового сектора купола (дуга по кромке формы + два радиуса к центру).
     * startDeg/spanDeg — мировые градусы (0 = +x, против часовой в осях atan2).
     */
    public void drawArcOutline(float cx, float cy, float radius, float startDeg, float spanDeg, float stroke, Color color){
        if(radius <= 0.5f) return;
        if(spanDeg >= 359.9f){
            drawOutline(cx, cy, radius, stroke, color);
            return;
        }
        Draw.color(color);
        Lines.stroke(Math.max(1f, stroke));
        int steps = Math.max(2, Math.min(96, (int)Math.ceil(spanDeg / 3f)));
        float[] v = new float[(steps + 1) * 2];
        for(int i = 0; i <= steps; i++){
            float a = (startDeg + spanDeg * i / (float)steps) * Mathf.degRad;
            float b = boundaryRadius(a, radius);
            v[i * 2] = cx + Mathf.cos(a) * b;
            v[i * 2 + 1] = cy + Mathf.sin(a) * b;
        }
        Lines.polyline(v, v.length, false);
        Lines.line(cx, cy, v[0], v[1]);
        Lines.line(cx, cy, v[v.length - 2], v[v.length - 1]);
    }

    /** Рисует контур формы (для превью установки и fallback-рендера). */
    public void drawOutline(float cx, float cy, float radius, float stroke, Color color){
        if(radius <= 0.5f) return;
        Draw.color(color);
        Lines.stroke(Math.max(1f, stroke));
        switch(this){
            case hexagon -> {
                float[] v = new float[14];
                for(int i = 0; i < 7; i++){
                    float a = (i % 6) * Mathf.PI / 3f;
                    v[i * 2] = cx + Mathf.cos(a) * radius;
                    v[i * 2 + 1] = cy + Mathf.sin(a) * radius;
                }
                Lines.polyline(v, v.length, false);
            }
            case square -> {
                float k = radius * 0.70710678f;
                Lines.polyline(new float[]{
                    cx - k, cy - k, cx + k, cy - k, cx + k, cy + k, cx - k, cy + k, cx - k, cy - k
                }, 10, false);
            }
            default -> Lines.circle(cx, cy, radius);
        }
    }
}
