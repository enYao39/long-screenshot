package com.wellorbetter.longscreenshot;

import android.graphics.Bitmap;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Spools compressed rows so capture does not require a single tall bitmap. */
final class ScrollPng implements AutoCloseable {
    private static final int BLOCK = 64 * 1024;
    private static final int ROWS_PER_BLOCK = 24;
    private static final long PNG_SIGNATURE = 0x89504E470D0A1A0AL;
    private static final int IHDR = 0x49484452;
    private static final int IDAT = 0x49444154;
    private static final int IEND = 0x49454E44;

    private final File file;
    private final int width;
    private final int[] pixels;
    private final byte[] rgbRows;
    private final int rowStride;
    private final Deflater deflater;
    private final DeflaterOutputStream compressed;
    private int rows;

    ScrollPng(File cacheDir, int width) throws IOException {
        this.width = width;
        rowStride = width * 3 + 1;
        pixels = new int[width * ROWS_PER_BLOCK];
        rgbRows = new byte[rowStride * ROWS_PER_BLOCK];
        file = File.createTempFile("longshot-", ".rows", cacheDir);
        deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            compressed = new DeflaterOutputStream(
                    new BufferedOutputStream(new FileOutputStream(file)), deflater, BLOCK);
        } catch (IOException | RuntimeException e) {
            file.delete();
            deflater.end();
            throw e;
        }
    }

    int height() { return rows; }

    void append(Bitmap image, int start, int end) throws IOException {
        if (image.getWidth() != width || start < 0 || end < start || end > image.getHeight()) {
            throw new IOException("Invalid screenshot row range");
        }
        for (int y = start; y < end; y += ROWS_PER_BLOCK) {
            int count = Math.min(ROWS_PER_BLOCK, end - y);
            image.getPixels(pixels, 0, width, 0, y, width, count);
            appendRows(pixels, count);
        }
    }

    void appendRows(int[] colors, int count) throws IOException {
        for (int y = 0; y < count; y++) {
            int pixel = y * width;
            int index = y * rowStride + 1;
            for (int x = 0; x < width; x++) {
                int color = colors[pixel++];
                rgbRows[index++] = (byte) (color >>> 16);
                rgbRows[index++] = (byte) (color >>> 8);
                rgbRows[index++] = (byte) color;
            }
        }
        compressed.write(rgbRows, 0, count * rowStride);
        rows += count;
    }

    void writeTo(OutputStream out) throws IOException {
        if (rows == 0) throw new IOException("No screenshot rows to publish");
        compressed.finish();
        compressed.flush();
        DataOutputStream png = new DataOutputStream(new BufferedOutputStream(out, BLOCK));
        png.writeLong(PNG_SIGNATURE);
        byte[] header = java.nio.ByteBuffer.allocate(13).putInt(width).putInt(rows)
                .put((byte) 8).put((byte) 2).array();
        chunk(png, IHDR, header, header.length);
        try (FileInputStream data = new FileInputStream(file)) {
            byte[] block = new byte[BLOCK];
            for (int count; (count = data.read(block)) > 0;) chunk(png, IDAT, block, count);
        }
        chunk(png, IEND, header, 0);
        png.flush();
    }

    private static void chunk(DataOutputStream out, int type, byte[] bytes, int count)
            throws IOException {
        CRC32 crc = new CRC32();
        for (int shift = 24; shift >= 0; shift -= 8) crc.update(type >>> shift);
        crc.update(bytes, 0, count);
        out.writeInt(count);
        out.writeInt(type);
        out.write(bytes, 0, count);
        out.writeInt((int) crc.getValue());
    }

    @Override public void close() throws IOException {
        try {
            compressed.close();
        } finally {
            deflater.end();
            file.delete();
        }
    }
}
