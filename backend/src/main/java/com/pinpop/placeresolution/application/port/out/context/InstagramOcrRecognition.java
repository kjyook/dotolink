package com.pinpop.placeresolution.application.port.out.context;

import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface InstagramOcrRecognition {
    Result recognize(byte[] bytes, Instant deadline, BooleanSupplier permitted);

    /** Authority-aware callers require an explicit implementation; never downgrade to legacy. */
    default Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted, BooleanSupplier authority) {
        return new Result(false,0,List.of());
    }

    record Point(int x, int y) {}
    record Line(String text, List<Point> polygon) {
        public Line { polygon = List.copyOf(polygon); }
        @Override public String toString() { return "OcrRecognitionLine[redacted]"; }
    }
    record Result(boolean success, int conflicts, List<Line> lines) {
        public Result { lines = List.copyOf(lines); }
        @Override public String toString() { return "OcrRecognition[redacted]"; }
    }
}
