package com.kkokkkok.backend.client;

import com.kkokkkok.backend.domain.EditSubmission;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import tools.jackson.databind.json.JsonMapper;

/**
 * Offline: blends the same raw provider response ({@code <stem>-raw-<n>.png}, kept by {@link EditOnlineRun}) once with
 * the current colour matching and once with the single frame-wide shift used before, so the two can be compared
 * without another call. Writes {@code <stem>-blend-new.png} and {@code <stem>-blend-old.png}; focus re-edits are not
 * part of either. Also writes {@code mask-now.png}, the edit area as the current code draws it. Run: {@code ./gradlew editBlendCompare --args="<run folder>@<stem>..."}.
 */
public final class EditBlendCompare {
    private static final int MAX_COLOR_SHIFT = 48;

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        var preparer = new EditImagePreparer();
        for (String arg : args) {
            int at = arg.lastIndexOf('@');
            Path folder = Path.of(arg.substring(0, at));
            String stem = arg.substring(at + 1);
            Path originalFile;
            try (var files = Files.list(folder)) {
                originalFile = files.filter(p -> p.getFileName().toString().startsWith("original.")).findFirst().orElseThrow();
            }
            byte[] original = Files.readAllBytes(originalFile);
            String type = original[0] == (byte) 0x89 ? "image/png" : "image/jpeg";
            List<Map<String, Object>> cues = JsonMapper.builder().build().readValue(folder.resolve("cues.json").toFile(), List.class);
            var prepared = preparer.prepare(new EditSubmission(UUID.randomUUID(), original, type, cues, "", 50),
                    EditImagePreparer.Framing.CROP);
            Path first = folder.resolve(stem + "-raw-0.png"), retry = folder.resolve(stem + "-raw-1.png");
            if (!Files.exists(first)) { System.out.println(folder.getFileName() + ": no raw response"); continue; }
            byte[] response = Files.readAllBytes(first);
            double defect = preparer.defect(prepared, response);
            if (defect > 1 && Files.exists(retry)) {
                byte[] second = Files.readAllBytes(retry);
                if (preparer.defect(prepared, second) < defect) response = second;
            }
            BufferedImage generated = ImageIO.read(new ByteArrayInputStream(response));
            BufferedImage now = EditComposite.blend(prepared.source(), generated, prepared.distance(), prepared.grow(),
                    prepared.feather(), prepared.frame());
            BufferedImage before = constantShift(prepared.source(), generated, prepared.distance(), prepared.grow(),
                    prepared.feather(), prepared.frame());
            ImageIO.write(now, "png", folder.resolve(stem + "-blend-new.png").toFile());
            // The edit area as the current code draws it (white = full edit, grey = fade), to compare with the run's.
            BufferedImage mask = new BufferedImage(now.getWidth(), now.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
            for (int y = 0; y < now.getHeight(); y++) for (int x = 0; x < now.getWidth(); x++)
                mask.getRaster().setSample(x, y, 0, (int) Math.round(255 * EditComposite.weight(
                        prepared.distance()[y * now.getWidth() + x], prepared.grow(), prepared.feather())));
            ImageIO.write(mask, "png", folder.resolve("mask-now.png").toFile());
            ImageIO.write(before, "png", folder.resolve(stem + "-blend-old.png").toFile());
            System.out.println(folder.getFileName() + ": written");
        }
    }

    /** The blend as it was before {@link EditComposite.ColourCorrection}: one shift for the whole frame. */
    static BufferedImage constantShift(BufferedImage source, BufferedImage generated, short[] distance, int grow,
                                       int feather, Rectangle frame) {
        int width = source.getWidth(), height = source.getHeight();
        int gw = generated.getWidth(), gh = generated.getHeight();
        int[] gen = generated.getRGB(0, 0, gw, gh, null, 0, gw);
        double sx = gw / (double) frame.width, sy = gh / (double) frame.height;
        int unit = 3;
        int inner = (grow + feather) * unit, outer = (grow + feather + EditComposite.ring(width, height)) * unit;
        long[] sum = new long[3];
        long count = 0;
        int[] row = new int[width];
        for (int y = frame.y; y < frame.y + frame.height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            for (int x = frame.x; x < frame.x + frame.width; x++) {
                int d = distance[y * width + x];
                if (d <= inner || d > outer) continue;
                int edit = EditComposite.sample(gen, gw, gh, (x - frame.x + 0.5) * sx - 0.5, (y - frame.y + 0.5) * sy - 0.5);
                for (int c = 0; c < 3; c++) sum[c] += channel(row[x], c) - channel(edit, c);
                count++;
            }
        }
        int[] shift = new int[3];
        if (count > 0) for (int c = 0; c < 3; c++)
            shift[c] = (int) Math.max(-MAX_COLOR_SHIFT, Math.min(MAX_COLOR_SHIFT, Math.round(sum[c] / (double) count)));
        BufferedImage result = new BufferedImage(width, height,
                source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            if (y >= frame.y && y < frame.y + frame.height) for (int x = frame.x; x < frame.x + frame.width; x++) {
                double w = EditComposite.weight(distance[y * width + x], grow, feather);
                if (w <= 0) continue;
                int edit = EditComposite.sample(gen, gw, gh, (x - frame.x + 0.5) * sx - 0.5, (y - frame.y + 0.5) * sy - 0.5);
                int pixel = row[x] & 0xFF000000;
                for (int c = 0; c < 3; c++) {
                    int value = (int) Math.round(w * clamp(channel(edit, c) + shift[c]) + (1 - w) * channel(row[x], c));
                    pixel |= clamp(value) << (16 - 8 * c);
                }
                row[x] = pixel;
            }
            result.setRGB(0, y, width, 1, row, 0, width);
        }
        return result;
    }

    private static int channel(int rgb, int c) { return (rgb >> (16 - 8 * c)) & 0xFF; }
    private static int clamp(int value) { return Math.max(0, Math.min(255, value)); }

    private EditBlendCompare() {}
}
