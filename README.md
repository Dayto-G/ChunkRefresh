# ChunkRefresh

## In short

New Minecraft versions add new land, but only in places where nobody has been yet. ChunkRefresh **updates your Paper server** and **makes the land far from spawn new again**, so your players can find the new things without starting a new world.

- **Your spawn area stays.** You choose how far around it.
- **What people made farther away can stay too**: roads, houses, pets, portals. You choose how much.
- **You see it on a map first, in the game.** Red gets new land, the rest stays. Zoom in, and paint what you want to keep or renew. Nothing changes until you say so.
- **A backup is made first**, so you can undo the update. You then lose what players did since.

**How to use it:**

1. [Download it](https://github.com/Dayto-G/ChunkRefresh/releases) (the `.jar` file of the top version), put it in your `plugins` folder and restart the server.
2. Type `/chunkrefresh preview`, and when it is done `/chunkrefresh map`. A big map appears in front of you.
3. Look around, pick a level and press **CHOOSE**. Not sure? Take **Balanced**.
4. Restart the server. When it stops by itself, start it once more. Done!

![Red gets new land, the rest stays](docs/levels.png)

Needs Paper 26.3 or newer, Java 25, and Linux. All commands are in the [command center](#command-center), and the details come after that.

## Command center

Every command, by what you want to do. Server operators can use them in the game, or in the console without the `/`. "Where I stand" only works in the game; the console needs coordinates, such as `chunkrefresh keep 200 1500 -300`.

| I want to... | Type this |
| --- | --- |
| **Look first** (changes nothing) | |
| See what would get new land | `/chunkrefresh preview` |
| Keep a bigger area around spawn, here 2500 blocks | `/chunkrefresh preview 2500` |
| Keep 2500 blocks around where I stand instead | `/chunkrefresh preview 2500 here` |
| Open the map in the game | `/chunkrefresh map` |
| Open it at another place | `/chunkrefresh map 1500 -300` |
| Close it | `/chunkrefresh map close` |
| Save a detailed picture of where I stand | `/chunkrefresh map picture` |
| **Protect a place** | |
| Paint it on the map | `/chunkrefresh map`, then **KEEP** |
| Always keep 200 blocks around where I stand | `/chunkrefresh keep 200` |
| See the places I protected | `/chunkrefresh keep list` |
| Stop protecting number 2 on that list | `/chunkrefresh unkeep 2` |
| **Update** (happens at the next restart) | |
| Keep as much as possible | `/chunkrefresh confirm careful` |
| Take the normal choice | `/chunkrefresh confirm balanced` |
| Get the most new land. **Far bases are removed!** | `/chunkrefresh confirm fresh` |
| **Change my mind** | |
| Stop it, before the restart | `/chunkrefresh cancel` |
| Go back, after the update. **What players did since is lost!** | `/chunkrefresh undo` |

After `keep` or `unkeep`, run the preview again. After painting you do not have to.

**On the map**, your crosshair is the mouse:

| I want to... | Do this |
| --- | --- |
| Press a button | Right click it |
| Zoom | Turn the mouse wheel, or press **-** and **+** |
| Move the map | Click where you want to look |
| Go back to where I stand | **ME** |
| See another level | **CAREFUL**, **BALANCED** or **FRESH** |
| Keep a place | **KEEP**, then hold right click over it |
| Get new land in a place | **RENEW**, then hold right click over it |
| Wipe my paint off a place | **RESET**, then hold right click over it |
| Change the brush size | Hold Shift and turn the mouse wheel, or press **-** and **+** next to the size |
| Take back a brush stroke, or do it again | **UNDO** and **REDO** |
| Say: this is what I want | **CHOOSE** |

**Two different undos:** the **UNDO** button on the map only takes back a brush stroke. The command `/chunkrefresh undo` puts your whole server back to before the update. It first explains what will happen and asks you to confirm.

## Step by step

1. [Download the JAR](https://github.com/Dayto-G/ChunkRefresh/releases) of the top version, put it in `plugins/` and restart.
2. Run `/chunkrefresh preview`. It changes nothing. It scans the world once and draws [a map](#the-map-in-the-game) for each of the three levels: careful, balanced and fresh.
3. Run `/chunkrefresh map` and compare the levels. Red is removed, everything else stays. If something you want is red, [paint it](#painting) with **KEEP**.
4. Press **CHOOSE** and then yes. You can also click a level in the chat, or type it, such as `/chunkrefresh confirm balanced`. It downloads Paper and saves the plan.
5. Restart the server. Before the world opens, the plugin backs up the whole server folder, removes the chunks, replaces the Paper JAR and stops.
6. Start the server again. It now runs the new version. A service or panel that restarts the server after a failure does this by itself.

`/chunkrefresh cancel` calls off a confirmed update before the restart. Not happy afterwards? You can [undo](#undo) it.

That is all you need. The three levels are explained next.

## The three levels

Everything within the radius of spawn always stays. The level decides what stays **outside** it. The more stays, the less new terrain you get.

- **Balanced** is the normal choice. Roads and bases stay, explored caves are renewed.
- **Careful** is for when you would rather keep too much than lose something.
- **Fresh** is for big updates, when you want as much new terrain as possible. **Far roads and bases are removed**, so put the ones you want on the keep list first.

| Outside the radius | careful | balanced | fresh |
| --- | --- | --- | --- |
| Areas on your keep list | stays | stays | stays |
| Lit nether portals and opened end portals | stays | stays | stays |
| Pets, and named, leashed or saddled mobs | stays | stays | stays |
| Places where players logged out or respawn | stays | stays | stays |
| Roads with torches or rails | stays | stays | **removed** |
| Houses, and chests, beds or doors that players placed | stays | stays | **removed** |
| Item frames, paintings, armor stands, chest boats | stays | stays | **removed** |
| Places where players spent a long time | from 5 minutes | from 2 hours | **removed** |
| Caves with only torches left behind | stays | **removed** | **removed** |
| A single torch in the wild | stays | **removed** | **removed** |
| Land where nobody did anything | **removed** | **removed** | **removed** |

The picture at the top shows the same test world with each level. Red is removed. The green outline is the radius around spawn, yellow is placed blocks (here a road and houses), blue is play time and turquoise is a pet.

"Removed" means that the game generates that land again when someone goes there. Some chunks around each kept place stay too: 1 with balanced and fresh, 3 with careful (1 around placed blocks).

The preview shows all three, and you choose when you confirm: `/chunkrefresh confirm fresh`. To look at only one level, name it in the preview: `/chunkrefresh preview fresh`.

## Choosing what to keep

| Command | Keeps |
| --- | --- |
| `/chunkrefresh preview` | The radius from `config.yml` (1000 blocks) around spawn |
| `/chunkrefresh preview 2500` | 2500 blocks around spawn |
| `/chunkrefresh preview 2500 300 -800` | 2500 blocks around x 300, z -800 |
| `/chunkrefresh preview 2500 here` | 2500 blocks around where you stand |

A level goes before the radius, such as `/chunkrefresh preview fresh 2500 here`.

"Spawn" is the world spawn, which Spawnerino and `/setworldspawn` set. Spawns that other plugins save in their own YAML files (EssentialsX and similar) are looked up too, and the radius is kept around each one. The preview lists every spot it uses. If your plugin's spawn is missing from that list, use coordinates or `here`, or fill in `centers` in `config.yml`.

Only the overworld is changed.

## How it recognises what players made

The preview tells how many chunks each of these keeps. In the game, point at a level in the chat to see it.

**Play time.** Minecraft saves how long players have been near each chunk, not how often they came. Every visit adds up, and the time also counts for chunks up to about 128 blocks away from the player. That is why the limit is 2 hours with balanced: an hour in a distant cave should not keep everything around it.

**Roads and small builds.** ChunkRefresh also looks for blocks that people place. One visit is enough. Blocks inside generated villages, mineshafts, camps and other structures do not count, because the game saves where those are.

**Explored caves.** With balanced, torches, ladders, cobblestone, crafting tables and furnaces only count in the open, not with something above them. A few of them on their own do not count either, unless there is more within 2 chunks, as along a road. A chest, bed, door or rail does count underground, because that is more likely a base.

**Chests.** A chest that players placed is enough to keep a chunk. Loot chests in structures and dungeons are not, opened or not. They come back with new loot if the same structure generates again, but anything stored in them is lost.

**What it cannot recognise.** Minecraft does not record who placed a block. These are only safe if players spent enough time there, or if you put them on the keep list:

- with balanced, torches in a tunnel, such as where a road goes through a mountain
- builds made only of natural blocks, such as dirt, stone, logs or ice, and tunnels
- things you added inside a village or another structure
- a chest standing on mossy cobblestone, or on cobblestone underground, because that looks like a dungeon

### Your own numbers

If the three levels do not fit, change these settings in `plugins/ChunkRefresh/config.yml`. The preview then also shows a fourth level, `custom`, with your numbers. They start as balanced.

| Setting | Balanced | Meaning |
| --- | --- | --- |
| `keep-played-minutes` | 120 | Play time from which a chunk stays, 0 to ignore play time |
| `keep-buffer-chunks` | 1 | Chunks that also stay around each kept place |
| `keep-placed-blocks` | true | Keep roads, builds and portals |
| `keep-cave-torches` | false | Also keep explored caves and single torches |
| `placed-blocks-buffer-chunks` | 1 | Chunks that also stay around placed blocks |
| `keep-entities` | true | Keep pets, named mobs and decorations |

### The keep list

| Command | Does |
| --- | --- |
| `/chunkrefresh keep 200` | Always keeps 200 blocks around where you stand |
| `/chunkrefresh keep 200 1500 -300` | Always keeps 200 blocks around x 1500, z -300 |
| `/chunkrefresh keep list` | Shows the list |
| `/chunkrefresh unkeep 2` | Takes number 2 off the list |

The list is saved in `plugins/ChunkRefresh/keep.yml`. Run the preview again after changing it.

## The map in the game

![The map as a player sees it](docs/map-in-game.png)

*A test world. The white box is painted to stay, the orange box is painted to be renewed.*

After a preview, `/chunkrefresh map` puts this map in the air in front of you. Only you can see it, it uses no items, and it disappears when you close it, walk away or leave. Look at a place to read above your hotbar what happens there and why. The buttons are explained in the [command center](#command-center).

The colors are the same as in [the picture files](#the-picture-files). Right below the buttons you see how many chunks get new land and how many stay.

### Painting

Paint decides for the chunks under your brush, whatever the level says. A chunk is 16 by 16 blocks.

- **KEEP** (white outline): this land stays.
- **RENEW** (orange outline): this land becomes new. It **skips** builds, portals, pets, your keep list and the area around spawn, so you cannot wipe a house by accident.
- **Hold Shift with RENEW** to renew those too. Before you choose, a warning tells you how many of those chunks you painted over, and you have to agree. Chunks where players logged out or respawn always stay.
- **RESET**: the level decides again. **CLEAR ALL** does that everywhere.

Painting changes nothing in the world. It only counts after **CHOOSE** and a restart. What you paint after choosing does not change that choice. To change it, run the preview again and choose again, or use `/chunkrefresh cancel`.

Your paint is saved, also when the server restarts, until the update is done. Undo and redo remember up to 200 brush strokes, until the server restarts.

## The picture files

Each preview saves `preview-careful.png`, `preview-balanced.png` and `preview-fresh.png` in `plugins/ChunkRefresh/`. They show your own saved world from above, with your roads and buildings, not what the seed would generate. North is up, and the numbers are block coordinates.

- **Red**: removed and generated again.
- **Normal colors**: stays. The color of the outline tells why, and the list below the map explains the colors.
- **Dark stripes**: there is no land there yet. The game had only started on those chunks, as it does around the edge of explored land.

![Example of a preview map](docs/preview-map.png)

*A test world.*

A small world is drawn with one pixel per block. In larger worlds a pixel covers more blocks, and blocks that people build with are shown first, so roads stay visible. To save one place in full detail, use `/chunkrefresh map picture 1500 -300`, or `/chunkrefresh map picture` for where you stand. That draws the area around it, about 1300 by 1300 blocks, for each level of the last preview.

## The scan

Players see a progress bar during the preview, and the console prints a percentage every 5 seconds. A message says when the scan is finished. It uses at most half of the CPU cores, and never more than 4, so people can keep playing.

The preview only counts chunks that are already saved to disk, so the numbers are close but not exact. The update itself scans again while the server is starting.

## Undo

`/chunkrefresh undo` puts the whole server back to how it was right before the last update: all worlds, the players' items, the other plugins and the old Paper version. It first shows what will happen, and only `/chunkrefresh undo confirm` plans it.

1. Run `/chunkrefresh undo`, read the warning, then run `/chunkrefresh undo confirm`.
2. Restart the server. Before the world opens, the plugin saves the present state in `update-backups/<date>-before-undo/`, puts the backup back and stops.
3. Start the server again. It runs the old version.

**Everything players did since the update is lost.** It is all or nothing: you cannot undo only one area. `/chunkrefresh cancel` calls it off before the restart.

- If the server stops halfway, for example in a power cut, the next start goes on where it stopped.
- It needs as much free disk space as the server folder, for saving the present state.
- ChunkRefresh itself, its settings and your keep list stay as they are, and so do the server logs.
- If Docker or a panel chooses the Paper version, the undo waits until you put the old version back there.

If the server does not start at all, you can put a backup back by hand: stop the server and replace its files with those in `update-backups/<date>/`. **Delete `plugins/ChunkRefresh/pending.properties` before you start it.** Backups made with version 1.3 or older contain that file, and it would start the update again.

## Where old and new terrain meet

Minecraft 26.4 blends new chunks into older ones by itself: it smooths the height and matches the biomes at the edge. ChunkRefresh does not have to do anything for that. Some caves, trees and structures can still be cut off there.

## Good to know

- A version marked **Pre-release** still has to be tested on a real server. The green **Latest** label means that it was tested and works. If there is no green one yet, they are all still being tested.
- By default only Paper builds marked STABLE are installed. Until the new version has one, the preview works, but `confirm` asks you to agree first. To use the unfinished version anyway, add `unstable`: `/chunkrefresh confirm balanced unstable`. That counts for this one update. Set `allow-unstable: true` in `config.yml` to never be asked.
- A preview is forgotten when the server restarts or the keep list changes. Run it again before you confirm.
- If you type `confirm` yourself after painting over builds with Shift, it asks you to add `painted`.
- Other plugins are not updated. Check that they support the new version first.
- The backup needs as much free disk space as the server folder. Delete old backups yourself.
- If Docker or a panel chooses the Paper version, change it there and set `update-paper: false`. Then the plugin only removes chunks, during the next start.

## Permission

`chunkrefresh.use` (operators have it by default).

## Build

With JDK 25+ and Maven 3.9+: `mvn clean verify`. The JAR is created in `target/`.

To publish a release, update `RELEASE-NOTES.md` and raise the version in `pom.xml` on `main`. GitHub Actions builds it and publishes it as a pre-release. Once it is tested on a real server, open the release on GitHub, choose **Edit**, untick **Set as a pre-release**, tick **Set as the latest release** and save.

## Author

Made by [Dayto-G](https://github.com/Dayto-G), who also makes [Spawnerino](https://github.com/Dayto-G/Spawnerino).
