package com.kkokkkok.backend.client;

import com.kkokkkok.backend.apiPayload.exception.ApiFailure;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.IndexColorModel;
import java.awt.image.WritableRaster;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.TreeMap;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;

/**
 * Keeps a photo's colours as the file stores them. Phones save most photos in Display P3: decoding converted them to
 * sRGB (clipping the colours sRGB cannot show) and the result dropped the profile, so even the area outside an edit
 * looked different from the original. Instead the stored values are used as they are and the file's ICC profile is
 * written into the result again.
 */
final class EditColorProfile {
    private static final byte[] JPEG_ICC = "ICC_PROFILE\0".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_PROFILE_BYTES = 4 * 1024 * 1024;

    private EditColorProfile() {}

    /** The ICC profile embedded in a JPEG (APP2 segments) or PNG (iCCP chunk); null when there is none or it is unreadable. */
    static byte[] read(byte[] file) {
        try {
            if (file.length > 8 && (file[0] & 0xFF) == 0x89 && file[1] == 'P') return png(file);
            if (file.length > 4 && (file[0] & 0xFF) == 0xFF && (file[1] & 0xFF) == 0xD8) return jpeg(file);
        } catch (RuntimeException | DataFormatException ignored) {
            // A malformed profile is treated like none: the photo is still edited, as before.
        }
        return null;
    }

    private static byte[] jpeg(byte[] file) {
        var chunks = new TreeMap<Integer, byte[]>();
        int i = 2;
        while (i + 4 <= file.length && (file[i] & 0xFF) == 0xFF) {
            int marker = file[i + 1] & 0xFF;
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { i += 2; continue; }
            if (marker == 0xDA || marker == 0xD9) break;   // image data starts: no more metadata segments
            int length = ((file[i + 2] & 0xFF) << 8) | (file[i + 3] & 0xFF);
            int start = i + 4, end = i + 2 + length;
            if (length < 2 || end > file.length) break;
            if (marker == 0xE2 && end - start > JPEG_ICC.length + 2 && startsWith(file, start, JPEG_ICC)) {
                int sequence = file[start + JPEG_ICC.length] & 0xFF;
                int from = start + JPEG_ICC.length + 2;
                chunks.put(sequence, java.util.Arrays.copyOfRange(file, from, end));
            }
            i = end;
        }
        if (chunks.isEmpty()) return null;
        var profile = new ByteArrayOutputStream();
        for (byte[] chunk : chunks.values()) profile.writeBytes(chunk);
        return valid(profile.toByteArray());
    }

    private static byte[] png(byte[] file) throws DataFormatException {
        int i = 8;
        while (i + 12 <= file.length) {
            int length = ((file[i] & 0xFF) << 24) | ((file[i + 1] & 0xFF) << 16) | ((file[i + 2] & 0xFF) << 8) | (file[i + 3] & 0xFF);
            String type = new String(file, i + 4, 4, StandardCharsets.US_ASCII);
            int data = i + 8;
            if (length < 0 || data + length > file.length) return null;
            if (type.equals("iCCP")) {
                int name = data;
                while (name < data + length && file[name] != 0) name++;
                int compressed = name + 2;   // name terminator, compression method (0 = deflate)
                if (compressed > data + length) return null;
                return valid(inflate(java.util.Arrays.copyOfRange(file, compressed, data + length)));
            }
            if (type.equals("IDAT") || type.equals("IEND")) return null;
            i = data + length + 4;
        }
        return null;
    }

