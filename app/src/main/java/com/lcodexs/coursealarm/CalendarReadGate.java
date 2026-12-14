package com.lcodexs.coursealarm;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Limit only the first burst against a possibly cold provider. Never hold the monitor across IPC. */
final class CalendarReadGate {
    private final int limit;
    private final long idleNs, budgetNs;
    private final ThreadLocal<Boolean> inside = new ThreadLocal<>();
    private long lastRequest;
    private Wave current;

    static final class Wave {
        final long start = System.nanoTime();
        int active, deferred;
    }

    CalendarReadGate(int limit, long idleMs, long budgetMs) {
        this.limit = limit;
        idleNs = TimeUnit.MILLISECONDS.toNanos(idleMs);
        budgetNs = TimeUnit.MILLISECONDS.toNanos(budgetMs);
        lastRequest = System.nanoTime() - idleNs;
    }

    /** A null ticket means call the original method immediately, including on interruption. */
    synchronized Wave enter(BooleanSupplier cancelled) {
        if (inside.get() != null) return null;
        long now = System.nanoTime();
        if (now - lastRequest >= idleNs) current = new Wave();
        lastRequest = now;
        Wave wave = current;
        if (wave == null) return null;
        boolean counted = false;
        while (wave == current) {
            long remaining = budgetNs - (System.nanoTime() - wave.start);
            if (remaining <= 0) {
                current = null;
                notifyAll();
                return null;
            }
            if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean()))
                return null;
            if (wave.active < limit) {
                wave.active++;
                inside.set(true);
                return wave;
            }
            if (!counted) { wave.deferred++; counted = true; }
            try {
                // Do not install or replace the caller's cancellation listener.
                TimeUnit.NANOSECONDS.timedWait(this, cancelled == null ? remaining
                        : Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    synchronized int leave(Wave wave, boolean ready) {
        inside.remove();
        wave.active--;
        if (current != wave) return 0;
        if (ready) current = null;
        notifyAll();
        return ready ? wave.deferred : 0;
    }
}
