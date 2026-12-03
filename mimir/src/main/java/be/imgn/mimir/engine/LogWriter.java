package be.imgn.mimir.engine;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.wal.FileWal;

/**
 * The thread that gets the log to disk when commits do not wait for it ({@code Durability.ASYNC}): every so often it
 * writes and forces what has been appended since it last did.
 *
 * <p>If it fails, the log remembers the failure and refuses further work, as after any failed write.
 */
final class LogWriter implements Runnable {

    private static final long INTERVAL_MILLIS = 100;
    private static final long NANOS_PER_MILLI = 1_000_000;

    private final FileWal wal;
    private final Thread thread;
    private boolean stopped;

    private LogWriter(FileWal wal) {
        this.wal = wal;
        this.thread = new Thread(this, "mimir-log-writer");
        this.thread.setDaemon(true);
    }

    /** Starts a writer for a log. */
    static LogWriter start(FileWal wal) {
        LogWriter writer = new LogWriter(wal);
        writer.thread.start();
        return writer;
    }

    @Override
    public void run() {
        try {
            while (pause()) {
                long end = wal.end();
                if (wal.forced() < end) {
                    wal.force(end);
                }
            }
        } catch (MimirException e) {
            synchronized (this) {
                stopped = true;
            }
        }
    }

    /** Waits for the next round; returns false when the writer was stopped. */
    private synchronized boolean pause() {
        long deadline = System.nanoTime() + INTERVAL_MILLIS * NANOS_PER_MILLI;
        long left = INTERVAL_MILLIS;
        try {
            while (!stopped && left > 0) {
                wait(left);
                left = (deadline - System.nanoTime()) / NANOS_PER_MILLI;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stopped = true;
        }
        return !stopped;
    }

    /** Stops the writer and waits for it to end. What it has not written stays for the caller to deal with. */
    void stop() {
        synchronized (this) {
            stopped = true;
            notifyAll();
        }
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
