# Letter Vanish

A server-side Fabric mini-game mod for Minecraft 1.21.1. Every two minutes, a letter is drawn: blocks whose name contains a word starting with that letter stay, everything else vanishes around the players, then the world is restored.

## Features

- Fully server-side: vanilla clients can join, no client mod required.
- Random letter draw with a slot-machine style title animation.
- Weighted draw: letters with only a few blocks are rarer.
- 10-second countdown, 10-second vanish, then automatic restoration.
- The 2-minute timer starts only after everything has been restored.
- 3x3 chunk area around each online player.
- Time-sliced block updates (2 ms per tick) to avoid server freezes.
- Block entities (chests, signs, etc.) are saved and restored.
- Item frames and paintings are protected while their support is gone.
- Natural mob spawning is suppressed in affected worlds during a cycle.
- Bossbar, actionbar countdown, chat messages and title reveal.

## Matching rule

A block stays if **any word** in its registry ID starts with the drawn letter. Words are separated by underscores.

Examples:

| Block | Letter `T` | Letter `O` |
| --- | --- | --- |
| `oak_trapdoor` | stays (`trapdoor`) | stays (`oak`) |
| `spruce_trapdoor` | stays (`trapdoor`) | vanishes |
| `iron_ore` | vanishes | stays (`ore`) |
| `stone` | vanishes | vanishes |

Every letter with at least one matching block is in the draw pool. In vanilla 1.21.1, `u` and `x` have no block word starting with them, so they are never drawn.

## Commands

Permission level 2 (operators) is required.

| Command | Description |
| --- | --- |
| `/lettervanish start` | Enable the mod and draw a letter immediately. |
| `/lettervanish start <letter>` | Draw a specific letter immediately. |
| `/lettervanish config <seconds>` | Change the delay between draws (1 second to 24 hours). |
| `/lettervanish stop` | Stop the cycle and restore all blocks. |

## Requirements

- Minecraft 1.21.1
- Fabric Loader 0.20.1 or newer
- Fabric API 0.116.19+1.21.1 or compatible
- Java 21

## Installation

1. Install Fabric Loader for Minecraft 1.21.1.
2. Put Fabric API and `lettervanish-<version>.jar` into your server's `mods/` folder.
3. Start the server.
4. Run `/lettervanish start` once to enable automatic cycles.

The mod is server-side. Players can connect with unmodified vanilla clients.

## Building

```bash
./gradlew build
```

The remapped jar is written to `build/libs/`.

## Configuration

Most gameplay values are constants in `LetterVanishManager`:

| Constant | Default | Description |
| --- | --- | --- |
| `CYCLE_TICKS` | `2 * 60 * 20` | Default delay between draws, counted after restoration. Can be changed at runtime with `/lettervanish config <seconds>`. |
| `SPIN_TICKS` | `2 * 20` | Title animation duration. |
| `SPIN_INTERVAL` | `2` | Ticks between animation letters. |
| `COUNTDOWN_TICKS` | `10 * 20` | Time between the draw and the vanish. |
| `VANISH_TICKS` | `10 * 20` | Time blocks stay vanished. |
| `CHUNK_RADIUS` | `1` | Radius in chunks around each player (1 = 3x3). |
| `KEEP_BEDROCK` | `false` | Keep bedrock to avoid falling into the void. |
| `RARE_MAX_BLOCKS` | `5` | Block count below which a letter is considered rare. |
| `WEIGHT_RARE` / `WEIGHT_COMMON` | `1` / `2` | Draw weights for rare and common letters. |

Protection toggles live in `VanishProtection`:
`PROTECT_BLOCK_ATTACHED` and `SUPPRESS_NATURAL_SPAWNS`.

## Technical notes

- Block states are written directly into chunk sections and saved states are restored exactly, including block entities.
- Vanish and restore jobs are time-sliced to keep the server responsive.
- Target chunks are force-loaded during a cycle so no chunk is missed.
- Client updates are sent only to players watching the affected chunks.

## License

This project is released under the CC0 1.0 Universal license. See [LICENSE](LICENSE).
