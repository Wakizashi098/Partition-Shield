package exogenesis.render;

import arc.Core;
import arc.graphics.Blending;
import arc.graphics.Color;
import arc.graphics.Gl;
import arc.graphics.Mesh;
import arc.graphics.Pixmap;
import arc.graphics.Texture;
import arc.graphics.VertexAttribute;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.graphics.gl.Shader;
import arc.math.Mathf;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import exogenesis.ExoBalance;
import exogenesis.shield.ExoFx;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.Segment;
import exogenesis.shield.ShieldCluster;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.graphics.Layer;
import mindustry.graphics.Shaders;
import java.util.IdentityHashMap;

/**
 * Отрисовка куполов щита (v5: крупные pointy-top гексагональные ячейки, обрезанные формой и дугой).
 *
 * Один квад на купол + фрагментный шейдер exo-dome. Состояние каждой ячейки
 * (пробоина / активен + HP / сборка + прогресс / апгрейд + прогресс, уровень) пакуется
 * в RGBA-текстуру, которую шейдер читает по axial-координатам (q,r) ячейки.
 *
 * Эффекты:
 * - exo-dome.frag: основной шейдер купола с крупной гекс-сеткой, облачной дымкой,
 *   реакцией ячейки на урон и динамическим цветом по HP (normal blend);
 * - exo-aura.frag: мягкий внешний ореол кромки купола (additive);
 * - exo-hit.frag: светящийся удар — линза на кромке, звезда, рой игл и гало
 *   (отдельный аддитивный квад радиусом 4..10 тайлов = 32..80 px, жизнь 2.5 с,
 *   плавное затухание; накопление урона от нескольких попаданий в одну точку);
 * - exo-impact.frag: резервный шейдер вспышек.
 *
 * Рисуется на Layer.shields + 1.5f (выше прохода Mindustry Shaders.shield, который
 * искажает и затемняет всё в диапазоне 124..126).
 */
public final class ExoRenderer{
    private ExoRenderer(){}

    private static final int MAX_DOMES = 32;
    /** Базовая половина стороны квада в единицах радиуса купола (v_local = ±u_extent). */
    private static final float QUAD_EXTENT = 1.18f;
    /** Половина стороны квада аддитивного удара в единицах радиуса эффекта (v_local = ±1.5). */
    private static final float HIT_QUAD_EXTENT = 1.5f;
    /**
     * Минимальная и максимальная яркость (усиление) аддитивного свечения удара.
     * Даже самое слабое попадание должно заметно светиться (0.90), а накопленный
     * удар на 100% HP сегмента — вспыхивать в 1.5 раза ярче (1.35).
     */
    public static final float HIT_GLOW_MIN = 0.90f;
    public static final float HIT_GLOW_MAX = 1.35f;
    /** Сколько попаданий может жить одновременно (аддитивный проход + подсветки купола). */
    public static final int MAX_HITS = 16;
    /** Сколько последних попаданий подсвечивает шейдер купола (u_hitPos[4] и т.д.). */
    public static final int DOME_HIT_SLOTS = 4;

    // --- Шейдеры ---
    private static Shader domeShader;
    private static Shader impactShader;
    private static Shader auraShader;
    /** Аддитивный шейдер эффекта попадания (exo-hit.frag): светится поверх купола. */
    private static Shader hitShader;
    private static Mesh quad;
    private static boolean initTried = false;
    private static boolean shaderOk = false;

    private static final ShieldCluster[] visible = new ShieldCluster[MAX_DOMES];

    private static final Color tmpColor = new Color();
    private static final Color fallbackColor = new Color();
    private static final Color fallbackDark = new Color();
    private static final Color fallbackGold = Color.valueOf("d9a94e");
    private static final Color fallbackEmber = Color.valueOf("d9763a");
    private static final Color fallbackTint = Color.valueOf("8fd8ff");
    private static final float[] LIGHT_TINT = {0.72f, 0.92f, 1.0f};
    private static final IdentityHashMap<ShieldCluster, StateTexture> stateTextures = new IdentityHashMap<>();
    private static final Seq<ShieldCluster> staleTextures = new Seq<>();

    /**
     * Длительность анимации получения урона (секунды): 2.5 с — скорость вдвое выше
     * прежних 5 с (все фазы в exo-hit.frag/exo-dome.frag идут по HIT_LIFE = 2.5 с).
     * Плавное затухание встроено в шейдер (fadeAll), поэтому в конце нет обрыва.
     */
    public static final float HIT_ANIM_TIME = 2.5f;
    /** Потолок яркости/размера эффекта попадания: максимум 10 тайлов (80 px). */
    public static final float HIT_MAX_TILES = 10.0f;
    /** Максимальный радиус эффекта попадания: 10 тайлов = 80 px (пик яркости). */
    public static final float HIT_RADIUS_MAX_PX = HIT_MAX_TILES * ExoBalance.TILE;
    /**
     * Минимальный радиус эффекта при минимальном уроне: 4 тайла = 32 px.
     * Это масштаб референса: линза занимает ~1.6 гекс-ячейки (CELL_PX = 32 px),
     * а иглы выходят за кромку купола на ~1.2 радиуса эффекта.
     */
    public static final float HIT_RADIUS_MIN_TILES = 4.0f;
    public static final float HIT_RADIUS_MIN_PX = HIT_RADIUS_MIN_TILES * ExoBalance.TILE;
    /** Предельный множитель размера вспышки = 80 / 32 = 2.5 (1x .. HIT_SIZE_MAX). */
    public static final float HIT_SIZE_MAX = HIT_RADIUS_MAX_PX / HIT_RADIUS_MIN_PX;
    /** Минимальная и максимальная яркость эффекта попадания (доля урона 0 → 100% HP). */
    public static final float HIT_BRIGHT_MIN = 0.35f;
    public static final float HIT_BRIGHT_MAX = 1.0f;

