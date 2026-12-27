package com.derech.app;

import java.util.concurrent.Callable;

/** Runs the parts of a search one after the other, since a web worker has a single thread. */
final class Background {
    static final class Result<T> {
        private T value;
        private RuntimeException failure;

        boolean isDone() {
            return true;
        }

        T get() {
            if (failure != null) {
                throw failure;
            }
            return value;
        }
    }

    static <T> Result<T> submit(Callable<T> task) {
        Result<T> result = new Result<>();
        try {
            result.value = task.call();
        } catch (RuntimeException e) {
            result.failure = e;
        } catch (Exception e) {
            result.failure = new IllegalStateException(e);
        }
        return result;
    }
}
