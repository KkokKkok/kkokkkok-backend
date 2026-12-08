package com.kkokkkok.backend.client;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.kkokkkok.backend.apiPayload.exception.ApiFailure;
import com.kkokkkok.backend.client.PreparedEditImage.TextPart;
import com.kkokkkok.backend.domain.EditSubmission;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.ImageReader;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.stream.ImageInputStream;
import org.springframework.stereotype.Component;

/**
 * Normalizes the EXIF orientation and turns the selected cues' areas into one alpha mask: a text cue's
 * OCR polygons, an object cue's segmentation mask, and the bbox for a cue that has neither.
 */
@Component
class EditImagePreparer {
    private static final long MAX_PIXELS = 50_000_000L;
    static final int MODEL_LONG_SIDE = 2048;
    static final int MODEL_MIN_LONG_SIDE = 1024;
    private static final int MAX_PROVIDER_IMAGE_BYTES = 50 * 1024 * 1024;
    private static final int MAX_STORED_IMAGE_BYTES = 10 * 1024 * 1024;

    PreparedEditImage prepare(EditSubmission submission) { return prepare(submission, Framing.FULL); }

    /**
     * The upright photo, the image and mask the editor sees, and what is needed to blend its output back.
     * {@link Framing#FULL} sends the whole photo; {@link Framing#CROP} only the clue areas plus surrounding
     * context, so the editor's output resolution is spent on the part it changes. Either way the editor's
     * image is at most {@value #MODEL_LONG_SIDE}px on the long side; blending happens at the original size.
     */
    PreparedEditImage prepare(EditSubmission submission, Framing framing) {
        if (!"image/jpeg".equals(submission.contentType()) && !"image/png".equals(submission.contentType()))
            throw new ApiFailure(415, "EDIT_IMAGE_FORMAT_UNSUPPORTED", "실제 보호 편집은 JPEG와 PNG 사진을 지원합니다.");

        BufferedImage source = decode(submission.image());
        if ((long) source.getWidth() * source.getHeight() > MAX_PIXELS)
            throw new ApiFailure(413, "EDIT_IMAGE_TOO_LARGE", "보호 편집을 위한 사진 해상도가 너무 큽니다.");

        // The file's own colour values, not converted to sRGB: the result carries the file's profile again
        // (iccProfile), so everything outside the edit stays as the photo stored it.
        byte[] iccProfile = EditColorProfile.read(submission.image());
        BufferedImage oriented = applyOrientation(EditColorProfile.storedValues(source), readOrientation(submission.image()));
        int width = oriented.getWidth(), height = oriented.getHeight();
        var visualCues = new ArrayList<Map<String, Object>>();
        var textParts = new ArrayList<TextPart>();
        Rectangle photo = new Rectangle(0, 0, width, height);
        // Clue shapes drawn white on black at the original size.
        BufferedImage shapes = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        // The same for logos and objects only (everything but writing), which get the wider margin.
        BufferedImage objectShapes = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = shapes.createGraphics(), objects = objectShapes.createGraphics();
        try {
            graphics.setColor(java.awt.Color.WHITE);
            objects.setColor(java.awt.Color.WHITE);
            for (Map<String, Object> cue : submission.selectedCues()) {
                if (isMetadataOnly(cue) || isUnplacedHintOverOtherClues(cue, submission.selectedCues())) continue;
                double[] bbox = readBbox(cue);
                // The exact area when the analysis gave one (text polygon, object mask); else the box.
                var cueShapes = EditCueShapes.of(cue, bbox);
                if (!cueShapes.isEmpty()) {
                    var lines = new ArrayList<EditCueShapes.Shape>();
                    for (var shape : cueShapes) {
                        if (shape.text()) lines.add(shape);
                        else { shape.fill(graphics, width, height); shape.fill(objects, width, height); }
                    }
                    for (Path2D area : EditCueShapes.joinNearLines(lines, width, height)) {
                        graphics.fill(area);
                        addPart(textParts, cue, area, photo);
                    }
                    visualCues.add(cue);
                    continue;
                }
                int left = clamp((int) Math.floor(bbox[0] * width), 0, width - 1);
                int top = clamp((int) Math.floor(bbox[1] * height), 0, height - 1);
                int right = clamp((int) Math.ceil(bbox[2] * width), left + 1, width);
                int bottom = clamp((int) Math.ceil(bbox[3] * height), top + 1, height);
                graphics.fillRect(left, top, right - left, bottom - top);
                if (!"text".equals(cue.get("type"))) objects.fillRect(left, top, right - left, bottom - top);
                if ("text".equals(cue.get("type"))) {
                    Path2D.Double box = new Path2D.Double(new Rectangle(left, top, right - left, bottom - top));
                    addPart(textParts, cue, box, photo);
                }
                visualCues.add(cue);
            }
        } finally {
            graphics.dispose();
            objects.dispose();
        }

        if (visualCues.isEmpty()) {
            // Metadata-only: the photo is re-encoded at its own size to drop EXIF; nothing goes to the editor.
            byte[] imagePng = encodePng(oriented);
            if (imagePng.length > MAX_PROVIDER_IMAGE_BYTES)
                throw new ApiFailure(413, "EDIT_IMAGE_TOO_LARGE", "편집용 PNG 사진은 50MB 이하여야 합니다.");
            return new PreparedEditImage(imagePng, null, width, height, List.of(), oriented, null, 0, 0,
                    new Rectangle(0, 0, width, height), List.of(), iccProfile);
        }

        Layout layout = layout(shapes, objectShapes, oriented, framing == Framing.CROP);
        shapes = objectShapes = null;
        byte[][] model = modelView(oriented, layout, framing == Framing.CROP);
        return new PreparedEditImage(model[0], model[1], width, height, List.copyOf(visualCues), oriented,
                layout.distance(), layout.grow(), layout.feather(), layout.frame(), List.copyOf(textParts), iccProfile);
    }

