package exogenesis.shield;

import arc.graphics.Blending;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Mathf;
import arc.struct.Seq;
import mindustry.Vars;

/**
 * Локальная (не синхронизируемая) система эффектов щита: мягкие ударные кольца,
 * вспышки попаданий и электрические дуги, эффекты активации, регенерации,
 * перегрева и апгрейда.
 *
 * Все эффекты рисуются аддитивно, мягкими градиентами и полупрозрачными
 * кольцами в цвете команды/эффекта: без жёстких белых кругов и белых точек.
 * Живёт только на клиенте/SP, на выделенном сервере вызовы игнорируются.
 */
public final class ExoFx{
    private ExoFx(){}

    public static final int MAX_RINGS = 320;
    public static final int MAX_FLASHES = 320;
    public static final int MAX_ARCS = 200;
    public static final int MAX_SPARKS = 1200;
    public static final int MAX_SHARDS = 900;
    public static final int MAX_IMPULSES = 96;
    public static final int DRAW_BUDGET = 1200;
    public static final float IMPULSE_MIN_LIFE = 0.08f;

    /** Счётчики срабатываний (работают и в headless — для тестов и диагностики). */
    public static int sparkCount = 0;
    public static float lastSparkX = 0f, lastSparkY = 0f;
    public static int repulseCount = 0;
    public static int impulseCount = 0;
    /** Количество активных синих линий-связей реле (обновляется менеджером). */
    public static int relayLinks = 0;

    /** Временный цвет для отрисовки (не отдаётся наружу). */
    private static final Color drawColor = new Color();
    /** Базовый холодный светлый тон для мягкого осветления цвета команды (не белый). */
    private static final float[] LIGHT_TINT = {0.72f, 0.92f, 1.0f};
    private static final Color fallbackTint = Color.valueOf("8fd8ff");

    /** Летящий по цепочке реле импульс установки (точки пути: проектор -> реле -> ... -> шаблон). */
    public static class Impulse{
        public float[] pts;
        public float life, maxLife;
        public final Color color = new Color();
    }

    public static class Ring{
        public float x, y, from, to, life, maxLife, width;
        public final Color color = new Color();
    }

    public static class Flash{
        public float x, y, radius, life, maxLife;
        public final Color color = new Color();
    }

    public static class Arc{
        public float x1, y1, x2, y2, life, maxLife, width, seed;
        public final Color color = new Color();
    }

    public static class Spark{
        public float x, y, vx, vy, life, maxLife, size;
        public final Color color = new Color();
    }

    /** Светящийся осколок разбившегося гекса-кусочка щита (треугольник/ромб/пятиугольник). */
    public static class Shard{
        public float x, y, vx, vy, rot, vrot, size, life, maxLife;
        public int sides;
        public boolean quad;
        public final Color color = new Color();
    }

    public static final Seq<Ring> rings = new Seq<>();
    public static final Seq<Flash> flashes = new Seq<>();
    public static final Seq<Arc> arcs = new Seq<>();
    public static final Seq<Spark> sparks = new Seq<>();
    public static final Seq<Shard> shards = new Seq<>();
    public static final Seq<Impulse> impulses = new Seq<>();

    /** Тёплый золотой тон для светящихся осколков (не чистый белый). */
    private static final Color shardWarm = Color.valueOf("ffd45a");
    private static final Color shardTmp = new Color();

    private static boolean disabled(){
        return Vars.headless;
    }

    /** Мягкий светлый оттенок цвета эффекта: НЕ мутирует исходный Color и никогда не даёт чистый белый. */
    private static Color soft(Color color, float k){
        drawColor.set(color == null ? fallbackTint : color);
        drawColor.lerp(LIGHT_TINT[0], LIGHT_TINT[1], LIGHT_TINT[2], 1f, Mathf.clamp(k, 0f, 0.45f));
        drawColor.a(1f);
        return drawColor;
    }

    public static void clear(){
        rings.clear();
        flashes.clear();
        arcs.clear();
        sparks.clear();
        shards.clear();
        impulses.clear();
        sparkCount = 0;
        lastSparkX = lastSparkY = 0f;
        repulseCount = 0;
        impulseCount = 0;
        relayLinks = 0;
    }

