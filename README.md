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

Mindustry downloads the JAR attached to the [latest release](https://github.com/Wakizashi098/Partition-Shield/releases/latest), so this always installs the current version.

### Manual

1. Download **`PartitionShield.jar`** from the [latest release](https://github.com/Wakizashi098/Partition-Shield/releases/latest).
2. Put it into your Mindustry mods folder:
   - **Windows:** `%APPDATA%\Mindustry\mods`
   - **Linux:** `~/.local/share/Mindustry/mods`
   - **macOS:** `~/Library/Application Support/Mindustry/mods`
3. Restart Mindustry.

## Building from source

The mod is written in Java 17 against the Mindustry desktop JAR.

- `src/` — Java sources (`exogenesis.*`), `main` class `exogenesis.ExoMod`
- `bundles/`, `shaders/`, `sprites/`, `mod.json`, `icon.png` — mod resources
- `build.ps1` — Windows/PowerShell build script: compiles with `javac`, packs `build/exogenesis.jar`, and installs it into the mods folder. Adjust the `$Jdk`, `$GameJar`, and `$ModsDir` paths at the top for your setup (JDK 17+).
- `tools/gen_sprites.py` — regenerates the block sprites (Python 3 + Pillow)

## Русский

**Partition Shield** — мод для Mindustry, который строит командные энергетические купола из шестиугольных ячеек. **Ядро щита** питает и охлаждает сеть, **Шаблонный проектор** задаёт форму и сектор купола, а **Проекторы щита** заполняют купол ячейками, которые блокируют огонь противника и восстанавливаются.

**Установка (в игре):** откройте раздел модов → «Импорт мода» → GitHub → вставьте `https://github.com/Wakizashi098/Partition-Shield` и дождитесь загрузки.

**Вручную:** скачайте `PartitionShield.jar` из [последнего релиза](https://github.com/Wakizashi098/Partition-Shield/releases/latest) и положите в папку модов (`%APPDATA%\Mindustry\mods` в Windows).

Требуется **Mindustry 8, сборка 160.9 или новее**.
