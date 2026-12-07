package cn.normanclub.auth;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import cn.normanclub.common.ApiException;
import static cn.normanclub.common.ApiException.require;

final class AvatarImage {
    private static final String JPEG = "data:image/jpeg;base64,";
    private static final int MAX_BYTES = 20 * 1024;
    static final int MAX_TEXT = JPEG.length() + ((MAX_BYTES + 2) / 3) * 4;

    static String view(byte[] data) {
        return data == null ? "" : JPEG + Base64.getEncoder().encodeToString(data);
    }

    static byte[] decode(String value) {
        if (value.isEmpty()) return null;
        require(value.startsWith(JPEG),400,"头像需要使用 JPEG 图片");
        try {
            byte[] input = Base64.getDecoder().decode(value.substring(JPEG.length()));
            require(input.length >= 4 && input.length <= MAX_BYTES,400,"头像不能超过 20 KiB");
            require(input[input.length-2] == (byte) 0xff && input[input.length-1] == (byte) 0xd9,400,"头像文件不完整");
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(input))) {
                var readers = ImageIO.getImageReaders(stream);
                require(readers.hasNext(),400,"无法读取头像图片");
                var reader = readers.next();
                try {
                    require("JPEG".equals(reader.getFormatName()),400,"头像需要使用 JPEG 图片");
                    reader.setInput(stream, true, true);
                    int size = reader.getWidth(0);
                    require(size >= 1 && size <= 256 && reader.getHeight(0) == size,400,"请使用最长边不超过 256 像素的方形头像");
                    return encode(reader.read(0));
                } finally {
                    reader.dispose();
                }
            }
        } catch (IllegalArgumentException | IOException ex) {
            throw new ApiException(400,"无法读取头像图片");
        }
    }

    private static byte[] encode(BufferedImage image) throws IOException {
        var rgb = new BufferedImage(image.getWidth(),image.getHeight(),BufferedImage.TYPE_INT_RGB);
        var canvas = rgb.createGraphics();
        try { canvas.drawImage(image,0,0,null); }
        finally { canvas.dispose(); }
        var bytes = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(bytes)) {
            require(ImageIO.write(rgb,"JPEG",stream),400,"无法保存头像图片");
        }
        require(bytes.size() <= 48 * 1024,400,"头像图片过大");
        return bytes.toByteArray();
    }

    /** Center-crops a trusted image (e.g. WeChat headimgurl) into a 192x192 JPEG; returns null if unreadable. */
    static byte[] normalize(byte[] raw) {
        if (raw == null || raw.length < 4 || raw.length > 512 * 1024) return null;
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(raw))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!"JPEG".equalsIgnoreCase(format) && !"PNG".equalsIgnoreCase(format)) return null;
                reader.setInput(stream, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > 2048 || h > 2048) return null;
                BufferedImage src = reader.read(0);
                int crop = Math.min(w, h), sx = (w - crop) / 2, sy = (h - crop) / 2;
                int target = Math.min(crop, 192);
                var rgb = new BufferedImage(target, target, BufferedImage.TYPE_INT_RGB);
                var canvas = rgb.createGraphics();
                try {
                    canvas.setColor(java.awt.Color.WHITE);
                    canvas.fillRect(0, 0, target, target);
                    canvas.drawImage(src, 0, 0, target, target, sx, sy, sx + crop, sy + crop, null);
                } finally {
                    canvas.dispose();
                }
                var bytes = new ByteArrayOutputStream();
                try (var out = new MemoryCacheImageOutputStream(bytes)) {
                    if (!ImageIO.write(rgb, "JPEG", out)) return null;
                }
                return bytes.size() <= 48 * 1024 ? bytes.toByteArray() : null;
            } finally {
                reader.dispose();
            }
        } catch (IllegalArgumentException | IOException ex) {
            return null;
        }
    }

    private AvatarImage() {}
}
