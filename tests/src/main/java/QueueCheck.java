import de.lovinoes.velocitynetworkchat.SenderQueue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A player's messages must come out in the order they went in, whatever each one waits on. */
public final class QueueCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        slowFirstMessageDoesNotGetOvertaken();
        idleMessageRunsImmediately();
        aFailureDoesNotBlockTheRest();
        playersDoNotWaitOnEachOther();
        manyConcurrentSubmissionsKeepOrder();

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** "look [item]" waits on a backend; "nice right?" must still arrive second. */
    private static void slowFirstMessageDoesNotGetOvertaken() throws Exception {
        SenderQueue queue = new SenderQueue();
        UUID player = UUID.randomUUID();
        List<String> delivered = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> backend = new CompletableFuture<>();

        queue.submit(player, () -> backend.thenRun(() -> delivered.add("look [item]")));
        queue.submit(player, () -> {
            delivered.add("nice right?");
            return CompletableFuture.completedFuture(null);
        });

        expect("the second message waits for the first", delivered, List.of());
        backend.complete(null);
        waitFor(() -> delivered.size() == 2);
        expect("messages arrive in the order sent", delivered, List.of("look [item]", "nice right?"));
    }

    /** With nothing pending, a message runs on the spot, exactly as before this existed. */
    private static void idleMessageRunsImmediately() {
        SenderQueue queue = new SenderQueue();
        UUID player = UUID.randomUUID();
        List<String> delivered = new CopyOnWriteArrayList<>();
        queue.submit(player, () -> {
            delivered.add("hi");
            return CompletableFuture.completedFuture(null);
        });
        expect("an idle player's message runs synchronously", delivered, List.of("hi"));
    }

    private static void aFailureDoesNotBlockTheRest() throws Exception {
        SenderQueue queue = new SenderQueue();
        UUID player = UUID.randomUUID();
        List<String> delivered = new CopyOnWriteArrayList<>();

        queue.submit(player, () -> {
            throw new IllegalStateException("thrown while building the message");
        });
        queue.submit(player, () -> CompletableFuture.failedFuture(new IllegalStateException("failed later")));
        queue.submit(player, () -> null);
        queue.submit(player, () -> {
            delivered.add("still delivered");
            return CompletableFuture.completedFuture(null);
        });

        waitFor(() -> delivered.size() == 1);
        expect("a throwing, a failing and a null step do not hold up the next", delivered, List.of("still delivered"));
    }

    private static void playersDoNotWaitOnEachOther() throws Exception {
        SenderQueue queue = new SenderQueue();
        List<String> delivered = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> neverAnswered = new CompletableFuture<>();

        queue.submit(UUID.randomUUID(), () -> neverAnswered.thenRun(() -> delivered.add("stuck")));
        queue.submit(UUID.randomUUID(), () -> {
            delivered.add("someone else");
            return CompletableFuture.completedFuture(null);
        });
        expect("one player's pending message does not delay another's", delivered, List.of("someone else"));
        neverAnswered.complete(null);
    }

    /** Messages submitted from many threads at once still come out one by one, in submission order. */
    private static void manyConcurrentSubmissionsKeepOrder() throws Exception {
        SenderQueue queue = new SenderQueue();
        UUID player = UUID.randomUUID();
        List<Integer> delivered = new CopyOnWriteArrayList<>();
        List<Integer> submitted = new CopyOnWriteArrayList<>();
        int count = 2_000;
        CountDownLatch done = new CountDownLatch(count);
        Object lock = new Object();

        Thread[] threads = new Thread[8];
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                while (true) {
                    int index;
                    // Numbering and submitting under one lock pins down the submission order, so the
                    // check below can compare against it exactly.
                    synchronized (lock) {
                        index = next.getAndIncrement();
                        if (index >= count) {
                            return;
                        }
                        submitted.add(index);
                        int value = index;
                        queue.submit(player, () -> CompletableFuture.runAsync(() -> {
                            delivered.add(value);
                            done.countDown();
                        }));
                    }
                }
            });
            threads[t].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        if (!done.await(30, TimeUnit.SECONDS)) {
            fail("not every message was delivered: " + delivered.size() + " of " + count);
            return;
        }
        expect("2000 messages from 8 threads keep their order", delivered, submitted);
    }

    private interface Condition {
        boolean met();
    }

    private static void waitFor(Condition condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.met() && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            fail(what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private QueueCheck() {
    }
}
