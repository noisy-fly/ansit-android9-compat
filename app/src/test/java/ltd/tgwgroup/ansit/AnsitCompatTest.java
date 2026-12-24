package ltd.tgwgroup.ansit;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.StringReader;
import org.junit.Test;

public class AnsitCompatTest {

    @Test
    public void findDeviceParsesRangeWithoutTrailingSpace() throws Exception {
        String sample = ""
                + "add device 1: /dev/input/event1\n"
                + "  name:     \"fts_ts\"\n"
                + "  events:\n"
                + "    ABS (0003): 002f  : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0\n"
                + "                ABS_MT_SLOT\n"
                + "                ABS_MT_TRACKING_ID\n"
                + "                ABS_MT_POSITION_X : value 0, min 0, max 1079\n"
                + "                ABS_MT_POSITION_Y : value 0, min 0, max 2279\n"
                + "  input props:\n"
                + "    INPUT_PROP_DIRECT\n";
        LegacyTouchMonitor.TouchDevice device =
                LegacyTouchMonitor.findDevice(new BufferedReader(new StringReader(sample)));
        assertNotNull(device);
        assertEquals("/dev/input/event1", device.path);
        assertEquals(0, device.minX);
        assertEquals(1079, device.maxX);
        assertEquals(0, device.minY);
        assertEquals(2279, device.maxY);
    }