    /** Импульс установки, бегущий по цепочке реле (0.1 с за тайл). */
    public static void impulse(float[] pts, float lifeSec, Color color){
        if(pts == null || pts.length < 4) return;
        impulseCount++;
        if(disabled()) return;
        if(impulses.size >= MAX_IMPULSES) impulses.remove(0);
        Impulse im = new Impulse();
        im.pts = pts.clone();
        im.maxLife = im.life = Math.max(0.04f, lifeSec);
        im.color.set(color);
        impulses.add(im);
    }

    /** Искры в точке попадания (счётчик растёт даже в headless). */
    public static void spark(float x, float y, int count, Color color){
        if(count <= 0) return;
        sparkCount += count;
        lastSparkX = x;
        lastSparkY = y;
        if(disabled()) return;
        for(int i = 0; i < count; i++){
            if(sparks.size >= MAX_SPARKS) sparks.remove(0);
            Spark s = new Spark();
            float a = Mathf.random(360f);
            float sp = Mathf.random(26f, 120f);
            s.x = x; s.y = y;
            s.vx = Mathf.cosDeg(a) * sp;
            s.vy = Mathf.sinDeg(a) * sp;
            s.maxLife = s.life = Mathf.random(0.26f, 0.66f);
            s.size = Mathf.random(1.3f, 3.2f);
            // Только лёгкое осветление в сторону холодного оттенка (без белых искр).
            s.color.set(color == null ? fallbackTint : color);
            s.color.lerp(LIGHT_TINT[0], LIGHT_TINT[1], LIGHT_TINT[2], 1f, Mathf.random(0.05f, 0.20f));
            s.color.a(1f);
            sparks.add(s);
        }
    }

    /** Эффект отталкивания/блокировки юнита на кромке щита (без круговых колец). */
    public static void repulse(float x, float y, float radius, Color color){
        repulseCount++;
        if(disabled()) return;
        flash(x, y, radius * 1.35f, 0.34f, color);
    }

    public static void ring(float x, float y, float from, float to, float lifeSec, float width, Color color){
        if(disabled()) return;
        if(rings.size >= MAX_RINGS) rings.remove(0);
        Ring r = new Ring();
        r.x = x; r.y = y; r.from = from; r.to = to;
        r.maxLife = r.life = lifeSec;
        r.width = width;
        r.color.set(color);
        rings.add(r);
    }

    public static void flash(float x, float y, float radius, float lifeSec, Color color){
        if(disabled()) return;
        if(flashes.size >= MAX_FLASHES) flashes.remove(0);
        Flash f = new Flash();
        f.x = x; f.y = y; f.radius = radius;
        f.maxLife = f.life = lifeSec;
        f.color.set(color);
        flashes.add(f);
    }

    public static void arc(float x1, float y1, float x2, float y2, float lifeSec, float width, Color color){
        if(disabled()) return;
        if(arcs.size >= MAX_ARCS) arcs.remove(0);
        Arc a = new Arc();
        a.x1 = x1; a.y1 = y1; a.x2 = x2; a.y2 = y2;
        a.maxLife = a.life = lifeSec;
        a.width = width;
        a.seed = Mathf.random(1000f);
        a.color.set(color);
        arcs.add(a);
    }

    // ================= ЭФФЕКТЫ ПЕРЕХВАТА СНАРЯДА =================

    /**
     * Перехват снаряда: только мягкое свечение в точке контакта.
     * Частицы, искры и электрические разряды (крестом) убраны — основную
     * вспышку удара рисует шейдер купола (registerHit), без частиц и волн.
     */
    public static void intercept(float x, float y, float size, Color color, boolean laser){
        if(disabled()) return;
        // Мягкое свечение в точке контакта (радиальный градиент, без белого ядра).
        // size — уже готовый радиус в px мира (для попаданий 32..80 px = 4..10 тайлов).
        flash(x, y, size, 0.30f, color);
        flash(x, y, size * 0.55f, 0.16f, soft(color, 0.14f));
    }

    /** Перехват лазера: то же мягкое свечение, без частиц и разрядов. */
    public static void interceptLaser(float x, float y, float size, Color color){
        intercept(x, y, size, color, true);
    }

