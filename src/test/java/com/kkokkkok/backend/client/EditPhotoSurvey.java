package com.kkokkkok.backend.client;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.icc.IccDirectory;
import com.kkokkkok.backend.domain.EditSubmission;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

/**
 * What the edit path does to a photo's colours and encoding, without any edit or provider call: the photo goes
 * through {@link EditImagePreparer#prepare} and {@link EditImagePreparer#encodeResult} unchanged, which is exactly
 * what the area outside an edit gets. Per photo: its ICC profile, how the server's pixels compare with the file's
 * stored values ({@code raw.png}) and with the same values converted to sRGB ({@code srgb.png}), both written next to
 * a copy by macOS {@code sips}, and the stored format and size.
 *
 * <p>Arguments: lines of {@code <label>|<photo>|<raw.png>|<srgb.png>} in a file. Labels only are printed.
 */
public final class EditPhotoSurvey {
    public static void main(String[] args) throws Exception {
        var preparer = new EditImagePreparer();
        System.out.println("label|size|icc|vsRaw(max,mean,share>2)|vsSrgb(max,mean,share>2)|stored|storedKiB|storedIcc|storedVsSource");
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            if (line.isBlank()) continue;
            String[] f = line.split("\\|");
            byte[] bytes = Files.readAllBytes(Path.of(f[1]));
            String type = bytes[0] == (byte) 0x89 ? "image/png" : "image/jpeg";
            Map<String, Object> tinyCue = Map.of("id", "survey", "type", "text", "coordinateSpace", "analysis-normalized",
                    "bbox", List.of(.49, .49, .51, .51));
            var prepared = preparer.prepare(new EditSubmission(UUID.randomUUID(), bytes, type, List.of(tinyCue), "", 50));
            BufferedImage source = prepared.source();
            var stored = preparer.encodeResult(source, prepared.iccProfile());
            BufferedImage back = ImageIO.read(new ByteArrayInputStream(stored.bytes()));
            System.out.printf(Locale.ROOT, "%s|%dx%d|%s|%s|%s|%s|%d|%s|%s%n", f[0], source.getWidth(), source.getHeight(),
                    icc(bytes), diff(source, raster(f[2])), diff(source, raster(f[3])), stored.contentType(),
                    stored.bytes().length / 1024, icc(stored.bytes()), diff(source, back));
        }
    }

    /** The PNG's stored 8-bit values as RGB, ignoring any embedded profile. */
    private static int[][] raster(String path) throws Exception {
        BufferedImage image = ImageIO.read(Path.of(path).toFile());
        var raster = image.getRaster();
        int w = image.getWidth(), h = image.getHeight(), bands = raster.getNumBands();
        int shift = image.getColorModel().getComponentSize(0) > 8 ? 8 : 0;
        int[][] rows = new int[h][w];
        int[] px = new int[bands];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            raster.getPixel(x, y, px);
            int r = px[0] >> shift, g = px[bands >= 3 ? 1 : 0] >> shift, b = px[bands >= 3 ? 2 : 0] >> shift;
            rows[y][x] = (r << 16) | (g << 8) | b;
        }
        return rows;
    }

    private static String diff(BufferedImage source, int[][] other) {
        int w = source.getWidth(), h = source.getHeight();
        if (other.length != h || other[0].length != w) return "size-differs";
        long sum = 0, over = 0;
        int max = 0;
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            source.getRGB(0, y, w, 1, row, 0, w);
            for (int x = 0; x < w; x++) {
                int d = 0;
                for (int s = 0; s <= 16; s += 8) d = Math.max(d, Math.abs(((row[x] >> s) & 0xFF) - ((other[y][x] >> s) & 0xFF)));
                sum += d;
                if (d > 2) over++;
                max = Math.max(max, d);
            }
        }
        long n = (long) w * h;
        return String.format(Locale.ROOT, "%d,%.2f,%.1f%%", max, sum / (double) n, 100.0 * over / n);
    }

    private static String diff(BufferedImage source, BufferedImage other) {
        int w = other.getWidth(), h = other.getHeight();
        int[][] rows = new int[h][w];
        for (int y = 0; y < h; y++) other.getRGB(0, y, w, 1, rows[y], 0, w);
        for (int[] r : rows) for (int x = 0; x < r.length; x++) r[x] &= 0xFFFFFF;
        return diff(source, rows);
    }

    private static String icc(byte[] bytes) {
        try {
            var dir = ImageMetadataReader.readMetadata(new ByteArrayInputStream(bytes)).getFirstDirectoryOfType(IccDirectory.class);
            if (dir == null) return "none";
            String desc = dir.getDescription(IccDirectory.TAG_TAG_desc);
            return desc == null ? "present" : desc;
        } catch (Exception failure) {
            return "unreadable";
        }
    }

    private EditPhotoSurvey() {}
}
