package com.fongmi.android.tv.api.config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Return the first usable batch; remaining results go to the same generation's state owner. */
final class FirstUsable {
    static <I, O> List<O> load(ExecutorService executor, List<I> inputs, Function<I, O> fetch,
                               Predicate<O> usable, Consumer<Runnable> background, Consumer<O> append,
                               Consumer<Throwable> log) throws InterruptedException {
        ExecutorCompletionService<O> completed = new ExecutorCompletionService<>(executor);
        for (I item : inputs) completed.submit(() -> fetch.apply(item));
        List<O> batch = new ArrayList<>();
        for (int left = inputs.size() - 1; left >= 0; left--) {
            try {
                O value = completed.take().get();
                batch.add(value);
                if (!usable.test(value)) continue;
                int pending = left;
                if (pending > 0) background.accept(() -> {
                    for (int i = 0; i < pending; i++) {
                        ConfigLoadTask.check();
                        try {
                            append.accept(completed.take().get());
                        } catch (ExecutionException error) {
                            log.accept(error.getCause());
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                });
                break;
            } catch (ExecutionException error) {
                log.accept(error.getCause());
            }
        }
        return batch;
    }
}
