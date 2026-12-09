// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import static org.junit.Assert.*;
import java.io.IOException;
import com.sun.jna.Memory;
import org.junit.Test;

public class WindowsSourceFileStateTest {
    @Test public void supportedRecordVersionsReadTheirOwnUsnOffset() throws Exception {
        for (int major : new int[] {2, 3}) {
            try (Memory record = new Memory(128)) {
                record.clear();
                record.setInt(0, 80);
                record.setShort(4, (short) major);
                record.setLong(major == 2 ? 24 : 40, 123456789L);
                assertEquals(123456789L, WindowsSourceFileState.usn(record, 80));
            }
        }
    }

    @Test public void missingOrMalformedJournalRecordsCannotAuthorizeReuse() throws Exception {
        try (Memory record = new Memory(128)) {
            record.clear();
            record.setInt(0, 80);
            record.setShort(4, (short) 3);
            record.setLong(40, 123);
            for (int returned : new int[] {-1, 0, 7, 75, 79, 129}) {
                assertThrows(IOException.class, () -> WindowsSourceFileState.usn(record, returned));
            }
            record.setShort(4, (short) 4);
            assertThrows(IOException.class, () -> WindowsSourceFileState.usn(record, 80));
            record.setShort(4, (short) 3);
            record.setInt(0, 75);
            assertThrows(IOException.class, () -> WindowsSourceFileState.usn(record, 80));
            record.setInt(0, 80);
            for (long usn : new long[] {0, -1}) {
                record.setLong(40, usn);
                assertThrows(IOException.class, () -> WindowsSourceFileState.usn(record, 80));
            }
        }
    }
}