    /** The profile when Java can use it (so it can be written again), else null. */
    private static byte[] valid(byte[] profile) {
        if (profile == null || profile.length < 128 || profile.length > MAX_PROFILE_BYTES) return null;
        try {
            ICC_Profile.getInstance(profile);
            return profile;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /**
     * The decoded photo as 8-bit RGB(A) holding the values the file stores, without converting from the file's colour
     * space. Plain 8-bit sRGB images are returned as they are.
     */
    static BufferedImage storedValues(BufferedImage image) {
        ColorModel model = image.getColorModel();
        boolean eightBit = true;
        for (int size : model.getComponentSize()) eightBit &= size == 8;
        if (model instanceof IndexColorModel || (model.getColorSpace().isCS_sRGB() && eightBit)) return image;

        WritableRaster raster = image.getRaster();
        int width = image.getWidth(), height = image.getHeight(), bands = raster.getNumBands();
        boolean alpha = model.hasAlpha();
        int colours = bands - (alpha ? 1 : 0);
        int[] sizes = model.getComponentSize();
        BufferedImage out = new BufferedImage(width, height, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        int[] samples = new int[width * bands], row = new int[width];
        for (int y = 0; y < height; y++) {
            raster.getPixels(0, y, width, 1, samples);
            for (int x = 0; x < width; x++) {
                int base = x * bands;
                int r = eight(samples[base], sizes[0]);
                int g = colours >= 3 ? eight(samples[base + 1], sizes[1]) : r;
                int b = colours >= 3 ? eight(samples[base + 2], sizes[2]) : r;
                int a = alpha ? eight(samples[base + bands - 1], sizes[bands - 1]) : 255;
                row[x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
            out.setRGB(0, y, width, 1, row, 0, width);
        }
        return out;
    }

    private static int eight(int sample, int bits) {
        if (bits == 8) return sample;
        long max = (1L << bits) - 1;
        return (int) Math.round(sample * 255.0 / max);
    }

    /** PNG of {@code image}, with an iCCP chunk holding {@code iccProfile} when there is one. */
    static byte[] encodePng(BufferedImage image, byte[] iccProfile) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("png").next();
        try (var output = new ByteArrayOutputStream(); var stream = ImageIO.createImageOutputStream(output)) {
            IIOMetadata metadata = null;
            if (iccProfile != null) {
                metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null);
                String format = "javax_imageio_png_1.0";
                var root = new IIOMetadataNode(format);
                var iccp = new IIOMetadataNode("iCCP");
                iccp.setAttribute("profileName", "ICC Profile");
                iccp.setAttribute("compressionMethod", "deflate");
                iccp.setUserObject(deflate(iccProfile));
                root.appendChild(iccp);
                metadata.mergeTree(format, root);
            }
            writer.setOutput(stream);
            writer.write(null, new IIOImage(image, null, metadata), null);
            stream.flush();
            return output.toByteArray();
        } catch (IOException failure) {
            throw new ApiFailure(502, "EDIT_IMAGE_PREPARATION_FAILED", "편집용 사진을 준비하지 못했습니다.");
        } finally {
            writer.dispose();
        }
    }

    /**
     * {@code jpeg} with {@code iccProfile} in APP2 ICC_PROFILE segments right after SOI and any APP0 (JFIF), split into
     * segments of at most 65519 bytes as the ICC spec lays out. Unchanged when there is no profile.
     */
    static byte[] withProfile(byte[] jpeg, byte[] iccProfile) {
        if (iccProfile == null) return jpeg;
        int insert = 2;
        if (jpeg.length > 6 && (jpeg[2] & 0xFF) == 0xFF && (jpeg[3] & 0xFF) == 0xE0)
            insert = 4 + (((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF));
        int chunk = 65535 - 2 - JPEG_ICC.length - 2;
        int count = (iccProfile.length + chunk - 1) / chunk;
        var out = new ByteArrayOutputStream(jpeg.length + iccProfile.length + count * 18);
        out.write(jpeg, 0, insert);
        for (int k = 0; k < count; k++) {
            int from = k * chunk, length = Math.min(chunk, iccProfile.length - from);
            int segment = 2 + JPEG_ICC.length + 2 + length;
            out.write(0xFF); out.write(0xE2); out.write(segment >> 8); out.write(segment & 0xFF);
            out.writeBytes(JPEG_ICC);
            out.write(k + 1); out.write(count);
            out.write(iccProfile, from, length);
        }
        out.write(jpeg, insert, jpeg.length - insert);
        return out.toByteArray();
    }

    /**
     * For a reader that offers the file's own (non-sRGB) colour space as a destination, that type: the JPEG reader
     * otherwise converts an embedded profile to sRGB while decoding. Null when the reader offers none (PNG ignores its
     * iCCP chunk and keeps the stored values anyway).
     */
    static ImageTypeSpecifier ownColourSpace(ImageReader reader) throws IOException {
        var types = reader.getImageTypes(0);
        ImageTypeSpecifier first = null;
        while (types.hasNext()) {
            ImageTypeSpecifier type = types.next();
            if (first == null) { first = type; continue; }
            var space = type.getColorModel().getColorSpace();
            if (space instanceof java.awt.color.ICC_ColorSpace && !space.isCS_sRGB()
                    && type.getColorModel().getNumColorComponents() == first.getColorModel().getNumColorComponents()
                    && type.getColorModel().hasAlpha() == first.getColorModel().hasAlpha())
                return type;
        }
        return null;
    }

    private static boolean startsWith(byte[] data, int offset, byte[] prefix) {
        if (offset + prefix.length > data.length) return false;
        for (int k = 0; k < prefix.length; k++) if (data[offset + k] != prefix[k]) return false;
        return true;
    }

    private static byte[] deflate(byte[] data) {
        var deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer));
        deflater.end();
        return out.toByteArray();
    }

    private static byte[] inflate(byte[] data) throws DataFormatException {
        var inflater = new Inflater();
        inflater.setInput(data);
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!inflater.finished()) {
            int n = inflater.inflate(buffer);
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
            out.write(buffer, 0, n);
            if (out.size() > MAX_PROFILE_BYTES) break;
        }
        inflater.end();
        return out.toByteArray();
    }
}
