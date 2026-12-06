package com.pinpop.auth.domain.model;

/** Wire and persistence channel vocabulary. */
public enum AuthChannel {
	WEB("web", "WEB"),
	NATIVE("native", "NATIVE");

	private final String wireValue;

	private final String databaseClientKind;

	AuthChannel(String wireValue, String databaseClientKind) {
		this.wireValue = wireValue;
		this.databaseClientKind = databaseClientKind;
	}

	public String wireValue() {
		return this.wireValue;
	}

	public String databaseClientKind() {
		return this.databaseClientKind;
	}
}
