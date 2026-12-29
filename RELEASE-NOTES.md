Fixes maps with large areas in one solid color after an update.

- **Fixed:** after an update to 26.4.1, a new preview showed parts of the land you kept as solid blue, yellow, green or red, with nothing visible under it. The map now shows your land there too.
- **Fixed:** in those same places, torches left in caves counted as builds, so balanced kept more old land than it should. Nothing you built was at risk.
- **New:** places where no land exists yet, such as the border around explored land, now have dark stripes instead of solid red.

To update, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
