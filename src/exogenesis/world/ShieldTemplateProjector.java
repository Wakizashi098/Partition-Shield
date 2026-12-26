package exogenesis.world;

import arc.Core;
import arc.graphics.Blending;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Mathf;
import arc.scene.ui.layout.Table;
import arc.util.Time;
import arc.util.io.Reads;
import arc.util.io.Writes;
import exogenesis.ExoBalance;
import exogenesis.ExoConfig;
import exogenesis.ExoMod;
import exogenesis.shield.DomeSnapshot;
import exogenesis.shield.ExoFx;
import exogenesis.shield.ExoShieldManager;
import exogenesis.shield.ShieldCluster;
import exogenesis.shield.ShieldShape;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.graphics.Pal;
import mindustry.type.Category;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.ui.Bar;
import mindustry.world.Block;
import mindustry.world.meta.BlockGroup;
import mindustry.world.meta.Stat;
import mindustry.world.meta.StatUnit;

/**
 * Проектор шаблона щита (купол). Задаёт форму и угловой сектор щита (1–360° с шагом 45°),
 * является якорем купола и его зоной. Сам не строит сегменты: их устанавливают проекторы щита.
 *
 * Каждая установленная часть щита оплачивается шаблоном: 25 обычной энергии + до 5 SuperCooledCryogen
 * (сколько есть в баке; каждая единица снимает 5 тепла, без охлада часть добавляет +25 тепла).
 * Тепло купола 0..1000, пассивно остывает на 8/с; пока купол горячий, шаблон плавно тянет охлад из
 * бака (до 40 ед./с). При 1000 новые части не ставятся. Потребляет обычную энергию в буфер под установку и топливо
 * (уголь / торий / кинетический сплав = surge alloy), пока щит существует.
 */
public class ShieldTemplateProjector extends Block{
    public ShieldTemplateProjector(String name){
        super(name);
        size = 4;
        health = 900;
        armor = 2f;
        hasItems = true;
        itemCapacity = ExoBalance.TEMPLATE_ITEM_CAPACITY;
        hasPower = true;
        hasLiquids = true;
        liquidCapacity = ExoBalance.TEMPLATE_LIQUID_CAPACITY;
        update = true;
        solid = true;
        sync = true;
        configurable = true;
        saveConfig = true;
        rotate = false;
        group = BlockGroup.projectors;
        // Обычная энергия нужна только для зарядки буфера под установку частей (25 за часть).
        consumePowerDynamic(0f, (Building b) ->
            b instanceof ShieldTemplateProjectorBuild t ? t.requestedPowerNow() : 0f);
        requirements(Category.defense, ItemStack.with(
            Items.copper, 140,
            Items.lead, 110,
            Items.silicon, 120,
            Items.metaglass, 80,
            Items.titanium, 70
        ));
        alwaysUnlocked = true;
    }

    @Override
    public void setStats(){
        super.setStats();
        ExoMod.addInfo(stats, "shield-template-projector", 5);
    }

    @Override
    public void setBars(){
        super.setBars();
        addBar("exo-template-charge", (ShieldTemplateProjectorBuild build) -> new Bar(
            () -> "Template power: " + (int)Math.min(Integer.MAX_VALUE, build.templateCharge),
            () -> Color.valueOf("5fd0ff"),
            () -> build.chargeTarget <= 0.001 ? 0f : (float)Math.max(0.0, Math.min(1.0, build.templateCharge / build.chargeTarget))
        ));
        addBar("exo-template-heat", (ShieldTemplateProjectorBuild build) -> new Bar(
            () -> "Dome heat " + (build.cluster == null ? 0 : Math.round(build.cluster.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY * 100f)) + "%",
            () -> Color.valueOf("ffb35c").lerp(Color.valueOf("ff5a3c"), build.cluster == null ? 0f : build.cluster.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY),
            () -> build.cluster == null ? 0f : Mathf.clamp(build.cluster.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY)
        ));
        addBar("exo-template-fuel", (ShieldTemplateProjectorBuild build) -> new Bar(
            () -> "Fuel: " + (build.cluster == null ? "None" : ExoBalance.fuelName(build.cluster.fuelKind)),
            () -> Color.valueOf("ffd86b"),
            () -> build.items == null ? 0f : (float)build.items.total() / Math.max(1, build.block.itemCapacity)
        ));
    }

