package cn.ddlradar.mobile;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class OfflineChecksTest {
    @Test public void sync() throws Exception {
        assertTrue(SyncChecks.class.desiredAssertionStatus());
        SyncChecks.main(new String[0]);
    }

    @Test public void cdc() throws Exception {
        assertTrue(CdcChecks.class.desiredAssertionStatus());
        CdcChecks.main(new String[0]);
    }

    @Test public void integration() throws Exception {
        assertTrue(IntegrationChecks.class.desiredAssertionStatus());
        IntegrationChecks.main(new String[0]);
    }

    @Test public void groupingUsesManualTimeAndLocalOverrides() {
        String today = "2026-12-15";
        RadarSync.Task task = SyncChecks.task("");
        assertEquals("assignment", task.kind());
        assertEquals("undated", task.group(today));
        task.manual = "2026-12-15 00:01";
        assertEquals("pending", task.group(today));
        task.manual = "2026-12-14 23:59";
        assertEquals("overdue", task.group(today));
        task.marked = true;
        assertEquals("completed", task.group(today));
        task.ignored = true;
        assertEquals("ignored", task.group(today));
    }
}
