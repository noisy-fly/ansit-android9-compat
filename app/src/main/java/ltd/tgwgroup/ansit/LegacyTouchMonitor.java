package ltd.tgwgroup.ansit;

import android.content.Context;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LegacyTouchMonitor {
    private static final Pattern DEVICE = Pattern.compile("^add device \\d+: (/dev/input/event\\d+).*$");
    private static final Pattern RANGE = Pattern.compile(".*min\\s+(-?\\d+),\\s*max\\s+(-?\\d+).* ");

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
        new Thread(this::run, "ansit-touch-monitor").start();
    }

    synchronized void stop() {
        stopped = true;
        if (process != null) {
            try {
                process.getOutputStream().close();
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized Process open(String command) throws IOException {
        if (stopped) throw new IllegalStateException();
        process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
        return process;
    }

    private synchronized void release(Process finished) {
        if (process == finished) process = null;
    }

    private void run() {
        Process current = null;
        try {
            current = open("/system/bin/getevent -lp");
            TouchDevice device;
            try (BufferedReader input = new BufferedReader(new InputStreamReader(current.getInputStream()))) {
                device = findDevice(input);
            } finally {
                current.destroy();
                release(current);
            }
            if (stopped) return;
            if (device == null) throw new IllegalStateException();
            current = open("/data/adb/magisk/busybox setsid /data/adb/magisk/busybox script -q -c '/system/bin/getevent -lt "
                    + device.path
                    + "' /dev/null & child=$!; echo ANSIT_READY; read stop; kill -TERM -$child 2>/dev/null; wait $child 2>/dev/null");
            DisplayMetrics screen = new DisplayMetrics();
            ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(screen);
            Resources resources = context.getResources();
            int id = resources.getIdentifier("status_bar_height", "dimen", "android");
            int bar = id == 0 ? (int) (screen.density * 24f) : resources.getDimensionPixelSize(id);
            LegacyTouchDetector detector = new LegacyTouchDetector(
                    device.minX, device.maxX, device.minY, device.maxY, bar, screen.heightPixels);
            try (BufferedReader input = new BufferedReader(new InputStreamReader(current.getInputStream()))) {
                if (!"ANSIT_READY".equals(input.readLine())) throw new IllegalStateException();
                if (!stopped) listener.ready();
                String line;
                while (!stopped && (line = input.readLine()) != null) {
                    Log.i("AnsItCheck", "line=" + line.replaceAll("[0-9a-f]{4,}", "#"));
                    if (detector.accept(line) && !stopped) {
                        listener.triggered();
                    }
                }
            }
            if (!stopped) listener.unavailable();
        } catch (Exception error) {
            if (!stopped) listener.unavailable();
        } finally {
            if (current != null) {
                current.destroy();
                release(current);
            }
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
                    Matcher range = RANGE.matcher(line + " ");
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