    public class ShieldTemplateProjectorBuild extends Building{
        public transient ShieldCluster cluster;

        /** Буфер обычной энергии под установку частей щита. */
        public double templateCharge = 0.0;
        /** Желаемый уровень буфера (задаётся запросом на установку части). */
        public double chargeTarget = 0.0;
        public double totalTemplatePowerSpent = 0.0;
        public int piecesInstalled = 0;

        /** Форма и угловая зона купола (настраивается игроком). */
        public ShieldShape shape = ShieldShape.circle;
        public int arcStartStep = 0;
        public int arcSpanSteps = ExoBalance.ARC_STEPS;

        /** Синхронизированный/сохранённый снимок купола (клиент и загрузка мира). */
        public DomeSnapshot syncedDome;
        public int domeVersion = 0;

        @Override
        public boolean acceptItem(Building source, Item item){
            return ExoBalance.fuelKindOf(item) != ExoBalance.FUEL_NONE && items != null && items.get(item) < itemCapacity;
        }

        @Override
        public boolean acceptLiquid(Building source, Liquid liquid){
            return liquid == ExoMod.superCooledCryogen && liquids != null && liquids.get(liquid) < liquidCapacity - 0.001f;
        }

        /** Запрос обычной энергии на текущий кадр (за тик), для PowerGraph. */
        public float requestedPowerNow(){
            double room = chargeTarget - templateCharge;
            if(room <= 0.0001){
                return 0f;
            }
            float dtSec = Math.max(1f / 60f, delta() / 60f);
            double rateSec = Math.min(ExoBalance.TEMPLATE_CHARGE_RATE, room / dtSec);
            return (float)(Math.min(rateSec, ExoBalance.TEMPLATE_CHARGE_RATE) / 60.0);
        }

        public void requestCharge(double cost){
            double c = Math.max(0.0, cost);
            if(chargeTarget < c) chargeTarget = c;
            if(chargeTarget > ExoBalance.TEMPLATE_POWER_CAPACITY) chargeTarget = ExoBalance.TEMPLATE_POWER_CAPACITY;
        }

        // ---- конфигурация: форма + угловая зона ----

        public static int encodeConfig(int shapeId, int startStep, int spanSteps){
            return (shapeId & 3) | ((startStep & 7) << 2) | ((spanSteps & 15) << 5);
        }

        public int encodeConfig(){
            return encodeConfig(shape.id, arcStartStep, arcSpanSteps);
        }

        public static ShieldShape decodeShape(int code){ return ShieldShape.byId(code & 3); }
        public static int decodeStart(int code){ return (code >> 2) & 7; }
        public static int decodeSpan(int code){ return Math.max(1, Math.min(ExoBalance.ARC_STEPS, (code >> 5) & 15)); }

        public void applyConfig(int code){
            shape = decodeShape(code);
            arcStartStep = decodeStart(code);
            arcSpanSteps = decodeSpan(code);
            if(cluster != null) cluster.applyConfig(shape, arcStartStep, arcSpanSteps);
        }

        public void applyConfig(ShieldShape sh, int startStep, int spanSteps){
            shape = sh == null ? ShieldShape.circle : sh;
            arcStartStep = Math.floorMod(startStep, ExoBalance.ARC_STEPS);
            arcSpanSteps = Math.max(1, Math.min(ExoBalance.ARC_STEPS, spanSteps));
            if(cluster != null) cluster.applyConfig(shape, arcStartStep, arcSpanSteps);
        }

        @Override
        public Object config(){
            return encodeConfig();
        }

        @Override
        public void configured(Unit player, Object value){
            super.configured(player, value);
            if(value instanceof Number n){
                applyConfig(n.intValue());
            }else if(value instanceof String str){
                ShieldShape s = ShieldShape.byName(str);
                applyConfig(encodeConfig(s.id, arcStartStep, arcSpanSteps));
            }
        }

