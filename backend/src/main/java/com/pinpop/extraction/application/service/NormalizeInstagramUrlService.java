package com.pinpop.extraction.application.service;

import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;

/** Reuses the canonical v2 grammar behind a framework-independent application boundary. */
public final class NormalizeInstagramUrlService implements NormalizeInstagramUrlUseCase {

	@Override
	public Result normalize(String rawUrl) {
		return switch (InstagramUrlValidation.validate(rawUrl)) {
			case InstagramUrlValidation.Valid valid -> new Accepted(valid.url());
			case InstagramUrlValidation.Invalid invalid -> new Rejected(invalid.failure());
		};
	}
}
