package com.pinpop.placeresolution.concurrencystudy.adapter;

/** Approved protocol/decision identity that a PP-155 IUT must present to the runner. */
public record StudyHandoffIdentity(String protocolHash, String decisionDigest) {

	public StudyHandoffIdentity {
		if (!digest(protocolHash) || !digest(decisionDigest)) {
			throw new IllegalArgumentException("invalid study handoff digest");
		}
	}

	private static boolean digest(String value) {
		return value != null && value.matches("[0-9a-f]{64}");
	}
}
