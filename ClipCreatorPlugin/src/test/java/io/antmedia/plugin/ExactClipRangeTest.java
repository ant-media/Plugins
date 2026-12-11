package io.antmedia.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.time.OffsetDateTime;

import io.lindstrom.m3u8.model.MediaPlaylist;
import io.lindstrom.m3u8.model.MediaSegment;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class ExactClipRangeTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void selectsTheSegmentsCoveringBothExactMarkers() throws IOException {
        var playlistFile = folder.newFile("camera.m3u8").toPath();
        var first = folder.newFile("first.ts");
        var second = folder.newFile("second.ts");
        var date = OffsetDateTime.parse("2026-12-11T08:00:00Z");
        long start = date.toInstant().toEpochMilli();
        var playlist = MediaPlaylist.builder().targetDuration(2)
                .addMediaSegments(MediaSegment.builder().duration(2).uri("first.ts").programDateTime(date).build(),
                        MediaSegment.builder().duration(2).uri("second.ts").build()).build();

        var selection = ClipRangeSegments.select(playlist, playlistFile, start + 612, start + 3562);
        assertEquals(java.util.List.of(first, second), selection.files());
        assertEquals(start, selection.startTime());
        assertThrows(IOException.class, () -> ClipRangeSegments.select(playlist, playlistFile, start - 1, start + 3000));
        assertThrows(IOException.class, () -> ClipRangeSegments.select(playlist, playlistFile, start + 100, start + 4001));

        Files.delete(second.toPath());
        assertThrows(IOException.class, () -> ClipRangeSegments.select(playlist, playlistFile, start + 612, start + 3562));
    }
}