        @Override
        public void buildConfiguration(Table table){
            table.clearChildren();
            table.defaults().pad(4f);
            
            // --- Форма купола ---
            table.add("[lightgray]Shape:[]").left().padRight(8f);
            for(ShieldShape s : ShieldShape.values()){
                table.button(s.displayName, () -> configure(encodeConfig(s.id, arcStartStep, arcSpanSteps)))
                    .width(90f).height(36f).checked(shape == s);
            }
            table.row();
            
            // --- Покрытие (пресеты + степперы) ---
            table.add("[lightgray]Coverage:[]").left().padRight(8f);
            // Пресеты: 90, 180, 270, 360
            int[] presets = {90, 180, 270, 360};
            for(int deg : presets){
                final int span = deg / ExoBalance.ARC_STEP_DEG;
                table.button(deg + "°", () -> configure(encodeConfig(shape.id, arcStartStep, span)))
                    .width(54f).height(32f).checked(arcSpanSteps == span);
            }
            table.row();
            
            // Степперы для точной настройки
            table.add("[lightgray]Span:[]").left().padRight(6f);
            table.button("-", () -> configure(encodeConfig(shape.id, arcStartStep, Math.max(1, arcSpanSteps - 1)))).width(30f).height(30f);
            table.label(() -> "[white]" + arcSpanSteps * ExoBalance.ARC_STEP_DEG + "°[]").width(24f).left();
            table.button("+", () -> configure(encodeConfig(shape.id, arcStartStep, Math.min(ExoBalance.ARC_STEPS, arcSpanSteps + 1)))).width(30f).height(30f);
            table.row();
            
            // --- Поворот ---
            table.add("[lightgray]Rotate:[]").left().padRight(6f);
            table.button("<- 45°", () -> configure(encodeConfig(shape.id, arcStartStep + 7, arcSpanSteps))).width(70f).height(32f);
            table.label(() -> "[white]  " + (arcStartStep * ExoBalance.ARC_STEP_DEG) + "°  []").width(70f).left();
            table.button("45° ->", () -> configure(encodeConfig(shape.id, arcStartStep + 1, arcSpanSteps))).width(70f).height(32f);
            table.row();
            
            // --- Быстрые пресеты формы+угла ---
            table.add("[lightgray]Presets:[]").left().padRight(6f);
            table.button("Full Circle", () -> configure(encodeConfig(0, 0, ExoBalance.ARC_STEPS))).width(90f).height(30f);
            table.button("Half Hex", () -> configure(encodeConfig(1, 0, 4))).width(90f).height(30f);
            table.button("Quarter Sq", () -> configure(encodeConfig(2, 0, 2))).width(90f).height(30f);
            table.row();
            
            // --- Live summary ---
            if(cluster != null && cluster.initialized){
                table.add("[accent]Radius:[] [white]" + Math.round(cluster.radiusPx() / ExoBalance.TILE) + " tiles[]").left().colspan(3).padTop(4f);
                table.row();
                table.add("[accent]Cells:[] [white]" + cluster.coveredCount + "[]").left().colspan(3);
                table.row();
                table.add("[accent]Segments:[] [green]" + cluster.activeCount + "[]/[white]" + cluster.coveredCount + "[]").left().colspan(3);
                table.row();
            }
        }

        @Override
        public void updateTile(){
            if(templateCharge < 0.0 || Double.isNaN(templateCharge)) templateCharge = 0.0;
            if(chargeTarget > ExoBalance.TEMPLATE_POWER_CAPACITY) chargeTarget = ExoBalance.TEMPLATE_POWER_CAPACITY;
            if(chargeTarget > templateCharge && efficiency > 0.001f){
                float dtSec = Math.max(0.0001f, delta() / 60f);
                double room = chargeTarget - templateCharge;
                double rateSec = Math.min(ExoBalance.TEMPLATE_CHARGE_RATE, room / dtSec);
                templateCharge = Math.min(chargeTarget, templateCharge + rateSec * dtSec * efficiency);
            }
            if(templateCharge > ExoBalance.TEMPLATE_POWER_CAPACITY) templateCharge = ExoBalance.TEMPLATE_POWER_CAPACITY;
        }

