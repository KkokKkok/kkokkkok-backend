package com.kkokkkok.backend.client;

import com.kkokkkok.backend.domain.EditSubmission;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Outside the edit area (blend weight 0) the stored result must be the original, pixel for pixel, through the
 * whole path: decode, orientation, crop, blend, focus re-edit, and the stored encoding. Synthetic photos and a
 * synthetic "editor" only; no provider is called.
 */
class EditPreservationTest {
    private final EditImagePreparer preparer = new EditImagePreparer();

    @Test void jpegInputInEveryOrientationKeepsTheOutsideExactly() throws Exception {
        BufferedImage source = noise(300, 200, 1);
        byte[] jpeg = encode(source, "jpeg");
        for (int orientation = 1; orientation <= 8; orientation++) {
            var prepared = prepare(withOrientation(jpeg, orientation), "image/jpeg", List.of(cue(.3, .3, .6, .6)));
            var edited = preparer.compose(prepared, editor(prepared));
            var leak = measure(prepared, edited);
            System.out.println("orientation " + orientation + " (" + edited.contentType() + ")\n" + leak);
            assertEquals(0, leak.outside().changed, "orientation " + orientation);
            assertTrue(leak.shape().changed > 0, "the edit is used inside");
        }
    }

    @Test void transparentPngKeepsColourAndAlphaOutside() throws Exception {
        BufferedImage source = new BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB);
        var random = new Random(2);
        for (int y = 0; y < 200; y++) for (int x = 0; x < 200; x++)
            source.setRGB(x, y, (random.nextInt(256) << 24) | random.nextInt(0x1000000));
        var prepared = prepare(encode(source, "png"), "image/png", List.of(cue(.4, .4, .6, .6)));
        var edited = preparer.compose(prepared, editor(prepared));
        BufferedImage result = decode(edited.bytes());
        var leak = measure(prepared, edited);
        System.out.println("transparent png\n" + leak);
        assertEquals(0, leak.outside().changed);
        assertTrue(result.getColorModel().hasAlpha(), "alpha kept");
        long alphaChanged = 0;
        for (int y = 0; y < 200; y++) for (int x = 0; x < 200; x++)
            if (outside(prepared, x, y) && (source.getRGB(x, y) >>> 24) != (result.getRGB(x, y) >>> 24)) alphaChanged++;
        assertEquals(0, alphaChanged);
    }

    @Test void grayscalePngKeepsItsStoredValuesOutside() throws Exception {
        BufferedImage source = new BufferedImage(200, 200, BufferedImage.TYPE_BYTE_GRAY);
        var random = new Random(3);
        var raster = source.getRaster();
        for (int y = 0; y < 200; y++) for (int x = 0; x < 200; x++) raster.setSample(x, y, 0, 30 + random.nextInt(200));
        var prepared = prepare(encode(source, "png"), "image/png", List.of(cue(.4, .4, .6, .6)));
        BufferedImage result = decode(preparer.compose(prepared, editor(prepared)).bytes());
        // Compare with the file's own stored gray values, not with a colour-converted view of them.
        var zone = new EditLeak.Zone();
        for (int y = 0; y < 200; y++) for (int x = 0; x < 200; x++) if (outside(prepared, x, y)) {
            int stored = raster.getSample(x, y, 0), rgb = result.getRGB(x, y), diff = 0;
            for (int shift = 0; shift <= 16; shift += 8) diff = Math.max(diff, Math.abs(((rgb >> shift) & 0xFF) - stored));
            zone.add(diff);
        }
        System.out.println("grayscale png outside vs stored values\n" + zone);
        assertEquals(0, zone.changed);
    }

    @Test void focusedReEditKeepsTheOutsideExactly() throws Exception {
        int width = 1000, height = 600;
        BufferedImage source = noise(width, height, 4);
        // Two lines of dark stripes on bright cards; the first edit leaves the right one as it was.
        int[][] lines = {{100, 100}, {700, 450}};
        var cues = new java.util.ArrayList<Map<String, Object>>();
        for (int[] line : lines) {
            for (int y = line[1] - 40; y < line[1] + 64; y++) for (int x = line[0] - 40; x < line[0] + 160; x++)
                source.setRGB(x, y, (y >= line[1] && y < line[1] + 24 && x >= line[0] && x < line[0] + 120 && (x / 6) % 2 == 0)
                        ? 0xFF000000 : 0xFFC8BE3C);
            cues.add(cue(line[0] / (double) width, line[1] / (double) height,
                    (line[0] + 120) / (double) width, (line[1] + 24) / (double) height));
        }
        var prepared = prepare(encode(source, "png"), "image/png", cues);
        BufferedImage first = preparer.blend(prepared, editor(prepared));
        for (int y = 410; y < 514; y++) for (int x = 660; x < 860; x++) first.setRGB(x, y, source.getRGB(x, y));
        var focus = preparer.focusRequests(prepared, first);
        assertEquals(1, focus.size(), "the line left readable is sent again");
        BufferedImage result = first;
        for (var request : focus) {
            BufferedImage model = decode(request.imagePng());
            result = preparer.blendFocus(result, request, encode(solid(model.getWidth(), model.getHeight(), 0xFFC8BE3C), "png"));
        }
        assertNotEquals(source.getRGB(700, 450), result.getRGB(700, 450), "the focused edit is used");
        var leak = EditLeak.measure(prepared.source(), decode(preparer.encodeResult(result, prepared.iccProfile()).bytes()),
                prepared.distance(), prepared.grow(), prepared.feather(), null);
        System.out.println("focus re-edit (" + focus.size() + " request)\n" + leak);
        assertEquals(0, leak.outside().changed);
    }

    /**
     * A photo whose PNG is over the 10MB storage limit is stored as JPEG: then every pixel is re-compressed,
     * outside the edit area too. This measures how much.
     */
    @Test void largePhotoStoredAsJpegChangesTheOutside() throws Exception {
        BufferedImage source = photoLike(2400, 2400, 5);
        var prepared = prepare(encode(source, "png"), "image/png", List.of(cue(.4, .4, .6, .6)));
        var edited = preparer.compose(prepared, editor(prepared));
        var leak = measure(prepared, edited);
        System.out.println("large photo (" + edited.contentType() + ", " + edited.bytes().length / 1024 + " KiB)\n" + leak);
        assertEquals("image/jpeg", edited.contentType());
        assertTrue(leak.outside().changed > 0, "documents the current behaviour");
    }

    /**
     * A JPEG carrying a colour profile other than sRGB (phones save Display P3): the server keeps the stored values
     * instead of converting them to sRGB, and the result carries the same profile, so outside the edit the file
     * shows exactly what the original shows.
     */
    @Test void jpegWithAColourProfileKeepsItsStoredValuesAndProfile() throws Exception {
        BufferedImage source = noise(300, 200, 6);
        byte[] plain = encode(source, "jpeg");
        byte[] profile = java.awt.color.ICC_Profile.getInstance(java.awt.color.ColorSpace.CS_LINEAR_RGB).getData();
        byte[] withProfile = withJpegProfile(plain, profile);
        var prepared = prepare(withProfile, "image/jpeg", List.of(cue(.3, .3, .6, .6)));
        assertArrayEquals(profile, prepared.iccProfile());
        // Stored values = the same JPEG decoded without any profile.
        var stored = EditLeak.measure(decode(plain), prepared.source(), prepared.distance(), prepared.grow(), prepared.feather(), null);
        assertEquals(0, stored.outside().changed + stored.shape().changed + stored.margin().changed + stored.rim().changed);
        var edited = preparer.compose(prepared, editor(prepared));
        assertArrayEquals(profile, EditColorProfile.read(edited.bytes()), "the result carries the profile");
        var leak = EditLeak.measure(decode(plain), decodeStored(edited.bytes()), prepared.distance(), prepared.grow(), prepared.feather(), null);
        System.out.println("jpeg with a colour profile\n" + leak);
        assertEquals(0, leak.outside().changed);
    }

    @Test void sixteenBitPngWithAColourProfileKeepsItsValuesAndProfile() throws Exception {
        int width = 200, height = 150;
        var model = new java.awt.image.ComponentColorModel(java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_sRGB),
                false, false, java.awt.Transparency.OPAQUE, java.awt.image.DataBuffer.TYPE_USHORT);
        BufferedImage source = new BufferedImage(model, model.createCompatibleWritableRaster(width, height), false, null);
        var random = new Random(7);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
            source.getRaster().setPixel(x, y, new int[]{random.nextInt(65536), random.nextInt(65536), random.nextInt(65536)});
        byte[] profile = java.awt.color.ICC_Profile.getInstance(java.awt.color.ColorSpace.CS_LINEAR_RGB).getData();
        byte[] png = withPngProfile(encode(source, "png"), profile);
        var prepared = prepare(png, "image/png", List.of(cue(.4, .4, .6, .6)));
        assertArrayEquals(profile, prepared.iccProfile());
        var edited = preparer.compose(prepared, editor(prepared));
        assertArrayEquals(profile, EditColorProfile.read(edited.bytes()));
        BufferedImage result = decodeStored(edited.bytes());
        long off = 0;
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) if (outside(prepared, x, y)) {
            int[] px = source.getRaster().getPixel(x, y, (int[]) null);
            int rgb = result.getRGB(x, y);
            for (int c = 0; c < 3; c++)
                if (Math.abs(Math.round(px[c] * 255.0 / 65535) - ((rgb >> (16 - 8 * c)) & 0xFF)) > 0) off++;
        }
        assertEquals(0, off, "outside = the stored 16-bit values rounded to 8 bits");
    }

    @Test void largePhotoStoredAsJpegKeepsTheColourProfile() throws Exception {
        BufferedImage source = photoLike(2400, 2400, 8);
        byte[] profile = java.awt.color.ICC_Profile.getInstance(java.awt.color.ColorSpace.CS_LINEAR_RGB).getData();
        var prepared = prepare(withPngProfile(encode(source, "png"), profile), "image/png", List.of(cue(.4, .4, .6, .6)));
        var edited = preparer.compose(prepared, editor(prepared));
        assertEquals("image/jpeg", edited.contentType());
        assertArrayEquals(profile, EditColorProfile.read(edited.bytes()));
    }

    // ---- helpers

    private EditLeak measure(PreparedEditImage prepared, EditImagePreparer.EditedImage edited) throws Exception {
        return EditLeak.measure(prepared.source(), decode(edited.bytes()), prepared.distance(), prepared.grow(),
                prepared.feather(), null);
    }

    private static boolean outside(PreparedEditImage prepared, int x, int y) {
        return EditLeak.area(prepared.distance()[y * prepared.width() + x], prepared.grow(), prepared.feather())
                == EditLeak.Area.OUTSIDE;
    }

    /** The synthetic editor: the frame it was sent, all magenta, at the size it was sent. */
    private byte[] editor(PreparedEditImage prepared) throws Exception {
        BufferedImage model = decode(prepared.imagePng());
        return encode(solid(model.getWidth(), model.getHeight(), 0xFFFF00FF), "png");
    }

    private PreparedEditImage prepare(byte[] bytes, String type, List<Map<String, Object>> cues) {
        return preparer.prepare(new EditSubmission(UUID.randomUUID(), bytes, type, cues, "", 50),
                EditImagePreparer.Framing.CROP);
    }

    private static Map<String, Object> cue(double l, double t, double r, double b) {
        return Map.of("id", "synthetic", "type", "text", "coordinateSpace", "analysis-normalized", "bbox", List.of(l, t, r, b));
    }

    private static BufferedImage noise(int width, int height, long seed) {
        var random = new Random(seed);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
            image.setRGB(x, y, new Color(40 + random.nextInt(150), 40 + random.nextInt(150), 40 + random.nextInt(150)).getRGB());
        return image;
    }

    /** Smooth gradients with fine grain: compresses like a photo, and its PNG is still over 10MB at 2400px. */
    private static BufferedImage photoLike(int width, int height, long seed) {
        var random = new Random(seed);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int r = 60 + (x * 120 / width) + random.nextInt(24), g = 80 + (y * 100 / height) + random.nextInt(24),
                    b = 100 + ((x + y) * 60 / (width + height)) + random.nextInt(24);
            image.setRGB(x, y, new Color(r, g, b).getRGB());
        }
        return image;
    }

    private static BufferedImage solid(int width, int height, int argb) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) image.setRGB(x, y, argb);
        return image;
    }

    /** A JPEG with a synthetic EXIF block holding only the orientation tag. */
    private static byte[] withOrientation(byte[] jpeg, int orientation) throws Exception {
        byte[] exif = {'E', 'x', 'i', 'f', 0, 0, 'I', 'I', 42, 0, 8, 0, 0, 0, 1, 0, 18, 1, 3, 0, 1, 0, 0, 0,
                (byte) orientation, 0, 0, 0, 0, 0, 0, 0};
        var bytes = new ByteArrayOutputStream();
        bytes.write(jpeg, 0, 2);
        bytes.write(new byte[]{(byte) 255, (byte) 225, 0, (byte) (exif.length + 2)});
        bytes.write(exif);
        bytes.write(jpeg, 2, jpeg.length - 2);
        return bytes.toByteArray();
    }

    /** The stored pixel values, read without applying any embedded profile. */
    private static BufferedImage decodeStored(byte[] bytes) throws Exception {
        return EditColorProfile.storedValues(decode(bytes));
    }

    /** {@code jpeg} with {@code profile} in one APP2 ICC_PROFILE segment. */
    private static byte[] withJpegProfile(byte[] jpeg, byte[] profile) throws Exception {
        byte[] head = "ICC_PROFILE\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        int length = 2 + head.length + 2 + profile.length;
        var bytes = new ByteArrayOutputStream();
        bytes.write(jpeg, 0, 2);
        bytes.write(new byte[]{(byte) 0xFF, (byte) 0xE2, (byte) (length >> 8), (byte) length});
        bytes.write(head);
        bytes.write(new byte[]{1, 1});
        bytes.write(profile);
        bytes.write(jpeg, 2, jpeg.length - 2);
        return bytes.toByteArray();
    }

    /** {@code png} with an iCCP chunk holding {@code profile}, right after IHDR. */
    private static byte[] withPngProfile(byte[] png, byte[] profile) throws Exception {
        var deflater = new java.util.zip.Deflater();
        deflater.setInput(profile); deflater.finish();
        var compressed = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) compressed.write(buffer, 0, deflater.deflate(buffer));
        var data = new ByteArrayOutputStream();
        data.write("ICC\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        data.write(0);
        data.write(compressed.toByteArray());
        byte[] body = data.toByteArray(), type = "iCCP".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var crc = new java.util.zip.CRC32();
        crc.update(type); crc.update(body);
        int ihdrEnd = 8 + 4 + 4 + 13 + 4;
        var bytes = new ByteArrayOutputStream();
        bytes.write(png, 0, ihdrEnd);
        bytes.write(java.nio.ByteBuffer.allocate(4).putInt(body.length).array());
        bytes.write(type);
        bytes.write(body);
        bytes.write(java.nio.ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
        bytes.write(png, ihdrEnd, png.length - ihdrEnd);
        return bytes.toByteArray();
    }

    private static BufferedImage decode(byte[] bytes) throws Exception { return ImageIO.read(new ByteArrayInputStream(bytes)); }

    private static byte[] encode(BufferedImage image, String format) throws Exception {
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, bytes));
        return bytes.toByteArray();
    }
}
