package com.pinpop.extractionocr.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;

public interface RecognizeImageText {

    /**
     * Recognizes one encoded image. The caller retains ownership of the bytes until return.
     * The permission signal must be cheap and nonblocking, including during inference.
     */
    Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted);

    /** Authority-aware callers require an explicit implementation; never downgrade to legacy. */
    default Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted, BooleanSupplier authority) {
        return new Result(Status.CANCELLED,0,0,0,0,List.of());
    }

    enum Status {
        SUCCESS, INVALID_IMAGE, BUSY, CANCELLED, TIMED_OUT, FAILED
    }

    enum Pass {
        ORIGINAL, TOP, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT
    }

    record Point(int x, int y) {}

    record Line(String text, List<Point> polygon, Pass pass, boolean complete) {
        public Line {
            polygon = List.copyOf(polygon);
        }
    }

    record Result(Status status, int width, int height, int cropCount, int conflicts, List<Line> lines) {
        public Result {
            lines = List.copyOf(lines);
        }
    }
}