        @Override
        public void draw(){
            super.draw();
            if(Vars.headless) return;
            ShieldCluster c = cluster;
            boolean on = efficiency > 0.01f && c != null && c.online;
            Color col = on ? team.color : Pal.remove;
            float t = Time.time * 0.001f;
            float pulse = 0.55f + 0.45f * Mathf.sin(t * 2.4f + tile.x * 0.9f + tile.y * 0.6f);
            float sz = size * Vars.tilesize;

            Draw.blend(Blending.additive);
            if(on){
                Color lite = col.cpy().lerp(Color.white, 0.28f);
                // Голо-ядро проектора.
                Draw.color(col, 0.11f + 0.07f * pulse);
                Fill.circle(x, y, sz * 0.42f);
                Draw.color(col, 0.48f + 0.22f * pulse);
                Lines.stroke(1.4f);
                Lines.circle(x, y, sz * 0.30f * (0.94f + 0.08f * pulse));
                // Центральный пульсирующий узел (светлый тон команды, без белого).
                Draw.color(lite, 0.45f + 0.25f * pulse);
                Fill.circle(x, y, sz * 0.09f);
                Draw.color(col, 0.5f + 0.3f * pulse);
                Fill.circle(x, y, sz * 0.05f);
                // Вращающиеся дуги голограммы.
                Draw.color(lite, 0.18f + 0.14f * pulse);
                Lines.stroke(1.1f);
                for(int i = 0; i < 3; i++){
                    float a = t * (38f + i * 19f) + i * 120f;
                    Lines.arc(x, y, sz * (0.34f + i * 0.06f), 0.28f, a, 12);
                }
                // Энергетические кольцы вокруг ядра.
                Draw.color(col, 0.25f + 0.15f * pulse);
                Lines.stroke(1.3f);
                for(int i = 0; i < 2; i++){
                    float a = t * (22f + i * 11f) + i * 150f;
                    Lines.arc(x, y, sz * (0.42f + i * 0.08f), 0.30f, a, 10);
                }
                // Заряд буфера обычной энергии.
                if(chargeTarget > 0.001){
                    float p = (float)Math.max(0.0, Math.min(1.0, templateCharge / chargeTarget));
                    Draw.color(Color.valueOf("8fe6ff"), 0.65f);
                    Lines.stroke(1.8f);
                    Lines.arc(x, y, sz * 0.50f, 0.92f * p, -90f, 20);
                }
                if(c.initialized){
                    // Луч к середине угловой зоны купола.
                    float midDeg = c.arcStartStep * ExoBalance.ARC_STEP_DEG + c.arcSpanSteps * ExoBalance.ARC_STEP_DEG * 0.5f;
                    float mid = midDeg * Mathf.degRad;
                    float R = c.radiusPx();
                    float boundary = c.shape.boundaryRadius(mid, R);
                    float ang = mid + 0.35f * Mathf.sin(t * 0.6f + tile.x * 0.17f);
                    float b2 = c.shape.boundaryRadius(ang, R);
                    float ex = c.x + Mathf.cos(ang) * b2;
                    float ey = c.y + Mathf.sin(ang) * b2;
                    Draw.color(col, 0.13f + 0.08f * pulse);
                    Lines.stroke(1.3f);
                    Lines.line(x, y, ex, ey);
                    Draw.color(lite, 0.30f + 0.12f * pulse);
                    Fill.circle(ex, ey, 2.0f);
                }
            }else{
                // Выключенный/незапитанный проектор: тусклый красный контур.
                Draw.color(col, 0.45f);
                Lines.stroke(1.2f);
                Lines.circle(x, y, sz * 0.28f);
            }
            // Индикатор нагрева купола: тёплое кольцо вокруг проектора.
            if(c != null && c.heat > 1f){
                float hp = Mathf.clamp(c.heat / ExoBalance.TEMPLATE_HEAT_CAPACITY);
                Draw.color(Color.valueOf("ffb35c"), 0.30f + 0.5f * hp * (0.6f + 0.4f * pulse));
                Lines.stroke(2.0f + 1.5f * hp);
                Lines.arc(x, y, sz * 0.62f, 0.86f * hp, -90f, 18);
            }
            Draw.blend(Blending.normal);
            Draw.color();
            Lines.stroke(1f);
        }

        @Override
        public byte version(){
            return 5;
        }

        @Override
        public void write(Writes write){
            super.write(write);
            write.d(templateCharge);
            write.d(chargeTarget);
            write.d(totalTemplatePowerSpent);
            write.i(piecesInstalled);
            write.b(shape.id & 0xFF);
            write.b(arcStartStep & 0xFF);
            write.b(arcSpanSteps & 0xFF);
            ShieldCluster c = cluster;
            if(c != null && c.templateAnchor == this && c.initialized){
                write.b(DomeSnapshot.MARKER);
                c.makeSnapshot().write(write);
            }else{
                write.b(0);
            }
        }

