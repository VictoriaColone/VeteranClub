package cn.normanclub.wallet;

import cn.normanclub.common.ApiException;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import static cn.normanclub.common.ApiException.require;

/**
 * Validates and re-encodes admin-uploaded WeChat payee QR images without cropping aspect ratio,
 * stripping metadata and keeping payloads within the 64 KiB API and BLOB limits.
 */
public final class PayeeQrImage {
    private static final String JPEG_PREFIX = "data:image/jpeg;base64,";
    private static final String PNG_PREFIX = "data:image/png;base64,";
    private static final int MAX_INPUT_BYTES = 44 * 1024;
    private static final int MAX_STORED_BYTES = 48 * 1024;
    private static final int MAX_DIMENSION = 960;
    public static final int MAX_TEXT = JPEG_PREFIX.length() + ((MAX_INPUT_BYTES + 2) / 3) * 4;

    public static String view(byte[] data) {
        return data == null || data.length == 0 ? null : JPEG_PREFIX + Base64.getEncoder().encodeToString(data);
    }

    public static byte[] decode(String value) {
        if (value == null || value.isEmpty()) return null;
        String base64;
        if (value.startsWith(JPEG_PREFIX)) base64 = value.substring(JPEG_PREFIX.length());
        else if (value.startsWith(PNG_PREFIX)) base64 = value.substring(PNG_PREFIX.length());
        else throw new ApiException(400, "收款二维码需使用 JPG 或 PNG 图片");
        try {
            byte[] input = Base64.getDecoder().decode(base64);
            require(input.length >= 16 && input.length <= MAX_INPUT_BYTES, 400, "收款二维码图片不能超过 44 KiB");
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(input))) {
                var readers = ImageIO.getImageReaders(stream);
                require(readers.hasNext(), 400, "无法读取收款二维码图片");
                var reader = readers.next();
                try {
                    String format = reader.getFormatName();
                    require("JPEG".equalsIgnoreCase(format) || "PNG".equalsIgnoreCase(format), 400, "收款二维码需使用 JPG 或 PNG 图片");
                    reader.setInput(stream, true, true);
                    int w = reader.getWidth(0), h = reader.getHeight(0);
                    require(w >= 32 && h >= 32 && w <= MAX_DIMENSION && h <= MAX_DIMENSION,
                        400, "收款二维码尺寸需在 32 至 960 像素之间");
                    return reencodeCleanJpeg(reader.read(0));
                } finally {
                    reader.dispose();
                }
            }
        } catch (IllegalArgumentException | IOException ex) {
            throw new ApiException(400, "无法读取收款二维码图片");
        }
    }

    private static byte[] reencodeCleanJpeg(BufferedImage source) throws IOException {
        int w = source.getWidth(), h = source.getHeight();
        var rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = rgb.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.drawImage(source, 0, 0, null);
        } finally {
            g.dispose();
        }
        for (float quality : new float[]{0.86f, 0.74f, 0.60f, 0.46f}) {
            byte[] encoded = writeJpeg(rgb, quality);
            if (encoded.length <= MAX_STORED_BYTES) return encoded;
        }
        throw new ApiException(400, "收款二维码图片过大，请裁剪后重新上传");
    }

    private static byte[] writeJpeg(BufferedImage rgb, float quality) throws IOException {
        var writers = ImageIO.getImageWritersByFormatName("JPEG");
        require(writers.hasNext(), 500, "服务端缺少 JPEG 编码支持");
        var writer = writers.next();
        var bytes = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.write(null, new IIOImage(rgb, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private PayeeQrImage() {}
}
