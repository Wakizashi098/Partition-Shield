package exogenesis.shield;

import exogenesis.ExoBalance;

/**
 * Один сегмент купола — крупная pointy-top гексагональная ячейка (радиус 2 тайла),
 * обрезанная формой купола и угловым сектором. Координаты (q, r) — axial-координаты
 * гексагональной сетки, общей с шейдером и {@link ExoBalance}.
 */
public class Segment{
    public static final int KIND_NONE = 0;
    public static final int KIND_DEPLOY = 1; // первичная сборка или апгрейд
    public static final int KIND_REPAIR = 2; // ремонт пробоины

    public int index;
    /** Axial-координаты ячейки в локальной гексагональной сетке купола. */
    public final int q, r;
    /** Доля площади полной ячейки, попадающая в форму купола и сектор (0..1). */
    public float areaFraction = 1f;

    /** Уровень, на котором сегмент реально построен (0 = не построен). */
    public int tierLevel = 0;
    public float hp = 0f;
    public float maxHp = 0f;
    public boolean broken = true;
    public boolean assembling = false;

    public int assemblyKind = KIND_NONE;
    public int assemblyLevel = 0;
    public int assemblyTier = 1;
    public float assemble = 0f;
    public float assemblyTime = 1f;
    /** Секунд до прихода импульса от проектора к шаблону (0.1с за тайл цепочки). */
    public float impulseDelay = 0f;
    /** Секунд с последнего полученного урона (для x3 регена после 3с). */
    public float calmTimer = 0f;
    /** Остаток кулдауна до повторной установки/ремонта после разрушения (сек). */
    public float rebuildTimer = 0f;
    /**
     * Клиентская плавность появления/ремонта активной ячейки (0..1, не синхронизируется):
     * 0 — тёмный насыщенный оттенок команды, 1 — полный цвет по HP. Плавно выходит в цвет
     * команды после установки/ремонта, без белой вспышки.
     */
    public transient float renderFade = 1f;
    /** Была ли ячейка активна в прошлом кадре отрисовки (для запуска renderFade). */
    public transient boolean renderWasActive = false;
    /** Доля HP ячейки в прошлом кадре отрисовки (для детекта роста/падения HP). */
    public transient float renderPrevFrac = -1f;
    /** HP росла в прошлом кадре (регенерация уже идёт) — не перезапускаем пульс каждый кадр. */
    public transient boolean renderWasRegen = false;
    /** Остаток времени текущего цикла мягкого пульса регенерации (сек). */
    public transient float renderHealTimer = 0f;
    /** Ячейка была в апгрейде в прошлом кадре (для плавного завершения апгрейда пульсом). */
    public transient boolean renderWasUpgrading = false;

    public Segment(int index, int q, int r){
        this.index = index;
        this.q = q;
        this.r = r;
    }

    /** Сегмент реально держит урон (не дыра и не в процессе первичной сборки/ремонта). */
    public boolean active(){
        return tierLevel > 0 && !broken && hp > 0f;
    }

    /** Сегмент ещё строится/ремонтируется, но уже материализовался и его можно бить (10% HP). */
    public boolean constructing(){
        return assembling && !active() && hp > 0f;
    }

    /** По сегменту можно попасть (активный или строящийся). */
    public boolean hittable(){
        return active() || constructing();
    }

    public boolean upgrading(){
        return assembling && assemblyKind == KIND_DEPLOY && active();
    }

    public float hpFrac(){
        return maxHp <= 0f ? 0f : Math.max(0f, Math.min(1f, hp / maxHp));
    }

    public void resetFresh(){
        tierLevel = 0;
        hp = 0f;
        maxHp = 0f;
        broken = true;
        assembling = false;
        assemblyKind = KIND_NONE;
        assemblyLevel = 0;
        assemblyTier = 1;
        assemble = 0f;
        assemblyTime = 1f;
        impulseDelay = 0f;
        calmTimer = 0f;
        rebuildTimer = 0f;
        renderFade = 1f;
        renderWasActive = false;
        renderPrevFrac = -1f;
        renderWasRegen = false;
        renderHealTimer = 0f;
        renderWasUpgrading = false;
    }

    public float visualValue(){
        if(active()){
            if(upgrading()) return 2f + Math.max(0f, Math.min(0.999f, assemble));
            return 0.05f + 0.9f * hpFrac();
        }
        if(assembling) return 1f + Math.max(0f, Math.min(0.999f, assemble));
        return 0f;
    }

    public int visualTier(){
        return Math.max(0, Math.min(ExoBalance.MAX_LEVEL, tierLevel));
    }
}
