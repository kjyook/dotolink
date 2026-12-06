package com.pinpop.placeresolution.livecalibration;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.Objects;

import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.infrastructure.gemini.GeminiBoundedResponse;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocolException;
import com.pinpop.modelinference.infrastructure.gemini.GeminiResponseTooLargeException;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoResponseTooLargeException;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoTransportProtocolException;

/** Provider-payload-blind timing wrappers around the production HTTP transport seams. */
final class LiveCalibrationTimedTransports {

	private LiveCalibrationTimedTransports() {
	}

	static GeminiHttpTransport gemini(
			GeminiHttpTransport delegate,
			LiveCalibrationRunState state) {
		Objects.requireNonNull(delegate, "delegate");
		Objects.requireNonNull(state, "state");
		return new GeminiHttpTransport() {
			@Override
			public GeminiBoundedResponse send(HttpRequest request, int capBytes)
					throws IOException, InterruptedException, GeminiResponseTooLargeException,
					GeminiProtocolException {
				LiveCalibrationRunState.Dispatch dispatch = state.beforeGemini();
				boolean succeeded = false;
				try {
					GeminiBoundedResponse response = delegate.send(request, capBytes);
					succeeded = true;
					return response;
				}
				finally {
					state.after(dispatch, succeeded);
				}
			}

			@Override
			public void close() {
				delegate.close();
			}
		};
	}

	static KakaoHttpTransport kakao(
			KakaoHttpTransport delegate,
			LiveCalibrationRunState state) {
		Objects.requireNonNull(delegate, "delegate");
		Objects.requireNonNull(state, "state");
		return new KakaoHttpTransport() {
			@Override
			public KakaoBoundedResponse send(HttpRequest request, int capBytes)
					throws IOException, InterruptedException, KakaoResponseTooLargeException,
					KakaoTransportProtocolException {
				LiveCalibrationRunState.Dispatch dispatch = state.beforeKakao();
				boolean succeeded = false;
				try {
					KakaoBoundedResponse response = delegate.send(request, capBytes);
					succeeded = true;
					return response;
				}
				finally {
					state.after(dispatch, succeeded);
				}
			}

			@Override
			public void close() {
				delegate.close();
			}
		};
	}

	static RunStructuredPromptUseCase observingPrompt(
			RunStructuredPromptUseCase delegate,
			LiveCalibrationRunState state) {
		Objects.requireNonNull(delegate, "delegate");
		Objects.requireNonNull(state, "state");
		return (RunStructuredPromptCommand command) -> {
			RunStructuredPromptResult result = delegate.run(command);
			state.recordGeminiObservation(result.observation());
			return result;
		};
	}
}
