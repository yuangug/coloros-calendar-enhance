package com.lcodexs.coursealarm;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Simulates a cold CalendarProvider that needs one free worker to receive its startup callback. */
public final class CalendarReadGateCheck {
    public static void main(String[] args) throws Exception {
        callbackCanRunDuringBurst();
        failedLeaderReleasesSlot();
        cancellationAndDeadline();
        System.out.println("CalendarReadGateCheck PASS: 24 callers, 15 provider threads, startup callback, failure and cancellation");
    }

    private static void callbackCanRunDuringBurst() throws Exception {
        CalendarReadGate gate = new CalendarReadGate(4, 30_000, 5_000);
        CountDownLatch arrived = new CountDownLatch(24), busy = new CountDownLatch(4);
        CountDownLatch ready = new CountDownLatch(1);
        AtomicInteger beforeReady = new AtomicInteger(), deferred = new AtomicInteger();
        try (var callers = Executors.newFixedThreadPool(24); var provider = Executors.newFixedThreadPool(15)) {
            List<Future<Integer>> replies = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                int id = i;
                replies.add(callers.submit(() -> {
                    AtomicBoolean first = new AtomicBoolean(true);
                    CalendarReadGate.Wave ticket = gate.enter(() -> {
                        if (first.getAndSet(false)) arrived.countDown();
                        return false;
                    });
                    boolean success = false;
                    try {
                        int response = provider.submit(() -> {
                            if (ready.getCount() != 0) beforeReady.incrementAndGet();
                            busy.countDown();
                            require(ready.await(4, TimeUnit.SECONDS), "startup callback starved");
                            return id;
                        }).get(5, TimeUnit.SECONDS);
                        success = true;
                        return response;
                    } finally {
                        if (ticket != null) deferred.addAndGet(gate.leave(ticket, success));
                    }
                }));
            }
            try {
                require(arrived.await(2, TimeUnit.SECONDS) && busy.await(2, TimeUnit.SECONDS), "missing startup reads");
                provider.submit(ready::countDown).get(1, TimeUnit.SECONDS);
                for (int i = 0; i < replies.size(); i++)
                    require(replies.get(i).get(2, TimeUnit.SECONDS) == i, "wrong result or lost query");
                require(beforeReady.get() == 4 && deferred.get() == 20, "first wave overfilled the provider");
                require(gate.enter(null) == null, "hot queries should pass immediately");
            } finally { ready.countDown(); }
        }
    }

    private static void failedLeaderReleasesSlot() throws Exception {
        CalendarReadGate gate = new CalendarReadGate(1, 30_000, 3_000);
        CalendarReadGate.Wave first = gate.enter(null);
        require(first != null && gate.enter(null) == null, "a nested read waited on itself");
        try (var other = Executors.newSingleThreadExecutor()) {
            CountDownLatch waiting = new CountDownLatch(1);
            var reply = other.submit(() -> {
                var next = gate.enter(() -> { waiting.countDown(); return false; });
                require(next != null, "an error released the entire cold queue");
                return gate.leave(next, true);
            });
            require(waiting.await(1, TimeUnit.SECONDS), "follower never started");
            gate.leave(first, false);
            require(reply.get(1, TimeUnit.SECONDS) == 1, "a failed query stranded the next caller");
        }
    }

    private static void cancellationAndDeadline() throws Exception {
        CalendarReadGate gate = new CalendarReadGate(1, 30_000, 600);
        var stuck = gate.enter(null);
        try (var other = Executors.newSingleThreadExecutor()) {
            AtomicBoolean cancelled = new AtomicBoolean();
            CountDownLatch waiting = new CountDownLatch(1);
            var follower = other.submit(() -> gate.enter(() -> { waiting.countDown(); return cancelled.get(); }));
            require(waiting.await(1, TimeUnit.SECONDS), "no pending follower");
            cancelled.set(true);
            require(follower.get(350, TimeUnit.MILLISECONDS) == null, "caller cancellation ignored");
            require(other.submit(() -> gate.enter(null)).get(2, TimeUnit.SECONDS) == null, "wait was not bounded");
            gate.leave(stuck, true);
            require(gate.enter(null) == null, "late provider return reopened the gate");
        }
    }

    private static void require(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
