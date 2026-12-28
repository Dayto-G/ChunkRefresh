Maps that show your real world, and all three levels at once.

- **The maps now show your saved world from above**, with your roads and buildings. Red is removed, normal colors stay.
- **One preview shows all three levels.** `/chunkrefresh preview` scans once and draws a map each for careful, balanced and fresh. Compare them, then choose with `/chunkrefresh confirm balanced` (or `careful` or `fresh`).
- **New: `/chunkrefresh map <x> <z>`** draws one place in full detail, or where you stand if you leave out the coordinates.
- **Faster.** The scan takes less time than before, even though it now draws the world and checks three levels. The backup copies four files at a time.
- What each level keeps is the same as in 1.2.0.

If you changed the numbers in `config.yml`, they appear as a fourth level called `custom`.

To update, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
