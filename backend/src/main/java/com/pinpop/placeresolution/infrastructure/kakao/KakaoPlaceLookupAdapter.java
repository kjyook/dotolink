package com.pinpop.placeresolution.infrastructure.kakao;

import java.io.EOFException;
import java.io.IOException;
import com.pinpop.placeresolution.application.port.out.observability.ProviderUsageObserver;
import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.ProtocolException;
import java.net.SocketException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.net.ssl.SSLException;

import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery.Document;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery.InvalidPlaceUrlDocument;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery.MalformedDocument;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery.ReadyDocument;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupReasonCodes;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Plain, non-registering Kakao Local keyword adapter. One invocation performs at most one GET. */
public final class KakaoPlaceLookupAdapter implements PlaceLookup {

	private static final String PROVIDER_CODE = "KAKAO";

	private final KakaoHttpTransport transport;
	private final URI baseUri;
	private final String apiKey;
	private final ProviderUsageObserver usageObserver;
	private final ObjectMapper objectMapper = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
		.build();

	public KakaoPlaceLookupAdapter(KakaoHttpTransport transport, URI baseUri, String apiKey) {
		this(transport, baseUri, apiKey, ProviderUsageObserver.noop());
	}

	public KakaoPlaceLookupAdapter(KakaoHttpTransport transport, URI baseUri, String apiKey, ProviderUsageObserver observer) {
		this.usageObserver = ProviderUsageObserver.safe(observer);
		this.transport = Objects.requireNonNull(transport, "transport");
		this.baseUri = KakaoProtocol.allowedBaseUri(baseUri);
		if (this.baseUri == null) {
			throw new IllegalArgumentException(
					"Kakao base URI must be production or an explicit loopback test origin");
		}
		this.apiKey = KakaoProtocol.requireCredential(apiKey);
		this.usageObserver.activate("keyword_search", "none");
		this.usageObserver.activate("address_search", "none");
	}

	@Override
	public PlaceLookupResult lookup(PlaceLookupCommand command) {
		return lookup(command, () -> { });
	}

	@Override
	public PlaceLookupResult lookup(PlaceLookupCommand command, Runnable beforeDispatch) {
		Objects.requireNonNull(command, "command");
		Objects.requireNonNull(beforeDispatch, "beforeDispatch");
		if (PlaceLookupContract.utf8Length(command.query())
				> command.maximumQueryBytes()) {
			return new PlaceLookupResult.QueryRejected();
		}
		if (command.cancellation().isCancelled() || Thread.currentThread().isInterrupted()) {
			return failed(
					PlaceLookupFailure.Reason.CANCELLED,
					PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
					true);
		}
		long now = command.nanoTime().getAsLong();
		long callDeadline = command.hasDecisionDeadline()
				? Math.min(
						saturatedAdd(now, PlaceLookupCommand.CALL_DEADLINE.toNanos()),
						saturatedSubtract(
								command.decisionDeadlineNanos(),
								PlaceLookupCommand.TERMINALIZATION_RESERVE
										.toNanos()))
				: Math.min(
						saturatedAdd(now, PlaceLookupCommand.CALL_DEADLINE.toNanos()),
						saturatedAdd(now, command.remainingRequestBudget().toNanos()));
		long remaining = callDeadline - now;
		if (remaining <= 0) {
			return failed(
					PlaceLookupFailure.Reason.TIMED_OUT,
					PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
					true);
		}

		HttpRequest request = HttpRequest.newBuilder(
				(command.kind() == PlaceLookupCommand.Kind.ADDRESS || command.kind() == PlaceLookupCommand.Kind.MAP_ADDRESS)
                        ? KakaoProtocol.addressEndpoint(this.baseUri, command.query(),command.kind()==PlaceLookupCommand.Kind.MAP_ADDRESS)
                        : KakaoProtocol.keywordEndpoint(this.baseUri, command.query()))
			.timeout(Duration.ofNanos(remaining))
			.header("Accept", "application/json")
			.header("Authorization", "KakaoAK " + this.apiKey)
			.GET()
			.build();
		beforeDispatch.run();
		ProviderUsageObserver.Call observation = this.usageObserver.open(
				(command.kind() == PlaceLookupCommand.Kind.ADDRESS || command.kind() == PlaceLookupCommand.Kind.MAP_ADDRESS)
				? "address_search" : "keyword_search", "none");
		String observedOutcome = "transport_error";
		try {
		KakaoBoundedResponse response;
		try {
			observation.dispatched();
			response = observedSend(
					request,
					KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
					callDeadline,
					command);
		}
		catch (HttpTimeoutException exception) {
			observedOutcome = "timeout";
			return failed(
					PlaceLookupFailure.Reason.TIMED_OUT,
					PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
					true);
		}
		catch (InterruptedException exception) {
			observedOutcome = "cancelled";
			Thread.currentThread().interrupt();
			return failed(
					PlaceLookupFailure.Reason.CANCELLED,
					PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
					true);
		}
		catch (KakaoResponseTooLargeException overflow) {
            observedOutcome = "invalid_response";
            return command.kind()==PlaceLookupCommand.Kind.MAP_KEYWORD||command.kind()==PlaceLookupCommand.Kind.MAP_ADDRESS
                ?new PlaceLookupResult.TooLarge():protocolFailure();
        }
        catch (KakaoTransportProtocolException exception) {
			observedOutcome = "invalid_response";
			return protocolFailure();
		}
		catch (IOException exception) {
			return retryableNetworkFailure(exception)
					? failed(
							PlaceLookupFailure.Reason.TRANSPORT_FAILED,
							PlaceLookupReasonCodes.KAKAO_UPSTREAM_UNAVAILABLE,
							true)
					: protocolFailure();
		}
		catch (RuntimeException exception) {
			/* An adapter transport is an untrusted seam; its unknown failure is protocol-level. */
			return protocolFailure();
		}
		if (!response.isSuccess()) {
			observedOutcome = "http_error";
			return statusFailure(response.statusCode());
		}
		/*
		 * Provider-controlled malformed data returns null or a staged document rejection. Any
		 * RuntimeException beyond this point is therefore a programmer invariant violation and
		 * intentionally remains visible instead of being mislabeled as an upstream failure.
		 */
        PlaceLookupResult delivery = (command.kind() == PlaceLookupCommand.Kind.ADDRESS || command.kind() == PlaceLookupCommand.Kind.MAP_ADDRESS)
                ? parseAddresses(response.body(),command.kind()==PlaceLookupCommand.Kind.MAP_ADDRESS) : keywordResult(response.body(),command.kind()==PlaceLookupCommand.Kind.MAP_KEYWORD);
		if (callDeadline - command.nanoTime().getAsLong() <= 0) {
			observedOutcome = "timeout";
			return failed(
					PlaceLookupFailure.Reason.TIMED_OUT,
					PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
					true);
		}
		observedOutcome = delivery instanceof PlaceLookupResult.Delivered || delivery instanceof PlaceLookupResult.AddressDelivered ? "success" : "invalid_response";
		return delivery;
		} finally {
			observation.result(observedOutcome);
			observation.usage(java.util.Map.of("request", BigDecimal.ONE), true, null, null);
		}
	}

