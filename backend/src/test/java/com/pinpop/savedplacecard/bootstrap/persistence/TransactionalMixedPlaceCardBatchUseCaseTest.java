package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.savedplacecard.application.port.in.SaveMixedPlaceCardBatchUseCase;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardCommittedReplayPort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import com.pinpop.savedplacecard.infrastructure.persistence.HmacSavedPlaceCardV3ReplayVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class TransactionalMixedPlaceCardBatchUseCaseTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000210");
	private static final UUID DRAFT = UUID.fromString("00000000-0000-4000-8000-000000000212");
	private static final UUID CARD = UUID.fromString("00000000-0000-4000-8000-000000000213");
	private static final String KEY = "00000000-0000-4000-8000-000000000211";
	private static final String URL = "https://www.instagram.com/p/source/";

    @Test void cutoverBlocksOnlyNewKakaoSelectionsAndPreservesFreshPrivateSavesAndCommittedReplay() {
        var hmac=verifier();var writes=new AtomicInteger();var verification=new AtomicInteger();var p=place("내 장소","개인 주소","128.100000000000000","35.800000000000000","개인 메모");
        var fresh=new TransactionalMixedPlaceCardBatchUseCase(new SavedPlaceCardVerificationService(command->{verification.incrementAndGet();throw new AssertionError("must not verify a private or retired proof");}),
            (batch,ids)->{writes.incrementAndGet();return new SavedPlaceCardPersistenceResult(SavedPlaceCardPersistenceResult.Admission.FIRST_EXECUTION,List.of(new SavedPlaceCardPersistenceResult.Item(0,CARD,null,SavedPlaceCardPersistenceResult.Outcome.CREATED,1)));},
            (owner,digest,count)->new SavedPlaceCardCommittedReplayPort.Missing(),hmac,new TransactionTemplate(transactionManager()),()->true,()->true,null,command->{throw new AssertionError("no provider enrichment");}).withSourceInformationSelection(()->true).withLegacyProviderWrites(()->false);
        var privateRequest=privateCommand(p);
        var restricted=new SaveMixedPlaceCardBatchUseCase.Command(privateRequest.ownerId(),privateRequest.url(),privateRequest.saveProof(),privateRequest.idempotencyKey(),privateRequest.selections(),privateRequest.deadlineNanos(),privateRequest.cancellation(),false);
        assertThat(fresh.save(restricted)).isEqualTo(new SavePlaceCardBatchResult.Failed(SavePlaceCardBatchResult.Reason.REQUEST_INVALID));assertThat(writes).hasValue(0);
        assertThat(fresh.save(privateRequest)).isInstanceOf(SavePlaceCardBatchResult.Saved.class);assertThat(writes).hasValue(1);
        var kakao=kakaoCommand(new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO));
        assertThat(fresh.save(kakao)).isEqualTo(new SavePlaceCardBatchResult.Failed(SavePlaceCardBatchResult.Reason.PROOF_INVALID));assertThat(writes).hasValue(1);assertThat(verification).hasValue(0);
        var original=privateCommand(p);var replay=useCase(hmac,hmac.bind(privateInput(original)),writes,verification).withLegacyProviderWrites(()->false);
        assertThat(replay.save(restricted)).isInstanceOf(SavePlaceCardBatchResult.Saved.class);assertThat(writes).hasValue(1);
    }

	@Test
	void rejectsNoncanonicalSourceBeforeCommittedReplayOrWrites() {
		var verifier = verifier();
		var place = place("이지지커피", "대구 중구 동덕로 84-7", "128.100000000000000", "35.800000000000000", "아기자기한 내부");
		var original = privateCommand(place);
		var binding = verifier.bind(privateInput(original));
		AtomicInteger writes = new AtomicInteger();
		AtomicInteger verification = new AtomicInteger();
		var useCase = useCase(verifier, binding, writes, verification);
		var invalid = new SaveMixedPlaceCardBatchUseCase.Command(OWNER,
				"https://WWW.INSTAGRAM.COM/p/source/", null, KEY,
				List.of(new SaveMixedPlaceCardBatchUseCase.PrivatePlace(place)), Long.MAX_VALUE, () -> false);

		assertThat(useCase.save(invalid)).isEqualTo(new SavePlaceCardBatchResult.Failed(
				SavePlaceCardBatchResult.Reason.REQUEST_INVALID));
		assertThat(writes).hasValue(0);
		assertThat(verification).hasValue(0);
	}

	@Test
	void changedPrivateFieldsConflictBeforeVerificationOrWrites() {
		var verifier = verifier();
		var original = privateCommand(place("이지지커피", "대구 중구 동덕로 84-7", "128.100000000000000", "35.800000000000000", "아기자기한 내부"));
		var binding = verifier.bind(privateInput(original));
		AtomicInteger writes = new AtomicInteger();
		AtomicInteger verification = new AtomicInteger();
		var useCase = useCase(verifier, binding, writes, verification);

		assertThat(useCase.save(original)).isInstanceOf(SavePlaceCardBatchResult.Saved.class);
		List<UserConfirmedPlace> changed = List.of(
				place("다른 이름", "대구 중구 동덕로 84-7", "128.100000000000000", "35.800000000000000", "아기자기한 내부"),
				place("이지지커피", "다른 주소", "128.100000000000000", "35.800000000000000", "아기자기한 내부"),
				place("이지지커피", "대구 중구 동덕로 84-7", "128.200000000000000", "35.800000000000000", "아기자기한 내부"),
				place("이지지커피", "대구 중구 동덕로 84-7", "128.100000000000000", "35.900000000000000", "아기자기한 내부"),
				place("이지지커피", "대구 중구 동덕로 84-7", "128.100000000000000", "35.800000000000000", "다른 메모"));
		assertThat(changed).allSatisfy(place -> assertThat(useCase.save(privateCommand(place)))
				.isEqualTo(new SavePlaceCardBatchResult.Failed(
						SavePlaceCardBatchResult.Reason.IDEMPOTENCY_CONFLICT)));
		assertThat(writes).hasValue(0);
		assertThat(verification).hasValue(0);
	}

	@Test
	void changedSourceChoiceConflictsBeforeProofVerificationOrWrites() {
		var verifier = verifier();
		var original = kakaoCommand(new SourceInformationChoice(CARD, 7L,
				SourceInformationChoice.Decision.KEEP_EXISTING));
		var binding = verifier.bind(kakaoInput(original));
		AtomicInteger writes = new AtomicInteger();
		AtomicInteger verification = new AtomicInteger();
		var useCase = useCase(verifier, binding, writes, verification);

		assertThat(useCase.save(kakaoCommand(new SourceInformationChoice(CARD, 8L,
				SourceInformationChoice.Decision.KEEP_EXISTING))))
				.isEqualTo(new SavePlaceCardBatchResult.Failed(
						SavePlaceCardBatchResult.Reason.IDEMPOTENCY_CONFLICT));
		assertThat(useCase.save(kakaoCommand(new SourceInformationChoice(CARD, 7L,
				SourceInformationChoice.Decision.USE_INCOMING))))
				.isEqualTo(new SavePlaceCardBatchResult.Failed(
						SavePlaceCardBatchResult.Reason.IDEMPOTENCY_CONFLICT));
		assertThat(writes).hasValue(0);
		assertThat(verification).hasValue(0);
	}

	private static TransactionalMixedPlaceCardBatchUseCase useCase(
			SavedPlaceCardV3ReplayVerifierPort verifier,
			SavedPlaceCardV3ReplayVerifierPort.Binding binding,
			AtomicInteger writes, AtomicInteger verification) {
		var recorded = new SavedPlaceCardPersistenceResult(
				SavedPlaceCardPersistenceResult.Admission.REPLAY,
				List.of(new SavedPlaceCardPersistenceResult.Item(0, CARD, null,
						SavedPlaceCardPersistenceResult.Outcome.CREATED, 1)));
		return new TransactionalMixedPlaceCardBatchUseCase(
				new SavedPlaceCardVerificationService(command -> {
					verification.incrementAndGet();
					throw new AssertionError("committed replay must not verify proof");
				}), (batch, ids) -> {
					writes.incrementAndGet();
					throw new AssertionError("committed replay must not write");
				}, (owner, digest, count) -> new SavedPlaceCardCommittedReplayPort.V3(
						binding.keyId(), binding.verifier(), recorded, true), verifier,
				new TransactionTemplate(transactionManager()), () -> true, () -> true,
				null, command -> { throw new AssertionError("committed replay must not enrich"); })
				.withSourceInformationSelection(() -> true).withLegacyProviderWrites(() -> false);
	}

	private static SaveMixedPlaceCardBatchUseCase.Command privateCommand(UserConfirmedPlace place) {
		return new SaveMixedPlaceCardBatchUseCase.Command(OWNER, URL, null, KEY,
				List.of(new SaveMixedPlaceCardBatchUseCase.PrivatePlace(place)),
				Long.MAX_VALUE, () -> false);
	}

	private static SaveMixedPlaceCardBatchUseCase.Command kakaoCommand(SourceInformationChoice choice) {
		return new SaveMixedPlaceCardBatchUseCase.Command(OWNER, URL, "proof", KEY,
				List.of(new SaveMixedPlaceCardBatchUseCase.Kakao("kc-1", choice)),
				Long.MAX_VALUE, () -> false);
	}

	private static SavedPlaceCardV3ReplayVerifierPort.Input privateInput(
			SaveMixedPlaceCardBatchUseCase.Command command) {
		var place = ((SaveMixedPlaceCardBatchUseCase.PrivatePlace) command.selections().getFirst()).place();
		return input(command, List.of(URL, "NO_PROOF", "1", "USER_CONFIRMED",
				place.draftId().toString(), place.name(), place.address(), place.longitude(),
				place.latitude(), place.note()));
	}

	private static SavedPlaceCardV3ReplayVerifierPort.Input kakaoInput(
			SaveMixedPlaceCardBatchUseCase.Command command) {
		var kakao = (SaveMixedPlaceCardBatchUseCase.Kakao) command.selections().getFirst();
		var choice = kakao.sourceInformationChoice();
		return input(command, List.of(URL, "PROOF", "1", "KAKAO_VERIFIED", "kc-1",
				choice.expectedCardId().toString(), choice.expectedRevision().toString(),
				choice.decision().name()));
	}

	private static SavedPlaceCardV3ReplayVerifierPort.Input input(
			SaveMixedPlaceCardBatchUseCase.Command command, List<String> slots) {
		List<String> candidateIds = command.saveProof() == null ? List.of() : List.of("kc-1");
		return new SavedPlaceCardV3ReplayVerifierPort.Input(OWNER, KEY,
				command.saveProof() == null ? "" : command.saveProof(), candidateIds, 4,
				new ArrayList<>(slots));
	}

	private static UserConfirmedPlace place(String name, String address, String longitude,
			String latitude, String note) {
		return new UserConfirmedPlace(DRAFT, name, address, longitude, latitude, note);
	}

	private static HmacSavedPlaceCardV3ReplayVerifier verifier() {
		byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
		return new HmacSavedPlaceCardV3ReplayVerifier(
				"active=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key));
	}

	private static PlatformTransactionManager transactionManager() {
		return new PlatformTransactionManager() {
			@Override public TransactionStatus getTransaction(TransactionDefinition definition) {
				return new SimpleTransactionStatus();
			}
			@Override public void commit(TransactionStatus status) { }
			@Override public void rollback(TransactionStatus status) { }
		};
	}
}
