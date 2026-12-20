package dev.vklab.lab;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Build one read-only data object. The generated C++ header contains only declarations. */
final class NativeAssets {
    private static native byte[] glsl(String filename, int stage, byte[] source, byte[][] diagnostics);

    // shaderc has no cancellation API. A cancelled invocation may finish in this one worker,
    // which never writes the project, calls UI code, or touches the next build's inputs.
    private static final ThreadPoolExecutor shaders = new ThreadPoolExecutor(0, 1, 30,
            TimeUnit.SECONDS, new ArrayBlockingQueue<>(1),
            task -> new Thread(null, task, "Studio-shaderc", 4 * 1024 * 1024));

    private static int stage(String file) {
        if (file.endsWith(".vert")) return 0;
        if (file.endsWith(".frag")) return 1;
        if (file.endsWith(".comp")) return 2;
        return -1;
    }

    private final Runnable check;
    private final Consumer<String> log;
    private final StringBuilder header = new StringBuilder(
            "#pragma once\n#include <stdint.h>\nnamespace studio {\n");
    private final StringBuilder assembly = new StringBuilder(".section .rodata\n");
    private int pixels, modelBytes;

    private NativeAssets(Consumer<String> log, Runnable check) {
        this.log = log;
        this.check = check;
    }

    static boolean generate(Path work, Path headers, Map<String, String> files,
                            Consumer<String> log, Runnable check)
            throws Exception {
        return new NativeAssets(log, check).write(work, headers, files);
    }

    private boolean write(Path work, Path headers, Map<String, String> files) throws Exception {
        Map<String, String> symbols = new HashMap<>();
        for (var entry : files.entrySet()) {
            check.run();
            String file = entry.getKey();
            boolean binaryAsset = Project.binaryFile(file);
            if (!binaryAsset && stage(file) < 0) continue;
            String id = Project.assetSymbol(file);
            if (!id.matches("[A-Za-z_][A-Za-z_0-9]*"))
                throw new IOException("资源标识符无效 · " + file);
            String duplicate = symbols.putIfAbsent(id, file);
            if (duplicate != null)
                throw new IOException("资源标识符冲突 · " + duplicate + " 和 " + file + " → studio::" + id);
            byte[] data;
            if (Project.imageFile(file)) data = rgba(file, id, entry.getValue());
            else if (Project.modelFile(file)) {
                // Preserve all original model bytes. Parsing is up to the user's C++.
                data = Project.decodeBinary(file, entry.getValue(), Project.MODEL_LIMIT - modelBytes);
                modelBytes += data.length;
            }
            else data = shader(file, entry.getValue());
            check.run();
            String symbol = "vs_asset_" + symbols.size();
            String binary = symbol + ".bin";
            Files.write(work.resolve(binary), data);
            // Internal symbol names and binary paths are generated, never interpolated from input.
            assembly.append(".balign 4\n.globl ").append(symbol).append("\n.hidden ").append(symbol)
                    .append("\n.type ").append(symbol).append(",%object\n").append(symbol)
                    .append(":\n.incbin \"").append(binary).append("\"\n.size ").append(symbol)
                    .append(", .-").append(symbol).append('\n');
            header.append("extern const ").append(binaryAsset ? "unsigned char " : "uint32_t ")
                    .append(id).append('[').append(binaryAsset ? data.length : data.length / 4)
                    .append("] __asm__(\"").append(symbol).append("\");\n");
            log.accept(file + " → studio::" + id + " · " + data.length + " B\n");
        }
        header.append("}\n#include \"studio_input.hpp\"\n");
        Files.write(headers.resolve("studio_assets.hpp"), header.toString().getBytes(UTF_8));
        if (symbols.isEmpty()) return false;
        assembly.append(".section .note.GNU-stack,\"\",%progbits\n");
        Files.write(work.resolve("studio-assets.s"), assembly.toString().getBytes(UTF_8));
        return true;
    }

    private byte[] shader(String file, String text) throws Exception {
        log.accept("shaderc · " + file + "\n");
        // JNI's filename field holds 64 ASCII bytes. A shaderc invocation has just one input.
        String label = file.matches("[A-Za-z0-9_.-]{1,64}") ? file : "shader" + file.substring(file.lastIndexOf('.'));
        byte[][] diagnostics = new byte[1][];
        Future<byte[]> task;
        try {
            task = shaders.submit(() -> {
                System.loadLibrary("studio");
                return glsl(label, stage(file), text.getBytes(UTF_8), diagnostics);
            });
        } catch (RejectedExecutionException e) {
            throw new IOException("上一轮 shaderc 尚未退出，请稍后再试", e);
        }
        try {
            long end = SystemClock.elapsedRealtime() + 30000;
            while (true) {
                check.run();
                try {
                    byte[] data = task.get(100, TimeUnit.MILLISECONDS);
                    if (diagnostics[0] != null) {
                        String message = new String(diagnostics[0], UTF_8);
                        log.accept(message.replace(label + ":", file + ":") + "\n");
                    }
                    if (data == null || data.length == 0 || data.length % 4 != 0)
                        throw new IOException(file + " GLSL 编译失败");
                    return data;
                } catch (TimeoutException e) {
                    if (SystemClock.elapsedRealtime() >= end) throw new IOException(file + " 编译超时");
                }
            }
        } catch (ExecutionException e) {
            throw new IOException(file + " · shaderc " + e.getCause(), e);
        } finally {
            task.cancel(false);
            shaders.purge();
        }
    }

    private byte[] rgba(String file, String id, String encoded) throws IOException {
        byte[] raw = Project.decodeBinary(file, encoded, Project.IMAGE_LIMIT);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
        int width = opts.outWidth, height = opts.outHeight;
        String expected = file.toLowerCase(Locale.ROOT).endsWith(".png") ? "image/png" : "image/jpeg";
        if (!expected.equals(opts.outMimeType) || width < 1 || height < 1)
            throw new IOException(file + " 图片格式无效或与后缀不符");
        if (width > 1024 || height > 1024 || (pixels += width * height) > 1_500_000)
            throw new IOException(file + " 超限 · 单边最多 1024，工程最多 150 万像素");
        opts.inJustDecodeBounds = false;
        opts.inScaled = false;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        opts.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
        opts.inPremultiplied = false;
        Bitmap bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
        if (bitmap == null) throw new IOException(file + " 图片解码失败");
        try {
            if (bitmap.getWidth() != width || bitmap.getHeight() != height)
                throw new IOException(file + " 图片尺寸不一致");
            int[] row = new int[width];
            byte[] result = new byte[width * height * 4];
            int i = 0;
            for (int y = 0; y < height; ++y) {
                check.run();
                bitmap.getPixels(row, 0, width, 0, y, width, 1);
                for (int argb : row) {
                    result[i++] = (byte)(argb >>> 16);
                    result[i++] = (byte)(argb >>> 8);
                    result[i++] = (byte)argb;
                    result[i++] = (byte)(argb >>> 24);
                }
            }
            header.append("inline constexpr uint32_t ").append(id).append("_width = ")
                    .append(width).append(", ").append(id).append("_height = ").append(height).append(";\n");
            log.accept(file + " · RGBA8 " + width + "×" + height + "\n");
            return result;
        } finally {
            bitmap.recycle();
        }
    }
}
