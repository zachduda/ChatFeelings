package com.zachduda.chatfeelings.hook;

import com.zachduda.chatfeelings.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Shared error handling for hooks: a broken hook answers "no" and its first error is logged in debug mode. */
abstract class HookSupport implements PunishmentHook {
    private final AtomicBoolean reportedError = new AtomicBoolean(false);

    protected boolean safely(String action, BooleanSupplier check) {
        try {
            return check.getAsBoolean();
        } catch (RuntimeException | LinkageError err) {
            report(action, err);
            return false;
        }
    }

    protected long safelyLength(LongSupplier check) {
        try {
            return check.getAsLong();
        } catch (RuntimeException | LinkageError err) {
            report("ban length", err);
            return 0;
        }
    }

    private void report(String action, Throwable err) {
        if (reportedError.compareAndSet(false, true)) {
            Log.debug(name() + " " + action + " check failed (further errors from it are hidden):", err);
        }
    }
}
