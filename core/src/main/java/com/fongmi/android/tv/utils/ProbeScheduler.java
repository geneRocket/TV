package com.fongmi.android.tv.utils;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Best-effort live line measurements. Never block the submitter or use playback workers. */
public final class ProbeScheduler implements Executor, AutoCloseable {
    private static final int MAX_CONCURRENT = 20;
    private static final int MAX_PENDING = 2 * MAX_CONCURRENT;
    private final ThreadPoolExecutor workers;

    public ProbeScheduler(ThreadFactory factory) {
        workers = new ThreadPoolExecutor(MAX_CONCURRENT, MAX_CONCURRENT, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(MAX_PENDING), factory, new ThreadPoolExecutor.DiscardPolicy());
        workers.allowCoreThreadTimeOut(true);
    }

    @Override
    public void execute(Runnable task) {
        workers.execute(task);
    }

    public Group newGroup() {
        return new Group();
    }

    /** Each screen invalidates only its own queued channel, even if another screen is playing. */
    public final class Group implements AutoCloseable {
        private Batch current;
        private boolean closed;

        public synchronized Executor replace() {
            clear();
            if (closed) return task -> {};
            current = new Batch();
            return current;
        }

        public synchronized void clear() {
            if (current == null) return;
            Batch old = current;
            current = null;
            old.active = false;
            workers.getQueue().removeIf(task -> task instanceof Pending && ((Pending) task).batch == old);
        }

        @Override
        public synchronized void close() {
            closed = true;
            clear();
        }

        private final class Batch implements Executor {
            private volatile boolean active = true;

            @Override
            public void execute(Runnable task) {
                synchronized (Group.this) {
                    if (active) workers.execute(new Pending(this, task));
                }
            }
        }
    }

    private static final class Pending implements Runnable {
        private final Group.Batch batch;
        private final Runnable task;

        Pending(Group.Batch batch, Runnable task) {
            this.batch = batch;
            this.task = task;
        }

        @Override
        public void run() {
            // A worker may have dequeued this just before clear(). Already running probes
            // finish normally so changing channels does not count as a network failure.
            if (batch.active) task.run();
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
