package com.pinpop.savedplacecourse.api;

import com.pinpop.savedplacecourse.application.port.in.HttpOutcome;
import org.springframework.http.ResponseEntity;

/** Carries an observation beside unchanged wire bytes; consumed only for MVC's selected response. */
public final class HttpOutcomeResponse<T> extends ResponseEntity<T> implements HttpOutcome {
    private final Result result;

    private HttpOutcomeResponse(ResponseEntity<T> response, Result result) {
        super(response.getBody(), response.getHeaders(), response.getStatusCode());
        this.result = result;
    }

    public static <T> ResponseEntity<T> of(ResponseEntity<T> response, Result result) {
        return new HttpOutcomeResponse<>(response, result);
    }

    @Override public Result httpOutcome() { return result; }
}