    @Test
    public void buildMonitorCommandAvoidsHardcodedMagiskOnlyAndValidatesPath() {
        String cmd = LegacyTouchMonitor.buildMonitorCommand("/dev/input/event1");
        assertTrue(cmd.contains("ANSIT_READY"));
        assertTrue(cmd.contains("/system/bin/getevent -lt /dev/input/event1"));
        assertTrue("Should probe multiple busybox locations or fallback",
                cmd.contains("command -v busybox") || cmd.contains("/data/adb/ksu/bin/busybox"));
        try {
            LegacyTouchMonitor.buildMonitorCommand("/dev/input/event1; rm -rf /");
            fail("Expected IllegalArgumentException for unsafe device path");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void touchDetectorTriggersOnTopRightThreeSecondHold() {
        LegacyTouchDetector detector = new LegacyTouchDetector(0, 1079, 0, 2279, 80, 2280);
        assertFalse(detector.accept("[    10.000000] EV_ABS       ABS_MT_TRACKING_ID   00000001"));
        assertFalse(detector.accept("[    10.000000] EV_ABS       ABS_MT_POSITION_X    000003c0")); // 960 -> 0.89
        assertFalse(detector.accept("[    10.000000] EV_ABS       ABS_MT_POSITION_Y    00000020")); // 32 -> 0.014
        assertFalse(detector.accept("[    10.000000] EV_SYN       SYN_REPORT           00000000"));
        assertTrue(detector.accept("[    13.200000] EV_ABS       ABS_MT_TRACKING_ID   ffffffff"));
    }

    @Test
    public void touchDetectorRejectsShortTap() {
        LegacyTouchDetector detector = new LegacyTouchDetector(0, 1079, 0, 2279, 80, 2280);
        detector.accept("[    10.000000] EV_ABS       ABS_MT_TRACKING_ID   00000001");
        detector.accept("[    10.000000] EV_ABS       ABS_MT_POSITION_X    000003c0");
        detector.accept("[    10.000000] EV_ABS       ABS_MT_POSITION_Y    00000020");
        detector.accept("[    10.000000] EV_SYN       SYN_REPORT           00000000");
        assertFalse(detector.accept("[    11.000000] EV_ABS       ABS_MT_TRACKING_ID   ffffffff"));
    }

    @Test
    public void computeScaledSizeDownscalesLargeScreenPreservingAspect() {
        int[] scaled = LlmCall.computeScaledSize(1080, 2280, 1600);
        assertEquals(758, scaled[0]);
        assertEquals(1600, scaled[1]);

        int[] unchanged = LlmCall.computeScaledSize(800, 1200, 1600);
        assertEquals(800, unchanged[0]);
        assertEquals(1200, unchanged[1]);
    }

    @Test
    public void extractErrorDetailParsesMessageAndRedactsKey() {
        String body = "{\"error\":{\"message\":\"Invalid model deepseek-flash for key sk-secret123456\"}}";
        String detail = LlmCall.extractErrorDetail(body, "sk-secret123456");
        assertTrue(detail.contains("Invalid model deepseek-flash"));
        assertFalse(detail.contains("sk-secret123456"));
        assertTrue(detail.contains("[已隐藏]"));
    }

    @Test
    public void captureGateEnforcesSingleFlightAndStop() {
        LegacyCaptureGate gate = new LegacyCaptureGate();
        int id1 = gate.begin();
        assertTrue(id1 > 0);
        assertEquals(0, gate.begin());
        assertTrue(gate.current(id1));
        gate.finish(id1);
        assertFalse(gate.current(id1));
        int id2 = gate.begin();
        assertTrue(id2 > id1);
        gate.stop();
        assertFalse(gate.current(id2));
        assertEquals(0, gate.begin());
    }

    @Test
    public void resolvePromptFallsBackToDefaultWhenEmpty() {
        assertEquals(LegacyAnswer.PROMPT, LegacyAnswer.resolvePrompt(null));
        assertEquals(LegacyAnswer.PROMPT, LegacyAnswer.resolvePrompt(AnswerPromptConfig.DEFAULT));
        AnswerPromptConfig custom = new AnswerPromptConfig("  用英文简短作答  ");
        assertEquals("用英文简短作答", LegacyAnswer.resolvePrompt(custom).text());
    }

    @Test
    public void answerPromptRejectsTooLongText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1001; i++) sb.append('a');
        try {
            new AnswerPromptConfig(sb.toString());
            fail("Expected IllegalArgumentException for >1000 chars");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void searchConfigValidatesEnabledStateAndKey() throws Exception {
        SearchConfig disabled = SearchConfig.disabled();
        assertFalse(disabled.enabled);
        assertEquals("", disabled.key);

        SearchConfig enabled = new SearchConfig(true, "  sk-search-123  ");
        assertTrue(enabled.enabled);
        assertEquals("sk-search-123", enabled.key);

        try {
            new SearchConfig(true, "   ");
            fail("Expected SearchConfig.Invalid when enabled with blank key");
        } catch (SearchConfig.Invalid expected) {
            // ok
        }
    }

    @Test
    public void apiConfigNormalizesEndpointsAndRejectsInvalid() throws Exception {
        ApiConfig root = new ApiConfig("https://api.deepseek.com/", "sk-test", "deepseek-chat");
        assertEquals("https://api.deepseek.com/v1/chat/completions", root.endpoint);

        ApiConfig v1 = new ApiConfig("https://example.com/v1", "sk-test", "gpt-4o");
        assertEquals("https://example.com/v1/chat/completions", v1.endpoint);

        ApiConfig full = new ApiConfig("https://example.com/custom/chat/completions", "sk-test", "m");
        assertEquals("https://example.com/custom/chat/completions", full.endpoint);

        try {
            new ApiConfig("https://example.com/v1?foo=bar", "sk-test", "m");
            fail("Expected ApiConfig.Invalid for query params");
        } catch (ApiConfig.Invalid expected) {
            // ok
        }
    }

    @Test
    public void monitorCommandSupportsAndroid71BusyboxAndNoRawFractionalSleep() {
        String cmd = LegacyTouchMonitor.buildMonitorCommand("/dev/input/event2");
        assertTrue(cmd.contains("/system/xbin/busybox"));
        assertTrue(cmd.contains("/sbin/.magisk/busybox/busybox"));
        assertFalse("Raw fractional sleep fails on Android 7.1 toybox", cmd.contains("; sleep 0.1"));
    }

    @Test
    public void computePaddedWidthHandlesZeroOrSmallStrideSafely() {
        assertEquals(1080, LegacyService.computePaddedWidth(1080, 4320, 4));
        assertEquals(1088, LegacyService.computePaddedWidth(1080, 4352, 4));
        assertEquals(1080, LegacyService.computePaddedWidth(1080, 0, 0));
        assertEquals(1080, LegacyService.computePaddedWidth(1080, 100, 4));
    }
}
