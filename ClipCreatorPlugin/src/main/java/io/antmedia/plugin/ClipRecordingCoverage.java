package io.antmedia.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import io.antmedia.AntMediaApplicationAdapter;
import io.antmedia.datastore.db.DataStore;
import io.antmedia.datastore.db.types.Broadcast;
import io.antmedia.datastore.db.types.VoD;
import io.antmedia.muxer.Muxer;
import io.antmedia.muxer.RecordMuxer;

public record ClipRecordingCoverage(boolean recordingEnabled, List<ClipRecordingRange> ranges) {

    private static final int PAGE_SIZE = 50;

    public static ClipRecordingCoverage read(AntMediaApplicationAdapter app, Broadcast stream, long from, long now) {
        var settings = app.getAppSettings();
        if (!enabled(stream.getMp4Enabled(), settings.isMp4MuxingEnabled())
                && !enabled(stream.getWebMEnabled(), settings.isWebMMuxingEnabled())) {
            return new ClipRecordingCoverage(false, List.of());
        }

        List<ClipRecordingRange> ranges = new ArrayList<>();
        addLiveRanges(app, stream.getStreamId(), from, now, ranges);
        if (ranges.stream().noneMatch(range -> range.start() <= from && range.end() >= now)) {
            addSavedRanges(app.getDataStore(), stream.getStreamId(), from, now, ranges);
        }
        ranges.sort(Comparator.comparingLong(ClipRecordingRange::start));
        List<ClipRecordingRange> merged = new ArrayList<>();
        for (ClipRecordingRange range : ranges) {
            if (!merged.isEmpty() && merged.getLast().end() >= range.start()) {
                ClipRecordingRange previous = merged.removeLast();
                merged.add(new ClipRecordingRange(previous.start(), Math.max(previous.end(), range.end())));
            } else {
                merged.add(range);
            }
        }
        return new ClipRecordingCoverage(true, List.copyOf(merged));
    }

    private static boolean enabled(int setting, boolean applicationDefault) {
        return setting == 1 || (setting == 0 && applicationDefault);
    }

    private static void addLiveRanges(AntMediaApplicationAdapter app, String id, long from, long now, List<ClipRecordingRange> ranges) {
        var adaptor = app.getMuxAdaptor(id);
        if (adaptor == null) {
            return;
        }
        // A recorder opens its temporary media file when recording actually begins.
        // Using the file timestamp avoids treating HLS from before the recording as recorded footage.
        for (var muxer : adaptor.getMuxerList().toArray(Muxer[]::new)) {
            if (muxer instanceof RecordMuxer recorder && recorder.getFile() != null
                    && recorder.getFirstVideoDts() >= 0) {
                try {
                    Path media = Path.of(recorder.getFile().getAbsolutePath() + Muxer.TEMP_EXTENSION);
                    var attributes = Files.readAttributes(media, BasicFileAttributes.class);
                    long start = Math.max(from, attributes.creationTime().toMillis());
                    if (attributes.isRegularFile() && attributes.size() > 0 && start < now) {
                        ranges.add(new ClipRecordingRange(start, now));
                    }
                } catch (IOException ignored) {
                    // The recorder may have finalized the file while reading availability.
                }
            }
        }
    }

    private static void addSavedRanges(DataStore store, String id, long from, long now, List<ClipRecordingRange> ranges) {
        for (int offset = 0; ; offset += PAGE_SIZE) {
            var recordings = store.getVodList(offset, PAGE_SIZE, "date", "desc", id, null);
            for (VoD recording : recordings) {
                if (recording.getCreationDate() < from) {
                    return;
                }
                long start = recording.getStartTime();
                long end = Math.min(now, start + recording.getDuration());
                if (start > 0 && end > Math.max(start, from) && VoD.STREAM_VOD.equals(recording.getType())
                        && (recording.getProcessStatus() == null
                            || VoD.PROCESS_STATUS_FINISHED.equals(recording.getProcessStatus()))) {
                    ranges.add(new ClipRecordingRange(Math.max(from, start), end));
                }
            }
            if (recordings.size() < PAGE_SIZE) {
                return;
            }
        }
    }
}
