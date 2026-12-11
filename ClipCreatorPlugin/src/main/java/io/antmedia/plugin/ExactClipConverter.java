package io.antmedia.plugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ExactClipConverter {
    private static final Logger logger = LoggerFactory.getLogger(ExactClipConverter.class);

    private ExactClipConverter() {
    }

    static void export(List<File> segments, Path destination, long offsetMs, long durationMs) throws IOException {
        Path directory = destination.toAbsolutePath().getParent();
        Path list = Files.createTempFile("clip-segments-", ".txt");
        try {
            writeSegmentList(segments, list);
            Path output = Files.createTempFile(directory, ".clip-", ".mp4");
            try {
                transcode(list, output, offsetMs, durationMs);
                Files.move(output, destination, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(output);
            }
        } finally {
            Files.deleteIfExists(list);
        }
    }

    private static void writeSegmentList(List<File> segments, Path list) throws IOException {
        try (var writer = Files.newBufferedWriter(list)) {
            for (File segment : segments) {
                String path = segment.getAbsolutePath();
                if (path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
                    throw new IOException("Invalid HLS segment path.");
                }
                writer.write("file '" + path.replace("'", "'\\''") + "'");
                writer.newLine();
            }
        }
    }

    private static void transcode(Path list, Path output, long offsetMs, long durationMs) throws IOException {
        List<String> command = List.of(ClipCreatorConverter.ffmpegPath, "-nostdin", "-v", "error", "-y",
                "-f", "concat", "-safe", "0", "-protocol_whitelist", "file", "-i", list.toString(),
                "-ss", seconds(offsetMs), "-t", seconds(durationMs), "-map", "0:v:0", "-map", "0:a:0?",
                "-c:v", "libx264", "-threads", "2", "-preset", "veryfast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-movflags", "+faststart", output.toString());
        Path log = Files.createTempFile("clip-ffmpeg-", ".log");
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                if (!process.waitFor(Math.max(30_000, 4 * durationMs), TimeUnit.MILLISECONDS)) {
                    throw new IOException("FFmpeg timed out while exporting the clip.");
                }
                if (process.exitValue() != 0 || Files.size(output) == 0) {
                    try (var errors = Files.newInputStream(log)) {
                        logger.warn("FFmpeg clip export failed: {}", new String(errors.readNBytes(4096),
                                java.nio.charset.StandardCharsets.UTF_8));
                    }
                    throw new IOException("FFmpeg could not export the clip.");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Clip export was interrupted.", e);
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
            }
        } finally {
            Files.deleteIfExists(log);
        }
    }

    private static String seconds(long milliseconds) {
        return String.format(Locale.ROOT, "%.3f", milliseconds / 1000.0);
    }
}
