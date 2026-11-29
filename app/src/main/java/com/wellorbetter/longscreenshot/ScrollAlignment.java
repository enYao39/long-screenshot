package com.wellorbetter.longscreenshot;

/** Screen-space registration using sampled rows that agree even when another region is animated. */
final class ScrollAlignment {
    static final int COLUMNS = 32;
    private static final int ROW_STEP = 18;
    private static final int MATCH_ERROR = COLUMNS * 9;
    private static final int MIN_DETAIL = COLUMNS * 18;

    record Motion(int offset, boolean stationary) {}

    /** Resolves the first viewport's fixed edges from repeated two-frame comparisons. */
    static final class FrameEdges {
        private final int height;
        private int previousTop;
        private int previousBottom;
        private int comparisons;
        private int top;
        private int bottom;

        FrameEdges(int height) {
            this.height = height;
            previousBottom = height;
            bottom = height;
        }

        int top() { return top; }
        int bottom() { return bottom; }

        boolean observe(int[] original, int[] current, int shift) {
            if (shift < 24) return false;
            if (shift >= height / 3) return true;
            int candidateTop = fixedSize(original, current, shift, height, true);
            int candidateBottom = height - fixedSize(original, current, shift, height, false);
            if (top == 0 && candidateTop > 0 && previousTop > 0
                    && Math.abs(candidateTop - previousTop) <= 8) {
                top = Math.min(candidateTop, previousTop);
            }
            if (bottom == height && candidateBottom < height && previousBottom < height
                    && Math.abs(candidateBottom - previousBottom) <= 8) {
                bottom = Math.max(candidateBottom, previousBottom);
            }
            previousTop = candidateTop;
            previousBottom = candidateBottom;
            return ++comparisons >= 4 || (top > 0 && bottom < height);
        }
    }

    private static int fixedSize(int[] original, int[] current, int shift, int height, boolean top) {
        int evidence = 0;
        int changed = 0;
        int lastStable = -1;
        int edgeLimit = height / 4;
        int step = 0;
        for (; step < edgeLimit; step++) {
            int y = top ? step : height - 1 - step;
            if (agreement(original, current, y, y) <= MATCH_ERROR) {
                lastStable = step;
                changed = 0;
                int displaced = top ? y + shift : y - shift;
                if (displaced >= 0 && displaced < height && detail(current, y)
                        && (top ? agreement(original, current, displaced, y)
                                : agreement(original, current, y, displaced)) > MATCH_ERROR * 2) {
                    evidence++;
                }
            } else if (++changed >= 10) {
                break;
            }
        }
        if (step == edgeLimit || evidence < 4 || lastStable < 7) return 0;

        // Stop a blank or repeating edge from claiming adjacent scrolling rows.
        int moving = 0;
        for (int scan = lastStable + 1; scan < Math.min(height / 3, lastStable + 49); scan++) {
            int y = top ? scan : height - 1 - scan;
            int oldY = top ? y + shift : y;
            int newY = top ? y : y - shift;
            if (oldY < height && newY >= 0 && detail(current, newY)
                    && agreement(original, current, oldY, newY) <= MATCH_ERROR
                    && agreement(original, current, y, y) > MATCH_ERROR && ++moving >= 3) {
                return lastStable + 1;
            }
        }
        return 0;
    }