	private KakaoBoundedResponse observedSend(HttpRequest request, int capBytes, long deadline,
			PlaceLookupCommand command) throws IOException, InterruptedException,
			KakaoResponseTooLargeException, KakaoTransportProtocolException {
		long started = System.nanoTime();
		String outcome = "unknown";
		try {
			KakaoBoundedResponse response = this.transport.send(request, capBytes, deadline, command.nanoTime());
			outcome = response.isSuccess() ? "succeeded" : response.statusCode() == 429 ? "rate_limited" : "failed";
			return response;
		} catch (HttpTimeoutException timeout) {
			outcome = "timed_out";
			throw timeout;
		} finally {
			try {
				io.micrometer.core.instrument.Metrics.timer("pinpop.provider.http", "provider", "kakao",
						"operation", (command.kind() == PlaceLookupCommand.Kind.ADDRESS || command.kind() == PlaceLookupCommand.Kind.MAP_ADDRESS) ? "address" : "keyword",
						"outcome", outcome).record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
			} catch (RuntimeException ignored) { /* Metrics never change transport outcomes. */ }
		}
	}

    private PlaceLookupResult keywordResult(byte[] body,boolean map) {
        var delivery = parseDelivery(body);
        if(delivery==null)return protocolFailure();
        if(map)for(var document:delivery.documents()) {
            if(document instanceof PlaceLookupDelivery.ReadyDocument ready &&
                (!mapCoordinate(ready.observation().longitude())||!mapCoordinate(ready.observation().latitude())))return protocolFailure();
        }
        return new PlaceLookupResult.Delivered(delivery);
    }
    private PlaceLookupResult parseAddresses(byte[] body,boolean map) {
        JsonNode root = parseSingle(body);
        if (root == null || !root.isObject()) return protocolFailure();
        JsonNode meta = root.get("meta"), documents = root.get("documents");
        if (meta == null || !meta.isObject() || !meta.has("is_end") || !meta.get("is_end").isBoolean()
                || documents == null || !documents.isArray() || documents.size() > (map?3:5)) return protocolFailure();
        List<PlaceLookupResult.AddressLocation> locations = new ArrayList<>();
        int rank=0;
        for (JsonNode doc : documents) {
            rank++;
            if (!doc.isObject()) {if(map)return protocolFailure();continue;}
            JsonNode road = doc.get("road_address"), lot = doc.get("address");
            String address = addressText(road);
            if (address == null) address = addressText(lot);
            String x = requiredText(doc, "x"), y = requiredText(doc, "y");
            if (address == null || x == null || y == null || x.length() > 64 || y.length() > 64) {if(map)return protocolFailure();continue;}
            BigDecimal longitude = coordinate(x, -180, 180), latitude = coordinate(y, -90, 90);
            if (longitude == null || latitude == null || map&&(!mapCoordinate(longitude)||!mapCoordinate(latitude))) {if(map)return protocolFailure();continue;}
            String building=road!=null&&road.isObject()?optionalText(road,"building_name"):null;
            if(map){
                try { PlaceLookupContract.requireWellFormedUnicode(address,"map address");
                    if(building!=null)PlaceLookupContract.requireWellFormedUnicode(building,"map building"); }
                catch(IllegalArgumentException malformed){return protocolFailure();}
                if(building!=null&&(PlaceLookupContract.utf8Length(building)>1024||building.codePoints().anyMatch(Character::isISOControl)))return protocolFailure();
            }
            if(map&&road!=null&&road.isObject()&&road.has("building_name")&&!road.get("building_name").isNull()&&!road.get("building_name").isString())return protocolFailure();
            try {
                locations.add(new PlaceLookupResult.AddressLocation(address,
                    longitude.setScale(15, java.math.RoundingMode.UNNECESSARY).toPlainString(),
                    latitude.setScale(15, java.math.RoundingMode.UNNECESSARY).toPlainString(),
                    building,rank));
            } catch (ArithmeticException malformed) { if(map)return protocolFailure(); /* Legacy filtering remains unchanged. */ }
        }
        return new PlaceLookupResult.AddressDelivered(locations);
    }
    private static boolean mapCoordinate(BigDecimal value) {
        if(value==null||value.precision()>64)return false;
        // Reject compact negative exponents before setScale can allocate a huge power of ten.
        return value.signum()==0 || value.stripTrailingZeros().scale()<=15;
    }
    private static String addressText(JsonNode object) {
        if (object == null || !object.isObject()) return null;
        String value = requiredText(object, "address_name");
        if (value == null || value.codePoints().anyMatch(Character::isISOControl)) return null;
        value = value.strip();
        return PlaceLookupContract.utf8Length(value) <= 1024 ? value : null;
    }
	private PlaceLookupDelivery parseDelivery(byte[] body) {
		JsonNode root = parseSingle(body);
		if (root == null || !root.isObject()) {
			return null;
		}
		JsonNode meta = root.get("meta");
		JsonNode isEnd = meta == null || !meta.isObject() ? null : meta.get("is_end");
		JsonNode documents = root.get("documents");
		if (isEnd == null || !isEnd.isBoolean()
				|| documents == null || !documents.isArray()
				|| documents.size() > PlaceLookupContract.MAX_DOCUMENTS) {
			return null;
		}
		List<Document> mapped = new ArrayList<>(documents.size());
		for (int index = 0; index < documents.size(); index++) {
			mapped.add(mapDocument(documents.get(index), index + 1));
		}
		return new PlaceLookupDelivery(mapped, !isEnd.booleanValue());
	}

