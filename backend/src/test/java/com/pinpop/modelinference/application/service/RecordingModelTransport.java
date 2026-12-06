package com.pinpop.modelinference.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.pinpop.modelinference.application.port.out.ModelTransport;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;

/** Fake outbound transport that records every request it was asked to send. */
final class RecordingModelTransport implements ModelTransport {

	private final List<ModelTransportRequest> requests = new ArrayList<>();
	private final Function<ModelTransportRequest, ModelTransportResult> response;
    private final boolean dispatch;

	RecordingModelTransport(Function<ModelTransportRequest, ModelTransportResult> response) {
		this(response, true);
	}

    RecordingModelTransport(Function<ModelTransportRequest, ModelTransportResult> response, boolean dispatch) {
        this.response = response; this.dispatch = dispatch;
	}

	@Override
	public ModelTransportResult send(ModelTransportRequest request) {
		this.requests.add(request);
		if (dispatch) request.beforeDispatch().get();
		return this.response.apply(request);
	}

	List<ModelTransportRequest> requests() {
		return List.copyOf(this.requests);
	}
}
