package com.pinpop.placeresolution.bootstrap;

import java.util.Objects;
import com.pinpop.placeresolution.application.port.out.observability.ProviderUsageObserver;

import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupReasonCodes;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoPlaceLookupAdapter;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoProtocol;

/** One bootstrap-owned binding that remains fail-closed when the default credential is absent. */
final class ConfiguredKakaoPlaceLookup implements PlaceLookup {

	private final PlaceLookup delegate;

	ConfiguredKakaoPlaceLookup(
			PlaceResolutionProperties properties,
			KakaoHttpTransport transport) {
		this(properties, transport, ProviderUsageObserver.noop());
	}

	ConfiguredKakaoPlaceLookup(PlaceResolutionProperties properties, KakaoHttpTransport transport, ProviderUsageObserver observer) {
		Objects.requireNonNull(properties, "properties");
		Objects.requireNonNull(transport, "transport");
		this.delegate = properties.isKakaoConfigured()
				? new KakaoPlaceLookupAdapter(
						transport,
						KakaoProtocol.PRODUCTION_BASE_URI,
						properties.getKakao().getRestApiKey(), observer)
				: null;
	}

	@Override
	public PlaceLookupResult lookup(PlaceLookupCommand command) {
		return lookup(command, () -> { });
	}

	@Override
	public PlaceLookupResult lookup(PlaceLookupCommand command, Runnable beforeDispatch) {
		Objects.requireNonNull(command, "command");
		Objects.requireNonNull(beforeDispatch, "beforeDispatch");
		if (this.delegate == null) {
			return new PlaceLookupResult.Failed(new PlaceLookupFailure(
					PlaceLookupFailure.Reason.PROTOCOL_ERROR,
					PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR,
					false));
		}
		return this.delegate.lookup(command, beforeDispatch);
	}

	boolean configured() {
		return this.delegate != null;
	}
}
