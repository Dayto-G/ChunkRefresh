Three levels to choose how much old terrain stays outside the radius.

- `/chunkrefresh preview` now uses **balanced**. Caves that people only explored no longer stay: torches, ladders, cobblestone, crafting tables and furnaces with something above them do not count, and neither does a single torch in the wild. Roads, chests, beds, doors and rails still do. Play time counts from 2 hours instead of 5 minutes.
- `/chunkrefresh preview careful` keeps as much as version 1.1 did.
- `/chunkrefresh preview fresh` is for big updates. It only keeps your keep list, portals, pets and named mobs, and places where players log out or respawn. **Far roads and bases go**, unless they are on your keep list.
- The preview shows how many chunks each rule keeps.

**Updating from 1.1:** if you never changed the numbers in `config.yml`, balanced is used. Numbers you changed stay as they are. Run the preview again and check the map before you confirm.

To update, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
