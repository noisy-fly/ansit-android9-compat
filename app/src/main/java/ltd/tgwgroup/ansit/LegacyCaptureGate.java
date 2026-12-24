package ltd.tgwgroup.ansit;

final class LegacyCaptureGate {
    private boolean busy;
    private int generation;
    private boolean stopped;

    synchronized int begin() {
        if (busy || stopped) return 0;
        busy = true;
        return ++generation;
    }

    synchronized boolean current(int id) {
        return !stopped && busy && generation == id;
    }

    synchronized void finish(int id) {
        if (current(id)) busy = false;
    }

    synchronized void stop() {
        stopped = true;
        busy = false;
        generation++;
    }
}
