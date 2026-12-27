# ChunkRefresh

A Paper plugin that updates the server to a new Minecraft version and regenerates the chunks far from spawn, so new terrain such as the 26.4 Ice Caves can appear there. Everything near spawn stays as it is.

Needs Paper 26.3 or newer, Java 25, and Linux.

## Use

1. [Download the latest JAR](https://github.com/Dayto-G/ChunkRefresh/releases/latest), put it in `plugins/` and restart.
2. Run `/chunkrefresh preview`. It changes nothing and shows what would be kept, what would go, and which Paper build would be installed.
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

Outside the radius, these also stay:

- chunks where players spent at least 5 minutes in total, plus 3 chunks around them (both adjustable)
- places where a player logged out or respawns

A build that took less time than that and is outside the radius **will be removed**, so check the preview. Only the overworld is changed.

## Good to know

- By default only Paper builds marked STABLE are installed. Set `allow-unstable: true` in `config.yml` to accept others.
- Other plugins are not updated. Check that they support the new version first.
- A world opened in a newer version cannot go back. To undo, stop the server and replace its files with those in `update-backups/<date>/`.
- The backup needs as much free disk space as the server folder. Delete old backups yourself.
- If Docker or a panel chooses the Paper version, change it there and set `update-paper: false`. Then the plugin only removes chunks, during the next start.
- Terrain can end abruptly where kept and new chunks meet.

## Permission

`chunkrefresh.use` (operators have it by default).

## Build

With JDK 25+ and Maven 3.9+: `mvn clean verify`. The JAR is created in `target/`.

To publish a release, update `RELEASE-NOTES.md` and raise the version in `pom.xml` on `main`. GitHub Actions builds and publishes it.

## Author

Made by [Dayto-G](https://github.com/Dayto-G), who also makes [Spawnerino](https://github.com/Dayto-G/Spawnerino).
