package com.pinpop.extractionjob.domain;

public enum ExtractionProgressStage {
    COLLECTING_SOURCE, ORGANIZING_PLACES, CHECKING_LOCATIONS;

    public static String project(ExtractionJobStatus status, ExtractionProgressStage checkpoint) {
        return switch (status) {
            case QUEUED -> "QUEUED";
            case PROCESSING -> checkpoint == null ? "UNKNOWN" : checkpoint.name();
            case READY -> "COMPLETE";
            case NO_CANDIDATE, FAILED, EXPIRED -> "TERMINAL";
        };
    }
}