	private Document mapDocument(JsonNode document, int providerRank) {
		if (document == null || !document.isObject()) {
			return new MalformedDocument(providerRank);
		}
		String providerPlaceId = requiredText(document, "id");
		String placeName = requiredText(document, "place_name");
		String rawLongitude = requiredText(document, "x");
		String rawLatitude = requiredText(document, "y");
		String rawPlaceUrl = requiredText(document, "place_url");
		String categoryName = optionalText(document, "category_name");
		String categoryGroupCode = optionalText(document, "category_group_code");
		String categoryGroupName = optionalText(document, "category_group_name");
		String phone = optionalText(document, "phone");
		String addressName = optionalText(document, "address_name");
		String roadAddressName = optionalText(document, "road_address_name");
		if (providerPlaceId == null
				|| placeName == null
				|| rawLongitude == null
				|| rawLatitude == null
				|| rawPlaceUrl == null
				|| hasInvalidOptional(document, "category_name")
				|| hasInvalidOptional(document, "category_group_code")
				|| hasInvalidOptional(document, "category_group_name")
				|| hasInvalidOptional(document, "phone")
				|| hasInvalidOptional(document, "address_name")
				|| hasInvalidOptional(document, "road_address_name")
				|| addressName == null && roadAddressName == null) {
			return new MalformedDocument(providerRank);
		}

		BigDecimal longitude = coordinate(rawLongitude, -180, 180);
		BigDecimal latitude = coordinate(rawLatitude, -90, 90);
		try {
			PlaceLookupContract.requireProviderPlaceId(providerPlaceId);
		}
		catch (IllegalArgumentException exception) {
			return new MalformedDocument(providerRank);
		}
		if (longitude == null || latitude == null) {
			return new MalformedDocument(providerRank);
		}

		URI canonicalPlaceUrl = KakaoProtocol.canonicalPlaceUrl(rawPlaceUrl, providerPlaceId);
		if (canonicalPlaceUrl == null) {
			return new InvalidPlaceUrlDocument(providerRank, providerPlaceId);
		}
		try {
			return new ReadyDocument(new PlaceObservation(
					PROVIDER_CODE,
					providerPlaceId,
					placeName,
					categoryName,
					categoryGroupCode,
					categoryGroupName,
					phone,
					addressName,
					roadAddressName,
					longitude,
					latitude,
					canonicalPlaceUrl,
					providerRank));
		}
		catch (IllegalArgumentException exception) {
			return new MalformedDocument(providerRank);
		}
	}