    // ================= ЭФФЕКТЫ ПОВРЕЖДЕНИЯ =================

    /** Повреждение сегмента (не разрушение): искры и мягкая вспышка. */
    public static void hit(float x, float y, float size, Color color){
        if(disabled()) return;
        flash(x, y, size * 1.30f, 0.32f, color);
        flash(x, y, size * 0.45f, 0.14f, soft(color, 0.12f));
        spark(x, y, 6, color);
    }

    /**
     * Разрушение гекса-кусочка: он разлетается на случайные светящиеся осколки
     * (каждый раз новые: форма, размер, скорость, вращение, оттенок). Без крупных
     * колец — маленькое кольцо-вспышку внутри гекса рисует шейдер купола.
     */
    public static void breakFx(float x, float y, float size, Color color){
        if(disabled()) return;
        // Мягкая тёплая вспышка масштаба ячейки (не больше гекса).
        flash(x, y, size * 0.95f, 0.24f, color);
        float s = Math.max(8f, size);
        int count = (int)Mathf.random(13f, 19f);
        for(int i = 0; i < count; i++){
            if(shards.size >= MAX_SHARDS) shards.remove(0);
            Shard sh = new Shard();
            float a = Mathf.random(360f);
            float sp = Mathf.random(48f, 205f) * (s / 32f);
            sh.x = x + Mathf.cosDeg(a) * Mathf.random(0f, s * 0.16f);
            sh.y = y + Mathf.sinDeg(a) * Mathf.random(0f, s * 0.16f);
            sh.vx = Mathf.cosDeg(a) * sp;
            sh.vy = Mathf.sinDeg(a) * sp;
            // Дуга/ромб/пятиугольник — каждый осколок уникален.
            float shapeRoll = Mathf.random(1f);
            sh.sides = shapeRoll < 0.52f ? 3 : (shapeRoll < 0.86f ? 4 : 5);
            sh.quad = sh.sides == 4 && Mathf.random(1f) < 0.6f;
            sh.size = Mathf.random(2.4f, 6.4f) * Mathf.clamp(s / 32f, 0.75f, 1.5f);
            sh.rot = Mathf.random(360f);
            sh.vrot = Mathf.random(-1f, 1f) * Mathf.random(180f, 560f);
            sh.maxLife = sh.life = Mathf.random(0.48f, 1.02f);
            // Все осколки светятся: цвет команды → тёплое золото → светлый тон (не белый).
            shardTmp.set(color == null ? fallbackTint : color);
            float warm = Mathf.random(0.10f, 0.58f);
            shardTmp.lerp(shardWarm, warm);
            shardTmp.lerp(LIGHT_TINT[0], LIGHT_TINT[1], LIGHT_TINT[2], 1f, Mathf.random(0.06f, 0.34f));
            shardTmp.a(1f);
            sh.color.set(shardTmp);
            shards.add(sh);
        }
    }

    // ================= РЕГЕНЕРАЦИЯ =================

    /** Регенерация сегмента: мягкий пульс яркости рисует шейдер купола (без волн и частиц). */
    public static void regen(float x, float y, float size, Color color){
        // Намеренно пусто: покадровый вызов на десятках ячеек создавал «розетки» из
        // наложенных аддитивных колец/вспышек. См. флаг healing и healPhase в
        // ExoRenderer.updateStateTexture / exo-dome.frag (плавный пульс, не анимация удара).
    }

    /** Энергия течёт от источника к цели (визуальная дуга регенерации). */
    public static void regenFlow(float x1, float y1, float x2, float y2, Color color){
        if(disabled()) return;
        arc(x1, y1, x2, y2, 0.40f, 1.0f, color);
        flash(x2, y2, 4f, 0.18f, color);
    }

    // ================= АКТИВАЦИЯ / ДЕАКТИВАЦИЯ =================

    /** Активация купола: без круговых волн — только мягкая вспышка в центре. */
    public static void activateStart(float x, float y, float radius, Color color){
        if(disabled()) return;
        flash(x, y, radius * 0.25f, 0.34f, color);
    }