    // --- Данные для шейдерных эффектов ---
    private static final float[] hitX = new float[MAX_HITS];
    private static final float[] hitY = new float[MAX_HITS];
    private static final float[] hitAge = new float[MAX_HITS];
    private static final float[] hitStr = new float[MAX_HITS];
    /** Радиус вспышки в px мира (HIT_RADIUS_MIN_PX .. HIT_RADIUS_MAX_PX = 32..80 px). */
    private static final float[] hitSize = new float[MAX_HITS];
    /** Нормированная яркость от урона 0..1 (0 — малый урон, 1 — 100% HP = 10 тайлов). */
    private static final float[] hitBright = new float[MAX_HITS];
    /** Случайный сид на попадание (рандомизация лучей/осколков в шейдере). */
    private static final float[] hitSeed = new float[MAX_HITS];
    /**
     * Накопленная доля урона слота (0..1 от maxHp сегмента): много слабых
     * проджектайлов в одну точку суммируются в один усиливающийся удар (потолок 100%).
     */
    private static final float[] hitDmg = new float[MAX_HITS];
    /**
     * true — прямое попадание (полная светящаяся анимация exo-hit.frag + частицы);
     * false — ненаправленный урон: только мягкая подсветка ячейки купола без частиц.
     */
    private static final boolean[] hitFull = new boolean[MAX_HITS];
    private static final Color[] hitCol = new Color[MAX_HITS];
    private static int hitRingIndex = 0;
    private static float actionPulse = 0f;
    private static float actionPulseTimer = 0f;

    /** Текстура состояний ячеек одного купола (1 тексель = 1 гексагональная ячейка). */
    private static final class StateTexture{
        int size = 0;
        Pixmap pixmap;
        Texture texture;

        void dispose(){
            if(texture != null){
                try{ texture.dispose(); }catch(Throwable ignored){}
                texture = null;
            }
            if(pixmap != null){
                try{ pixmap.dispose(); }catch(Throwable ignored){}
                pixmap = null;
            }
            size = 0;
        }
    }

    public static void reset(){
        disposeStateTextures();
        for(int i = 0; i < MAX_DOMES; i++) visible[i] = null;
        staleTextures.clear();
        hitRingIndex = 0;
        actionPulse = 0f;
        actionPulseTimer = 0f;
        for(int i = 0; i < MAX_HITS; i++){
            hitAge[i] = 0f;
            hitStr[i] = 0f;
            hitSize[i] = HIT_RADIUS_MIN_PX;
            hitBright[i] = 0f;
            hitSeed[i] = 0f;
            hitDmg[i] = 0f;
            hitFull[i] = false;
            hitCol[i] = null;
        }
    }

    public static void dispose(){
        disposeStateTextures();
        staleTextures.clear();
        for(int i = 0; i < MAX_DOMES; i++) visible[i] = null;
        if(quad != null){
            try{ quad.dispose(); }catch(Throwable ignored){}
            quad = null;
        }
        if(domeShader != null){
            try{ domeShader.dispose(); }catch(Throwable ignored){}
            domeShader = null;
        }
        if(impactShader != null){
            try{ impactShader.dispose(); }catch(Throwable ignored){}
            impactShader = null;
        }
        if(auraShader != null){
            try{ auraShader.dispose(); }catch(Throwable ignored){}
            auraShader = null;
        }
        if(hitShader != null){
            try{ hitShader.dispose(); }catch(Throwable ignored){}
            hitShader = null;
        }
        initTried = false;
        shaderOk = false;
    }

    private static void disposeStateTextures(){
        if(stateTextures.isEmpty()) return;
        for(StateTexture st : stateTextures.values()){
            if(st != null) st.dispose();
        }
        stateTextures.clear();
    }

    private static void pruneStateTextures(){
        if(stateTextures.isEmpty()) return;
        staleTextures.clear();
        for(IdentityHashMap.Entry<ShieldCluster, StateTexture> e : stateTextures.entrySet()){
            ShieldCluster k = e.getKey();
            if(k == null || !k.initialized || !ExoShieldManager.clusters.contains(k, true)){
                staleTextures.add(k);
            }
        }
        for(int i = 0; i < staleTextures.size; i++){
            StateTexture st = stateTextures.remove(staleTextures.get(i));
            if(st != null) st.dispose();
        }
        staleTextures.clear();
    }

    private static void ensureInit(){
        if(initTried) return;
        initTried = true;
        try{
            domeShader = new Shader(Shaders.getShaderFi("exo-dome.vert"), Shaders.getShaderFi("exo-dome.frag"));
            impactShader = new Shader(Shaders.getShaderFi("exo-dome.vert"), Shaders.getShaderFi("exo-impact.frag"));
            auraShader = new Shader(Shaders.getShaderFi("exo-dome.vert"), Shaders.getShaderFi("exo-aura.frag"));
            // Аддитивный эффект удара необязателен: если не собрался, купол всё равно работает.
            try{
                hitShader = new Shader(Shaders.getShaderFi("exo-dome.vert"), Shaders.getShaderFi("exo-hit.frag"));
                if(!hitShader.isCompiled()){
                    Log.err("[Partition Shield] exo-hit.frag failed to compile: @", hitShader.getLog());
                    hitShader = null;
                }
            }catch(Throwable t){
                Log.err("[Partition Shield] exo-hit.frag unavailable: @", String.valueOf(t));
                hitShader = null;
            }

            float[] verts = {
                -0.5f, -0.5f,  0.5f, -0.5f,  0.5f, 0.5f,
                -0.5f, -0.5f,  0.5f, 0.5f, -0.5f, 0.5f
            };
            quad = new Mesh(false, 6, 0, new VertexAttribute(2, "a_position"));
            quad.setVertices(verts);
            if(!domeShader.isCompiled()){
                throw new IllegalStateException("exo-dome.frag failed to compile: " + domeShader.getLog());
            }
            shaderOk = true;
            Log.info("[Partition Shield] Dome shaders loaded (v5 hex cells + effects).");
        }catch(Throwable t){
            Log.err("[Partition Shield] Dome shaders unavailable, using fallback renderer: @", String.valueOf(t));
            shaderOk = false;
            dispose();
            initTried = true;
        }
    }

