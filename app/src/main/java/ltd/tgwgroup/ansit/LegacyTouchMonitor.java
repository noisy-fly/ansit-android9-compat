package ltd.tgwgroup.ansit;

import android.content.Context;
import android.content.res.Resources;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LegacyTouchMonitor {
    private static final Pattern DEVICE = Pattern.compile("^add device \\d+: (/dev/input/event\\d+).*$");
    private static final Pattern DEVICE_PATH = Pattern.compile("^/dev/input/event\\d+$");
    private static final Pattern RANGE = Pattern.compile(".*min\\s+(-?\\d+),\\s*max\\s+(-?\\d+).*");

    private final Context context;
    private final Listener listener;
    private Process process;
    private volatile boolean stopped;

    interface Listener {
        void ready();
        void triggered();
        void unavailable();
    }

    static final class TouchDevice {
        final String path;
        boolean direct;
        boolean tracking;
        boolean slots;
        int minX;
        int maxX;
        int minY;
        int maxY;

        TouchDevice(String path) {
            this.path = path;
        }

        boolean valid() {
            return direct && tracking && slots && maxX > minX && maxY > minY;
        }
    }

    LegacyTouchMonitor(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void start() {
        Thread thread = new Thread(this::run, "ansit-touch-monitor");
        thread.setDaemon(true);
        thread.start();
    }

    synchronized void stop() {
        stopped = true;
        Process current = process;
        process = null;
        if (current != null) {
            try {
                current.getOutputStream().close();
            } catch (Exception ignored) {
            }
            try {
                current.destroy();
            } catch (Exception ignored) {
            }
        }
    }

    static String buildMonitorCommand(String devicePath) {
        if (devicePath == null || !DEVICE_PATH.matcher(devicePath).matches()) {
            throw new IllegalArgumentException("Invalid input device path");
        }
        return "BB=''; "
                + "for p in /data/adb/magisk/busybox /sbin/.magisk/busybox/busybox /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /su/xbin/busybox /system/xbin/busybox /system/bin/busybox; do "
                + "  if [ -x \"$p\" ]; then BB=\"$p\"; break; fi; "
                + "done; "
                + "if [ -z \"$BB\" ]; then BB=\"$(command -v busybox 2>/dev/null)\"; fi; "
                + "if [ -n \"$BB\" ]; then "
                + "  \"$BB\" setsid \"$BB\" script -q -c '/system/bin/getevent -lt " + devicePath + "' /dev/null & "
                + "else "
                + "  /system/bin/getevent -lt " + devicePath + " & "
                + "fi; "
                + "child=$!; echo ANSIT_READY; read stop; "
                + "kill -TERM -$child $child 2>/dev/null; "
                + "if [ -n \"$BB\" ]; then \"$BB\" sleep 0.1 2>/dev/null; fi; "
                + "kill -KILL -$child $child 2>/dev/null; "
                + "wait $child 2>/dev/null";
    }

    private synchronized Process open(String command) throws IOException {
        if (stopped) throw new IllegalStateException();
        process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
        return process;
    }

    private synchronized void release(Process finished) {
        if (process == finished) process = null;
    }

    private void destroyProcess(Process target) {
        if (target == null) return;
        try {
            target.getOutputStream().close();
        } catch (Exception ignored) {
        }
        try {
            target.destroy();
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                target.destroyForcibly();
            } catch (Exception ignored) {
            }
        }
        release(target);
    }

    private void run() {
        Process current = null;
        try {
            current = open("/system/bin/getevent -lp");
            TouchDevice device;
            try (BufferedReader input = new BufferedReader(new InputStreamReader(current.getInputStream()))) {
                device = findDevice(input);
            } finally {
                destroyProcess(current);
                current = null;
            }
            if (stopped) return;
            if (device == null) throw new IllegalStateException();
            current = open(buildMonitorCommand(device.path));
            DisplayMetrics screen = new DisplayMetrics();
            ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(screen);
            Resources resources = context.getResources();
            int id = resources.getIdentifier("status_bar_height", "dimen", "android");
            int bar = id == 0 ? (int) (screen.density * 24f) : resources.getDimensionPixelSize(id);
            LegacyTouchDetector detector = new LegacyTouchDetector(
                    device.minX, device.maxX, device.minY, device.maxY, bar, screen.heightPixels);
            try (BufferedReader input = new BufferedReader(new InputStreamReader(current.getInputStream()))) {
                String readyLine = input.readLine();
                if (!"ANSIT_READY".equals(readyLine)) throw new IllegalStateException();
                if (!stopped) listener.ready();
                String line;
                while (!stopped && (line = input.readLine()) != null) {
                    if (detector.accept(line) && !stopped) {
                        listener.triggered();
                    }
                }
            }
            if (!stopped) listener.unavailable();
        } catch (Exception error) {
            if (!stopped) listener.unavailable();
        } finally {
            destroyProcess(current);
        }
    }

    static TouchDevice findDevice(BufferedReader input) throws IOException {
        TouchDevice device = null;
        int lines = 0;
        String line;
        while ((line = input.readLine()) != null && ++lines <= 10000) {
            Matcher header = DEVICE.matcher(line.trim());
            if (header.matches()) {
                if (device != null && device.valid()) return device;
                device = new TouchDevice(header.group(1));
            } else if (device != null) {
                if (line.contains("INPUT_PROP_DIRECT")) device.direct = true;
                if (line.contains("ABS_MT_TRACKING_ID")) device.tracking = true;
                if (line.contains("ABS_MT_SLOT")) device.slots = true;
                if (line.contains("ABS_MT_POSITION_X") || line.contains("ABS_MT_POSITION_Y")) {
                    Matcher range = RANGE.matcher(line);
                    if (range.matches()) {
                        int min = Integer.parseInt(range.group(1));
                        int max = Integer.parseInt(range.group(2));
                        if (line.contains("ABS_MT_POSITION_X")) {
                            device.minX = min;
                            device.maxX = max;
                        } else {
                            device.minY = min;
                            device.maxY = max;
                        }
                    }
                }
            }
        }
        return (device != null && device.valid()) ? device : null;
    }
}
