package com.pinpop.auth.bootstrap.persistence;

import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;

/**
 * The eleven approved auth crypto keys, bound exactly as {@code application-auth.yml} declares
 * them.
 *
 * <p>Every value defaults to empty rather than to a generated key. A process that asked for the
 * auth database capability without supplying a keyring must fail at startup, because the
 * alternative is a runtime that silently derives lookups and envelopes from a key nobody
 * provisioned and that no other process shares.
 *
 * <p>Binding happens here, but nothing parses these strings until the capability-gated crypto bean
 * is built, so a process without the capability holds only the empty holder.
 */
public class AuthCryptoProperties {

	private String credentialDigestKeys = "";

	private String credentialDigestActiveKid = "";

	private String bindingHmacKeys = "";

	private String bindingHmacActiveKid = "";

	private String subjectLookupKeyV1 = "";

	private String loginAttemptKeys = "";

	private String loginAttemptActiveKid = "";

	private String piiKeys = "";

	private String piiActiveKid = "";

	private String retryEnvelopeKeys = "";

	private String retryEnvelopeActiveKid = "";

	private String appleProviderTokenKeys = "";

	private String appleProviderTokenActiveKid = "";

	/** Projects the bound properties onto the adapter's own configuration contract. */
	public JdkAuthCrypto.Configuration toConfiguration() {
		return new JdkAuthCrypto.Configuration(
				this.credentialDigestKeys, this.credentialDigestActiveKid,
				this.bindingHmacKeys, this.bindingHmacActiveKid,
				this.subjectLookupKeyV1,
				this.loginAttemptKeys, this.loginAttemptActiveKid,
				this.piiKeys, this.piiActiveKid,
				this.retryEnvelopeKeys, this.retryEnvelopeActiveKid,
                this.appleProviderTokenKeys, this.appleProviderTokenActiveKid);
	}

	public String getCredentialDigestKeys() {
		return this.credentialDigestKeys;
	}

	public void setCredentialDigestKeys(String credentialDigestKeys) {
		this.credentialDigestKeys = credentialDigestKeys;
	}

	public String getCredentialDigestActiveKid() {
		return this.credentialDigestActiveKid;
	}

	public void setCredentialDigestActiveKid(String credentialDigestActiveKid) {
		this.credentialDigestActiveKid = credentialDigestActiveKid;
	}

	public String getBindingHmacKeys() {
		return this.bindingHmacKeys;
	}

	public void setBindingHmacKeys(String bindingHmacKeys) {
		this.bindingHmacKeys = bindingHmacKeys;
	}

	public String getBindingHmacActiveKid() {
		return this.bindingHmacActiveKid;
	}

	public void setBindingHmacActiveKid(String bindingHmacActiveKid) {
		this.bindingHmacActiveKid = bindingHmacActiveKid;
	}

	public String getSubjectLookupKeyV1() {
		return this.subjectLookupKeyV1;
	}

	public void setSubjectLookupKeyV1(String subjectLookupKeyV1) {
		this.subjectLookupKeyV1 = subjectLookupKeyV1;
	}

	public String getLoginAttemptKeys() {
		return this.loginAttemptKeys;
	}

	public void setLoginAttemptKeys(String loginAttemptKeys) {
		this.loginAttemptKeys = loginAttemptKeys;
	}

	public String getLoginAttemptActiveKid() {
		return this.loginAttemptActiveKid;
	}

	public void setLoginAttemptActiveKid(String loginAttemptActiveKid) {
		this.loginAttemptActiveKid = loginAttemptActiveKid;
	}

	public String getPiiKeys() {
		return this.piiKeys;
	}

	public void setPiiKeys(String piiKeys) {
		this.piiKeys = piiKeys;
	}

	public String getPiiActiveKid() {
		return this.piiActiveKid;
	}

	public void setPiiActiveKid(String piiActiveKid) {
		this.piiActiveKid = piiActiveKid;
	}

	public String getRetryEnvelopeKeys() {
		return this.retryEnvelopeKeys;
	}

	public void setRetryEnvelopeKeys(String retryEnvelopeKeys) {
		this.retryEnvelopeKeys = retryEnvelopeKeys;
	}

	public String getRetryEnvelopeActiveKid() {
		return this.retryEnvelopeActiveKid;
	}

	public void setRetryEnvelopeActiveKid(String retryEnvelopeActiveKid) {
		this.retryEnvelopeActiveKid = retryEnvelopeActiveKid;
	}

    public String getAppleProviderTokenKeys() { return this.appleProviderTokenKeys; }
    public void setAppleProviderTokenKeys(String value) { this.appleProviderTokenKeys = value; }
    public String getAppleProviderTokenActiveKid() { return this.appleProviderTokenActiveKid; }
    public void setAppleProviderTokenActiveKid(String value) { this.appleProviderTokenActiveKid = value; }
}
