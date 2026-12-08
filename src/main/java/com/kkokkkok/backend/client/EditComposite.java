package com.kkokkkok.backend.client;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps an image edit inside the clue areas. The model repaints the whole image it is given (and may return it at
 * another size), so its output is only used inside the mask: the selected clue shapes, grown by a margin so glyph
 * edges and outlines go too, then faded out over a few pixels. Everything else is the original pixel, unchanged.
 */
final class EditComposite {
    private static final int UNIT = 3;          // chamfer 3-4: one pixel step = 3, one diagonal step = 4
    private static final int MAX_COLOR_SHIFT = 48;

    private EditComposite() {}

    /** Full-strength margin around the clue shapes, in pixels; 0 for tiny images. */
    static int grow(int width, int height) { return (int) Math.floor(Math.min(width, height) * 0.008); }

    /** Width of the fade from edited to original pixels beyond the margin. */
    static int feather(int width, int height) { return (int) Math.floor(Math.min(width, height) * 0.005); }

    static int ring(int width, int height) { return Math.max(2, (int) Math.floor(Math.min(width, height) * 0.01)); }

    /** Approximate distance (in thirds of a pixel) from each pixel to the nearest clue pixel, capped at {@code cap} pixels. */
    static short[] distances(boolean[] region, int width, int height, int cap) {
        int limit = Math.min(Short.MAX_VALUE, (cap + 1) * UNIT);
        short[] d = new short[width * height];
        for (int i = 0; i < d.length; i++) d[i] = region[i] ? 0 : (short) limit;
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int i = y * width + x, v = d[i];
            if (v == 0) continue;
            if (x > 0) v = Math.min(v, d[i - 1] + 3);
            if (y > 0) {
                v = Math.min(v, d[i - width] + 3);
                if (x > 0) v = Math.min(v, d[i - width - 1] + 4);
                if (x < width - 1) v = Math.min(v, d[i - width + 1] + 4);
            }
            d[i] = (short) Math.min(v, limit);
        }
        for (int y = height - 1; y >= 0; y--) for (int x = width - 1; x >= 0; x--) {
            int i = y * width + x, v = d[i];
            if (v == 0) continue;
            if (x < width - 1) v = Math.min(v, d[i + 1] + 3);
            if (y < height - 1) {
                v = Math.min(v, d[i + width] + 3);
                if (x < width - 1) v = Math.min(v, d[i + width + 1] + 4);
                if (x > 0) v = Math.min(v, d[i + width - 1] + 4);
            }
            d[i] = (short) Math.min(v, limit);
        }
        return d;
    }

    /** Luma of every pixel, averaged over its 3x3 neighbourhood so sensor noise and JPEG blocks do not read as edges. */
    static byte[] smoothLuma(BufferedImage image) {
        int width = image.getWidth(), height = image.getHeight();
        byte[] luma = new byte[width * height];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            for (int x = 0; x < width; x++) luma[y * width + x] = (byte) luma(row[x]);
        }
        byte[] smooth = new byte[luma.length];
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int sum = 0, n = 0;
            for (int j = Math.max(0, y - 1); j <= Math.min(height - 1, y + 1); j++)
                for (int i = Math.max(0, x - 1); i <= Math.min(width - 1, x + 1); i++) { sum += luma[j * width + i] & 0xFF; n++; }
            smooth[y * width + x] = (byte) (sum / n);
        }
        return smooth;
    }

    /** Above this change across a pixel (both directions together) the surface is an edge, not flat. */
    static final int FLAT_STEP = 10;

    static boolean flat(byte[] luma, int width, int height, int x, int y) {
        if (x < 1 || y < 1 || x >= width - 1 || y >= height - 1) return false;
        int i = y * width + x;
        return Math.abs((luma[i + 1] & 0xFF) - (luma[i - 1] & 0xFF))
                + Math.abs((luma[i + width] & 0xFF) - (luma[i - width] & 0xFF)) <= FLAT_STEP;
    }

    /**
     * Pixels reachable from {@code seeds} within {@code reach} pixels by steps through flat pixels only (seeds
     * excepted): the clue shapes carried over the plain surface around them, stopping at the first edge.
     */
    static boolean[] extendOverFlat(boolean[] seeds, byte[] luma, int width, int height, int reach) {
        boolean[] out = new boolean[seeds.length];
        if (reach <= 0) return out;
        int limit = reach * UNIT;
        short[] d = new short[seeds.length];
        java.util.Arrays.fill(d, Short.MAX_VALUE);
        // Bucket queue by chamfer distance: one growable list of pixel indices per distance.
        int[][] buckets = new int[limit + 1][];
        int[] sizes = new int[limit + 1];
        for (int i = 0; i < seeds.length; i++) if (seeds[i]) {
            d[i] = 0;
            out[i] = true;
            int x = i % width, y = i / width;
            // Only the shape's border starts the search: its inside has nowhere new to go.
            if ((x > 0 && !seeds[i - 1]) || (x < width - 1 && !seeds[i + 1])
                    || (y > 0 && !seeds[i - width]) || (y < height - 1 && !seeds[i + width]))
                push(buckets, sizes, 0, i);
        }
        int[] dx = {1, -1, 0, 0, 1, 1, -1, -1}, dy = {0, 0, 1, -1, 1, -1, 1, -1}, cost = {3, 3, 3, 3, 4, 4, 4, 4};
        for (int dist = 0; dist <= limit; dist++) {
            for (int k = 0; k < sizes[dist]; k++) {
                int i = buckets[dist][k];
                if (d[i] != dist) continue;
                int x = i % width, y = i / width;
                for (int n = 0; n < 8; n++) {
                    int nx = x + dx[n], ny = y + dy[n], next = dist + cost[n];
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height || next > limit) continue;
                    int j = ny * width + nx;
                    if (d[j] <= next || !flat(luma, width, height, nx, ny)) continue;
                    d[j] = (short) next;
                    out[j] = true;
                    push(buckets, sizes, next, j);
                }
            }
            buckets[dist] = null;
        }
        return out;
    }

    /**
     * Pixels reachable from {@code seeds} within {@code reach} pixels through shadow only: darker than the surface
     * around (the local mean of the photo away from the seeds) and of the same hue, as a sign's cast shadow or the
     * grime under its letters is. Such a shadow has crisp edges, so {@link #extendOverFlat} stops at it and it stayed
     * as the original just past the edit, drawing the removed letters again. Only where the surface around is plain
     * (a wall, a board): next to railings, plants or people, darker pixels are other things. Each connected piece is
     * kept only when it fades out and ends within the reach, as a cast shadow does.
     */
    static boolean[] extendOverShadow(boolean[] seeds, BufferedImage photo, int reach) {
        int width = photo.getWidth(), height = photo.getHeight();
        boolean[] out = new boolean[seeds.length];
        if (reach <= 0) return out;
        int left = width, top = height, right = -1, bottom = -1;
        for (int i = 0; i < seeds.length; i++) if (seeds[i]) {
            int x = i % width, y = i / width;
            if (x < left) left = x; if (x > right) right = x; if (y < top) top = y; if (y > bottom) bottom = y;
        }
        if (right < 0) return out;
        int radius = 2 * reach, margin = reach + radius;
        int x0 = Math.max(0, left - margin), y0 = Math.max(0, top - margin);
        int x1 = Math.min(width, right + margin + 1), y1 = Math.min(height, bottom + margin + 1);
        int w = x1 - x0, h = y1 - y0;
        int[] rgb = photo.getRGB(x0, y0, w, h, null, 0, w);
        // The surface around: pixels farther than the reach from the seeds, averaged over a box twice the reach.
        boolean[] local = new boolean[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) local[y * w + x] = seeds[(y0 + y) * width + x0 + x];
        short[] near = distances(local, w, h, reach + 1);
        double[][] sum = new double[5][(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x, j = (y + 1) * (w + 1) + x + 1;
            boolean surface = near[i] > reach * UNIT;
            int p = rgb[i], r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            double luma = 0.299 * r + 0.587 * g + 0.114 * b;
            double[] v = surface ? new double[]{1, r, g, b, luma * luma} : new double[5];
            for (int k = 0; k < 5; k++) sum[k][j] = v[k] + sum[k][j - 1] + sum[k][j - w - 1] - sum[k][j - w - 2];
        }
        int[] dx = {1, -1, 0, 0, 1, 1, -1, -1}, dy = {0, 0, 1, -1, 1, -1, 1, -1}, cost = {3, 3, 3, 3, 4, 4, 4, 4};
        int limit = reach * UNIT;
        short[] d = new short[w * h];
        float[] ratio = new float[w * h];
        java.util.Arrays.fill(d, Short.MAX_VALUE);
        int[][] buckets = new int[limit + 1][];
        int[] sizes = new int[limit + 1];
        for (int i = 0; i < w * h; i++) if (local[i]) { d[i] = 0; push(buckets, sizes, 0, i); }
        for (int dist = 0; dist <= limit; dist++) {
            for (int k = 0; k < sizes[dist]; k++) {
                int i = buckets[dist][k];
                if (d[i] != dist) continue;
                int x = i % w, y = i / w;
                for (int n = 0; n < 8; n++) {
                    int nx = x + dx[n], ny = y + dy[n], next = dist + cost[n];
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h || next > limit) continue;
                    int j = ny * w + nx;
                    if (d[j] <= next) continue;
                    double darkness = shadow(rgb[j], sum, w, h, nx, ny, radius);
                    if (darkness < 0) continue;
                    d[j] = (short) next;
                    ratio[j] = (float) darkness;
                    push(buckets, sizes, next, j);
                }
            }
            buckets[dist] = null;
        }
        // Each connected piece separately: a cast shadow fades out and ends before the reach does, while a darker
        // material (a navy wall next to a lighter ceiling) or an object's own dark edge stays as dark.
        int[] label = new int[w * h];
        int[] stack = new int[w * h];
        int pieces = 0;
        for (int start = 0; start < w * h; start++) {
            if (local[start] || d[start] == Short.MAX_VALUE || label[start] != 0) continue;
            int sp = 0, count = 0, atReach = 0, nearCount = 0, farCount = 0;
            double nearSum = 0, farSum = 0;
            stack[sp++] = start; label[start] = ++pieces;
            java.util.List<Integer> members = new java.util.ArrayList<>();
            while (sp > 0) {
                int i = stack[--sp];
                members.add(i); count++;
                if (d[i] > limit * 0.85) atReach++;
                if (d[i] <= limit / 3) { nearSum += ratio[i]; nearCount++; }
                else if (d[i] > limit / 2) { farSum += ratio[i]; farCount++; }
                int x = i % w, y = i / w;
                for (int n = 0; n < 8; n++) {
                    int nx = x + dx[n], ny = y + dy[n];
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                    int j = ny * w + nx;
                    if (local[j] || d[j] == Short.MAX_VALUE || label[j] != 0) continue;
                    label[j] = pieces; stack[sp++] = j;
                }
            }
            double nearMean = nearCount == 0 ? 1 : nearSum / nearCount, farMean = farCount == 0 ? 1 : farSum / farCount;
            double reached = (double) atReach / count;
            boolean keep = reached <= SHADOW_ENDS && farMean - nearMean >= SHADOW_FADES;
            if (keep) for (int i : members) out[(y0 + i / w) * width + x0 + i % w] = true;
        }
        return out;
    }

    /** A piece of shadow is kept when at most this share of it lies at the far end of the reach... */
    static final double SHADOW_ENDS = 0.3;
    /** ...and it gets lighter by at least this share of the surface from near the clue to its far part (a piece
     * with nothing far from the clue counts as fading: it ended early). A dark frame or edge that stays as dark is
     * the object itself, and covering it lets the editor's version of the edge show. */
    static final double SHADOW_FADES = 0.05;

    /** Darker than the surface around by at least this share... */
    static final double SHADOW_DARKER = 0.9;
    /** ...but not this dark (a black frame or gap is not a shadow on a lighter wall)... */
    static final double SHADOW_FLOOR = 0.2;
    /** ...with each channel's share of the colour within this of the surface's. */
    static final double SHADOW_HUE = 0.035;
    /** The surface around counts as plain below this spread of brightness (standard deviation). */
    static final double SHADOW_PLAIN = 32;

    /** The pixel's brightness as a share of the surface around when it looks like shadow there; otherwise -1. */
    private static double shadow(int pixel, double[][] sum, int w, int h, int x, int y, int radius) {
        int ax = Math.max(0, x - radius), ay = Math.max(0, y - radius), bx = Math.min(w, x + radius + 1), by = Math.min(h, y + radius + 1);
        double[] mean = new double[5];
        for (int k = 0; k < 5; k++)
            mean[k] = sum[k][by * (w + 1) + bx] - sum[k][ay * (w + 1) + bx] - sum[k][by * (w + 1) + ax] + sum[k][ay * (w + 1) + ax];
        if (mean[0] < radius) return -1;   // too little surface around to tell
        double r = mean[1] / mean[0], g = mean[2] / mean[0], b = mean[3] / mean[0];
        int pr = (pixel >> 16) & 0xFF, pg = (pixel >> 8) & 0xFF, pb = pixel & 0xFF;
        double surface = 0.299 * r + 0.587 * g + 0.114 * b, value = 0.299 * pr + 0.587 * pg + 0.114 * pb;
        // Only on a plain surface (a wall, a board): around railings, plants or people "darker" means other things.
        if (Math.sqrt(Math.max(0, mean[4] / mean[0] - surface * surface)) > SHADOW_PLAIN) return -1;
        if (value > SHADOW_DARKER * surface || value < SHADOW_FLOOR * surface) return -1;
        double total = r + g + b + 1, own = pr + pg + pb + 1;
        boolean hue = Math.abs(pr / own - r / total) <= SHADOW_HUE && Math.abs(pg / own - g / total) <= SHADOW_HUE
                && Math.abs(pb / own - b / total) <= SHADOW_HUE;
        return hue ? value / surface : -1;
    }

    private static void push(int[][] buckets, int[] sizes, int dist, int index) {
        if (buckets[dist] == null) buckets[dist] = new int[64];
        else if (sizes[dist] == buckets[dist].length) buckets[dist] = java.util.Arrays.copyOf(buckets[dist], sizes[dist] * 2);
        buckets[dist][sizes[dist]++] = index;
    }

    /** Pixels the model is asked to repaint: the clue shapes plus margin and fade. */
    static boolean inModelMask(int distance, int grow, int feather) { return distance <= (grow + feather) * UNIT; }

    /** How much of the edited pixel to use: 1 inside shape + margin, fading to 0 across the feather. */
    static double weight(int distance, int grow, int feather) {
        double pixels = distance / (double) UNIT;
        if (pixels <= grow) return 1;
        if (feather <= 0 || pixels >= grow + feather) return 0;
        return (grow + feather - pixels) / feather;
    }

    /**
     * The part of the photo to send when cropping: the edit area plus context on every side (half the area's own
     * size, at least 12% of the photo's short side) so the model sees what to continue, and always including the
     * colour-matching ring.
     */
    static Rectangle cropAround(short[] distance, int width, int height, int grow, int feather) {
        int reach = (grow + feather) * UNIT;
        int left = width, top = height, right = -1, bottom = -1;
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            if (distance[y * width + x] > reach) continue;
            if (x < left) left = x; if (x > right) right = x;
            if (y < top) top = y; if (y > bottom) bottom = y;
        }
        if (right < 0) return new Rectangle(0, 0, width, height);
        return pad(new Rectangle(left, top, right - left + 1, bottom - top + 1), width, height);
    }

    private static Rectangle pad(Rectangle box, int width, int height) {
        int floor = Math.max((int) (Math.min(width, height) * 0.12), ring(width, height) + 2);
        int padX = Math.max(box.width / 2, floor), padY = Math.max(box.height / 2, floor);
        int x0 = Math.max(0, box.x - padX), y0 = Math.max(0, box.y - padY);
        int x1 = Math.min(width, box.x + box.width + padX), y1 = Math.min(height, box.y + box.height + padY);
        return new Rectangle(x0, y0, x1 - x0, y1 - y0);
    }

    /** High-quality resize (halving steps for large reductions, then bicubic). */
    static BufferedImage resize(BufferedImage image, int width, int height) {
        BufferedImage current = image;
        int w = image.getWidth(), h = image.getHeight();
        while (w / 2 >= width && h / 2 >= height) {
            w /= 2; h /= 2;
            current = draw(current, w, h);
        }
        return current.getWidth() == width && current.getHeight() == height && current != image
                ? current : draw(current, width, height);
    }

    private static BufferedImage draw(BufferedImage image, int width, int height) {
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    /**
     * The original with the edit blended in only where {@link #weight} is above 0, at the original size.
     * {@code generated} shows {@code frame} (original pixels) at whatever size the model returned.
     */
    static BufferedImage blend(BufferedImage source, BufferedImage generated, short[] distance, int grow, int feather,
                               Rectangle frame) {
        int width = source.getWidth(), height = source.getHeight();
        int gw = generated.getWidth(), gh = generated.getHeight();
        int[] gen = generated.getRGB(0, 0, gw, gh, null, 0, gw);
        double sx = gw / (double) frame.width, sy = gh / (double) frame.height;

        int[] row = new int[width];
        ColourCorrection correction = ColourCorrection.of(source, gen, gw, gh, distance, grow, feather, frame);

        boolean alpha = source.getColorModel().hasAlpha();
        BufferedImage result = new BufferedImage(width, height, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        double[] shift = new double[3];
        for (int y = 0; y < height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            boolean inFrame = y >= frame.y && y < frame.y + frame.height;
            if (inFrame) for (int x = frame.x; x < frame.x + frame.width; x++) {
                double w = weight(distance[y * width + x], grow, feather);
                if (w <= 0) continue;
                int edit = sample(gen, gw, gh, (x - frame.x + 0.5) * sx - 0.5, (y - frame.y + 0.5) * sy - 0.5);
                correction.at(x, y, shift);
                int pixel = row[x] & 0xFF000000;
                for (int c = 0; c < 3; c++) {
                    double corrected = clamp((int) Math.round(channel(edit, c) + shift[c]));
                    int value = (int) Math.round(w * corrected + (1 - w) * channel(row[x], c));
                    pixel |= clamp(value) << (16 - 8 * c);
                }
                row[x] = pixel;
            }
            result.setRGB(0, y, width, 1, row, 0, width);
        }
        return result;
    }

    /**
     * How much to add to the edit, per channel, so it meets the original without a visible step. Models shift the
     * tone of what they repaint, and not by the same amount everywhere: a caption on a dark screen came back as a
     * darker patch while a sign elsewhere in the same frame came back lighter, so one shift for the whole frame
     * fitted neither. The difference between the original and the edit is measured on the ring just outside the
     * edit area, averaged per cell of a coarse grid, and carried smoothly into the edit area (each unknown cell the
     * mean of its neighbours, solved by over-relaxation) so every part of the edit matches the original around it.
     * Ring pixels the model drew very differently (an edge it moved) are left out of the averages.
     */
    static final class ColourCorrection {
        private static final int MAX_RING_DIFFERENCE = 80;
        private static final int MIN_SAMPLES = 3;
        private static final int MAX_SWEEPS = 4000;
        private final Rectangle frame;
        private final int cell, columns, rows;
        /** Per cell and channel; only meaningful where {@link #used}. */
        private final double[][] value;
        private final boolean[] used;
        private final double[] fallback;

        private ColourCorrection(Rectangle frame, int cell, int columns, int rows, double[][] value, boolean[] used,
                                 double[] fallback) {
            this.frame = frame; this.cell = cell; this.columns = columns; this.rows = rows;
            this.value = value; this.used = used; this.fallback = fallback;
        }

        static ColourCorrection of(BufferedImage source, int[] gen, int gw, int gh, short[] distance, int grow,
                                   int feather, Rectangle frame) {
            int width = source.getWidth(), height = source.getHeight();
            double sx = gw / (double) frame.width, sy = gh / (double) frame.height;
            int inner = (grow + feather) * UNIT, outer = (grow + feather + ring(width, height)) * UNIT;
            int cell = Math.max(8, 2 * ring(width, height));
            int columns = (frame.width + cell - 1) / cell, rows = (frame.height + cell - 1) / cell;
            int cells = columns * rows;
            double[][] sum = new double[3][cells];
            int[] samples = new int[cells];
            boolean[] edited = new boolean[cells];
            // First the frame-wide mean (the single shift used before): the start for unknown cells, the answer when
            // nothing is known, and the centre against which ring pixels drawn very differently are left out.
            int[] row = new int[width];
            double[] total = new double[3];
            long count = 0;
            for (int y = frame.y; y < frame.y + frame.height; y++) {
                source.getRGB(0, y, width, 1, row, 0, width);
                for (int x = frame.x; x < frame.x + frame.width; x++) {
                    int d = distance[y * width + x];
                    if (d <= inner || d > outer) continue;
                    int edit = sample(gen, gw, gh, (x - frame.x + 0.5) * sx - 0.5, (y - frame.y + 0.5) * sy - 0.5);
                    for (int c = 0; c < 3; c++) total[c] += channel(row[x], c) - channel(edit, c);
                    count++;
                }
            }
            double[] fallback = new double[3];
            if (count > 0) for (int c = 0; c < 3; c++) fallback[c] = total[c] / count;
            int[] diff = new int[3];
            for (int y = frame.y; y < frame.y + frame.height; y++) {
                source.getRGB(0, y, width, 1, row, 0, width);
                int cy = (y - frame.y) / cell;
                for (int x = frame.x; x < frame.x + frame.width; x++) {
                    int d = distance[y * width + x], index = cy * columns + (x - frame.x) / cell;
                    if (d <= inner) { edited[index] = true; continue; }
                    if (d > outer) continue;
                    int edit = sample(gen, gw, gh, (x - frame.x + 0.5) * sx - 0.5, (y - frame.y + 0.5) * sy - 0.5);
                    double off = 0;
                    for (int c = 0; c < 3; c++) {
                        diff[c] = channel(row[x], c) - channel(edit, c);
                        off = Math.max(off, Math.abs(diff[c] - fallback[c]));
                    }
                    if (off > MAX_RING_DIFFERENCE) continue;
                    for (int c = 0; c < 3; c++) sum[c][index] += diff[c];
                    samples[index]++;
                }
            }
            for (int c = 0; c < 3; c++) fallback[c] = limit(fallback[c]);
            boolean[] known = new boolean[cells], used = new boolean[cells];
            double[][] value = new double[3][cells];
            int unknownCount = 0;
            for (int i = 0; i < cells; i++) {
                known[i] = samples[i] >= MIN_SAMPLES;
                used[i] = known[i] || edited[i];
                if (known[i]) {
                    // Pooled with the neighbouring cells: one cell's ring pixels are few and textured pixels the model
                    // drew a little off make single cells noisy.
                    int cx = i % columns, cy = i / columns;
                    long pooled = 0;
                    double[] pool = new double[3];
                    for (int y = Math.max(0, cy - 1); y <= Math.min(rows - 1, cy + 1); y++)
                        for (int x = Math.max(0, cx - 1); x <= Math.min(columns - 1, cx + 1); x++) {
                            int j = y * columns + x;
                            pooled += samples[j];
                            for (int c = 0; c < 3; c++) pool[c] += sum[c][j];
                        }
                    for (int c = 0; c < 3; c++) value[c][i] = pool[c] / pooled;
                }
                else if (used[i]) { for (int c = 0; c < 3; c++) value[c][i] = fallback[c]; unknownCount++; }
            }
            if (unknownCount > 0) relax(value, known, used, columns, rows);
            for (int i = 0; i < cells; i++) if (used[i]) for (int c = 0; c < 3; c++) value[c][i] = limit(value[c][i]);
            return new ColourCorrection(frame, cell, columns, rows, value, used, fallback);
        }

        /** Unknown cells become the mean of their used neighbours (a smooth fill between the known ring cells). */
        private static void relax(double[][] value, boolean[] known, boolean[] used, int columns, int rows) {
            double omega = 1.9;
            double[] mean = new double[3];
            for (int sweep = 0; sweep < MAX_SWEEPS; sweep++) {
                double change = 0;
                for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                    int i = y * columns + x;
                    if (!used[i] || known[i]) continue;
                    int n = 0;
                    mean[0] = mean[1] = mean[2] = 0;
                    if (x > 0 && used[i - 1]) { n++; for (int c = 0; c < 3; c++) mean[c] += value[c][i - 1]; }
                    if (x < columns - 1 && used[i + 1]) { n++; for (int c = 0; c < 3; c++) mean[c] += value[c][i + 1]; }
                    if (y > 0 && used[i - columns]) { n++; for (int c = 0; c < 3; c++) mean[c] += value[c][i - columns]; }
                    if (y < rows - 1 && used[i + columns]) { n++; for (int c = 0; c < 3; c++) mean[c] += value[c][i + columns]; }
                    if (n == 0) continue;
                    for (int c = 0; c < 3; c++) {
                        double step = omega * (mean[c] / n - value[c][i]);
                        value[c][i] += step;
                        change = Math.max(change, Math.abs(step));
                    }
                }
                if (change < 0.05) return;
            }
        }

        /** The correction at photo pixel ({@code x}, {@code y}), interpolated between cell centres. */
        void at(int x, int y, double[] out) {
            double fx = (x - frame.x + 0.5) / cell - 0.5, fy = (y - frame.y + 0.5) / cell - 0.5;
            int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
            double tx = fx - x0, ty = fy - y0, weights = 0;
            out[0] = out[1] = out[2] = 0;
            for (int j = 0; j <= 1; j++) for (int i = 0; i <= 1; i++) {
                int cx = x0 + i, cy = y0 + j;
                if (cx < 0 || cy < 0 || cx >= columns || cy >= rows) continue;
                int index = cy * columns + cx;
                if (!used[index]) continue;
                double w = (i == 0 ? 1 - tx : tx) * (j == 0 ? 1 - ty : ty);
                if (w <= 0) continue;
                weights += w;
                for (int c = 0; c < 3; c++) out[c] += w * value[c][index];
            }
            if (weights <= 0) { System.arraycopy(fallback, 0, out, 0, 3); return; }
            for (int c = 0; c < 3; c++) out[c] /= weights;
        }

        private static double limit(double shift) { return Math.max(-MAX_COLOR_SHIFT, Math.min(MAX_COLOR_SHIFT, shift)); }
    }

    /**
     * Share of the edited area the model filled with near-black although nothing around it is dark: a known failure
     * where a hole or flat dark patch is painted instead of the surface. 0 when the surroundings are dark themselves.
     */
    static double darkPatchShare(BufferedImage source, BufferedImage generated, short[] distance, int grow, int feather,
                                 Rectangle frame) {
        int width = source.getWidth(), height = source.getHeight();
        int gw = generated.getWidth(), gh = generated.getHeight();
        int[] gen = generated.getRGB(0, 0, gw, gh, null, 0, gw);
        double sx = gw / (double) frame.width, sy = gh / (double) frame.height;
        int inner = (grow + feather) * UNIT, outer = (grow + feather + ring(width, height)) * UNIT;
        long masked = 0, dark = 0, around = 0, darkAround = 0;
        int[] row = new int[width];
        for (int y = frame.y; y < frame.y + frame.height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            for (int x = frame.x; x < frame.x + frame.width; x++) {
                int d = distance[y * width + x];
                if (d <= grow * UNIT) {
                    masked++;
                    int edit = gen[clampIndex((y - frame.y + 0.5) * sy, gh) * gw + clampIndex((x - frame.x + 0.5) * sx, gw)];
                    if (luma(edit) < DARK_LUMA) dark++;
                } else if (d > inner && d <= outer) {
                    around++;
                    if (luma(row[x]) < DARK_LUMA) darkAround++;
                }
            }
        }
        if (masked == 0 || around == 0 || darkAround > around * DARK_SURROUNDING_SHARE) return 0;
        return dark / (double) masked;
    }

    /**
     * Share of the whole photo the model painted pure black inside the edit where the original was not dark: a hole
     * torn into the scene (seen at a photo corner when a large area was repainted). Unlike {@link #darkPatchShare}
     * this counts also when the surroundings are dark in places, since near-black over a bright original is never
     * a plausible surface. Real edits measured at most 0.03% of the photo; the hole was 2.4%.
     */
    static double blackHoleShare(BufferedImage source, BufferedImage generated, short[] distance, int grow, Rectangle frame) {
        int width = source.getWidth();
        int gw = generated.getWidth(), gh = generated.getHeight();
        int[] gen = generated.getRGB(0, 0, gw, gh, null, 0, gw);
        double sx = gw / (double) frame.width, sy = gh / (double) frame.height;
        long hole = 0;
        int[] row = new int[width];
        for (int y = frame.y; y < frame.y + frame.height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            for (int x = frame.x; x < frame.x + frame.width; x++) {
                if (distance[y * width + x] > grow * UNIT || luma(row[x]) < DARK_LUMA) continue;
                int edit = gen[clampIndex((y - frame.y + 0.5) * sy, gh) * gw + clampIndex((x - frame.x + 0.5) * sx, gw)];
                if (luma(edit) < BLACK_LUMA) hole++;
            }
        }
        return hole / ((double) width * source.getHeight());
    }

    static final double BLACK_HOLE_LIMIT = 0.005;
    private static final int BLACK_LUMA = 12;

    static final double DARK_PATCH_LIMIT = 0.15;
    private static final int DARK_LUMA = 40;
    private static final double DARK_SURROUNDING_SHARE = 0.05;

    /**
     * How much of a text area's writing is left after the edit, measured as the share of stroke pixels (sharp luma
     * steps) above what the untouched surroundings have: near 0 when the area now looks like what is around it, near
     * 1 when the editor left the writing as it was. Comparing against the surroundings keeps leaves, tiles or other
     * texture that runs across the writing from counting as writing. 0 when the original area had no more strokes than
     * its surroundings, since there is nothing to check.
     */
    static double remainingWriting(BufferedImage source, BufferedImage result, PreparedEditImage.TextPart part,
                                   short[] distance, int grow, int feather) {
        int width = source.getWidth(), height = source.getHeight();
        Rectangle box = part.bounds();
        // Only a thin band just outside the edit: farther out there is often other busy content (tiles, other signs).
        int pad = grow + feather + Math.max(4, (int) (Math.min(width, height) * 0.015));
        Rectangle around = new Rectangle(box.x - pad, box.y - pad, box.width + 2 * pad, box.height + 2 * pad)
                .intersection(new Rectangle(0, 0, width, height));
        if (around.width < 2 || around.height < 2) return 0;
        int[] before = source.getRGB(around.x, around.y, around.width, around.height, null, 0, around.width);
        int[] after = result.getRGB(around.x, around.y, around.width, around.height, null, 0, around.width);
        int reach = (grow + feather) * UNIT;
        long inside = 0, strokesBefore = 0, strokesAfter = 0, ring = 0, strokesRing = 0;
        for (int y = 1; y < around.height; y++) for (int x = 1; x < around.width; x++) {
            int px = around.x + x, py = around.y + y, i = y * around.width + x;
            if (part.path().contains(px + 0.5, py + 0.5)) {
                inside++;
                if (stroke(before, i, around.width)) strokesBefore++;
                if (stroke(after, i, around.width)) strokesAfter++;
            } else if (distance[py * width + px] > reach) {
                ring++;
                if (stroke(after, i, around.width)) strokesRing++;
            }
        }
        if (inside == 0) return 0;
        double was = strokesBefore / (double) inside, is = strokesAfter / (double) inside;
        double usual = ring == 0 ? 0 : strokesRing / (double) ring;
        if (was - usual < MIN_STROKE_EXCESS) return 0;
        return Math.max(0, (is - usual) / (was - usual));
    }

    /**
     * Above this {@link #remainingWriting} the writing still reads. On real edits, erased areas measured at most
     * 0.10, including lines behind leaves that the plain edge ratio took for unerased.
     */
    static final double UNERASED_WRITING = 0.3;
    private static final int STROKE_STEP = 40;
    private static final double MIN_STROKE_EXCESS = 0.05;

    private static boolean stroke(int[] pixels, int i, int width) {
        int value = luma(pixels[i]);
        return Math.abs(value - luma(pixels[i - 1])) + Math.abs(value - luma(pixels[i - width])) > STROKE_STEP;
    }

    /** Lines whose boxes come within {@code gap} pixels of each other, chained, as one group each. */
    static List<List<PreparedEditImage.TextPart>> groups(List<PreparedEditImage.TextPart> parts, int gap) {
        int[] parent = new int[parts.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        for (int i = 0; i < parts.size(); i++) {
            Rectangle near = parts.get(i).bounds();
            near = new Rectangle(near.x - gap, near.y - gap, near.width + 2 * gap, near.height + 2 * gap);
            for (int j = i + 1; j < parts.size(); j++)
                if (near.intersects(parts.get(j).bounds())) parent[root(parent, j)] = root(parent, i);
        }
        var grouped = new java.util.LinkedHashMap<Integer, List<PreparedEditImage.TextPart>>();
        for (int i = 0; i < parts.size(); i++) grouped.computeIfAbsent(root(parent, i), key -> new ArrayList<>()).add(parts.get(i));
        return List.copyOf(grouped.values());
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) i = parent[i] = parent[parent[i]];
        return i;
    }

    private static int clampIndex(double position, int size) { return Math.max(0, Math.min(size - 1, (int) position)); }

    private static int luma(int rgb) { return (299 * channel(rgb, 0) + 587 * channel(rgb, 1) + 114 * channel(rgb, 2)) / 1000; }

    /** Bicubic (Catmull-Rom) sample of an RGB pixel array at fractional coordinates, edges clamped. */
    static int sample(int[] pixels, int width, int height, double fx, double fy) {
        int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
        double tx = fx - x0, ty = fy - y0;
        double[] wx = cubic(tx), wy = cubic(ty);
        double[] acc = new double[3];
        for (int j = 0; j < 4; j++) {
            int yy = Math.max(0, Math.min(height - 1, y0 - 1 + j));
            for (int i = 0; i < 4; i++) {
                int xx = Math.max(0, Math.min(width - 1, x0 - 1 + i));
                int p = pixels[yy * width + xx];
                double w = wx[i] * wy[j];
                for (int c = 0; c < 3; c++) acc[c] += w * channel(p, c);
            }
        }
        return (clamp((int) Math.round(acc[0])) << 16) | (clamp((int) Math.round(acc[1])) << 8) | clamp((int) Math.round(acc[2]));
    }

    private static double[] cubic(double t) {
        double t2 = t * t, t3 = t2 * t;
        return new double[]{
                (-t3 + 2 * t2 - t) / 2, (3 * t3 - 5 * t2 + 2) / 2, (-3 * t3 + 4 * t2 + t) / 2, (t3 - t2) / 2};
    }

    private static int channel(int rgb, int c) { return (rgb >> (16 - 8 * c)) & 0xFF; }
    private static int clamp(int value) { return Math.max(0, Math.min(255, value)); }
}
