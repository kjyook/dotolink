package com.pinpop.modelinference.architecture.fixtures.vocabulary.application.port.in;

/**
 * A result that imports nothing from a consumer yet restates its domain, which is exactly the
 * leak the cross-feature import ban cannot see.
 */
public record PlaceShapedResult(String placeName, String evidenceQuote) {
}
