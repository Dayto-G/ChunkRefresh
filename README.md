# ChunkRefresh: Minecraft Paper plugin to regenerate old chunks

## In short

New Minecraft versions add new biomes, such as the ice caves in 26.4, but only in places where nobody has been yet. ChunkRefresh is a Paper plugin that **updates your Minecraft server**, if you want that, and **regenerates the old chunks far from spawn**, so the new biomes appear there too. You keep your world.

![The same Minecraft cave before and after regenerating old chunks: stone in 26.3, an ice cave in 26.4.1](docs/ice-cave.jpg)

*The same spot in a test world, before and after a ChunkRefresh update. Night vision is on in both pictures.*

**See it in one minute:**

[![Watch the ChunkRefresh video on YouTube: new biomes in an old world](docs/video.jpg)](https://www.youtube.com/watch?v=lTbaMpOJsKU)

- **Spawn stays**, and so can roads, houses, pets and portals farther away. You choose how much.
- **Places you lit with many torches** can stay too: big caves, stairways and explored structures.
- **You see it on a map first, in the game.** Red gets new land, the rest stays. You can paint what to keep or renew.
- **Your world gets smaller too.** Old chunks are trimmed, and only come back as new land when someone goes there.
- **A backup is made first**, so you can undo the update. You then lose what players did since. Old backups are cleaned up for you.

**Already on 26.4.1, but still on your old world?** Then your server is new, but your map isn't: land explored in an older version doesn't get the new biomes by itself. ChunkRefresh **updates your map to match your version**. Press **Keep** when it asks which Paper version you want, and your version stays as it is.

**How to use it:**

1. [Download it](https://github.com/Dayto-G/ChunkRefresh/releases/latest) (the `.jar` file), put it in your `plugins` folder and restart the server.
2. Type `/chunkrefresh preview`, and when it is done `/chunkrefresh map`. A big map appears in front of you.
3. Pick a level and press **CHOOSE**. Not sure? Take **Balanced**.
4. Choose your Paper version: keep the one you have, or update. The newest stable version is marked as recommended.
5. Press **Yes, restart now**. Players get a 30 second warning, and the server does the rest by itself. When you are back, the chat tells you whether it worked. Done!

**Not happy with it?** Type `/chunkrefresh undo` and press **Undo and restart now**.

![The in-game map that shows which Minecraft chunks are kept and which are regenerated](docs/map-in-game.png)

*A test world. The white box is painted to stay, the orange box to be renewed.*

Needs Paper 26.3 or newer, Java 25, and Linux.

## Command center

For server operators, or anyone with the permission `chunkrefresh.use`. In the console, leave out the `/` and use coordinates, such as `chunkrefresh keep 200 1500 -300`. There, `map` saves pictures instead of opening the map.

| I want to... | Type this |
| --- | --- |
| **Look first** (changes nothing) | |
| See what would get new land | `/chunkrefresh preview` |
| Keep 2500 blocks around spawn | `/chunkrefresh preview 2500` |
| Keep 2500 blocks around me or around a place, instead of around spawn | `/chunkrefresh preview 2500 here` or `... 2500 300 -800` |
| Open the map, here or at a place | `/chunkrefresh map` or `... map 1500 -300` |
| Close the map | `/chunkrefresh map close` |
| Save a detailed picture of where I stand | `/chunkrefresh map picture` |
| **Protect a place** (then preview again) | |
| Always keep 200 blocks around me | `/chunkrefresh keep 200` |
| See my protected places (the keep list) | `/chunkrefresh keep list` |
| Stop protecting number 2 on that list | `/chunkrefresh unkeep 2` |
| **Update** (the server restarts by itself) | |
| Choose a level without the map. It then asks which Paper version you want | `/chunkrefresh confirm balanced` (or `careful`, `fresh`) |
| Only refresh the map, and keep my Paper version | `/chunkrefresh confirm balanced keep-version` |
| Go to a Paper version that I choose | `/chunkrefresh confirm balanced 26.4.1` |
| Wait until I restart the server myself | `/chunkrefresh confirm balanced keep-version later` |
| Stop it, also during the countdown | `/chunkrefresh cancel` |
| **Go back** (what players did since is lost!) | |
| Undo the last update. It explains first, then asks | `/chunkrefresh undo` |
| Go back further: see all backups, then choose number 2 | `/chunkrefresh undo list`, then `/chunkrefresh undo 2` |
| **Backups** (each is about as big as your server) | |
| See them all, with date, version and size | `/chunkrefresh backups` |
| Delete number 2. It asks first | `/chunkrefresh backups delete 2` |
| Never delete number 2 | `/chunkrefresh backups lock 2` |
| Allow deleting it again | `/chunkrefresh backups unlock 2` |
| **Check** | |
| Did it work? Is something planned? | `/chunkrefresh status` |

### On the map

Your crosshair is the mouse. Click to press a button. **To paint, hold right click**: the map also says so when you pick a brush. Left click does not paint.

| I want to... | Do this |
| --- | --- |
| Zoom | Mouse wheel, or **-** and **+** |
| Move the map, or go back to me | **MOVE**, then click a place, or press **ME** |
| Keep land | **KEEP**, then hold right click over it |
| Get new land | **RENEW**, then hold right click over it |
| Wipe my paint off | **RESET** and hold right click, or **CLEAR ALL** |
| Change the brush size | Shift + mouse wheel, or **-** and **+** next to the size |
| Hide or show what the colors mean | **LEGEND** |
| Take back a brush stroke, or do it again | **UNDO** and **REDO** |

- **A light green line** means that the land stays because you lit something there with torches: a big cave, a stairway or a structure. Want it new anyway? Paint **RENEW** over it.
- **No spoilers:** the map does not mark structures that nobody explored. You see the land from above, so a village can be visible, just as on any map.
- **RENEW renews everything you paint**, also builds, places lit with torches, portals, pets, your protected places and the area around spawn. You get a warning while painting and again before you choose. **UNDO** takes it back. Only the places where players log out or respawn always stay.
- **UNDO on the map** only takes back a brush stroke. The command `/chunkrefresh undo` puts the whole server back.
- Your paint is saved until the update is done. Once you have chosen, you cannot paint any more. Changed your mind? Type `/chunkrefresh cancel`, and you can paint and choose again.

## The three levels

The area around spawn stays, unless you paint **RENEW** over it: 1000 blocks, or another number that you give. The level decides what stays **outside** it. "Removed" means that the game makes that land again when someone goes there.

| Outside the radius | Careful | Balanced | Fresh |
| --- | --- | --- | --- |
| Protected places, lit nether portals, opened end portals | stays | stays | stays |
| Pets, and named, leashed or saddled mobs, also happy ghasts with a harness and foxes that trust someone | stays | stays | stays |
| Places where players logged out or respawn | stays | stays | stays |
| Roads with torches or rails, houses, placed chests, beds and doors | stays | stays | **removed** |
| Item frames, paintings, armor stands, chest boats | stays | stays | **removed** |
| Places where players spent a long time | from 5 minutes | from 2 hours | **removed** |
| Big caves you lit up (about 100 torches or more, close together) | stays | stays | **removed** |
| Stairways you dug, with torches | stays | stays | **removed** |
| Structures you explored and lit with many torches | stays | stays | **removed** |
| Other explored caves with torches, a single torch in the wild | stays | **removed** | **removed** |
| Land where nobody did anything | **removed** | **removed** | **removed** |

A small edge around each kept place stays too. **With Fresh, far bases are removed**, so protect the ones you want first.

![The same world with each level](docs/levels.png)

The legend in the corner of the map explains the colors that are on it. The outline tells why land stays: green is the area around spawn, yellow is placed blocks, blue is play time, turquoise is a pet, light green is a place that you lit with torches. Dark stripes are places where no land exists yet. Each preview also saves these maps as pictures in `plugins/ChunkRefresh/`.

## Good to know

- **Not everything can be recognised.** Minecraft does not save who placed a block. Protect tunnels, builds made only of natural blocks (dirt, stone, logs), and things you added inside a village or another structure.
- **Very old land stays.** That is land where players were before Minecraft 1.18, and where nobody came since. It is saved in a way that cannot be searched for builds. Want it new? Paint **RENEW** over it.
- **Loot chests** in structures do not keep land, and what you stored in them is lost.
- **Only the overworld** gets new land.
- **You choose the Paper version** each time: keep yours, take the newest stable one, or pick another newer one. An older version is not possible, because that can break your world. To go back, use `/chunkrefresh undo`.
- **Unfinished Paper versions** (alpha and beta) are marked, and you get a warning before one is installed.
- **Other plugins are not updated.** Check that they support the new version.
- **Backups** are as big as your server folder. The newest 2 stay, and older ones are deleted once an update has worked. Lock the ones that you always want to keep.
- **After a server restart**, run the preview again before you choose.
- **Old and new land** are blended by Minecraft 26.4 itself. Some caves, trees and structures can still be cut off at the edge.
- **Pre-release** means that a version still has to be tested on a real server. The green **Latest** label means that it was tested and works.

## Common questions

### How do I get new biomes in an existing Minecraft world?

Land that was already explored keeps its old biomes after an update. You can travel to places where nobody has been, or regenerate the old chunks. ChunkRefresh does the second: it removes old chunks far from spawn, and the game makes them again with the new biomes.

### Can I reset chunks without losing my base?

Yes. The area around spawn stays, and you can protect other places with `/chunkrefresh keep` or on the map. Check the map before you choose, because not every build can be recognised.

### Does it work on Spigot or Fabric?

No, it is made for Paper 26.3 or newer.

## More details

<details>
<summary><b>Which spawn it uses</b></summary>

The world spawn, which Spawnerino and `/setworldspawn` set. Spawns that other plugins save in their own YAML files, such as EssentialsX, are looked up too, and the radius is kept around each one. The preview lists every spot. If yours is missing, use coordinates or `here`, or fill in `centers` in `config.yml`.

</details>

<details>
<summary><b>How it recognises what players made</b></summary>

- **Play time:** Minecraft saves how long players were near each chunk, up to about 128 blocks away. Every visit adds up.
- **Placed blocks:** it looks for blocks that people place. One visit is enough. Blocks inside generated structures do not count.
- **Caves:** with Balanced, torches, ladders, cobblestone, crafting tables and furnaces only count in the open, and only if there is more nearby. That is why torches in a road tunnel do not count. A chest, bed, door or rail does count underground.
- **Lit caves:** with Balanced, a cave stays as a whole if it has about 100 torches or more, close together. A mining trip leaves a thin trail of torches, so that does not count. Very long trips that light up everything can count.
- **Dug stairways:** a narrow tunnel with torches that goes down one block with every step, or every second step. Spirals count too. Not found: stairways wider than 3 blocks, stairways without torches, and flat tunnels with only torches.
- **Explored structures:** a structure stays as a whole if it has many torches of yours: from about 8 in a small one to 25 in a large one, such as a trial chamber or an ancient city. If you only passed through, it is renewed. Mineshafts, strongholds and mansions have torches of their own, so those need more. **Villages and outposts** have so many that this is not reliable: use `/chunkrefresh keep` or paint **KEEP** there.
- **Chests:** a placed chest counts, unless it stands on mossy cobblestone, or on cobblestone underground. That looks like a dungeon.

In the game, point at a level in the chat to see how much each of these keeps.

</details>

<details>
<summary><b>Your own numbers</b></summary>

Change these in `plugins/ChunkRefresh/config.yml`. The preview then also shows a fourth level, `custom`.

| Setting | Balanced | Meaning |
| --- | --- | --- |
| `keep-played-minutes` | 120 | Play time from which a chunk stays, 0 to ignore it |
| `keep-buffer-chunks` | 1 | Chunks that also stay around each kept place |
| `keep-placed-blocks` | true | Keep roads, builds and portals |
| `keep-cave-torches` | false | Also keep all other explored caves and single torches |
| `placed-blocks-buffer-chunks` | 1 | Chunks that also stay around placed blocks |
| `keep-entities` | true | Keep pets, named mobs and decorations |

`allow-unstable: true` skips the extra warning in the chat when you choose an unfinished Paper version. To accept one only once, use `/chunkrefresh confirm balanced 26.4.1 unstable`.

`target-version` from older versions of ChunkRefresh is no longer used. You can delete that line.

</details>

<details>
<summary><b>Undo the whole update</b></summary>

`/chunkrefresh undo` puts everything back to right before the last update: all worlds, items, other plugins and the old Paper version. **Everything players did since is lost.** You cannot undo only one area.

1. Type `/chunkrefresh undo`. It shows which version and date you go back to. Nothing happens yet.
2. Press **Undo and restart now**. In the console, type the command that it shows.
3. Players get a warning, and the server does the rest by itself. When you are back, the chat says "The undo worked!"

**Updated twice?** `undo` goes back one update. To go back further, use `/chunkrefresh undo list` and choose the backup with the old version.

**Changed your mind after an undo?** How the server was just before the undo is saved too, and is in the same list. This needs free disk space, up to about as much as the server folder and the backup together. It checks that first.

ChunkRefresh, its settings and your protected places stay as they are.

**Made a new link to a folder since the update?** The undo removes the link, and leaves the files behind it alone.

**If the server does not start at all,** put the backup back by hand:

1. Stop the server. Move everything in the server folder to another folder, also `update-backups`. Do not delete it.
2. Copy everything from `update-backups/<date>/`, which you just moved, into the empty server folder.
3. If they are there, delete `pending.properties` and `undo.properties` in `plugins/ChunkRefresh`. Otherwise an update or undo can start again.
4. Start the server. If all is well, move `update-backups` back.

</details>

<details>
<summary><b>Which backups are deleted</b></summary>

Each update and each undo makes a backup. Once an update has worked and the server runs again, only the newest 2 stay. Time alone never deletes a backup.

- **You are told first.** When you choose an update, the chat names the backups that will go. Press **keep it** to lock one.
- **Locked backups always stay**, and do not count as one of the 2. You cannot delete one before you unlock it.
- **Backups made before version 1.9.0 start locked**, so nothing that you already have disappears. Don't need one any more? Unlock it, then delete it.
- **The backup of your last update** is never deleted by itself, so you can always undo that.
- **You get a reminder** after an update if you still have locked backups, with how much room they take.
- **Changed `backup-folder`?** Backups in the old folder stay where they are. After the next update they are not copied, listed or deleted any more.
- **Leave room for one more.** The new backup is made before an old one goes.

To keep another number, change `keep-backups` in `plugins/ChunkRefresh/config.yml`. With `0`, no backup is ever deleted by itself. If you used an older version, that line is not in your file yet: add `keep-backups: 2` yourself. Without it, 2 is used.

</details>

<details>
<summary><b>The restart</b></summary>

The server closes normally, so everything is saved. Then it starts itself again with the same start command. It does that twice for an undo, or if the Paper version changes. To a start script, panel or service it looks like the server just kept running.

In `config.yml` you can change the warning time (`restart-countdown-seconds`). With `restart-by-itself: false` you restart the server yourself. If the Paper version changes, and after each undo, it then stops halfway, and you start it once more.

</details>

<details>
<summary><b>Docker and server panels</b></summary>

If Docker or a panel chooses the Paper version, change it there and set `update-paper: false` in `config.yml`. The plugin then does not ask for a version, and only removes chunks. For an undo, put the old version back there too.

</details>

<details>
<summary><b>For developers</b></summary>

With JDK 25+ and Maven 3.9+, run `mvn clean verify`. The JAR is created in `target/`.

To publish, update `RELEASE-NOTES.md` and raise the version in `pom.xml` on `main`. GitHub Actions publishes it as a pre-release. Once it is tested, edit the release on GitHub, untick **Set as a pre-release** and tick **Set as the latest release**.

That last step also uploads the JAR and its notes to [Hangar](https://hangar.papermc.io/Dayto-G/ChunkRefresh). It needs the repository secret `HANGAR_API_TOKEN`: a Hangar API key with the `create_version` permission. To check the key without uploading anything, run **Upload to Hangar** by hand on the **Actions** tab. The Paper versions shown on Hangar are listed in `.github/workflows/hangar.yml`.

</details>

Made by [Dayto-G](https://github.com/Dayto-G), who also makes [Spawnerino](https://github.com/Dayto-G/Spawnerino).