    /**
     * Доля урона (от maxHp сегмента) → фактор яркости/размера 0..1:
     * мягкая кривая sqrt (заметный отклик уже на малом уроне), насыщение при 100% HP.
     * Урон за один выстрел ограничен 100% HP сегмента — это и есть потолок яркости.
     */
    public static float hitDamageFactor(float damageFrac){
        float frac = Mathf.clamp(damageFrac, 0f, 1f);
        return (float)Math.sqrt(frac);
    }

    /**
     * Радиус эффекта попадания в px мира: чем больше урон — тем крупнее/ярче,
     * от 4 тайлов (32 px) до максимума 10 тайлов (80 px) при 100%+ HP за удар.
     */
    public static float hitRadiusPx(float damageFrac){
        return Mathf.lerp(HIT_RADIUS_MIN_PX, HIT_RADIUS_MAX_PX, hitDamageFactor(damageFrac));
    }

    /**
     * Яркость эффекта попадания 0.35..1.0: линейно растёт с фактором урона,
     * максимум (1.0) соответствует потолку 10 тайлов при 100%+ HP сегмента.
     */
    public static float hitBrightness(float damageFrac){
        return Mathf.lerp(HIT_BRIGHT_MIN, HIT_BRIGHT_MAX, hitDamageFactor(damageFrac));
    }

    /**
     * Усиление аддитивного свечения удара (exo-hit.frag) по фактору урона 0..1:
     * выпуклая кривая b^1.5 от HIT_GLOW_MIN (слабый удар) до HIT_GLOW_MAX (100% HP).
     */
    public static float hitGlowGain(float damageFactor){
        float b = Mathf.clamp(damageFactor, 0f, 1f);
        return Mathf.lerp(HIT_GLOW_MIN, HIT_GLOW_MAX, b * (float)Math.sqrt(b));
    }

    /** Множитель размера вспышки от доли урона: 1..HIT_SIZE_MAX (32 px .. 80 px = 4..10 тайлов). */
    public static float hitFlashScale(float damageFrac){
        return hitRadiusPx(damageFrac) / HIT_RADIUS_MIN_PX;
    }

    /** Обратная к hitFlashScale: масштаб размера → доля урона (sqrt-кривая). */
    private static float sizeScaleToDamageFrac(float sizeScale){
        if(HIT_SIZE_MAX <= 1f) return 0f;
        float d = (Mathf.clamp(sizeScale, 1f, HIT_SIZE_MAX) - 1f) / (HIT_SIZE_MAX - 1f);
        return d * d;
    }

    /** Вызывается при прямом попадании в щит (минимальный урон → минимальный радиус/яркость). */
    public static void registerHit(float worldX, float worldY, float strength, Color color){
        registerHit(worldX, worldY, strength, 1f, color);
    }

    /**
     * Прямое попадание с масштабом размера вспышки (см. {@link #hitFlashScale(float)}):
     * 1 → 32 px (4 тайла), HIT_SIZE_MAX (2.5) → 80 px (10 тайлов). Пока анимация
     * свежая, попадания в ту же точку НАКАПЛИВАЮТ урон (сумма долей до 100% HP):
     * много слабых проджектайлов дают одну растущую вспышку, а не перезапуск.
     */
    public static void registerHit(float worldX, float worldY, float strength, float sizeScale, Color color){
        registerHit(worldX, worldY, strength, sizeScale, color, true);
    }

    /**
     * Ненаправленный урон (splash/взрыв/без точки контакта): щит только мягко
     * подсвечивается в ячейке — без аддитивной анимации удара и без частиц.
     * Накопление урона работает так же, как у прямых попаданий.
     */
    public static void registerGlowHit(float worldX, float worldY, float strength, float sizeScale, Color color){
        registerHit(worldX, worldY, strength, sizeScale, color, false);
    }

    /** Ненаправленный урон без заданного масштаба урона (минимальная подсветка). */
    public static void registerGlowHit(float worldX, float worldY, float strength, Color color){
        registerGlowHit(worldX, worldY, strength, 1f, color);
    }

    private static void registerHit(float worldX, float worldY, float strength, float sizeScale, Color color, boolean full){
        float scl = Mathf.clamp(sizeScale, 1f, HIT_SIZE_MAX);
        float rad = HIT_RADIUS_MIN_PX * scl;
        float str = Mathf.clamp(strength);
        float frac = sizeScaleToDamageFrac(scl);

        // Склеиваем попадания в одном и том же месте (та же ячейка/точка кромки), пока
        // анимация ещё не начала плавно гаснуть: шквальный огонь накапливает урон в одной
        // вспышке и не перезаписывает её возраст/слоты — звезда и иглы успевают раскрыться.
        // Прямые попадания и ненаправленные подсветки не смешиваются между собой.
        int slot = -1;
        for(int i = 0; i < MAX_HITS; i++){
            if(hitAge[i] <= 0f || hitAge[i] >= HIT_ANIM_TIME) continue;
            if(hitFull[i] != full) continue;
            if(hitAge[i] > HIT_ANIM_TIME * 0.52f) continue; // начавшую гаснуть вспышку не оживляем — пусть догорает
            // Для подсветки ячейки склеиваем только попадания в ту же точку (центр ячейки),
            // чтобы splash по соседним гексам подсвечивал каждую задетую ячейку отдельно.
            float mergeR = full ? Math.max(14f, Math.max(hitSize[i], rad) * 0.55f) : 8f;
            if(Mathf.dst2(worldX, worldY, hitX[i], hitY[i]) <= mergeR * mergeR){
                slot = i;
                break;
            }
        }
        if(slot < 0){
            slot = hitRingIndex;
            hitRingIndex = (hitRingIndex + 1) % MAX_HITS;
            hitX[slot] = worldX;
            hitY[slot] = worldY;
            hitStr[slot] = 0f;
            hitSize[slot] = HIT_RADIUS_MIN_PX;
            hitBright[slot] = 0f;
            hitDmg[slot] = 0f;
            hitFull[slot] = full;
            // Новый случайный сид на каждое попадание — иглы/осколки каждый раз разные.
            hitSeed[slot] = Mathf.random(0f, 97f);
            hitAge[slot] = 0.0001f; // активен с первого кадра
        }
        hitStr[slot] = Math.max(hitStr[slot], str);
        // Накапливаем урон: много проджектайлов = одна усиливающаяся вспышка, потолок 100% HP.
        hitDmg[slot] = Mathf.clamp(hitDmg[slot] + frac, 0f, 1f);
        float factor = hitDamageFactor(hitDmg[slot]);
        hitSize[slot] = Mathf.lerp(HIT_RADIUS_MIN_PX, HIT_RADIUS_MAX_PX, factor);
        hitBright[slot] = factor;
        if(hitCol[slot] == null) hitCol[slot] = new Color();
        hitCol[slot].set(color == null ? fallbackTint : color);
    }

