# Partition Shield

![Partition Shield icon](icon.png)

**Partition Shield** is a Mindustry mod that builds team-colored energy shield domes out of hexagonal cells. A **Shield Core** powers the network, a **Template Projector** sets the dome's shape and coverage, and **Shield Projectors** fill the dome with cells that block enemy fire and regenerate.

## Blocks

| Block | Role |
| --- | --- |
| **Shield Core** | Main block of the shield network. One per team; powers and cools supported domes and limits their maximum level. |
| **Shield Core Extension** | Extends the Shield Core chain, raising the core level and letting the core support more domes. |
| **Shield Cooler** | Converts cryofluid into **SuperCooledCryogen** coolant for the Shield Core and dome projector. |
| **Shield Relay** | Extends the dome build zone and carries installation impulses from Shield Projectors along the chain. |
| **Shield Template Projector** | Anchor of the dome. Sets its shape and angular coverage, stores fuel and coolant, and pays for every installed cell. |
| **Shield Projector T1 / T2 / T3** | Installs and repairs shield cells in the dome. Higher tiers work faster and support higher dome levels. |

**SuperCooledCryogen** is a liquid produced by the Shield Cooler. Pipe it to the Shield Core and the dome projector to keep the shield network cool.

## Installation

Requires **Mindustry 8, build 160.9 or newer**.

### In-game (recommended)

1. Open **Mods** from the main menu.
2. Choose **Import Mod** → **GitHub**.
3. Paste the repository URL:

   ```
   https://github.com/Wakizashi098/Partition-Shield
   ```

4. Wait for the download to finish, then restart the game when prompted.

Mindustry downloads the JAR attached to the [latest release](https://github.com/Wakizashi098/Partition-Shield/releases/latest), so this always installs the current version. The release contains `dexed-PartitionShield.jar` (both Java classes for PC and `classes.dex` for Android), and the game automatically prefers that asset over the PC-only `PartitionShield.jar`.

> If the import fails with **Forbidden**, GitHub's anonymous API limit for your IP is temporarily exhausted (60 requests per hour, shared between everyone on the same IP). Wait a few minutes and try again, or use the direct download below.
>
> If a browser or phone scanner says the file contains a **virus**, it is a false positive: the mod is open source, and the JAR contains only the compiled mod classes and its textures/shaders/bundles. Use the in-game GitHub import or the direct links below.

### Manual

**PC (Windows / Linux / macOS):**

1. Download **`PartitionShield.jar`**:
   - direct link (always the newest JAR, no GitHub API involved): <https://github.com/Wakizashi098/Partition-Shield/releases/latest/download/PartitionShield.jar>
   - or from the [latest release](https://github.com/Wakizashi098/Partition-Shield/releases/latest) page
2. Put it into your Mindustry mods folder:
   - **Windows:** `%APPDATA%\Mindustry\mods`
   - **Linux:** `~/.local/share/Mindustry/mods`
   - **macOS:** `~/Library/Application Support/Mindustry/mods`
3. Restart Mindustry.

**Android:**

1. Download **`dexed-PartitionShield.jar`**: <https://github.com/Wakizashi098/Partition-Shield/releases/latest/download/dexed-PartitionShield.jar>
2. Import it in Mindustry via **Mods → Import Mod → File**, or copy it into the game's mods folder (`Android/data/io.anuke.mindustry/files/mods`; for the beta build `io.anuke.mindustry.be`).
3. Restart Mindustry.

> **Android 14 and newer:** on some devices Android blocks loading Java mods entirely, and Mindustry shows *"Mindustry is unable to load this mod. Your device is blocking import of Java mods due to recent changes in Android."* This is an Android security restriction rather than a mod bug. The dexed build works where Mindustry's compatibility workaround works; if the device still blocks it, there is no known workaround short of playing on PC or an older Android version.

## Building from source

The mod is written in Java 17 against the Mindustry desktop JAR.

- `src/` — Java sources (`exogenesis.*`), `main` class `exogenesis.ExoMod`
- `bundles/`, `shaders/`, `sprites/`, `mod.json`, `icon.png` — mod resources
- `build.ps1` — Windows/PowerShell build script: compiles with `javac`, packs `build/exogenesis.jar`, and installs it into the mods folder. Adjust the `$Jdk`, `$GameJar`, and `$ModsDir` paths at the top for your setup (JDK 17+).
- `tools/build_dexed.ps1` — builds `build/dexed-PartitionShield.jar` (the original JAR plus `classes.dex`) for Android using D8 from R8 and an Android SDK `android.jar`; it downloads R8 from Google Maven automatically if no local copy is supplied.
- `tools/gen_sprites.py` — regenerates the block sprites (Python 3 + Pillow)

## Русский

**Partition Shield** — мод для Mindustry, который строит командные энергетические купола из шестиугольных ячеек. **Ядро щита** питает и охлаждает сеть, **Шаблонный проектор** задаёт форму и сектор купола, а **Проекторы щита** заполняют купол ячейками, которые блокируют огонь противника и восстанавливаются.

**Установка (в игре):** откройте раздел модов → «Импорт мода» → GitHub → вставьте `https://github.com/Wakizashi098/Partition-Shield` и дождитесь загрузки. Игра сама выберет `dexed-PartitionShield.jar` — он подходит и для ПК, и для Android.

**Вручную:**

- **ПК:** скачайте `PartitionShield.jar` по прямой ссылке — <https://github.com/Wakizashi098/Partition-Shield/releases/latest/download/PartitionShield.jar> — и положите в `%APPDATA%\Mindustry\mods` (Windows).
- **Android:** скачайте `dexed-PartitionShield.jar` — <https://github.com/Wakizashi098/Partition-Shield/releases/latest/download/dexed-PartitionShield.jar> — и импортируйте его в игре через «Моды» → «Импорт мода» → «Файл» (или положите в `Android/data/io.anuke.mindustry/files/mods`).

Если импорт в игре выдаёт **Forbidden** — это не вирус и не ошибка мода: GitHub ограничивает число анонимных запросов к своему API (60 в час на IP-адрес). Подождите несколько минут или установите jar вручную по ссылке выше.

Если браузер или телефон пишет **«обнаружен вирус»** — это ложное срабатывание на неподписанный `.jar`. Мод открытый, его исходники лежат в этом репозитории, а внутри архива только классы мода и ресурсы. Скачайте через импорт в игре или по прямой ссылке.

**Android 14 и новее:** на части устройств Android вообще запрещает загрузку Java-модов (в игре появляется сообщение «Ваше устройство блокирует импорт Java-модов из-за недавних изменений в Android»). Это ограничение системы, а не мода; если dexed-сборка не загрузилась, известного обхода нет — остаётся ПК или более старая версия Android.

Требуется **Mindustry 8, сборка 160.9 или новее**.