        @Override
        public void read(Reads read, byte revision){
            super.read(read, revision);
            if(revision >= 3){
                templateCharge = read.d();
                chargeTarget = read.d();
                totalTemplatePowerSpent = read.d();
                piecesInstalled = read.i();
                shape = ShieldShape.byId(read.ub());
                arcStartStep = Math.floorMod(read.ub(), ExoBalance.ARC_STEPS);
                arcSpanSteps = Math.max(1, Math.min(ExoBalance.ARC_STEPS, read.ub()));
                byte marker = read.b();
                if(marker == DomeSnapshot.MARKER){
                    DomeSnapshot snapshot = new DomeSnapshot();
                    snapshot.read(read);
                    syncedDome = snapshot;
                    domeVersion++;
                }
            }else if(revision >= 2){
                templateCharge = read.d();
                chargeTarget = read.d();
                totalTemplatePowerSpent = read.d();
                piecesInstalled = read.i();
            }else if(revision >= 1){
                templateCharge = read.f();
                chargeTarget = read.f();
                totalTemplatePowerSpent = read.f();
                piecesInstalled = read.i();
            }
            if(Double.isNaN(templateCharge) || Double.isInfinite(templateCharge)) templateCharge = 0.0;
            if(Double.isNaN(chargeTarget) || Double.isInfinite(chargeTarget)) chargeTarget = 0.0;
            if(Double.isNaN(totalTemplatePowerSpent) || Double.isInfinite(totalTemplatePowerSpent)) totalTemplatePowerSpent = 0.0;
            templateCharge = Math.max(0.0, Math.min(ExoBalance.TEMPLATE_POWER_CAPACITY, templateCharge));
            chargeTarget = Math.max(0.0, Math.min(ExoBalance.TEMPLATE_POWER_CAPACITY, chargeTarget));
            totalTemplatePowerSpent = Math.max(0.0, totalTemplatePowerSpent);
            piecesInstalled = Math.max(0, piecesInstalled);
        }
    }

    @Override
    public void drawPlace(int x, int y, int rotation, boolean valid){
        super.drawPlace(x, y, rotation, valid);
        if(Vars.headless) return;

        float cx = x * Vars.tilesize + offset;
        float cy = y * Vars.tilesize + offset;

        ShieldShape shape = ShieldShape.circle;
        int arcStart = 0, arcSpan = ExoBalance.ARC_STEPS;
        float radiusPx = ExoConfig.radiusPx(1);
        float px = cx, py = cy;
        Color color = valid ? Pal.accent : Pal.remove;

        // Если есть существующий купол команды — показываем его радиус/форму
        for(int i = 0; i < ExoShieldManager.clusters.size; i++){
            ShieldCluster c = ExoShieldManager.clusters.get(i);
            if(c == null || !c.initialized) continue;
            if(Vars.player != null && c.team != Vars.player.team()) continue;
            shape = c.shape;
            arcStart = c.arcStartStep;
            arcSpan = c.arcSpanSteps;
            radiusPx = c.radiusPx();
            px = c.x;
            py = c.y;
            color = valid ? (c.inZone(cx, cy) ? c.team.color : Color.valueOf("ffd37f")) : Pal.remove;
            break;
        }

        float stroke = Math.max(1.5f, radiusPx * 0.012f);
        if(arcSpan >= ExoBalance.ARC_STEPS){
            shape.drawOutline(px, py, radiusPx, stroke, color);
        }else{
            Draw.color(color, 0.25f);
            Lines.stroke(1.0f);
            shape.drawOutline(px, py, radiusPx, 1.0f, color);
            shape.drawArcOutline(px, py, radiusPx, arcStart * ExoBalance.ARC_STEP_DEG, arcSpan * ExoBalance.ARC_STEP_DEG, stroke, color);
        }
        Draw.color(color, 0.35f);
        Lines.stroke(1f);
        Lines.circle(px, py, radiusPx * 0.5f);
        Lines.circle(px, py, radiusPx * 0.25f);
        Draw.color();
        drawPlaceText(Core.bundle.format("partition-shield.place.preview", shape.displayName, Math.round(radiusPx / Vars.tilesize)), x, y, valid);
    }
}