    /** Вызывается при действии игрока (стройка/клик/настройка). */
    public static void triggerActionPulse(){
        actionPulse = 1f;
        actionPulseTimer = 0.6f; // длительность в секундах
    }

    /** Обновление таймеров эффектов. Вызывается каждый кадр. */
    public static void updateEffects(float dt){
        // Затухание actionPulse
        if(actionPulse > 0f){
            actionPulseTimer -= dt;
            actionPulse = Mathf.clamp(actionPulseTimer / 0.6f);
            if(actionPulseTimer <= 0f) actionPulse = 0f;
        }
        // Старение ударов (2.5 с — скорость анимации вдвое выше прежних 5 с)
        for(int i = 0; i < MAX_HITS; i++){
            if(hitAge[i] > 0f){
                hitAge[i] += dt;
                if(hitAge[i] >= HIT_ANIM_TIME + 0.01f) hitAge[i] = 0f;
            }
        }
    }

    public static void draw(){
        if(Vars.headless || Vars.state == null || !Vars.state.isGame()) return;
        // Mindustry рендерит диапазон Layer.shields ± 1 (124..126) в effectBuffer и затем
        // прогоняет его через Shaders.shield (волнистый сдвиг выборки, ступенчатое
        // расширение и тёмная 18%-я заливка). Поэтому купол рисуем ВЫШЕ этого прохода:
        // 126.5 — после blit'а щит-шейдера, но ниже weather (130) и light (140).
        Draw.draw(Layer.shields + 1.5f, ExoRenderer::drawLayer);
    }

    private static void drawLayer(){
        // Time.delta в Mindustry измеряется в «кадрах 60 Гц»; переводим в секунды.
        float dtSec = Mathf.clamp(Time.delta / 60f, 0f, 0.1f);
        // Обновляем таймеры эффектов
        updateEffects(dtSec);

        Seq<ShieldCluster> list = ExoShieldManager.clusters;
        pruneStateTextures();

        // Очистка массива видимых кластеров перед заполнением.
        for(int i = 0; i < MAX_DOMES; i++) visible[i] = null;

        float camX = Core.camera.position.x;
        float camY = Core.camera.position.y;
        float halfW = Core.camera.width * 0.5f + 64f;
        float halfH = Core.camera.height * 0.5f + 64f;

        int count = 0;
        for(int i = 0; i < list.size && count < MAX_DOMES; i++){
            ShieldCluster c = list.get(i);
            if(c == null || !c.initialized) continue;
            // Неактивный/офлайн щит не показываем вообще — ни купола, ни шаблона.
            if(!c.online) continue;
            float R = c.radiusPx();
            if(R <= 0.5f) continue;
            // Квад купола (эффект попадания рисуется своим квадом в drawHitEffects).
            float ext = R * QUAD_EXTENT;
            if(c.x + ext < camX - halfW || c.x - ext > camX + halfW) continue;
            if(c.y + ext < camY - halfH || c.y - ext > camY + halfH) continue;
            visible[count++] = c;
        }

        if(count > 0){
            ensureInit();
            Draw.flush();

            // Купола рисуются normal-блендингом: плотная тёмная насыщенная плёнка
            // (straight alpha из exo-dome.frag); ореол и эффекты — аддитивно.
            Draw.blend(Blending.normal);

            for(int i = 0; i < count; i++){
                ShieldCluster c = visible[i];
                visible[i] = null;
                if(c == null) continue;
                float R = c.radiusPx();
                if(shaderOk){
                    StateTexture st = updateStateTexture(c, dtSec);
                    if(st != null){
                        drawDome(c, R, st);
                        continue;
                    }
                }
                drawFallback(c, R);
            }

            Draw.blend(Blending.normal);
        }

        // Вспышки/осколки/искры ExoFx рисуются аддитивно поверх куполов.
        ExoFx.draw();

        // Светящийся эффект попадания — ПОСЛЕДНИМ аддитивным проходом, поверх осколков и искр:
        // линза, звезда, иглы и гало реально добавляют свет к кадру и не тонут в облаке частиц.
        drawHitEffects();
    }

