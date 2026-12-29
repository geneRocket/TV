package com.fongmi.android.tv.api.config;

import org.junit.Test;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class FirstUsableTest {
    @Test(timeout = 5000) public void slowFirstSourceDoesNotHoldUpUsableSite() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch release = new CountDownLatch(1);
        List<Runnable> deferred = new ArrayList<>();
        List<String> appended = new ArrayList<>();
        try {
            List<String> batch = FirstUsable.load(executor, Arrays.asList("slow", "empty", "fast"), name -> {
                if (name.equals("slow")) {
                    try { release.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
                }
                return name;
            }, name -> !name.equals("empty"), deferred::add, appended::add, e -> fail(e.toString()));
            assertEquals(Arrays.asList("empty", "fast"), batch);
            release.countDown();
            deferred.get(0).run();
            assertEquals(Collections.singletonList("slow"), appended);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
