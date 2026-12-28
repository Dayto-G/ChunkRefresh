# ChunkRefresh

A Paper plugin that updates the server to a new Minecraft version and regenerates the chunks far from spawn, so new terrain such as the 26.4 Ice Caves can appear there. Everything near spawn stays as it is.

Needs Paper 26.3 or newer, Java 25, and Linux.

## Use

1. [Download the latest JAR](https://github.com/Dayto-G/ChunkRefresh/releases/latest), put it in `plugins/` and restart.
2. Run `/chunkrefresh preview`. It changes nothing. It shows what would stay, what would go and which Paper build would be installed, and saves [a map](#the-map).
3. Run `/chunkrefresh confirm`. It downloads Paper and saves the plan.
4. Restart the server. Before the world opens, the plugin backs up the whole server folder, removes the chunks, replaces the Paper JAR and stops.
5. Start the server again. It now runs the new version. A service or panel that restarts the server after a failure does this by itself.

`/chunkrefresh cancel` calls off a confirmed update before the restart.

## Choosing what to keep

| Command | Keeps |
| --- | --- |
| `/chunkrefresh preview` | The radius from `config.yml` (1000 blocks) around spawn |
| `/chunkrefresh preview 2500` | 2500 blocks around spawn |
| `/chunkrefresh preview 2500 300 -800` | 2500 blocks around x 300, z -800 |
| `/chunkrefresh preview 2500 here` | 2500 blocks around where you stand |

"Spawn" is the world spawn, which Spawnerino and `/setworldspawn` set. Spawns that other plugins save in their own YAML files (EssentialsX and similar) are looked up too, and the radius is kept around each one. The preview lists every spot it uses. If your plugin's spawn is missing from that list, use coordinates or `here`, or fill in `centers` in `config.yml`.

Only the overworld is changed.

## What stays outside the radius

| Kept | Chunks kept around it | Setting in `config.yml` |
| --- | --- | --- |
| Chunks where players spent at least 5 minutes in total | 3 | `keep-played-minutes`, `keep-buffer-chunks` |
| Visited chunks with blocks people build with, such as torches, rails, paths, planks, cobblestone and chests | 1 | `keep-placed-blocks`, `placed-blocks-buffer-chunks` |
| Lit nether portals and opened end portals | 3 | `keep-placed-blocks` |
| Pets, named, leashed or saddled mobs, item frames, paintings, armor stands, chest boats and storage minecarts | 3 | `keep-entities` |
| Places where a player logged out or respawns | 3 | always on |
| Chunks that cannot be read | 3 | always on |
| Areas on your keep list | none | `/chunkrefresh keep` |

**Play time.** Minecraft saves how long players have been near each chunk, not how often they came. Every visit adds up, and the time also counts for chunks up to about 128 blocks away from the player. Walking past a chunk once adds roughly a minute. Riding or flying adds much less, so a road you rarely use may stay under 5 minutes.

**Roads and small builds.** That is why ChunkRefresh also looks for blocks that people place. One visit is enough. Blocks inside generated villages, mineshafts, camps and other structures do not count, because the game saves where those are.

**Chests.** A chest that players placed is enough to keep a chunk. Loot chests in structures and dungeons are not, opened or not. They come back with new loot if the same structure generates again, but anything stored in them is lost.

**What it cannot recognise.** Minecraft does not record who placed a block. These are only safe if players spent enough time there, or if you put them on the keep list:

- builds made only of natural blocks, such as dirt, stone, logs or ice, and tunnels
- things you added inside a village or another structure
- a chest standing on mossy cobblestone, or on cobblestone underground, because that looks like a dungeon

### The keep list

| Command | Does |
| --- | --- |
| `/chunkrefresh keep 200` | Always keeps 200 blocks around where you stand |
| `/chunkrefresh keep 200 1500 -300` | Always keeps 200 blocks around x 1500, z -300 |
| `/chunkrefresh keep list` | Shows the list |
| `/chunkrefresh unkeep 2` | Takes number 2 off the list |

The list is saved in `plugins/ChunkRefresh/keep.yml`. Run the preview again after changing it.

## The map

Each preview saves `plugins/ChunkRefresh/preview-map.png`. Every square is a chunk, north is up, and the numbers are block coordinates. Red goes, everything else stays. If a road or base is red, add it to the keep list and run the preview again.

![Example of a preview map](docs/preview-map.png)

*An example, not a real world.*

## The scan

Players see a progress bar during the preview, and the console prints a percentage every 5 seconds. A message says when the scan is finished. It uses at most half of the CPU cores, and never more than 4, so people can keep playing.

The preview only counts chunks that are already saved to disk, so the numbers are close but not exact. The update itself scans again while the server is starting.

## Where old and new terrain meet

Minecraft 26.4 blends new chunks into older ones by itself: it smooths the height and matches the biomes at the edge. ChunkRefresh does not have to do anything for that. Some caves, trees and structures can still be cut off there.

## Good to know

- By default only Paper builds marked STABLE are installed. Set `allow-unstable: true` in `config.yml` to accept others.
- Other plugins are not updated. Check that they support the new version first.
- A world opened in a newer version cannot go back. To undo, stop the server and replace its files with those in `update-backups/<date>/`.
- The backup needs as much free disk space as the server folder. Delete old backups yourself.
- If Docker or a panel chooses the Paper version, change it there and set `update-paper: false`. Then the plugin only removes chunks, during the next start.

## Permission

`chunkrefresh.use` (operators have it by default).

## Build

With JDK 25+ and Maven 3.9+: `mvn clean verify`. The JAR is created in `target/`.

To publish a release, update `RELEASE-NOTES.md` and raise the version in `pom.xml` on `main`. GitHub Actions builds and publishes it.

## Author

Made by [Dayto-G](https://github.com/Dayto-G), who also makes [Spawnerino](https://github.com/Dayto-G/Spawnerino).
