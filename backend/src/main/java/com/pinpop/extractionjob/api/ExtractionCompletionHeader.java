package com.pinpop.extractionjob.api;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;

/** One exact opt-in value; a missing header always preserves the legacy wire. */
final class ExtractionCompletionHeader {
    static final String NAME = "X-PinPop-Extraction-Completion";
    static boolean hybrid(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders(NAME));
        return values.size() == 1 && "hybrid-v1".equals(values.getFirst());
    }
    static boolean invalid(HttpServletRequest request) {
        return request.getHeader(NAME) != null && !hybrid(request);
    }
    private ExtractionCompletionHeader() { }
}
