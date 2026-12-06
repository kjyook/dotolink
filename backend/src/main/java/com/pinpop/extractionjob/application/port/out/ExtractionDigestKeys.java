package com.pinpop.extractionjob.application.port.out;

import java.util.Set;

public interface ExtractionDigestKeys {

	String activeKeyId();

	byte[] key(String keyId);

	Set<String> keyIds();
}
