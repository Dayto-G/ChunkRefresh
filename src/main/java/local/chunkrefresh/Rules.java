package local.chunkrefresh;

/**
 * What to keep outside the radius.
 *
 * @param minutes      play time from which a chunk is kept, 0 to ignore play time
 * @param buffer       chunks also kept around each kept chunk
 * @param placed       whether to keep chunks where players placed blocks
 * @param placedBuffer the buffer for those, smaller so that one torch does not hold on to a lot of old terrain
 * @param entities     whether to keep chunks with pets, named mobs and decorations
 */
record Rules(double minutes, int buffer, boolean placed, int placedBuffer, boolean entities) {}
