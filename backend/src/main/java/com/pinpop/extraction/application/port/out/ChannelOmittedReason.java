package com.pinpop.extraction.application.port.out;

/**
 * Omission reason for a coverage channel. The caption channel may only use
 * {@link #CAPTION_NOT_FOUND}; body and visible-text channels may only use
 * {@link #NOT_REQUESTED_BY_SCOPE}.
 */
public enum ChannelOmittedReason {
	CAPTION_NOT_FOUND,
	NOT_REQUESTED_BY_SCOPE
}