    static Motion measure(int[] previous, int[] current, int height) {
        int first = Math.max(12, height / 12);
        int last = height * 9 / 10;
        int stationary = 0;
        int stationaryMiddle = 0;
        int moving = 0;
        boolean[] movingCandidates = new boolean[height];
        for (int y = first; y < last; y += ROW_STEP) {
            if (!detail(current, y)) continue;
            if (agreement(previous, current, y, y) <= MATCH_ERROR) {
                stationary++;
                if (y >= height / 4 && y <= height * 3 / 4) stationaryMiddle++;
            } else {
                movingCandidates[y] = true;
                moving++;
            }
        }

        boolean stopped = stationary >= 7 && stationaryMiddle >= 4;
        if (moving < 5) return new Motion(0, stopped);

        int maxShift = height / 2;
        int[] scores = new int[maxShift + 1];
        int best = 0;
        for (int shift = 1; shift <= maxShift; shift++) {
            int matches = 0;
            int earliest = -1;
            int latest = -1;
            for (int y = first; y + shift < last; y += ROW_STEP) {
                if (!movingCandidates[y]
                        || agreement(previous, current, y + shift, y) > MATCH_ERROR) continue;
                matches++;
                if (earliest < 0) earliest = y;
                latest = y;
            }
            if (latest - earliest >= ROW_STEP * 3) scores[shift] = matches;
            if (scores[shift] > scores[best]) best = shift;
        }
        if (scores[best] >= 5) {
            for (int shift = 1; shift <= maxShift; shift++) {
                if (Math.abs(shift - best) >= 6 && scores[shift] >= scores[best] - 1) {
                    return new Motion(0, false);
                }
            }
            return new Motion(best, false);
        }
        return new Motion(0, stopped);
    }

    static int join(int[] older, int olderOffset, int[] newer, int newerOffset,
            int written, int height, int bottom) {
        return join(older, olderOffset, newer, newerOffset, written, height, 0, bottom);
    }

    static int join(int[] older, int olderOffset, int[] newer, int newerOffset,
            int written, int height, int top, int bottom) {
        int overlapStart = Math.max(olderOffset, newerOffset) + top;
        int overlapEnd = Math.min(olderOffset, newerOffset) + bottom;
        int overlap = overlapEnd - overlapStart;
        if (overlap < 36) return -1;
        int inset = overlap / 4;
        int start = Math.max(written + 1, overlapStart + inset);
        int end = Math.min(overlapEnd - 16, overlapEnd - inset);
        if (start > end) return -1;
        int middle = Math.max(start, (overlapStart + overlapEnd) / 2);
        middle = Math.min(middle, end);
        for (int distance = 0; distance <= Math.max(middle - start, end - middle); distance++) {
            int before = middle - distance;
            if (before >= start && seamMatches(older, newer, before - olderOffset, before - newerOffset)) {
                return before;
            }
            int after = middle + distance;
            if (distance > 0 && after <= end
                    && seamMatches(older, newer, after - olderOffset, after - newerOffset)) {
                return after;
            }
        }
        return -1;
    }

    private static boolean seamMatches(int[] older, int[] newer, int oldY, int newY) {
        return agreement(older, newer, oldY, newY) <= MATCH_ERROR
                && agreement(older, newer, oldY + 4, newY + 4) <= MATCH_ERROR
                && agreement(older, newer, oldY + 9, newY + 9) <= MATCH_ERROR
                && agreement(older, newer, oldY + 15, newY + 15) <= MATCH_ERROR;
    }

    /** Returns the first strongly stationary textured row close to the bottom edge. */
    static int footer(int[] previous, int[] current, int shift, int height) {
        for (int y = height * 86 / 100; y < height - 12; y += 4) {
            if (y + shift >= height) break;
            if (detail(current, y) && detail(current, y + 8)
                    && agreement(previous, current, y, y) <= MATCH_ERROR
                    && agreement(previous, current, y + 8, y + 8) <= MATCH_ERROR
                    && agreement(previous, current, y + shift, y) > MATCH_ERROR * 2) {
                return y;
            }
        }
        return height;
    }

    private static boolean detail(int[] rows, int y) {
        int start = y * COLUMNS;
        int detail = 0;
        for (int x = 1; x < COLUMNS; x++) {
            detail += difference(rows[start + x - 1], rows[start + x]);
        }
        return detail >= MIN_DETAIL;
    }

    private static int agreement(int[] a, int[] b, int ya, int yb) {
        int aa = ya * COLUMNS;
        int bb = yb * COLUMNS;
        int error = 0;
        for (int x = 0; x < COLUMNS; x++) {
            error += difference(a[aa + x], b[bb + x]);
            if (error > MATCH_ERROR * 2) break;
        }
        return error;
    }

    private static int difference(int a, int b) {
        return Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255))
                + Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255))
                + Math.abs((a & 255) - (b & 255));
    }

    private ScrollAlignment() {}
}