	private JsonNode parseSingle(byte[] bytes) {
		try (JsonParser parser = this.objectMapper.createParser(bytes)) {
			if (parser.nextToken() == null) {
				return null;
			}
			JsonNode root = this.objectMapper.readTree(parser);
			return parser.nextToken() == null ? root : null;
		}
		catch (JacksonException exception) {
			return null;
		}
	}

	private static String requiredText(JsonNode object, String field) {
		JsonNode value = object.get(field);
		return value != null
				&& value.isString()
				&& !value.stringValue().isBlank()
				&& PlaceLookupContract.isWellFormedUnicode(value.stringValue())
				? value.stringValue()
				: null;
	}

	/** Missing, JSON null and blank optional strings all normalize to Java null. */
	private static String optionalText(JsonNode object, String field) {
		JsonNode value = object.get(field);
		return value == null || value.isNull() || value.isString() && value.stringValue().isBlank()
				? null
				: value.isString() ? value.stringValue() : null;
	}

	private static boolean hasInvalidOptional(JsonNode object, String field) {
		JsonNode value = object.get(field);
		return value != null
				&& !value.isNull()
				&& (!value.isString()
						|| !PlaceLookupContract.isWellFormedUnicode(value.stringValue()));
	}

	private static BigDecimal coordinate(String raw, int minimum, int maximum) {
		try {
			BigDecimal value = new BigDecimal(raw);
			return value.compareTo(BigDecimal.valueOf(minimum)) < 0
					|| value.compareTo(BigDecimal.valueOf(maximum)) > 0
					? null
					: value;
		}
		catch (NumberFormatException exception) {
			return null;
		}
	}

	private static PlaceLookupResult statusFailure(int statusCode) {
		if (statusCode == 408 || statusCode == 504) {
			return failed(
					PlaceLookupFailure.Reason.TIMED_OUT,
					PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
					true);
		}
		if (statusCode == 429) {
			return failed(
					PlaceLookupFailure.Reason.RATE_LIMITED,
					PlaceLookupReasonCodes.KAKAO_RATE_LIMITED,
					true);
		}
		if (statusCode == 500 || statusCode == 502 || statusCode == 503) {
			return failed(
					PlaceLookupFailure.Reason.TRANSPORT_FAILED,
					PlaceLookupReasonCodes.KAKAO_UPSTREAM_UNAVAILABLE,
					true);
		}
		return protocolFailure();
	}

	private static PlaceLookupResult protocolFailure() {
		return failed(
				PlaceLookupFailure.Reason.PROTOCOL_ERROR,
				PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR,
				false);
	}

	private static PlaceLookupResult failed(
			PlaceLookupFailure.Reason reason, String reasonCode, boolean retryable) {
		return new PlaceLookupResult.Failed(
				new PlaceLookupFailure(reason, reasonCode, retryable));
	}

	/** Only the explicitly transient network families are retryable; unknown I/O fails closed. */
	private static boolean retryableNetworkFailure(IOException exception) {
		if (hasCause(exception, SSLException.class)
				|| hasCause(exception, CertificateException.class)
				|| hasCause(exception, ProtocolException.class)
				|| hasCause(exception, InterruptedIOException.class)) {
			return false;
		}
		return hasCause(exception, ConnectException.class)
				|| hasCause(exception, UnknownHostException.class)
				|| hasCause(exception, SocketException.class)
				|| hasCause(exception, EOFException.class);
	}

	private static boolean hasCause(Throwable failure, Class<? extends Throwable> expected) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			if (expected.isInstance(current)) {
				return true;
			}
			if (current.getCause() == current) {
				break;
			}
		}
		return false;
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException exception) {
			return Long.MAX_VALUE;
		}
	}

	private static long saturatedSubtract(long left, long right) {
		try {
			return Math.subtractExact(left, right);
		}
		catch (ArithmeticException exception) {
			return Long.MIN_VALUE;
		}
	}
}
