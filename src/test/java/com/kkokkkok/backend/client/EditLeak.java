package com.kkokkkok.backend.client;

import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * Pixel differences between an upright original and an edit result, split by how the blend treats each pixel:
 * the clue shape itself, the full-weight margin around it, the fading rim, and everything outside (weight 0),
 * which must stay the original.
 */
record EditLeak(Zone shape, Zone margin, Zone rim, Zone outside) {
    enum Area { SHAPE, MARGIN, RIM, OUTSIDE }

    /** Per area: pixels, pixels with any channel different, largest channel difference, and a difference histogram. */
    static final class Zone {
        long pixels, changed, sumMax;
        int maxDiff;
        /** Pixels whose largest channel difference is 0, 1-2, 3-10, above 10. */
        final long[] histogram = new long[4];

        void add(int diff) {
            pixels++;
            if (diff == 0) { histogram[0]++; return; }
            changed++;
            sumMax += diff;
            maxDiff = Math.max(maxDiff, diff);
            histogram[diff <= 2 ? 1 : diff <= 10 ? 2 : 3]++;
        }

        double changedShare() { return pixels == 0 ? 0 : changed / (double) pixels; }

        @Override public String toString() {
            return String.format(Locale.ROOT, "pixels=%d changed=%d (%.4f%%) max=%d meanOfChanged=%.2f hist[0|1-2|3-10|>10]=%d|%d|%d|%d",
                    pixels, changed, 100 * changedShare(), maxDiff, changed == 0 ? 0 : sumMax / (double) changed,
                    histogram[0], histogram[1], histogram[2], histogram[3]);
        }
    }

    static Area area(int distance, int grow, int feather) {
        if (distance == 0) return Area.SHAPE;
        double weight = EditComposite.weight(distance, grow, feather);
        return weight >= 1 ? Area.MARGIN : weight > 0 ? Area.RIM : Area.OUTSIDE;
    }

    /**
     * Compare {@code result} with {@code original} (same size, upright) using the distance map of the prepared
     * edit. {@code leaks}, when not null and the same size, gets the outside pixels that differ painted red.
     */
    static EditLeak measure(BufferedImage original, BufferedImage result, short[] distance, int grow, int feather,
                            BufferedImage leaks) {
        int width = original.getWidth(), height = original.getHeight();
        if (result.getWidth() != width || result.getHeight() != height)
            throw new IllegalArgumentException("size differs: " + width + "x" + height + " vs "
                    + result.getWidth() + "x" + result.getHeight());
        var zones = new Zone[]{new Zone(), new Zone(), new Zone(), new Zone()};
        int[] a = new int[width], b = new int[width];
        for (int y = 0; y < height; y++) {
            original.getRGB(0, y, width, 1, a, 0, width);
            result.getRGB(0, y, width, 1, b, 0, width);
            for (int x = 0; x < width; x++) {
                int diff = 0;
                for (int shift = 0; shift <= 16; shift += 8)
                    diff = Math.max(diff, Math.abs(((a[x] >> shift) & 0xFF) - ((b[x] >> shift) & 0xFF)));
                Area area = area(distance[y * width + x], grow, feather);
                zones[area.ordinal()].add(diff);
                if (leaks != null && area == Area.OUTSIDE && diff > 0) leaks.setRGB(x, y, 0xFFFF0000);
            }
        }
        return new EditLeak(zones[0], zones[1], zones[2], zones[3]);
    }

    @Override public String toString() {
        return "shape   " + shape + "\nmargin  " + margin + "\nrim     " + rim + "\noutside " + outside;
    }
}
