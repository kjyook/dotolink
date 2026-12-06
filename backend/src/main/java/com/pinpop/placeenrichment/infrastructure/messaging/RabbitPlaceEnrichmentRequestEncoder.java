package com.pinpop.placeenrichment.infrastructure.messaging;

import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Canonical publisher-side JSON encoder with a closed, identifier-only root. */
final class RabbitPlaceEnrichmentRequestEncoder {

	private static final int MAX_BODY_BYTES = 1_024;

	private final ObjectMapper mapper = JsonMapper.builder().build();

	byte[] encode(PublishRequest request) {
		ObjectNode root = this.mapper.createObjectNode();
        boolean shared="shared-place-enrichment.v1".equals(request.profile());
        boolean neutral=shared||"naver-direct-enrichment.v1".equals(request.profile());
		root.put("schemaVersion", shared?"shared-place-enrichment-job.v1":neutral?"place-enrichment-request.v2":"place-enrichment-request.v1");
		root.put("jobId", request.jobId().toString());
        if(neutral)root.put("profile",request.profile());
        else {root.put("provider", "KAKAO");root.put("providerPlaceId", request.providerPlaceId());}
		root.put("requestedAt", request.requestedAt().toString());
		byte[] body = this.mapper.writeValueAsBytes(root);
		if (body.length > MAX_BODY_BYTES) {
			throw new IllegalArgumentException("place enrichment request exceeds wire limit");
		}
		return body;
	}
}