    /** Рисует основной купол через exo-dome.frag. */
    private static void drawDome(ShieldCluster c, float R, StateTexture st){
        // Круговая волна апгрейда убрана: u_progress больше не передаётся в шейдер.

        // Чистый цвет команды: затемнение/насыщенность и осветление считает шейдер.
        tmpColor.set(c.team.color);

        float glitch = c.glitchAmount();
        float domeHeatFrac = Mathf.clamp(c.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY, 0f, 1f);
        float over = Math.max(
            Mathf.clamp((c.coreHeatFrac - ExoBalance.CORE_HEAT_BOOST_END) / (1f - ExoBalance.CORE_HEAT_BOOST_END), 0f, 1f),
            Mathf.clamp((domeHeatFrac - 0.72f) / 0.28f, 0f, 1f)
        );
        float online = c.online ? 1f : 0f;
        // Квад купола постоянный: эффект попадания рисуется своим квадом (drawHitEffects).
        float quadExtent = QUAD_EXTENT;
        float quadSize = R * quadExtent * 2f;

        // --- Вычисление среднего HP купола ---
        float avgHp = 0f;
        int hpCount = 0;
        for(Segment s : c.segs){
            if(s.active()){
                avgHp += s.hpFrac();
                hpCount++;
            }
        }
        if(hpCount > 0) avgHp /= hpCount;

        domeShader.bind();
        domeShader.setUniformMatrix4("u_projTrans", Core.camera.mat);
        domeShader.setUniformf("u_center", c.x, c.y);
        domeShader.setUniformf("u_quadSize", quadSize);
        domeShader.setUniformf("u_extent", quadExtent);
        domeShader.setUniformf("u_color", tmpColor.r, tmpColor.g, tmpColor.b, 1f);
        domeShader.setUniformf("u_time", Time.globalTime * 0.001f);
        domeShader.setUniformf("u_glitch", c.glitchAmount());
        domeShader.setUniformf("u_online", online);
        domeShader.setUniformf("u_throttle", over);
        domeShader.setUniformf("u_shape", (float)c.shape.id);
        domeShader.setUniformf("u_px", 1f / Math.max(1f, R));
        domeShader.setUniformf("u_arcStart", c.arcStartStep * (float)ExoBalance.ARC_STEP_DEG);
        domeShader.setUniformf("u_arcSpan", c.arcSpanSteps * (float)ExoBalance.ARC_STEP_DEG);

        float boost = Mathf.clamp((c.coreHeatMult - 1f) / (ExoBalance.CORE_HEAT_BOOST - 1f), 0f, 1f);
        domeShader.setUniformf("u_boost", boost);
        domeShader.setUniformf("u_domeHeat", Mathf.clamp(c.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY, 0f, 1f));
        domeShader.setUniformf("u_fuel", (float)c.fuelKind);
        domeShader.setUniformf("u_cell", ExoBalance.CELL_PX / Math.max(1f, R));
        domeShader.setUniformf("u_gridHalf", (float)c.gridHalf());
        domeShader.setUniformf("u_gridSize", (float)st.size);

        // --- Интерактивные/боевые uniform-ы ---
        domeShader.setUniformf("u_avgHp", avgHp);

        // В шейдер купола передаём 4 последних зарегистрированных попадания.
        for(int k = 0; k < DOME_HIT_SLOTS; k++){
            int i = ((hitRingIndex - 1 - k) % MAX_HITS + MAX_HITS) % MAX_HITS;
            boolean live = hitAge[i] > 0f && hitAge[i] < HIT_ANIM_TIME;
            domeShader.setUniformf("u_hitPos[" + k + "]",
                live ? (hitX[i] - c.x) / R : 99f,
                live ? (hitY[i] - c.y) / R : 99f);
            domeShader.setUniformf("u_hitAge[" + k + "]", live ? hitAge[i] : 0f);
            domeShader.setUniformf("u_hitStr[" + k + "]", live ? hitStr[i] : 0f);
            // Нормированная яркость от урона 0..1 (для мягкого отклика ячейки).
            domeShader.setUniformf("u_hitBright[" + k + "]", live ? hitBright[i] : 0f);
            // 1 — ненаправленный урон: только усиленная подсветка ячейки без частиц/анимации.
            domeShader.setUniformf("u_hitGlow[" + k + "]", live && !hitFull[i] ? 1f : 0f);
        }

        st.texture.bind(0);
        domeShader.setUniformi("u_state", 0);

        // Плотная тёмная насыщенная плёнка купола: normal-blend со straight alpha из шейдера.
        Blending.normal.apply();
        quad.render(domeShader, Gl.triangles);

        // Мягкий внешний ореол купола (exo-aura.frag) — аддитивно поверх.
        if(auraShader != null && auraShader.isCompiled()){
            auraShader.bind();
            auraShader.setUniformMatrix4("u_projTrans", Core.camera.mat);
            auraShader.setUniformf("u_center", c.x, c.y);
            auraShader.setUniformf("u_quadSize", quadSize);
            auraShader.setUniformf("u_extent", quadExtent);
            auraShader.setUniformf("u_color", tmpColor.r, tmpColor.g, tmpColor.b, 1f);
            auraShader.setUniformf("u_time", Time.globalTime * 0.001f);
            auraShader.setUniformf("u_health", avgHp);
            auraShader.setUniformf("u_boost", boost);
            auraShader.setUniformf("u_heat", Mathf.clamp(c.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY, 0f, 1f));
            auraShader.setUniformf("u_shape", (float)c.shape.id);
            auraShader.setUniformf("u_arcStart", c.arcStartStep * (float)ExoBalance.ARC_STEP_DEG);
            auraShader.setUniformf("u_arcSpan", c.arcSpanSteps * (float)ExoBalance.ARC_STEP_DEG);
            Blending.additive.apply();
            quad.render(auraShader, Gl.triangles);
            Blending.normal.apply();
        }
    }

    /** Ближайший онлайн-купол, к кромке которого относится точка удара (нужен для нормали). */
    private static ShieldCluster nearestDomeForHit(float x, float y){
        Seq<ShieldCluster> list = ExoShieldManager.clusters;
        ShieldCluster best = null;
        float bestScore = Float.MAX_VALUE;
        for(int i = 0; i < list.size; i++){
            ShieldCluster c = list.get(i);
            if(c == null || !c.initialized || !c.online) continue;
            float R = c.radiusPx();
            if(R <= 0.5f) continue;
            float dist = Mathf.dst(x, y, c.x, c.y);
            if(dist > R * 1.12f + 8f) continue;
            float score = Math.abs(dist - R);
            if(score < bestScore){
                bestScore = score;
                best = c;
            }
        }
        return best;
    }

