package com.pinpop.extraction.api;

/** HTTP-only request limits for the extraction preview endpoint. */
final class PreviewHttpContract {

	static final int REQUEST_BODY_CURRENT_CAP_BYTES = 4_096;
	static final int REQUEST_BODY_ABSOLUTE_CEILING_BYTES = 8_192;

	private PreviewHttpContract() {
	}
}