    /**
     * A clue the analysis placed only by the vision model's hint ({@code regions[].verified} false on every region),
     * whose box overlaps a region another selected clue has verified by OCR. Such a hint mostly points at the same
     * sign the verified clue already covers, but as a loose box: it cut across that sign's other lines and the
     * writing around it, and the editor wiped the sign up to its edge, leaving torn half-lines. It is left out.
     */
    static boolean isUnplacedHintOverOtherClues(Map<String, Object> cue, List<Map<String, Object>> selected) {
        if (!(cue.get("regions") instanceof List<?> regions) || regions.isEmpty()) return false;
        for (Object region : regions)
            if (!(region instanceof Map<?, ?> map) || Boolean.TRUE.equals(map.get("verified"))) return false;
        double[] box = normalizedBox(cue.get("bbox"));
        if (box == null) return false;
        for (Map<String, Object> other : selected) {
            if (other == cue || !(other.get("regions") instanceof List<?> otherRegions)) continue;
            for (Object region : otherRegions) {
                if (!(region instanceof Map<?, ?> map) || !Boolean.TRUE.equals(map.get("verified"))) continue;
                double[] seen = normalizedBox(map.get("bbox"));
                if (seen != null && Math.min(box[2], seen[2]) > Math.max(box[0], seen[0])
                        && Math.min(box[3], seen[3]) > Math.max(box[1], seen[1])) return true;
            }
        }
        return false;
    }