    /**
     * Аддитивный проход эффектов попадания (exo-hit.frag): для каждого активного
     * удара рисуется квад радиусом HIT_QUAD_EXTENT * hitSize[i] (4..10 тайлов = 32..80 px)
     * с Blending.additive, поэтому линза, звезда, иглы и гало светятся поверх купола
     * и выходят за его кромку. Яркость растёт с долей урона (hitBright 0..1).
     */
    private static void drawHitEffects(){
        if(hitShader == null || !hitShader.isCompiled()) return;
        boolean bound = false;
        // Масштаб мира (экранных px на мировую единицу) в этой версии игры.
        float zoom = Math.max(0.05f, Vars.renderer.getDisplayScale());
        for(int i = 0; i < MAX_HITS; i++){
            // Ненаправленный урон (hitFull == false) остаётся только подсветкой купола:
            // аддитивная линза/звезда/иглы и частицы для него не рисуются.
            if(!hitFull[i]) continue;
            if(hitAge[i] <= 0f || hitAge[i] >= HIT_ANIM_TIME || hitStr[i] <= 0.01f) continue;
            ShieldCluster c = nearestDomeForHit(hitX[i], hitY[i]);
            if(c == null) continue;

            float dx = hitX[i] - c.x, dy = hitY[i] - c.y;
            float dl = (float)Math.sqrt(dx * dx + dy * dy);
            if(dl < 1e-3f){ dx = 1f; dy = 0f; dl = 1f; }

            float rad = Mathf.clamp(hitSize[i], HIT_RADIUS_MIN_PX, HIT_RADIUS_MAX_PX);
            // Яркость: выпуклая кривая по фактору урона — малый урон мягко светится,
            // 100% HP сегмента даёт максимальное свечение (HIT_GLOW_MAX).
            float gain = hitGlowGain(hitBright[i]);

            if(!bound){
                hitShader.bind();
                hitShader.setUniformMatrix4("u_projTrans", Core.camera.mat);
                hitShader.setUniformf("u_time", Time.globalTime * 0.001f);
                Blending.additive.apply();
                bound = true;
            }
            Color col = hitCol[i] == null ? fallbackTint : hitCol[i];
            hitShader.setUniformf("u_center", hitX[i], hitY[i]);
            hitShader.setUniformf("u_quadSize", rad * HIT_QUAD_EXTENT * 2f);
            hitShader.setUniformf("u_extent", HIT_QUAD_EXTENT);
            hitShader.setUniformf("u_color", col.r, col.g, col.b, 1f);
            hitShader.setUniformf("u_age", hitAge[i]);
            hitShader.setUniformf("u_strength", hitStr[i] * gain);
            hitShader.setUniformf("u_seed", hitSeed[i]);
            hitShader.setUniformf("u_dir", dx / dl, dy / dl);
            // Размер пикселя экрана в единицах радиуса эффекта — для чёткого AA игл.
            hitShader.setUniformf("u_px", 1f / (zoom * Math.max(1f, rad)));
            quad.render(hitShader, Gl.triangles);
        }
        if(bound) Blending.normal.apply();
    }

    /** Рисует эффекты попаданий (exo-impact). */
    private static void drawEffects(){
        if(!shaderOk) return;

        // --- exo-impact: вспышки попаданий (квад с exo-dome.vert, v_uv 0..1) ---
        for(int i = 0; i < 4; i++){
            if(hitAge[i] > 0f && hitAge[i] < HIT_ANIM_TIME && hitStr[i] > 0.01f && impactShader != null && impactShader.isCompiled()){
                float progress = Mathf.clamp(hitAge[i] / HIT_ANIM_TIME, 0f, 1f);
                float size = 52f + 44f * progress; // мировой размер квада растёт с волной
                Color col = hitCol[i] == null ? fallbackTint : hitCol[i];

                impactShader.bind();
                impactShader.setUniformMatrix4("u_projTrans", Core.camera.mat);
                impactShader.setUniformf("u_center", hitX[i], hitY[i]);
                impactShader.setUniformf("u_quadSize", size);
                impactShader.setUniformf("u_extent", 1f);
                impactShader.setUniformf("u_color", col.r, col.g, col.b, 1f);
                impactShader.setUniformf("u_progress", progress);
                impactShader.setUniformf("u_seed", (float)i + hitX[i] * 0.01f + hitY[i] * 0.01f);
                impactShader.setUniformf("u_strength", hitStr[i]);

                Blending.additive.apply();
                quad.render(impactShader, Gl.triangles);
                Blending.normal.apply();
            }
        }
    }