    /** Волна формирования купола убрана: круговой волны больше нет. */
    public static void activateWave(float x, float y, float fromRadius, float toRadius, float lifeSec, float width, Color color){
        // Намеренно пусто: круговая волна от центра к кромке удалена.
    }

    /** Сегмент мягко загорается при активации (без колец). */
    public static void segmentIgnite(float x, float y, float size, Color color){
        if(disabled()) return;
        flash(x, y, size * 0.9f, 0.30f, color);
        spark(x, y, 4, soft(color, 0.10f));
    }

    /** Деактивация: без схлопывающихся круговых колец — только мягкая вспышка. */
    public static void deactivate(float x, float y, float radius, Color color){
        if(disabled()) return;
        flash(x, y, radius * 0.3f, 0.40f, color);
    }

    // ================= АПГРЕЙД =================

    public static void upgradeFx(float x, float y, float radius, Color color){
        if(disabled()) return;
        flash(x, y, radius * 0.38f, 0.42f, color);
        spark(x, y, 12, soft(color, 0.12f));
    }

    // ================= ПЕРЕГРЕВ =================

    /** Перегрев: тёплое свечение, разряды (без круговых колец). */
    public static void overheat(float x, float y, float radius, float intensity, Color color){
        if(disabled()) return;
        float hot = Mathf.clamp(intensity);
        flash(x, y, radius * 0.15f * hot, 0.24f * hot, color);
        if(hot > 0.5f) spark(x, y, (int)(4 * hot), Color.valueOf("ff7a3c"));
    }

    // ================= СБОРКА =================

    /** Начало материализации сегмента: мягкая дуга от проектора + мягкое свечение на ячейке. */
    public static void assemblyStart(float px, float py, float sx, float sy, float size, Color color, boolean upgraded){
        arc(px, py, sx, sy, 0.46f, 2.0f, color);
        arc(px, py, sx, sy, 0.56f, 1.1f, soft(color, 0.14f));
        flash(sx, sy, size * 0.9f, 0.34f, upgraded ? Color.valueOf("ffb65e") : color);
    }

    /** Мягкое завершение установки/ремонта: градиентная вспышка и искры, без круговых колец. */
    public static void repairDone(float x, float y, float size, Color color){
        flash(x, y, size * 1.35f, 0.40f, color);
        spark(x, y, 8, soft(color, 0.10f));
    }

    public static void update(float dtSec){
        if(disabled()) return;
        for(int i = rings.size - 1; i >= 0; i--){
            Ring r = rings.get(i);
            r.life -= dtSec;
            if(r.life <= 0f) rings.remove(i);
        }
        for(int i = flashes.size - 1; i >= 0; i--){
            Flash f = flashes.get(i);
            f.life -= dtSec;
            if(f.life <= 0f) flashes.remove(i);
        }
        for(int i = arcs.size - 1; i >= 0; i--){
            Arc a = arcs.get(i);
            a.life -= dtSec;
            if(a.life <= 0f) arcs.remove(i);
        }
        for(int i = sparks.size - 1; i >= 0; i--){
            Spark s = sparks.get(i);
            s.life -= dtSec;
            if(s.life <= 0f){
                sparks.remove(i);
                continue;
            }
            s.x += s.vx * dtSec;
            s.y += s.vy * dtSec;
            s.vx *= Math.max(0f, 1f - dtSec * 4.5f);
            s.vy *= Math.max(0f, 1f - dtSec * 4.5f);
        }
        for(int i = shards.size - 1; i >= 0; i--){
            Shard sh = shards.get(i);
            sh.life -= dtSec;
            if(sh.life <= 0f){
                shards.remove(i);
                continue;
            }
            sh.x += sh.vx * dtSec;
            sh.y += sh.vy * dtSec;
            // Плавное торможение разлёта + лёгкое «всплытие» светящихся обломков.
            float drag = Math.max(0f, 1f - dtSec * 2.6f);
            sh.vx *= drag;
            sh.vy = sh.vy * drag + 9f * dtSec;
            sh.rot += sh.vrot * dtSec;
            sh.vrot *= Math.max(0f, 1f - dtSec * 0.9f);
        }
        for(int i = impulses.size - 1; i >= 0; i--){
            Impulse im = impulses.get(i);
            im.life -= dtSec;
            if(im.life <= 0f) impulses.remove(i);
        }
    }

