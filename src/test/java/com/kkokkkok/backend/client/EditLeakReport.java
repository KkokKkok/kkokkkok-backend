package com.kkokkkok.backend.client;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.icc.IccDirectory;
import com.kkokkkok.backend.domain.EditSubmission;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import tools.jackson.databind.json.JsonMapper;

/**
 * Offline check of a stored edit: is everything outside the edit area still the original? No provider is called.
 *
 * <p>Each run folder holds {@code original.<ext>}, {@code result.<ext>} and {@code cues.json} (the selected cues as
 * the analysis gave them), and optionally {@code reference.png}: the original decoded by another decoder (e.g.
 * macOS {@code sips}), to tell decoder differences from edit differences. The edit area is rebuilt with the current
 * code, so for a result made by older code a different area shows up as changes just outside it.
 *
 * <p>Writes {@code leaks.png} into the folder (original dimmed, outside changes red, edit area tinted) and prints
 * the per-zone numbers. Run: {@code ./gradlew editLeakReport --args="<run folder>..."}.
 */
public final class EditLeakReport {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("usage: EditLeakReport <run folder>...");
        // "<folder>" compares result.<ext>; "<folder>@<stem>" compares <stem>.<ext> (e.g. result-new).
        for (String arg : args) {
            int colon = arg.lastIndexOf('@');
            boolean stem = colon > 0 && !arg.substring(colon + 1).contains("/");
            report(Path.of(stem ? arg.substring(0, colon) : arg), stem ? arg.substring(colon + 1) : "result");
        }
    }

    @SuppressWarnings("unchecked")
    private static void report(Path folder, String resultStem) throws Exception {
        // "<folder>@area:<name>": only the edit area, as <name>.png, with no result to compare.
        // "<folder>@mask:<name>": the zones as a grey mask <name>.png (shape 255, margin 192, rim 96, outside 0).
        boolean maskOnly = resultStem.startsWith("mask:");
        boolean areaOnly = resultStem.startsWith("area:") || maskOnly;
        Path originalFile = find(folder, "original"), resultFile = areaOnly ? null : find(folder, resultStem);
        byte[] original = Files.readAllBytes(originalFile);
        String type = original[0] == (byte) 0x89 ? "image/png" : "image/jpeg";
        List<Map<String, Object>> cues = JsonMapper.builder().build().readValue(folder.resolve("cues.json").toFile(), List.class);

        var preparer = new EditImagePreparer();
        var prepared = preparer.prepare(new EditSubmission(UUID.randomUUID(), original, type, cues, "", 50),
                EditImagePreparer.Framing.CROP);
        int width = prepared.width(), height = prepared.height();
        if (areaOnly) {
            long editArea = 0;
            for (short d : prepared.distance())
                if (EditLeak.area(d, prepared.grow(), prepared.feather()) != EditLeak.Area.OUTSIDE) editArea++;
            System.out.printf(Locale.ROOT, "== %s edit area %.2f%%%n", folder.getFileName(), 100.0 * editArea / ((long) width * height));
            ImageIO.write(maskOnly ? zoneMask(prepared) : heatmapBase(prepared), "png",
                    folder.resolve(resultStem.substring(5) + ".png").toFile());
            return;
        }
        BufferedImage result = ImageIO.read(resultFile.toFile());

        System.out.println("== " + folder.getFileName() + "  " + width + "x" + height + "  cues=" + cues.size()
                + "  grow=" + prepared.grow() + " feather=" + prepared.feather()
                + "  original ICC=" + icc(originalFile) + "  result ICC=" + icc(resultFile)
                + "  result=" + resultFile.getFileName());
        long editArea = 0;
        for (short d : prepared.distance())
            if (EditLeak.area(d, prepared.grow(), prepared.feather()) != EditLeak.Area.OUTSIDE) editArea++;
        System.out.printf(Locale.ROOT, "   edit area %.1f%% of the photo%n", 100.0 * editArea / ((long) width * height));
        if (result.getWidth() != width || result.getHeight() != height) {
            System.out.println("   size differs: result " + result.getWidth() + "x" + result.getHeight());
            ImageIO.write(heatmapBase(prepared), "png", folder.resolve("area.png").toFile());
            return;
        }
        BufferedImage leaks = heatmapBase(prepared);
        var leak = EditLeak.measure(prepared.source(), result, prepared.distance(), prepared.grow(), prepared.feather(), leaks);
        System.out.println("-- (A) result vs original as the server decodes it\n" + indent(leak.toString()));
        System.out.println(indent("outside changes by distance beyond the edit area: " + beyond(prepared, result)));
        ImageIO.write(leaks, "png", folder.resolve("leaks-" + resultStem + ".png").toFile());

        File reference = folder.resolve("reference.png").toFile();
        if (reference.exists()) {
            BufferedImage other = ImageIO.read(reference);
            var decoder = EditLeak.measure(prepared.source(), other, prepared.distance(), prepared.grow(), prepared.feather(), null);
            var seen = EditLeak.measure(other, result, prepared.distance(), prepared.grow(), prepared.feather(), null);
            System.out.println("-- (B) decoder: original by server vs by reference decoder (no edit involved)\n"
                    + indent("outside " + decoder.outside()));
            System.out.println("-- (B) result vs original by reference decoder (what a viewer compares)\n"
                    + indent("outside " + seen.outside()));
        }
    }

    /**
     * Changed outside pixels counted by how far past the edit area they are (in pixels): changes hugging the area
     * point at a differently drawn area, changes spread far away at the whole photo being altered.
     */
    private static String beyond(PreparedEditImage prepared, BufferedImage result) {
        int width = prepared.width(), height = prepared.height(), reach = prepared.grow() + prepared.feather();
        long[] bins = new long[5];   // <=4px, <=16, <=64, farther (within the capped map), at the map cap
        int[] a = new int[width], b = new int[width];
        short cap = 0;
        for (short d : prepared.distance()) if (d > cap) cap = d;
        for (int y = 0; y < height; y++) {
            prepared.source().getRGB(0, y, width, 1, a, 0, width);
            result.getRGB(0, y, width, 1, b, 0, width);
            for (int x = 0; x < width; x++) {
                if ((a[x] & 0xFFFFFF) == (b[x] & 0xFFFFFF)) continue;
                int d = prepared.distance()[y * width + x];
                if (EditLeak.area(d, prepared.grow(), prepared.feather()) != EditLeak.Area.OUTSIDE) continue;
                double past = d / 3.0 - reach;
                bins[d == cap ? 4 : past <= 4 ? 0 : past <= 16 ? 1 : past <= 64 ? 2 : 3]++;
            }
        }
        return String.format(Locale.ROOT, "<=4px %d | <=16px %d | <=64px %d | farther %d | beyond map %d",
                bins[0], bins[1], bins[2], bins[3], bins[4]);
    }

    private static BufferedImage zoneMask(PreparedEditImage prepared) {
        int width = prepared.width(), height = prepared.height();
        BufferedImage mask = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        var raster = mask.getRaster();
        int[] levels = {255, 192, 96, 0};
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
            raster.setSample(x, y, 0, levels[EditLeak.area(prepared.distance()[y * width + x], prepared.grow(), prepared.feather()).ordinal()]);
        return mask;
    }

    private static BufferedImage heatmapBase(PreparedEditImage prepared) {
        int width = prepared.width(), height = prepared.height();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            prepared.source().getRGB(0, y, width, 1, row, 0, width);
            for (int x = 0; x < width; x++) {
                int p = row[x], r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, bl = p & 0xFF;
                int luma = (299 * r + 587 * g + 114 * bl) / 1000 / 3 + 40;
                var area = EditLeak.area(prepared.distance()[y * width + x], prepared.grow(), prepared.feather());
                row[x] = area == EditLeak.Area.OUTSIDE ? (luma << 16) | (luma << 8) | luma
                        : (luma << 16) | (Math.min(255, luma + 60) << 8) | Math.min(255, luma + 120);
            }
            image.setRGB(0, y, width, 1, row, 0, width);
        }
        return image;
    }

    private static String icc(Path file) {
        try {
            var dir = ImageMetadataReader.readMetadata(file.toFile()).getFirstDirectoryOfType(IccDirectory.class);
            if (dir == null) return "none";
            String desc = dir.getDescription(IccDirectory.TAG_TAG_desc);
            return desc == null ? "present" : desc;
        } catch (Exception failure) {
            return "unreadable";
        }
    }

    private static Path find(Path folder, String stem) throws Exception {
        try (var files = Files.list(folder)) {
            return files.filter(p -> p.getFileName().toString().startsWith(stem + "."))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException(stem + ".* missing in " + folder));
        }
    }

    private static String indent(String text) { return "   " + text.replace("\n", "\n   "); }

    private EditLeakReport() {}
}