    /**
     * Собирает/обновляет RGBA-текстуру состояний ячеек купола.
     * Байты: R = state (0..3) | (фаза пульса регенерации 0..63 << 2),
     * G = HP-доля 0..255, B = tier (0..127) | флаг healing (0x80),
     * A = прогресс мягкого появления renderFade (0..1) для активной ячейки.
     * Фаза пульса регенерации хранится в старших 6 битах R, чтобы шейдер рисовал
     * плавное высветление ячейки (без анимации удара, волн и частиц).
     */
    private static StateTexture updateStateTexture(ShieldCluster c, float dtSec){
        int half = Math.max(1, c.gridHalf());
        int need = half * 2 + 1;
        int size = 1;
        while(size < need) size <<= 1;

        StateTexture st = stateTextures.get(c);
        if(st == null){
            st = new StateTexture();
            stateTextures.put(c, st);
        }
        try{
            if(st.texture == null || st.pixmap == null || st.size != size){
                st.dispose();
                st.size = size;
                st.pixmap = new Pixmap(size, size);
                st.texture = new Texture(size, size);
                st.texture.setFilter(Texture.TextureFilter.nearest);
                st.texture.setWrap(Texture.TextureWrap.clampToEdge);
            }
            st.pixmap.fill(0);

            for(Segment seg : c.segs){
                int ix = seg.q + half;
                int iy = seg.r + half;
                if(ix < 0 || iy < 0 || ix >= size || iy >= size) continue;

                int state, g, aux;
                int healPhase = 0;
                boolean activeNow = seg.active();
                boolean upgradingNow = activeNow && seg.upgrading();
                boolean wasUpgrading = seg.renderWasUpgrading;
                boolean healing = false;
                if(activeNow){
                    float fracNow = Mathf.clamp(seg.hpFrac());
                    g = Math.round(fracNow * 255f);
                    if(!seg.renderWasActive){
                        // Ячейка только что появилась/починена: стартуем с яркой кристаллизации.
                        seg.renderFade = 0f;
                        seg.renderPrevFrac = -1f;
                        seg.renderWasRegen = false;
                        seg.renderHealTimer = 0f;
                        seg.renderWasUpgrading = upgradingNow;
                    }else if(wasUpgrading && !upgradingNow){
                        // Апгрейд только что завершён (или отменён): плавное «оседание» —
                        // запускаем мягкий пульс регенерации, без резкого скачка цвета.
                        seg.renderHealTimer = ExoBalance.HEAL_WAVE_TIME;
                        seg.renderWasRegen = true;
                        seg.renderPrevFrac = fracNow;
                        seg.renderWasUpgrading = false;
                    }else{
                        seg.renderWasUpgrading = upgradingNow;
                    }
                    // Пульс регенерации (чуть светлее + плавное мерцание яркости) запускается
                    // только по событию:
                    //  - HP упала (урон): текущий пульс прерывается, следующее восстановление
                    //    запустит новый;
                    //  - HP снова растёт после паузы/урона (renderWasRegen == false): старт пульса.
                    // Пока HP растёт непрерывно, цикл перезапускается только когда предыдущий
                    // полностью погас (healPulse = 0 на концах), поэтому пульсация плавная.
                    if(seg.renderPrevFrac >= 0f){
                        if(fracNow < seg.renderPrevFrac - 1e-4f){
                            seg.renderHealTimer = 0f;
                            seg.renderWasRegen = false;
                        }else if(fracNow > seg.renderPrevFrac + 1e-4f){
                            if(!seg.renderWasRegen || seg.renderHealTimer <= 0f){
                                seg.renderHealTimer = ExoBalance.HEAL_WAVE_TIME;
                            }
                            seg.renderWasRegen = true;
                        }
                    }
                    seg.renderPrevFrac = fracNow;
                    if(seg.renderHealTimer > 0f){
                        seg.renderHealTimer = Math.max(0f, seg.renderHealTimer - dtSec);
                        healPhase = Math.round((1f - seg.renderHealTimer / ExoBalance.HEAL_WAVE_TIME) * 63f);
                    }
                    // На последнем кадре таймер уже 0, но фаза 63 — пульс плавно догорает.
                    if(seg.renderHealTimer > 0f || healPhase > 0) healing = true;
                    seg.renderFade = Mathf.clamp(seg.renderFade + dtSec / Math.max(0.05f, ExoBalance.CELL_FADE_IN_TIME), 0f, 1f);
                    seg.renderWasActive = true;
                    if(seg.upgrading()){
                        state = 3;
                        aux = Math.round(Mathf.clamp(seg.assemble) * 255f);
                    }else{
                        state = 1;
                        aux = Math.round(Mathf.clamp(seg.renderFade) * 255f);
                    }
                }else if(seg.assembling){
                    seg.renderWasActive = false;
                    seg.renderFade = 0f;
                    seg.renderPrevFrac = -1f;
                    seg.renderWasRegen = false;
                    seg.renderHealTimer = 0f;
                    seg.renderWasUpgrading = false;
                    state = 2;
                    g = aux = Math.round(Mathf.clamp(seg.assemble) * 255f);
                }else{
                    seg.renderWasActive = false;
                    seg.renderFade = 0f;
                    seg.renderPrevFrac = -1f;
                    seg.renderWasRegen = false;
                    seg.renderHealTimer = 0f;
                    seg.renderWasUpgrading = false;
                    state = 0;
                    g = 0;
                    aux = (seg.broken && seg.tierLevel > 0) ? 1 : 0;
                }
                // Старший бит байта tier — флаг активной регенерации (tier <= 10).
                // Фаза пульса (0..63) пакуется в биты 2..7 байта state (state занимает 0..3).
                int tier = Mathf.clamp(seg.tierLevel, 0, 127) | (healing ? 0x80 : 0);
                int stateByte = (state & 0x03) | ((healPhase & 0x3F) << 2);
                int rgba = ((stateByte & 0xFF) << 24) | ((g & 0xFF) << 16) | ((tier & 0xFF) << 8) | (aux & 0xFF);
                st.pixmap.set(ix, iy, rgba);
            }

            st.texture.draw(st.pixmap);
            return st;
        }catch(Throwable t){
            Log.err("[Partition Shield] Shield state texture failed, using fallback: @", String.valueOf(t));
            StateTexture removed = stateTextures.remove(c);
            if(removed != null) removed.dispose();
            else st.dispose();
            return null;
        }
    }

    /**
     * Тёмная насыщенная палитра купола (синхронизирована с exo-dome.frag):
     * низ HP / начало появления — тёмный насыщенный вариант цвета команды,
     * высокий HP — чуть более холодный и насыщенный цвет команды, затемнённый на ~14%.
     * Мягкий тёплый оттенок при низком HP — лишь лёгкий акцент, без белых/ярких вспышек.
     */
    private static void healthColor(Color team, float hp, Color out){
        Color t = team == null ? fallbackTint : team;
        float h = Mathf.clamp(hp);
        float l = 0.299f * t.r + 0.587f * t.g + 0.114f * t.b;
        // brightTeamColor = clamp(mix(rich(sat=1.38), white, 0.16) * 1.10) — как в шейдере.
        float rr = Mathf.clamp(l + (t.r - l) * 1.38f, 0f, 1f);
        float rg = Mathf.clamp(l + (t.g - l) * 1.38f, 0f, 1f);
        float rb = Mathf.clamp(l + (t.b - l) * 1.38f, 0f, 1f);
        float highR = Mathf.clamp((rr + (1f - rr) * 0.16f) * 1.10f, 0f, 1f);
        float highG = Mathf.clamp((rg + (1f - rg) * 0.16f) * 1.10f, 0f, 1f);
        float highB = Mathf.clamp((rb + (1f - rb) * 0.16f) * 1.10f, 0f, 1f);
        // lo = mix(hi * 0.62, (1.0, 0.32, 0.10), 0.58)
        float lowR = highR * 0.62f * 0.42f + 1.0f * 0.58f;
        float lowG = highG * 0.62f * 0.42f + 0.32f * 0.58f;
        float lowB = highB * 0.62f * 0.42f + 0.10f * 0.58f;
        float k = Mathf.clamp((h - 0.04f) / 0.72f);
        k = k * k * (3f - 2f * k);
        float r = lowR + (highR - lowR) * k;
        float g = lowG + (highG - lowG) * k;
        float b = lowB + (highB - lowB) * k;
        float low = Mathf.clamp((0.40f - h) / 0.40f);
        low = low * low * 0.50f;
        r += (1.0f - r) * low;
        g += (0.36f - g) * low;
        b += (0.12f - b) * low;
        out.set(r, g, b, 1f);
    }

