package io.antmedia.plugin;

import io.lindstrom.m3u8.model.MediaPlaylist;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

record ClipRangeSegments(ArrayList<File> files, long startTime) {

    private static final long TIMESTAMP_TOLERANCE_MS = 50;

    static ClipRangeSegments select(MediaPlaylist playlist, Path playlistFile, long start, long end) throws IOException {
        var files = new ArrayList<File>();
        Path directory = playlistFile.toRealPath().getParent();
        long nextTime = -1;
        long firstTime = -1;
        long coveredUntil = -1;

        for (var segment : playlist.mediaSegments()) {
            long time = segment.programDateTime().map(pdt -> pdt.toInstant().toEpochMilli()).orElse(nextTime);
            long duration = Math.round(segment.duration() * 1000);
            nextTime = time < 0 || duration <= 0 ? -1 : time + duration;
            if (nextTime <= start || time < 0) {
                continue;
            }
            if (time >= end) {
                break;
            }
            if (files.isEmpty() && time > start) {
                break;
            }
            if (segment.gap() || segment.byteRange().isPresent() || segment.segmentKey().isPresent()
                    || (!files.isEmpty() && (segment.discontinuity()
                            || Math.abs(time - coveredUntil) > TIMESTAMP_TOLERANCE_MS))) {
                throw new IOException("Selected video is discontinuous or unsupported.");
            }
            if (files.isEmpty()) {
                firstTime = time;
            }
            Path segmentFile = directory.resolve(segment.uri()).normalize();
            if (!segmentFile.startsWith(directory) || !segmentFile.getFileName().toString().endsWith(".ts")) {
                throw new IOException("Selected video contains an unsupported segment path.");
            }
            Path realSegment = segmentFile.toRealPath();
            if (!realSegment.startsWith(directory) || !Files.isRegularFile(realSegment)) {
                throw new IOException("Selected video contains an unavailable segment.");
            }
            files.add(realSegment.toFile());
            coveredUntil = nextTime;
            if (coveredUntil >= end) {
                return new ClipRangeSegments(files, firstTime);
            }
        }
        throw new IOException("Selected video is outside the retained range.");
    }
}
