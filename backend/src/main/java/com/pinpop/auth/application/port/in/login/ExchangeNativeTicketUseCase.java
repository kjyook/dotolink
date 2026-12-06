package com.pinpop.auth.application.port.in.login;

import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.NativeTokens;

public interface ExchangeNativeTicketUseCase {

	NativeTokens exchange(String ticket, String verifier);
}
