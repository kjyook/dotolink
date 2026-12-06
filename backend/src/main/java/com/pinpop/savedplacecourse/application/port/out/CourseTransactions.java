package com.pinpop.savedplacecourse.application.port.out;

import java.util.function.Supplier;

public interface CourseTransactions {
    <T> T write(Supplier<T> work);
    <T> T read(Supplier<T> work);
    final class Failure extends RuntimeException {
        public enum Kind { TEMPORARILY_UNAVAILABLE, INTERNAL }
        private final Kind kind;
        public Failure(Kind kind, Throwable cause) { super("course transaction failed", cause); this.kind = kind; }
        public Kind kind() { return kind; }
    }
}
