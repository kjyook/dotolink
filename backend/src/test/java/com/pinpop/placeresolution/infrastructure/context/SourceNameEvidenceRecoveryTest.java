package com.pinpop.placeresolution.infrastructure.context;

import java.util.List;
import java.util.Map;
import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV2;
import com.pinpop.placeresolution.application.port.out.context.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SourceNameEvidenceRecoveryTest {
    private static final String ADDRESS = "대구 중구 달구벌대로 2109-17";
    private static Map<String,Object> place(String name, String quote, String address) {
        var p = SourceContextV2Responses.place(name, quote);
        p.put("addressHint", SourceContextV2Responses.field(address, address));
        p.put("entryEvidenceQuote", null);
        return p;
    }
    private static SourceContextExtractionResult run(String caption, Map<String,Object>... places) {
        var root = SourceContextV2Responses.root(List.of(places));
        root.put("nonCandidateMentions", List.of());
        return new SourceContextMapperV3().validate(CollectionContextJson.canonicalMapper().writeValueAsString(root),
                caption, new SourceContextProfileV3().extraction());
    }
    @Test void wrongNameQuoteIsReanchoredOnlyToAnExactUniqueOwnedNameAndAddress() {
        String quote = "다양한 좌석이 있어요";
        String caption = "🌿 " + quote + "\n\n키츠네\n" + ADDRESS + "\n\n11:00-22:00";
        assertThat(SourceCaptionOwnershipV2.copiedCandidates(caption,"키츠네",quote)).isEmpty();
        var result = run(caption, place("키츠네",quote,ADDRESS));
        assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
        var name = result.snapshot().placeContexts().getFirst().identityContext().placeName();
        assertThat(name.value()).isEqualTo("키츠네");
        assertThat(caption.substring(caption.offsetByCodePoints(0,name.evidenceRef().startCodePoint()),
                caption.offsetByCodePoints(0,name.evidenceRef().endCodePoint()))).isEqualTo("키츠네");
        assertThat(name.evidenceRef().startCodePoint()).isEqualTo(caption.codePointCount(0,caption.indexOf("키츠네")));
        new SourceContextSnapshotValidatorV3().validate(caption,result.snapshot());
        // The supplied unrelated quote still does not pass the exact-copy guard.
        assertThat(SourceCaptionOwnershipV2.copiedCandidates(caption,"키츠네",quote)).isEmpty();
    }
    @Test void missingNameQuoteAddressOrExactSourceTextNeverGetsInvented() {
        String caption = "다양한 좌석이 있어요\n\n키츠네\n" + ADDRESS;
        for (var p : List.of(place("없는카페","다양한 좌석이 있어요",ADDRESS),
                place("키츠네","원문에 없는 설명",ADDRESS),
                place("키츠네",null,ADDRESS),
                place("키츠네","다양한 좌석이 있어요",null),
                place("키츠네","다양한 좌석이 있어요","서울 성동구 성수이로 10"))) {
            assertThat(run(caption,p).snapshot()).isNull();
        }
    }
    @Test void aTruncatedBuildingNumberCannotSupportNameEvidenceRecovery() {
        String quote = "다양한 좌석이 있어요";
        String caption = quote + "\n\n키츠네\n" + ADDRESS;
        assertThat(run(caption, place("키츠네", quote, ADDRESS)).snapshot()).isNotNull();
        assertThat(run(caption, place("키츠네", quote, "대구 중구 달구벌대로 2109")).snapshot()).isNull();
    }

    @Test void anotherPlacesQuoteCannotDonateEvidenceToTheNamedPlace() {
        String caption = "1. 다른카페\n다양한 좌석이 있어요\n📍서울 성동구 성수이로 10\n\n"
                + "2. 키츠네\n📍" + ADDRESS;
        assertThat(run(caption,place("키츠네","다양한 좌석이 있어요",ADDRESS)).snapshot()).isNull();
    }
    @Test void anIncidentalProseMentionDoesNotBecomeAPlaceNameHeader() {
        String caption = "다양한 좌석이 있어요\n다음에는 키츠네에도 가고 싶어요\n" + ADDRESS;
        assertThat(run(caption,place("키츠네","다양한 좌석이 있어요",ADDRESS)).snapshot()).isNull();
    }
    @Test void repeatedNameIsNotGuessedWhenTheSuppliedQuoteDoesNotNameIt() {
        String caption = "1. 키츠네 성수점\n다양한 좌석이 있어요\n📍서울 성동구 성수이로 10\n\n"
                + "2. 키츠네 대구점\n📍" + ADDRESS;
        assertThat(run(caption,place("키츠네","다양한 좌석이 있어요",ADDRESS)).snapshot()).isNull();
    }
    @Test void multipleModelPlacesCannotUseTheSinglePlaceRepair() {
        String caption = "1. 키츠네\n다양한 좌석이 있어요\n📍" + ADDRESS
                + "\n\n2. 달카페\n📍서울 성동구 성수이로 10";
        var result = run(caption,place("키츠네","다양한 좌석이 있어요",ADDRESS),
                place("달카페","달카페","서울 성동구 성수이로 10"));
        assertThat(result.snapshot()).isNotNull();
        assertThat(result.snapshot().placeContexts()).extracting(p -> p.identityContext().placeName().value())
                .containsExactly("달카페");
        assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
    }
    @Test void repeatedValidNameQuoteUsesCanonicalOffsetInsideItsOwnEntry() {
        String caption = "나무카페\n📍서울 성동구 성수이로 10\n나무카페는 조용해요\n\n"
                + "달카페\n📍서울 마포구 월드컵로 20";
        var early = run(caption,place("나무카페","나무카페","서울 성동구 성수이로 10"),
                place("달카페","달카페","서울 마포구 월드컵로 20"));
        var late = run(caption,place("나무카페","나무카페는 조용해요","서울 성동구 성수이로 10"),
                place("달카페","달카페","서울 마포구 월드컵로 20"));
        assertThat(early.snapshot()).isNotNull();
        assertThat(late.snapshot()).as(late.outcome().toString()).isNotNull();
        assertThat(late.snapshot().placeContexts()).hasSize(2);
        assertThat(late.snapshot().placeContexts().getFirst().identityContext().placeName())
                .isEqualTo(early.snapshot().placeContexts().getFirst().identityContext().placeName());
        assertThat(late.snapshot().placeContexts().getFirst().identityContext().placeName().evidenceRef().startCodePoint()).isZero();
        new SourceContextSnapshotValidatorV3().validate(caption,late.snapshot());
    }
    @Test void repeatedSameNameAtDifferentAddressesKeepsDistinctOwnedOffsets() {
        String caption = "1. 나무카페 성수점\n📍서울 성동구 성수이로 10\n\n"
                + "2. 나무카페 홍대점\n📍서울 마포구 월드컵로 20";
        var result = run(caption,place("나무카페","나무카페 성수점","서울 성동구 성수이로 10"),
                place("나무카페","나무카페 홍대점","서울 마포구 월드컵로 20"));
        assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
        assertThat(result.snapshot().placeContexts()).hasSize(2);
        var names = result.snapshot().placeContexts().stream().map(p -> p.identityContext().placeName()).toList();
        assertThat(names.get(0).evidenceRef().startCodePoint()).isLessThan(names.get(1).evidenceRef().startCodePoint());
        assertThat(result.snapshot().placeContexts()).extracting(p -> p.identityContext().addressHint().value())
                .containsExactly("서울 성동구 성수이로 10","서울 마포구 월드컵로 20");
        new SourceContextSnapshotValidatorV3().validate(caption,result.snapshot());
    }
}
