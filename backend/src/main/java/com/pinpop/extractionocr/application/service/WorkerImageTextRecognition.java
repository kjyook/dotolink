package com.pinpop.extractionocr.application.service;

import java.time.Instant;
import java.util.function.BooleanSupplier;

import com.pinpop.extractionocr.application.port.in.RecognizeImageText;
import com.pinpop.extractionocr.application.port.out.CpuImageOcr;

public final class WorkerImageTextRecognition implements RecognizeImageText {

    private static final Pass[] PASSES = Pass.values();

    private final CpuImageOcr engine;

    public WorkerImageTextRecognition(CpuImageOcr engine) {
        this.engine = engine;
    }

    @Override
    public Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted) {
        return mapped(engine.recognize(image, deadline, permitted));
    }

    @Override
    public Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted, BooleanSupplier authority) {
        return mapped(engine.recognize(image, deadline, permitted, authority));
    }

    private static Result mapped(CpuImageOcr.Result recognized) {
        return new Result(Status.valueOf(recognized.status().name()),
                recognized.width(), recognized.height(), recognized.cropCount(), recognized.conflicts(),
                recognized.lines().stream().map(WorkerImageTextRecognition::toLine).toList());
    }

    private static Line toLine(CpuImageOcr.Line line) {
        return new Line(line.text(), line.polygon().stream().map(point -> new Point(point.x(), point.y())).toList(),
                PASSES[line.crop()], line.complete());
    }
}
