package io.antmedia.plugin;

import java.util.List;

import io.antmedia.AntMediaApplicationAdapter;
import io.antmedia.AppSettings;
import io.antmedia.datastore.db.DataStore;
import io.antmedia.datastore.db.types.Broadcast;
import io.antmedia.datastore.db.types.VoD;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ClipRecordingCoverageTest {

    @Test
    public void inheritsRecordingSettingsAndKeepsGapsBetweenSavedRecordings() throws Exception {
        var stream = new Broadcast();
        stream.setStreamId("camera");
        var app = mock(AntMediaApplicationAdapter.class);
        var settings = new AppSettings();
        settings.setMp4MuxingEnabled(true);
        var store = mock(DataStore.class);
        when(app.getAppSettings()).thenReturn(settings);
        when(app.getDataStore()).thenReturn(store);
        when(store.getVodList(0, 50, "date", "desc", "camera", null)).thenReturn(List.of(
                recording(3000, 500, "three"),
                recording(1500, 500, "two"),
                recording(1000, 500, "one")));

        var coverage = ClipRecordingCoverage.read(app, stream, 1200, 4000);
        assertTrue(coverage.recordingEnabled());
        assertEquals(List.of(new ClipRecordingRange(1200, 2000), new ClipRecordingRange(3000, 3500)),
                coverage.ranges());

        stream.setMp4Enabled(-1);
        assertFalse(ClipRecordingCoverage.read(app, stream, 1200, 4000).recordingEnabled());
    }

    private static VoD recording(long start, long duration, String id) {
        return new VoD("Camera", "camera", "streams/" + id + ".mp4", id, start + duration,
                start, duration, 1, VoD.STREAM_VOD, id, null);
    }
}
