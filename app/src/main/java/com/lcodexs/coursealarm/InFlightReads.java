package com.lcodexs.coursealarm;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Shares pending acquisition only. Completed values are never retained for a later caller. */
final class InFlightReads<K, V> {
    private final Object lock = new Object();
    private final Map<K, Flight> pending = new HashMap<>();
    private final Executor reader, canceller;

    private final class Flight {
        final FutureTask<V> task;
        final Runnable cancel;
        int waiters;

        Flight(K key, Callable<V> query, Runnable cancel) {
            this.cancel = cancel;
            task = new FutureTask<>(() -> {
                try { return query.call(); }
                finally {
                    synchronized (lock) { if (pending.get(key) == this) pending.remove(key); }
                }
            });
        }
    }

    InFlightReads(Executor reader, Executor canceller) { this.reader = reader; this.canceller = canceller; }

    V read(K key, Callable<V> query, Runnable cancelQuery, BooleanSupplier callerCancelled) throws Exception {
        return read(key, query, cancelQuery, callerCancelled, 24_000L);
    }

    V read(K key, Callable<V> query, Runnable cancelQuery, BooleanSupplier callerCancelled,
           long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        if (callerCancelled.getAsBoolean()) throw new CancellationException();
        Flight flight;
        synchronized (lock) {
            flight = pending.get(key);
            if (flight == null) {
                flight = new Flight(key, query, cancelQuery);
                pending.put(key, flight);
                try { reader.execute(flight.task); }
                catch (RuntimeException rejected) { pending.remove(key); throw rejected; }
            }
            flight.waiters++;
        }
        try {
            for (;;) {
                if (callerCancelled.getAsBoolean()) throw new CancellationException();
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new TimeoutException("日历存储响应超时");
                try {
                    V value = flight.task.get(Math.min(left, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                    if (callerCancelled.getAsBoolean()) throw new CancellationException();
                    return value;
                } catch (TimeoutException waiting) {
                    // Each caller can leave independently without replacing another's cancel listener.
                } catch (ExecutionException failed) {
                    Throwable cause = failed.getCause();
                    if (cause instanceof Exception) throw (Exception) cause;
                    if (cause instanceof Error) throw (Error) cause;
                    throw new IllegalStateException(cause);
                }
            }
        } finally {
            boolean cancel;
            synchronized (lock) {
                cancel = --flight.waiters == 0 && !flight.task.isDone();
                if (cancel && pending.get(key) == flight) pending.remove(key);
            }
            if (cancel && flight.task.cancel(false)) {
                // A queued task never reached the provider. Drop it without queuing a remote
                // cancellation behind one that might itself be blocked.
                if (!(reader instanceof ThreadPoolExecutor pool && pool.remove(flight.task))) {
                    // A remote CancellationSignal.cancel() may block in Binder; never block the waiter.
                    canceller.execute(flight.cancel);
                }
            }
        }
    }

    /** Existing waiters retain their original read; requests after a write must start fresh. */
    void invalidate() { synchronized (lock) { pending.clear(); } }
}