    /** Приглушённый старт появления ячейки для fallback-рендера (0.55 от яркого цвета команды). */
    private static void darkTeamColor(Color team, Color out){
        Color t = team == null ? fallbackTint : team;
        float l = 0.299f * t.r + 0.587f * t.g + 0.114f * t.b;
        float rr = Mathf.clamp(l + (t.r - l) * 1.38f, 0f, 1f);
        float rg = Mathf.clamp(l + (t.g - l) * 1.38f, 0f, 1f);
        float rb = Mathf.clamp(l + (t.b - l) * 1.38f, 0f, 1f);
        float highR = Mathf.clamp((rr + (1f - rr) * 0.16f) * 1.10f, 0f, 1f);
        float highG = Mathf.clamp((rg + (1f - rg) * 0.16f) * 1.10f, 0f, 1f);
        float highB = Mathf.clamp((rb + (1f - rb) * 0.16f) * 1.10f, 0f, 1f);
        out.set(highR * 0.55f, highG * 0.55f, highB * 0.55f, 1f);
    }

    /** Простой рендер без шейдера: крупные светящиеся гексагональные ячейки по динамической сетке. */
    private static void drawFallback(ShieldCluster c, float R){
        Draw.blend(Blending.additive);
        float hexR = ExoBalance.HEX_RADIUS_PX * 0.92f;
        float domeHeat = c.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY;
        float over = Math.max(
            Mathf.clamp((c.coreHeatFrac - ExoBalance.CORE_HEAT_BOOST_END) / (1f - ExoBalance.CORE_HEAT_BOOST_END), 0f, 1f),
            Mathf.clamp((domeHeat - 0.72f) / 0.28f, 0f, 1f)
        );

        for(Segment s : c.segs){
            float sx = c.segmentX(s), sy = c.segmentY(s);
            boolean act = s.active();
            if(act){
                float health = s.hpFrac();
                // Плавное появление/ремонт: тёмный насыщенный оттенок команды -> полный цвет.
                float appear = s.upgrading() ? 1f : Mathf.clamp(s.renderFade);
                float k = appear * appear * (3f - 2f * appear);
                healthColor(c.team.color, health, fallbackColor);
                darkTeamColor(c.team.color, fallbackDark);
                fallbackColor.lerp(fallbackDark, 1f - k);
                if(s.upgrading()) fallbackColor.lerp(fallbackGold, 0.35f);
                if(over > 0.01f) fallbackColor.lerp(fallbackEmber, 0.22f * over);
                float vis = (0.35f + 0.65f * health) * (0.40f + 0.60f * k);
                Draw.color(fallbackColor, (0.16f + 0.15f * health) * vis * (0.75f + 0.35f * over));
                Fill.poly(sx, sy, 6, hexR, 30f);
                Draw.color(fallbackColor, (0.28f + 0.30f * health) * vis);
                Lines.stroke(1.1f);
                Lines.poly(sx, sy, 6, hexR, 30f);
            }else if(s.assembling){
                float prog = Mathf.clamp(s.assemble);
                fallbackColor.set(c.team.color).lerp(LIGHT_TINT[0], LIGHT_TINT[1], LIGHT_TINT[2], 1f, 0.20f);
                if(s.tierLevel > 0) fallbackColor.lerp(fallbackGold, 0.45f);
                Draw.color(fallbackColor, 0.07f + 0.16f * prog);
                Fill.poly(sx, sy, 6, hexR * (0.55f + 0.35f * prog), 30f);
                Draw.color(fallbackColor, 0.20f + 0.34f * prog);
                Lines.stroke(1.2f);
                Lines.poly(sx, sy, 6, hexR, 30f);
            }else if(s.broken && s.tierLevel > 0){
                Draw.color(fallbackEmber, 0.15f + 0.08f * Mathf.sin(Time.globalTime * 0.004f + s.q * 1.7f + s.r * 2.3f));
                Lines.stroke(1.05f);
                Lines.poly(sx, sy, 6, hexR, 30f);
            }
        }

        Lines.stroke(1f);
        tmpColor.set(c.team.color).lerp(LIGHT_TINT[0], LIGHT_TINT[1], LIGHT_TINT[2], 1f, 0.18f);
        if(c.arcSpanSteps < ExoBalance.ARC_STEPS){
            c.shape.drawOutline(c.x, c.y, R, Math.max(1f, R * 0.003f), tmpColor);
            c.shape.drawArcOutline(c.x, c.y, R, c.arcStartStep * ExoBalance.ARC_STEP_DEG,
                c.arcSpanSteps * ExoBalance.ARC_STEP_DEG, Math.max(1.5f, R * 0.006f), tmpColor);
        }else{
            c.shape.drawOutline(c.x, c.y, R, Math.max(1.5f, R * 0.006f), tmpColor);
        }
        Draw.color();
        Lines.stroke(1f);
        Draw.blend(Blending.normal);
    }
}