    private static double[] normalizedBox(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() != 4) return null;
        double[] box = new double[4];
        for (int i = 0; i < 4; i++) {
            if (!(list.get(i) instanceof Number number)) return null;
            box[i] = number.doubleValue();
        }
        return box;
    }

    private static void addPart(List<TextPart> parts, Map<String, Object> cue, Path2D path, Rectangle photo) {
        Rectangle bounds = path.getBounds().intersection(photo);
        if (!bounds.isEmpty()) parts.add(new TextPart(cue, path, bounds));
    }

    /** How many usual margins writing and logos/objects are carried over flat surroundings in all. */
    static final int TEXT_MARGIN_TIMES = 2, OBJECT_MARGIN_TIMES = 3;
    /** How far past that a shadow the clue casts (darker than the wall, same hue, fading out) is covered, in usual margins. */
    static final int SHADOW_MARGIN_TIMES = 4;

    /** Distance of every pixel to the clue shapes, the margin/fade widths, and the frame sent to the editor. */
    private record Layout(short[] distance, int grow, int feather, Rectangle frame) {}

    /**
     * Grow the exact clue shapes (white on black) so glyph edges and outlines are repainted too, and remember each
     * pixel's distance to them so the edit can be blended back only there.
     */
    private Layout layout(BufferedImage shapes, boolean crop) { return layout(shapes, null, null, crop); }

    /**
     * As {@link #layout(BufferedImage, boolean)}, the clue shapes first carried further over the flat surface around
     * them (see {@link EditComposite#extendOverFlat}): writing by one more margin, logos and objects
     * ({@code objectShapes}) by two more. A sign's soft shadow or glow on the wall, or the last faint fragments of
     * its edge, lie just past the usual margin and stayed as the original, drawing the outline of what was removed.
     * The extension stops at the first edge in {@code photo}: past a neighbouring picture's, sticker's or wheel's
     * outline the area reaches no further than the usual margin would.
     */
    private Layout layout(BufferedImage shapes, BufferedImage objectShapes, BufferedImage photo, boolean crop) {
        int width = shapes.getWidth(), height = shapes.getHeight();
        byte[] raster = ((DataBufferByte) shapes.getRaster().getDataBuffer()).getData();
        boolean[] region = new boolean[raster.length];
        for (int i = 0; i < raster.length; i++) region[i] = raster[i] != 0;
        int grow = EditComposite.grow(width, height), feather = EditComposite.feather(width, height);
        if (photo != null && grow > 0) {
            byte[] objectRaster = ((DataBufferByte) objectShapes.getRaster().getDataBuffer()).getData();
            boolean[] objectRegion = new boolean[objectRaster.length];
            for (int i = 0; i < objectRaster.length; i++) objectRegion[i] = objectRaster[i] != 0;
            byte[] smooth = EditComposite.smoothLuma(photo);
            boolean[] wider = EditComposite.extendOverFlat(region, smooth, width, height, grow * (TEXT_MARGIN_TIMES - 1));
            boolean[] widest = EditComposite.extendOverFlat(objectRegion, smooth, width, height, grow * (OBJECT_MARGIN_TIMES - 1));
            for (int i = 0; i < region.length; i++) region[i] |= wider[i] || widest[i];
            boolean[] shade = EditComposite.extendOverShadow(region, photo, grow * SHADOW_MARGIN_TIMES);
            for (int i = 0; i < region.length; i++) region[i] |= shade[i];
        }
        short[] distance = EditComposite.distances(region, width, height, grow + feather + 64);
        Rectangle frame = crop ? EditComposite.cropAround(distance, width, height, grow, feather)
                : new Rectangle(0, 0, width, height);
        return new Layout(distance, grow, feather, frame);
    }

    /**
     * Text lines the editor left readable, grouped by closeness, each group as a new crop of {@code result} (the
     * photo after the first edit) for one more request. A crop around a few lines shows them much larger than a
     * frame spanning the whole photo, which is when the editor tends to skip small writing. At most
     * {@value #MAX_FOCUS_REQUESTS} groups.
     */
    List<FocusRequest> focusRequests(PreparedEditImage prepared, BufferedImage result) {
        var readable = prepared.textParts().stream()
                .filter(part -> EditComposite.remainingWriting(prepared.source(), result, part, prepared.distance(),
                        prepared.grow(), prepared.feather()) > EditComposite.UNERASED_WRITING)
                .toList();
        if (readable.isEmpty()) return List.of();
        int gap = (int) (Math.min(prepared.width(), prepared.height()) * 0.06);
        var requests = new ArrayList<FocusRequest>();
        for (List<TextPart> group : EditComposite.groups(readable, gap)) {
            if (requests.size() == MAX_FOCUS_REQUESTS) break;
            byte[][] model = modelView(result, layout(draw(group, prepared.width(), prepared.height()), true), true);
            List<Map<String, Object>> cues = group.stream().map(TextPart::cue).distinct().toList();
            requests.add(new FocusRequest(group, cues, model[0], model[1]));
        }
        return requests;
    }

    static final int MAX_FOCUS_REQUESTS = 4;

    /** One more edit request for a group of readable lines: the crop and mask the editor sees and their clues. */
    record FocusRequest(List<TextPart> parts, List<Map<String, Object>> cues, byte[] imagePng, byte[] maskPng) {}

    /**
     * {@code base} with the focused edit blended in around its lines only. A dark patch or black hole instead of the
     * surface keeps {@code base} as it was.
     */
    BufferedImage blendFocus(BufferedImage base, FocusRequest focus, byte[] generated) {
        BufferedImage decoded = decodeGenerated(generated);
        Layout layout = layout(draw(focus.parts(), base.getWidth(), base.getHeight()), true);
        if (defect(base, decoded, layout.distance(), layout.grow(), layout.feather(), layout.frame()) > 1) return base;
        return EditComposite.blend(base, decoded, layout.distance(), layout.grow(), layout.feather(), layout.frame());
    }

    private static BufferedImage draw(List<TextPart> parts, int width, int height) {
        BufferedImage shapes = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = shapes.createGraphics();
        try {
            graphics.setColor(java.awt.Color.WHITE);
            for (TextPart part : parts) graphics.fill(part.path());
        } finally {
            graphics.dispose();
        }
        return shapes;
    }

    /**
     * The editor's view of one frame, at most MODEL_LONG_SIDE on the long side (crops are enlarged to at least
     * MODEL_MIN_LONG_SIDE so the editor has enough pixels to work with), and the grown mask sampled to match.
     */
    private byte[][] modelView(BufferedImage oriented, Layout layout, boolean crop) {
        short[] distance = layout.distance();
        int grow = layout.grow(), feather = layout.feather();
        Rectangle frame = layout.frame();
        int width = oriented.getWidth(), height = oriented.getHeight();
        int frameLong = Math.max(frame.width, frame.height);
        int targetLong = Math.min(MODEL_LONG_SIDE, crop ? Math.max(MODEL_MIN_LONG_SIDE, frameLong) : frameLong);
        double scale = targetLong / (double) frameLong;
        int modelWidth = Math.max(1, (int) Math.round(frame.width * scale));
        int modelHeight = Math.max(1, (int) Math.round(frame.height * scale));
        BufferedImage modelImage = EditComposite.resize(oriented.getSubimage(frame.x, frame.y, frame.width, frame.height),
                modelWidth, modelHeight);
        BufferedImage modelMask = new BufferedImage(modelWidth, modelHeight, BufferedImage.TYPE_INT_ARGB);
        int[] maskPixels = new int[modelWidth * modelHeight];
        for (int y = 0; y < modelHeight; y++) {
            int sy = Math.min(height - 1, frame.y + (int) ((y + 0.5) * frame.height / modelHeight));
            for (int x = 0; x < modelWidth; x++) {
                int sx = Math.min(width - 1, frame.x + (int) ((x + 0.5) * frame.width / modelWidth));
                maskPixels[y * modelWidth + x] = EditComposite.inModelMask(distance[sy * width + sx], grow, feather) ? 0 : 0xFF000000;
            }
        }
        modelMask.setRGB(0, 0, modelWidth, modelHeight, maskPixels, 0, modelWidth);
        return new byte[][]{encodePng(modelImage), encodePng(modelMask)};
    }

    /** FULL: the whole photo. CROP: the clue areas with surrounding context (sharper; the default). */
    enum Framing { FULL, CROP }

    /**
     * The original photo with the editor's output used only inside the (grown, faded) clue areas, at the
     * original size. Stored as PNG, or as a high-quality JPEG when a large photo's PNG would exceed the limit.
     */
    EditedImage compose(PreparedEditImage prepared, byte[] generated) {
        return encodeResult(blend(prepared, generated), prepared.iccProfile());
    }

    /** The original photo with the editor's output used only inside the (grown, faded) clue areas. */
    BufferedImage blend(PreparedEditImage prepared, byte[] generated) {
        return EditComposite.blend(prepared.source(), decodeGenerated(generated), prepared.distance(), prepared.grow(),
                prepared.feather(), prepared.frame());
    }

    private BufferedImage decodeGenerated(byte[] generated) {
        BufferedImage decoded = decode(generated);
        if ((long) decoded.getWidth() * decoded.getHeight() > MAX_PIXELS)
            throw new ApiFailure(502, "INVALID_EDIT_OUTPUT", "편집 결과의 해상도가 허용 범위를 벗어났습니다.");
        return decoded;
    }

    /** Stored as PNG, or as a high-quality JPEG when a large photo's PNG would exceed the limit. */
    EditedImage encodeResult(BufferedImage result, byte[] iccProfile) {
        byte[] png = EditColorProfile.encodePng(result, iccProfile);
        if (png.length <= MAX_STORED_IMAGE_BYTES) return new EditedImage(png, "image/png");
        if (!result.getColorModel().hasAlpha()) for (float quality : new float[]{0.95f, 0.92f, 0.88f}) {
            byte[] jpeg = encodeJpeg(result, quality, iccProfile);
            if (jpeg.length <= MAX_STORED_IMAGE_BYTES) return new EditedImage(jpeg, "image/jpeg");
        }
        throw new ApiFailure(413, "EDIT_OUTPUT_TOO_LARGE", "수정 결과 이미지는 10MB 이하여야 합니다.");
    }

    record EditedImage(byte[] bytes, String contentType) {}

    /**
     * How badly the editor painted a dark patch or a black hole instead of the surface, relative to the limits:
     * above 1 the edit is not usable as it is (0 = none).
     */
    double defect(PreparedEditImage prepared, byte[] generated) {
        BufferedImage decoded = decodeGenerated(generated);
        return defect(prepared.source(), decoded, prepared.distance(), prepared.grow(), prepared.feather(), prepared.frame());
    }

    private static double defect(BufferedImage source, BufferedImage decoded, short[] distance, int grow, int feather,
                                 Rectangle frame) {
        double dark = EditComposite.darkPatchShare(source, decoded, distance, grow, feather, frame) / EditComposite.DARK_PATCH_LIMIT;
        double hole = EditComposite.blackHoleShare(source, decoded, distance, grow, frame) / EditComposite.BLACK_HOLE_LIMIT;
        return Math.max(dark, hole);
    }

    /** The photo re-encoded as PNG (no EXIF), with the colour profile it was taken with. */
    byte[] sanitizeGeneratedImage(byte[] bytes, byte[] iccProfile) {
        BufferedImage decoded = decode(bytes);
        if ((long) decoded.getWidth() * decoded.getHeight() > MAX_PIXELS)
            throw new ApiFailure(502, "INVALID_EDIT_OUTPUT", "편집 결과의 해상도가 허용 범위를 벗어났습니다.");
        byte[] png = EditColorProfile.encodePng(decoded, iccProfile);
        if (png.length > MAX_STORED_IMAGE_BYTES)
            throw new ApiFailure(413, "EDIT_OUTPUT_TOO_LARGE", "수정 결과 이미지는 10MB 이하여야 합니다.");
        return png;
    }

    private BufferedImage decode(byte[] bytes) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) throw new IOException("unsupported image");
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("unsupported image");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > MAX_PIXELS)
                    throw new ApiFailure(413, "EDIT_IMAGE_TOO_LARGE", "보호 편집을 위한 사진 해상도가 너무 큽니다.");
                ImageReadParam param = reader.getDefaultReadParam();
                ImageTypeSpecifier own = EditColorProfile.ownColourSpace(reader);
                // A destination image, not a destination type: the JPEG reader rebuilds its colour space objects
                // and then refuses its own type as "not matching".
                if (own != null) param.setDestination(own.createBufferedImage(width, height));
                BufferedImage image = reader.read(0, param);
                if (image == null) throw new IOException("unsupported image");
                return image;
            } finally {
                reader.dispose();
            }
        } catch (ApiFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw new ApiFailure(415, "EDIT_IMAGE_DECODE_FAILED", "사진을 편집용 이미지로 읽을 수 없습니다.");
        }
    }

    private byte[] encodePng(BufferedImage image) {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", output))
                throw new IOException("PNG writer unavailable");
            return output.toByteArray();
        } catch (IOException failure) {
            throw new ApiFailure(502, "EDIT_IMAGE_PREPARATION_FAILED", "편집용 사진을 준비하지 못했습니다.");
        }
    }

    private byte[] encodeJpeg(BufferedImage image, float quality, byte[] iccProfile) {
        var writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new ApiFailure(502, "EDIT_IMAGE_PREPARATION_FAILED", "편집 결과를 저장하지 못했습니다.");
        ImageWriter writer = writers.next();
        try (var output = new ByteArrayOutputStream(); var stream = ImageIO.createImageOutputStream(output)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.setOutput(stream);
            writer.write(null, new IIOImage(image, null, null), param);
            stream.flush();
            return EditColorProfile.withProfile(output.toByteArray(), iccProfile);
        } catch (IOException failure) {
            throw new ApiFailure(502, "EDIT_IMAGE_PREPARATION_FAILED", "편집 결과를 저장하지 못했습니다.");
        } finally {
            writer.dispose();
        }
    }

    private int readOrientation(byte[] bytes) {
        try {
            var metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(bytes));
            var directory = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            return directory != null && directory.containsTag(ExifIFD0Directory.TAG_ORIENTATION)
                    ? directory.getInt(ExifIFD0Directory.TAG_ORIENTATION) : 1;
        } catch (Exception ignored) {
            return 1;
        }
    }

    private BufferedImage applyOrientation(BufferedImage source, int orientation) {
        int width = source.getWidth();
        int height = source.getHeight();
        boolean swapsDimensions = orientation >= 5 && orientation <= 8;
        BufferedImage target = new BufferedImage(swapsDimensions ? height : width,
                swapsDimensions ? width : height,
                source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        AffineTransform transform = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);
            default -> new AffineTransform();
        };
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.Src);
            graphics.drawImage(source, transform, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private double[] readBbox(Map<String, Object> cue) {
        Object space = cue.get("coordinateSpace");
        if (space != null && !("analysis-normalized".equals(space)
                || "exif-oriented-normalized".equals(space)))
            throw invalidGeometry();
        Object raw = cue.get("bbox");
        if (!(raw instanceof List<?> values) || values.size() != 4) throw invalidGeometry();
        double[] bbox = new double[4];
        for (int index = 0; index < 4; index++) {
            if (!(values.get(index) instanceof Number number)) throw invalidGeometry();
            bbox[index] = number.doubleValue();
            if (!Double.isFinite(bbox[index]) || bbox[index] < 0 || bbox[index] > 1) throw invalidGeometry();
        }
        if (bbox[0] >= bbox[2] || bbox[1] >= bbox[3]) throw invalidGeometry();
        return bbox;
    }

    private boolean isMetadataOnly(Map<String, Object> cue) {
        String type = String.valueOf(cue.getOrDefault("type", "")).toLowerCase();
        if (cue.get("bbox") != null) return false;
        if (type.contains("gps") || type.contains("exif") || type.contains("metadata")) return true;
        throw invalidGeometry();
    }

    private ApiFailure invalidGeometry() {
        return new ApiFailure(409, "ANALYSIS_CUE_GEOMETRY_UNAVAILABLE",
                "선택한 단서의 bbox가 없거나 사진 기준과 일치하지 않습니다.");
    }

    private int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
