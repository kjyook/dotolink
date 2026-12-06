package com.pinpop.extractionocr.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;

public interface CpuImageOcr extends AutoCloseable {

    Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted);

    /** Authority-aware callers require an explicit implementation; never downgrade to legacy. */
    default Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted, BooleanSupplier authority) {
        return Result.failed(Status.CANCELLED);
    }

    @Override
    void close();

    enum Status {
        SUCCESS, INVALID_IMAGE, BUSY, CANCELLED, TIMED_OUT, FAILED
    }

    record Point(int x, int y) {}

    record Line(String text, List<Point> polygon, int crop, boolean complete) {}

    record Result(Status status, int width, int height, int cropCount, int conflicts, List<Line> lines) {
        public static Result failed(Status status) {
            return new Result(status, 0, 0, 0, 0, List.of());
        }
    }
}