    /** Рисуется из ExoRenderer внутри слоя Layer.shields. Всё аддитивно и мягко. */
    public static void draw(){
        if(disabled()) return;
        int budget = DRAW_BUDGET;
        Draw.blend(Blending.additive);

        // Летящие импульсы по цепочке реле: тусклый след + мягкая бегущая искра в цвете команды.
        for(int i = 0; i < impulses.size && budget > 0; i++, budget--){
            Impulse im = impulses.get(i);
            float p = 1f - Mathf.clamp(im.life / im.maxLife);
            float[] pts = im.pts;
            float fade = Mathf.sin(p * Mathf.PI * 0.999f);
            // общий след пути
            drawColor.set(im.color);
            drawColor.a(0.12f + 0.16f * fade);
            Draw.color(drawColor);
            Lines.stroke(1.0f + 0.7f * fade);
            for(int k = 0; k + 3 < pts.length; k += 2){
                Lines.line(pts[k], pts[k + 1], pts[k + 2], pts[k + 3]);
            }
            // позиция бегущей искры вдоль ломаной
            float total = 0f;
            for(int k = 0; k + 3 < pts.length; k += 2){
                total += Mathf.dst(pts[k], pts[k + 1], pts[k + 2], pts[k + 3]);
            }
            float want = total * p;
            float acc = 0f;
            for(int k = 0; k + 3 < pts.length; k += 2){
                float seg = Mathf.dst(pts[k], pts[k + 1], pts[k + 2], pts[k + 3]);
                if(acc + seg >= want && seg > 0.001f){
                    float f = (want - acc) / seg;
                    float bx = Mathf.lerp(pts[k], pts[k + 2], f);
                    float by = Mathf.lerp(pts[k + 1], pts[k + 3], f);
                    // мягкий радиальный ореол вместо жёсткого белого круга
                    drawColor.set(im.color);
                    drawColor.a(0.22f + 0.26f * fade);
                    Fill.light(bx, by, 18, 9.0f + 4.0f * fade, drawColor, Color.clear);
                    drawColor.set(im.color);
                    drawColor.lerp(LIGHT_TINT[0], LIGHT_TINT[1], LIGHT_TINT[2], 1f, 0.24f);
                    drawColor.a(0.34f + 0.28f * fade);
                    Fill.circle(bx, by, 1.5f + 0.8f * fade);
                    break;
                }
                acc += seg;
            }
        }

        for(int i = 0; i < arcs.size && budget > 0; i++, budget--){
            Arc a = arcs.get(i);
            float p = 1f - Mathf.clamp(a.life / a.maxLife);
            float dx = a.x2 - a.x1, dy = a.y2 - a.y1;
            float len = (float)Math.sqrt(dx * dx + dy * dy);
            if(len < 0.01f) continue;
            float nx = -dy / len, ny = dx / len;
            int segs = 5;
            // два прохода: широкий мягкий ореол и тонкая цветная нить
            for(int pass = 0; pass < 2; pass++){
                drawColor.set(a.color);
                drawColor.a(pass == 0 ? (1f - p) * 0.16f : (1f - p * 0.75f) * 0.62f);
                Draw.color(drawColor);
                Lines.stroke(Math.max(0.6f, a.width * (1f - p * 0.55f) * (pass == 0 ? 2.4f : 1f)));
                float px = a.x1, py = a.y1;
                for(int s = 1; s <= segs; s++){
                    float t = s / (float)segs;
                    float off = 0f;
                    if(s < segs){
                        float h = Mathf.sin(a.seed + s * 12.9898f) * Mathf.sin(a.seed * 0.37f + s * 4.1414f);
                        off = h * len * 0.055f;
                    }
                    float qx = a.x1 + dx * t + nx * off;
                    float qy = a.y1 + dy * t + ny * off;
                    Lines.line(px, py, qx, qy);
                    px = qx; py = qy;
                }
            }
        }

        // Мягкие вспышки: радиальный градиент цвет→прозрачный (никаких жёстких кругов).
        for(int i = 0; i < flashes.size && budget > 0; i++, budget--){
            Flash f = flashes.get(i);
            float p = 1f - Mathf.clamp(f.life / f.maxLife);
            float fade = (1f - p) * (1f - p);
            float rad = f.radius * (0.70f + 0.55f * p);
            drawColor.set(f.color);
            drawColor.a(Mathf.clamp(fade * 0.44f, 0f, 1f));
            Fill.light(f.x, f.y, 24, rad, drawColor, Color.clear);
        }

        for(int i = 0; i < sparks.size && budget > 0; i++, budget--){
            Spark s = sparks.get(i);
            float p = 1f - Mathf.clamp(s.life / s.maxLife);
            drawColor.set(s.color);
            drawColor.a((1f - p) * 0.78f);
            Draw.color(drawColor);
            Lines.stroke(Math.max(0.7f, s.size * 0.72f * (1f - p * 0.6f)));
            Lines.line(s.x, s.y, s.x - s.vx * 0.05f, s.y - s.vy * 0.05f);
        }

        // Светящиеся осколки разбитых гексов: мягкий ореол + полупрозрачная заливка + яркий контур.
        for(int i = 0; i < shards.size && budget > 0; i++, budget--){
            Shard sh = shards.get(i);
            float p = 1f - Mathf.clamp(sh.life / sh.maxLife);
            float fade = (1f - p) * (1f - p);
            float pop = Mathf.clamp(p / 0.10f);
            float r = sh.size * (0.80f + 0.35f * p) * (0.55f + 0.45f * pop);
            float alphaK = Mathf.clamp(fade * 1.05f, 0f, 1f);
            if(r < 0.3f || alphaK < 0.01f) continue;

            // Мягкое свечение вокруг осколка (аддитивно, без белого ядра).
            shardTmp.set(sh.color);
            shardTmp.a(alphaK * 0.16f);
            Fill.light(sh.x, sh.y, 12, r * 3.1f, shardTmp, Color.clear);
            // Полупрозрачное тело осколка (треугольник/ромб/пятиугольник).
            shardTmp.set(sh.color);
            shardTmp.a(alphaK * 0.40f);
            Draw.color(shardTmp);
            Fill.poly(sh.x, sh.y, sh.sides, r, sh.rot);
            // Яркий светящийся контур.
            shardTmp.set(sh.color);
            shardTmp.lerp(LIGHT_TINT[0], LIGHT_TINT[1], LIGHT_TINT[2], 1f, 0.26f);
            shardTmp.a(alphaK * 0.88f);
            Draw.color(shardTmp);
            Lines.stroke(Math.max(0.7f, 1.15f * (0.6f + 0.4f * (1f - p))));
            Lines.poly(sh.x, sh.y, sh.sides, r, sh.rot);
            // Маленькая яркая грань внутри (эффект светящегося кристалла).
            shardTmp.a(alphaK * 0.46f);
            Draw.color(shardTmp);
            Lines.stroke(0.8f);
            Lines.poly(sh.x, sh.y, sh.sides, r * 0.52f, sh.rot + 22f);
        }

        // Кольца: мягкое полупрозрачное аддитивное свечение в два прохода (широкий ореол + тонкая нить).
        for(int i = 0; i < rings.size && budget > 0; i++, budget--){
            Ring r = rings.get(i);
            float p = 1f - Mathf.clamp(r.life / r.maxLife);
            float e = 1f - (1f - p) * (1f - p);
            float rad = Mathf.lerp(r.from, r.to, e);
            if(rad <= 0.01f) continue;
            float fade = (1f - p) * (1f - p);
            float w = Math.max(0.5f, r.width * (0.45f + 0.35f * (1f - p)));
            drawColor.set(r.color);
            drawColor.a(fade * 0.15f);
            Draw.color(drawColor);
            Lines.stroke(w * 2.6f);
            Lines.circle(r.x, r.y, rad);
            drawColor.set(r.color);
            drawColor.a(fade * 0.46f);
            Draw.color(drawColor);
            Lines.stroke(w);
            Lines.circle(r.x, r.y, rad);
        }

        Draw.color();
        Lines.stroke(1f);
        Draw.blend(Blending.normal);
    }
}
