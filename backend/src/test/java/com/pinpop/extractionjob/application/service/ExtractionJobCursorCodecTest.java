package com.pinpop.extractionjob.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore.Cursor;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import org.junit.jupiter.api.Test;

class ExtractionJobCursorCodecTest {

	@Test
	void cursorsBindOwnerAndClosedQueryOrderInBothDirections() {
		var keys = new InMemoryExtractionDigestKeys(Map.of("test", new byte[32]), "test");
		var jobs = new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT);
		var notifications = new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT);
		var owner = UUID.randomUUID();
		var cursor = new Cursor(Instant.parse("2026-09-18T00:00:00Z"), UUID.randomUUID());
		String jobCursor = jobs.encode(owner, cursor);
		String notificationCursor = notifications.encode(owner, cursor);
		assertThat(jobs.decode(owner, jobCursor)).isEqualTo(cursor);
		assertThat(notifications.decode(owner, notificationCursor)).isEqualTo(cursor);
		assertThatThrownBy(() -> jobs.decode(owner, notificationCursor)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> notifications.decode(owner, jobCursor)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> jobs.decode(UUID.randomUUID(), jobCursor)).isInstanceOf(IllegalArgumentException.class);
	}
    @Test void naverEpochIsAuthenticatedBeforeReturningExpiryAndLegacyCursorBytesStayUnscoped(){
        var keys=new InMemoryExtractionDigestKeys(Map.of("test",new byte[32]),"test");var codec=new ExtractionJobCursorCodec(keys,ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT);
        UUID owner=UUID.randomUUID();var anchor=new Cursor(Instant.parse("2026-10-15T00:00:00Z"),UUID.randomUUID());String epoch="NAVER_V1:"+UUID.randomUUID(),next="NAVER_V1:"+UUID.randomUUID();
        String token=codec.encode(owner,anchor,epoch);assertThat(codec.decode(owner,token,epoch)).isEqualTo(anchor);
        assertThatThrownBy(()->codec.decode(owner,token,next)).isExactlyInstanceOf(ExtractionJobCursorCodec.EpochExpired.class);
        assertThatThrownBy(()->codec.decode(UUID.randomUUID(),token,next)).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->codec.decode(owner,token)).isExactlyInstanceOf(IllegalArgumentException.class);
        String legacy=codec.encode(owner,anchor);assertThat(codec.decode(owner,legacy)).isEqualTo(anchor);assertThatThrownBy(()->codec.decode(owner,legacy,epoch)).isExactlyInstanceOf(ExtractionJobCursorCodec.EpochExpired.class);
        String payload=new String(java.util.Base64.getUrlDecoder().decode(legacy.split("\\.")[1]),java.nio.charset.StandardCharsets.US_ASCII);assertThat(payload).isEqualTo(anchor.createdAt()+"."+anchor.jobId());
    }

}
