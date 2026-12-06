package com.pinpop.placeresolution.api;

import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.placeresolution.application.port.in.ValidatePlaceResolutionUrlUseCase;

final class PlaceResolutionRequestDecoderFixture {

	private PlaceResolutionRequestDecoderFixture() { }

	static PlaceResolutionRequestDecoder decoder() {
		return new PlaceResolutionRequestDecoder(
				new PlaceResolutionRequestBodyReader(),
				rawUrl -> switch (InstagramUrlValidation.validate(rawUrl)) {
					case InstagramUrlValidation.Valid valid ->
							new ValidatePlaceResolutionUrlUseCase.Accepted(
									valid.url().normalizedUrl());
					case InstagramUrlValidation.Invalid invalid ->
							new ValidatePlaceResolutionUrlUseCase.Rejected(
									ValidatePlaceResolutionUrlUseCase.Failure.valueOf(
											invalid.failure().name()));
				});
	}
}
