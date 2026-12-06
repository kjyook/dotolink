package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition.Line;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition.Point;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction.CollectionLookupArea;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction.Proposal;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction.Quote;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV3;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator.SourceOcrTrigger;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class InstagramOcrEvidenceTest {
    @Test void localNameSurvivesMissingOrFusedAddressWithoutRepairingDigits() {
        var photo = new InstagramOcrEvidence.Photo(3, List.of(
                line("우향가", 0, 0), line("서울 성동구 아차산로7길42층", 0, 12)));
        var verified = InstagramOcrEvidence.verify(
                List.of(new Proposal(3, quote(1, "우향가"), null, null, quote(2, "서울 성동구 아차산로7길42층"))),
                List.of(photo), null);
        assertThat(verified).singleElement().satisfies(place -> {
            assertThat(place.ordinal()).isEqualTo(3);
            assertThat(place.name()).isEqualTo("우향가");
            assertThat(place.region()).isEqualTo("서울 성동구");
            assertThat(place.rankingAddress()).isNull();
        });
        assertThat(InstagramOcrEvidence.verify(List.of(new Proposal(3, quote(1, "우향가"), null, null, null)),
                List.of(photo), "서울 성동구")).hasSize(1);
    }

    @Test void foreignPhotoFalseQuoteOtherBlockAndConflictingCaptionCannotMakeAPlace() {
        var photos = List.of(new InstagramOcrEvidence.Photo(2, List.of(line("우향가", 0, 0),
                line("다른 가게", 200, 12), line("서울 성동구 연무장길 17", 200, 24))));
        var wrong = List.of(new Proposal(1, quote(1, "우향가"), null, null, quote(3, "서울 성동구 연무장길 17")),
                new Proposal(2, quote(1, "우향"), null, null, quote(3, "서울 성동구 연무장길 17")),
                new Proposal(2, quote(1, "우향가"), null, null, quote(3, "서울 성동구 연무장길 17")));
        assertThat(InstagramOcrEvidence.verify(wrong, photos, null)).isEmpty();
        var local = new InstagramOcrEvidence.Photo(2, List.of(line("우향가", 0, 0), line("서울 성동구 연무장길 17", 0, 12)));
        assertThat(InstagramOcrEvidence.verify(List.of(new Proposal(2, quote(1, "우향가"), null, null, quote(2, "서울 성동구 연무장길 17"))), List.of(local), "부산 해운대구")).isEmpty();
    }

    @Test void broadRegionQuoteKeepsTheVerifiedLinesMoreSpecificDistrict() {
        var photo = new InstagramOcrEvidence.Photo(1,List.of(line("오후식당",0,0),
                line("위치: 서울 성동구 연무장길 17",0,12)));
        var proposal = new Proposal(1,quote(1,"오후식당"),null,quote(2,"서울"),null);
        assertThat(InstagramOcrEvidence.verify(List.of(proposal),List.of(photo),null))
                .singleElement().satisfies(place -> assertThat(place.region()).isEqualTo("서울 성동구"));
    }

    @Test void instagramVerifiesTheWholeHashtagNameWithoutAFirstLevelRegion() {
        var photo = new InstagramOcrEvidence.Photo(3, List.of(line("#두모망", 0, 0)));
        for (String text : List.of("#두모망", "두모망")) {
            var proposal = new Proposal(3, quote(1, text), null, null, null);
            assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(photo), null, true, "합정"))
                    .singleElement().satisfies(place -> {
                        assertThat(place.name()).isEqualTo("두모망");
                        assertThat(place.lookupArea()).isEqualTo("합정");
                        assertThat(place.requireRegionMatch()).isFalse();
                    });
            assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(photo), null)).isEmpty();
        }
        var proposal = new Proposal(3, quote(1, "두모망"), null, null, null);
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(photo), null, true, null))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isNull());
        for (String invalid : List.of("#두모망카페", "#두모망 #인근", "#두모망 본점")) {
            var invalidPhoto = new InstagramOcrEvidence.Photo(3, List.of(line(invalid, 0, 0)));
            assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(invalidPhoto), null, true, "합정"))
                    .isEmpty();
        }
        var taggedAddress = new InstagramOcrEvidence.Photo(3, List.of(line("#서울 마포구 양화로 10", 0, 0)));
        var address = new Proposal(3, quote(1, "#서울 마포구 양화로 10"), null, null, null);
        assertThat(InstagramOcrEvidence.verify(List.of(address), List.of(taggedAddress), null, true, "합정")).isEmpty();
    }

    @Test void commonHintRequiresAnExactCaptionQuoteAndAnIndependentPlaceOrTagPrefix() {
        var locality = new CollectionLookupArea("합정", "#합정카페");
        assertThat(InstagramOcrEvidence.collectionLookupArea(locality, "⭐️#합정카페 베스트! #합정카페추천"))
                .isEqualTo("합정");
        assertThat(InstagramOcrEvidence.collectionLookupArea(locality, "추천 목록\n#합정카페 #감성카페"))
                .isEqualTo("합정");
        assertThat(InstagramOcrEvidence.collectionLookupArea(new CollectionLookupArea("합정", "합정 카페"),
                "이번 주 합정 카페 모음")).isEqualTo("합정");
        for (String invalid : List.of("합정 카페", "#합정카페추천", "#합정카페_추천", "#합정카페 #합정카페",
                "https://example.test/#합정카페", "WWW.example.test/#합정카페", "naver.me/#합정카페",
                "정답@#합정카페", "#합정카페\u200b", "#합정카페 #망원카페")) {
            assertThat(InstagramOcrEvidence.collectionLookupArea(locality, invalid)).isNull();
        }
        assertThat(InstagramOcrEvidence.collectionLookupArea(new CollectionLookupArea("합정", "합정"),
                "https://example.test/?area=합정")).isNull();
        assertThat(InstagramOcrEvidence.collectionLookupArea(new CollectionLookupArea("합정", "#신합정카페"),
                "#신합정카페")).isNull();
        assertThat(InstagramOcrEvidence.collectionLookupArea(new CollectionLookupArea("감성", "#감성카페"),
                "#감성카페")).isNull();
        assertThat(InstagramOcrEvidence.collectionLookupArea(new CollectionLookupArea("합 정", "#합정카페"),
                "#합정카페")).isNull();
    }

    @Test void ownedLocalityWinsWithoutBorrowingFromAnotherBusinessBlock() {
        var name = quote(1, "두모망");
        var region = quote(2, "망원역");
        var proposal = new Proposal(3, name, null, region, null);
        var local = new InstagramOcrEvidence.Photo(3, List.of(line("두모망", 0, 0), line("망원역", 0, 12)));
        var otherBlock = new InstagramOcrEvidence.Photo(3, List.of(line("두모망", 0, 0), line("망원역", 300, 12)));
        var town = new InstagramOcrEvidence.Photo(3, List.of(line("두모망", 0, 0), line("망원동", 0, 12)));
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(local), null, true, "합정"))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("망원역"));
        var listedTown = new Proposal(3, name, null, quote(2, "망원동"), null);
        assertThat(InstagramOcrEvidence.verify(List.of(listedTown), List.of(town), null, true, "합정"))
                .singleElement().satisfies(place -> {
                    assertThat(place.lookupArea()).isEqualTo("망원동");
                    assertThat(place.region()).isNull();
                });
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(otherBlock), null, true, "합정"))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("합정"));
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(local), "합정동", true, "합정"))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("망원역"));
        assertThat(InstagramOcrEvidence.verify(List.of(listedTown), List.of(town), "합정동", true, "합정"))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("망원동"));
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(local), "서울 마포구", true, "합정"))
                .singleElement().satisfies(place -> {
                    assertThat(place.lookupArea()).isNull();
                    assertThat(place.region()).isEqualTo("서울 마포구");
                    assertThat(place.requireRegionMatch()).isTrue();
                });
    }

    @Test void verifiedAddressAndExistingCaptionTownWinOverTheNewCollectionHint() {
        String address = "망원동 17";
        var proposal = new Proposal(3, quote(1, "두모망"), null, null, quote(2, address));
        var ownAddress = new InstagramOcrEvidence.Photo(3, List.of(line("두모망", 0, 0), line(address, 0, 12)));
        var otherAddress = new InstagramOcrEvidence.Photo(3, List.of(line("두모망", 0, 0), line(address, 300, 12)));

        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(ownAddress), "합정동", true, "합정"))
                .singleElement().satisfies(place -> {
                    assertThat(place.lookupArea()).isEqualTo("망원동");
                    assertThat(place.rankingAddress()).isEqualTo(address);
                    assertThat(place.region()).isNull();
                    assertThat(place.requireRegionMatch()).isFalse();
                });
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(otherAddress), null, true, "합정"))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("합정"));
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(otherAddress), "망원동", true, "합정"))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("망원동"));
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(otherAddress), "망원", true, "합정"))
                .singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("망원"));
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(otherAddress), "https://example.test/망원",
                true, "합정")).singleElement().satisfies(place -> assertThat(place.lookupArea()).isEqualTo("합정"));
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(ownAddress), "서울 마포구 합정동",
                true, "합정")).isEmpty();
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(ownAddress), "은평구 합정동", true, "합정"))
                .singleElement().satisfies(place -> {
                    assertThat(place.lookupArea()).isEqualTo("망원동");
                    assertThat(place.region()).isNull();
                });

        String districtAddress = "마포구 " + address;
        var districtRow = new Proposal(3, quote(1, "두모망"), null, null, quote(2, districtAddress));
        var districtPhoto = new InstagramOcrEvidence.Photo(3,
                List.of(line("두모망", 0, 0), line(districtAddress, 0, 12)));
        assertThat(InstagramOcrEvidence.verify(List.of(districtRow), List.of(districtPhoto), "은평구 합정동",
                true, "합정")).isEmpty();
    }

    @Test void localDispatchChecksTheRightsFenceAgainAfterThePermitIsGranted() {
        var coordinator = mock(ProviderConcurrencyCoordinator.class);
        var permit = mock(StageLease.class);
        var transport = mock(PlaceDiscovery.class);
        var granted = new java.util.concurrent.atomic.AtomicBoolean();
        when(coordinator.acquireStage(any(StageAdmissionCommand.class))).thenAnswer(call -> {
            granted.set(true);
            return new StageAdmissionResult.Granted(permit);
        });
        when(transport.discover(any(),any())).thenAnswer(call -> {
            call.<Runnable>getArgument(1).run();
            throw new AssertionError("revoked OCR request must not be sent");
        });
        var dispatcher = new NaverDiscoveryDispatcher(transport, coordinator);
        assertThatThrownBy(() -> dispatcher.dispatch(mock(AdmissionLease.class), PlaceDiscovery.Kind.NAMED_SEARCH,
                "우향가 서울 성동구",null,System.nanoTime()+TimeUnit.SECONDS.toNanos(3),() -> false,
                () -> !granted.get())).isInstanceOfSatisfying(NaverDiscoveryDispatcher.Rejected.class,
                        rejected -> assertThat(rejected.outcome()).isEqualTo(AdmissionOutcome.CANCELLED));
        verify(permit,never()).recordDispatch(anyInt());
    }

    @Test void nearerBusinessBlockWinsEvenWhenTheModelOmitsItsName() {
        String address = "서울 중구 세종대로 17";
        var photo = new InstagramOcrEvidence.Photo(1,List.of(line("이웃가게",0,0), line(address,0,11),
                line("다른가게",0,28)));
        var wrong = new Proposal(1,quote(3,"다른가게"),null,null,quote(2,address));
        assertThat(InstagramOcrEvidence.verify(List.of(wrong),List.of(photo),null)).isEmpty();
        var supported = new Proposal(1,quote(1,"이웃가게"),null,null,quote(2,address));
        assertThat(InstagramOcrEvidence.verify(List.of(supported),List.of(photo),null)).hasSize(1);
    }

    @Test void observedTownRemainsAConstraintAndTheNameCannotSupplyItsOwnRegion() {
        var placeName = quote(1, "우향가");
        var address = quote(2, "서울 성동구 성수동2가 17");
        var photo = new InstagramOcrEvidence.Photo(1, List.of(line(placeName.text(), 0, 0),
                line(address.text(), 0, 12)));
        var result = InstagramOcrEvidence.verify(List.of(new Proposal(1,placeName,null,null,address)), List.of(photo), null);
        assertThat(result).singleElement().satisfies(place -> {
            assertThat(place.region()).isEqualTo("서울 성동구 성수동2가");
            assertThat(com.pinpop.placeresolution.domain.region.NaverAddressEvidence.compare(null, place.region(), null,
                    "서울 성동구 금호동2가 17"))
                    .isNotEqualTo(com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.MATCHED);
        });
        assertThat(InstagramOcrEvidence.verify(List.of(new Proposal(1,placeName,null,null,address)),
                List.of(photo), "서울 성동구 금호동2가")).isEmpty();

        var business = new InstagramOcrEvidence.Photo(1,List.of(line("제주 제주시 카페",0,0)));
        assertThat(InstagramOcrEvidence.verify(List.of(new Proposal(1,quote(1,"제주 제주시 카페"),null,
                quote(1,"제주 제주시"),null)),List.of(business),null)).isEmpty();
    }

    @Test void addressOnlyPhotosCannotSupplyAnOcrNameEvenWithCaptionRegion() {
        for (String address : List.of("서울 성동구 연무장길 17","서울 성동구 아차산로7길42층")) {
            var photo = new InstagramOcrEvidence.Photo(1,List.of(line(address,0,0)));
            assertThat(InstagramOcrEvidence.verify(List.of(new Proposal(1,quote(1,address),null,null,null)),
                    List.of(photo),"서울 성동구")).isEmpty();
        }
    }

    @Test void branchAndWholeNameMustMatchWithoutSubstringOrAlias() {
        assertThat(NaverEntryDiscoveryService.ocrNameMatches("Café 나무", "성수점", "CAFÉ 나무 성수점")).isTrue();
        assertThat(NaverEntryDiscoveryService.ocrNameMatches("CAFE 나무", "성수점", "cafe  나무 성수점")).isTrue();
        assertThat(NaverEntryDiscoveryService.ocrNameMatches("나무", "성수점", "나무 강남점")).isFalse();
        assertThat(NaverEntryDiscoveryService.ocrNameMatches("나무", null, "나무 카페")).isFalse();
        assertThat(NaverEntryDiscoveryService.ocrFullNameKey("나무 성수점", null))
                .isEqualTo(NaverEntryDiscoveryService.ocrFullNameKey("나무","성수점"));
    }

    @Test void adjacentExplicitBranchCannotBeOmittedOrTruncated() {
        for (String branch : List.of("성수본점", "성수 본점", "성수 연무장 본점", "서울 성수점", "성수 연무장점")) {
            var photo = new InstagramOcrEvidence.Photo(1, List.of(line("나무", 0, 0), line(branch, 0, 12)));
            var missing = new Proposal(1, quote(1, "나무"), null, null, null);
            String suffix = branch.contains(" ") ? branch.substring(branch.lastIndexOf(' ') + 1) : "본점";
            var partial = new Proposal(1, quote(1, "나무"), quote(2, suffix), null, null);
            assertThat(InstagramOcrEvidence.verify(List.of(missing, partial), List.of(photo), "서울 성동구")).isEmpty();

            var explicit = new Proposal(1, quote(1, "나무"), quote(2, branch), null, null);
            assertThat(InstagramOcrEvidence.verify(List.of(explicit), List.of(photo), "서울 성동구"))
                    .singleElement().satisfies(place -> assertThat(place.branch()).isEqualTo(branch));
        }
    }

    @Test void aNearbyNumericRatingDoesNotLookLikeAnOmittedBranch() {
        var photo = new InstagramOcrEvidence.Photo(1, List.of(line("나무", 0, 0), line("추천 10점", 0, 12)));
        var proposal = new Proposal(1, quote(1, "나무"), null, null, null);
        assertThat(InstagramOcrEvidence.verify(List.of(proposal), List.of(photo), "서울 성동구")).hasSize(1);
    }

    @Test void supplementalOcrRequiresNormalZeroOrAValidatedCountShortfall() {
        assertThat(trigger("근거 없는 일반 캡션", null, null, List.of())).isEqualTo(SourceOcrTrigger.NO_SUPPORTED_PLACE);
        assertThat(trigger("서울 카페 5곳\n나무카페\n가을카페", 5, "서울 카페 5곳", List.of("나무카페","가을카페")))
                .isEqualTo(SourceOcrTrigger.DECLARED_COUNT_SHORTFALL);
        assertThat(trigger("서울 카페 2곳\n나무카페\n가을카페", 2, "서울 카페 2곳", List.of("나무카페","가을카페"))).isNull();
        assertThat(trigger("서울 카페 글\n나무카페", 5, "다른 캡션", List.of("나무카페"))).isNull();
    }

    private static SourceOcrTrigger trigger(String caption, Integer count, String quote, List<String> names) {
        var rows = names.stream().map(name -> """
                {"placeName":{"value":"%s","evidenceQuote":"%s"},"branchHint":{"value":null,"evidenceQuote":null},
                 "regionHint":{"value":null,"evidenceQuote":null},"addressHint":{"value":null,"evidenceQuote":null},
                 "contextHint":{"value":null,"evidenceQuote":null},"entryEvidenceQuote":null,
                 "attribution":{"status":"AVAILABLE","ambiguousEvidenceQuotes":[]},
                 "summary":{"value":null,"evidenceQuotes":[]},"keywords":[],"mentionedItems":[],"businessHours":[]}
                """.formatted(name,name)).toList();
        String json = """
                {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},
                 "declaredPlaceCount":{"value":%s,"evidenceQuote":%s}},
                 "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
                 "sharedPlaceClaims":[],"places":[%s],"nonCandidateMentions":[]}
                """.formatted(count, quote == null ? "null" : "\"" + quote + "\"", String.join(",", rows));
        var snapshot = new SourceContextMapperV3().validate(json, caption, new SourceContextProfileV3().extraction()).snapshot();
        assertThat(snapshot).isNotNull();
        return InstagramOcrSupplement.captionTrigger(snapshot);
    }

    @Test void ocrLocalQueryUsesNameAndRegionAndKeepsMultipleCandidatesInRankOrder() {
        var dispatcher = mock(NaverDiscoveryDispatcher.class);
        var lease = mock(AdmissionLease.class);
        var otherNumber = local("우향가", "서울특별시 성동구 연무장길 10");
        var exact = local("우향가", "서울특별시 성동구 연무장길 17");
        var alias = local("우향가 별관", "서울특별시 성동구 연무장길 17");
        var wrongRegion = local("우향가", "서울특별시 용산구 연무장길 17");
        var unresolved = local("우향가", "연무장길 17");
        var sent = new PlaceDiscovery.Delivered(List.of(otherNumber, exact, alias, wrongRegion, unresolved),
                List.of(), 5, 0, null);
        when(dispatcher.dispatch(eq(lease), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("우향가 서울 성동구"),
                isNull(), anyLong(), any(BooleanSupplier.class), any(BooleanSupplier.class))).thenReturn(sent);
        var service = new NaverEntryDiscoveryService(dispatcher);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        var result = service.discoverOcr(lease, "우향가", null, "서울 성동구", "서울 성동구 연무장길 17",
                null, true, deadline, () -> false, () -> true, ignored -> false);
        assertThat(result.candidates()).extracting(NaverEntryDiscoveryService.Candidate::place).containsExactly(exact, otherNumber);
        var missing = service.discoverOcr(lease, "우향가", null, "서울 성동구", null,
                null, true, deadline, () -> false, () -> true, ignored -> false);
        assertThat(missing.candidates()).extracting(NaverEntryDiscoveryService.Candidate::place).containsExactly(otherNumber, exact);
        verify(dispatcher, times(2)).dispatch(eq(lease), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("우향가 서울 성동구"),
                isNull(), anyLong(), any(BooleanSupplier.class), any(BooleanSupplier.class));
    }

    @Test void namedListSearchUsesTheSameEightVerifiedRowsWithAndWithoutACaptionHint() {
        for (String hint : new String[] {"해방촌", null}) {
            var dispatcher = mock(NaverDiscoveryDispatcher.class);
            var lookup = new NaverEntryDiscoveryService(dispatcher);
            for (int ordinal = 1; ordinal <= 8; ordinal++) {
                String name = "예시식당" + ordinal;
                var input = new InstagramOcrEvidence.Photo(ordinal, List.of(line(name, 0, 0)));
                var row = InstagramOcrEvidence.verify(List.of(new Proposal(ordinal, quote(1,name), null,null,null)),
                        List.of(input), null, true, hint).getFirst();
                String query = hint == null ? name : hint + " " + name;
                when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq(query), isNull(), anyLong(), any(), any()))
                        .thenReturn(new PlaceDiscovery.Delivered(List.of(),List.of(),0,0,null));
                assertThat(lookup.discoverOcr(mock(AdmissionLease.class),row,Long.MAX_VALUE,()->false,()->true,t->false).candidates()).isEmpty();
                verify(dispatcher).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq(query),isNull(),anyLong(),any(),any());
            }
            verifyNoMoreInteractions(dispatcher);
        }
    }

    @Test void labelledCardsRecoverOnlyTheOwnedAddressBeforeTheSingleLocalLookup() {
        record Example(String name, String address, String branch, String registered, String returned, int gap) { }
        for (var e : List.of(
                new Example("캐롤스","서울 강남구 예시로 12",null,"캐롤스","서울 강남구 예시로 12",98),
                new Example("비와별닭갈비","서울 강남구 예시로 12","강남점","비와별닭갈비 강남점","서울 강남구 예시로 12",102),
                new Example("원형가게","서울 강남구 예시로 12 (예시빌딩)","강남점",
                        "원형가게 강남점","서울 강남구 예시로 12",102),
                new Example("원형가게","서울 강남구 예시로 12(예시빌딩)","강남점",
                        "원형가게 강남점","서울 강남구 예시로 12",102),
                new Example("원형가게","서울 강남구 예시로 12（예시빌딩）","강남점",
                        "원형가게 강남점","서울 강남구 예시로 12",102),
                new Example("원형가게","서울 강남구 예시로 12 (" + "가".repeat(350) + "빌딩)","강남점",
                        "원형가게 강남점","서울 강남구 예시로 12",102),
                new Example("합성식당","서울 강남구 예시로 12 2층(201호)","강남 본점",
                        "합성식당 강남 본점","서울 강남구 예시로 12 2층(201호)",102),
                new Example("합성카페","서울 성동구 예시로 12","성수 연무장점",
                        "합성카페 성수 연무장점","서울 성동구 예시로 12",102),
                new Example("82올리언즈","서울 강남구 예시로3번길 1-2","강남점","강남 82올리언즈","서울 강남구 예시로3번길 1-2",98),
                new Example("부엉이산장","인천 서구 예시로 15","검단점","부엉이산장 검단점","인천 검단구 예시로 15",102))) {
            String label = "주소: " + e.address + (e.branch == null ? "" : " " + e.branch);
            var photo = new InstagramOcrEvidence.Photo(1, List.of(line(e.name,0,0),line("메뉴: 식사",0,40),
                    line(label,0,e.gap),line(label,1,e.gap)));
            var proposal = new Proposal(1,quote(1,e.name),null,null,null);
            var row = InstagramOcrEvidence.verify(List.of(proposal),List.of(photo),null,true,null).getFirst();
            assertThat(row.card()).as(e.name).isNotNull();
            assertThat(row.card().address()).isEqualTo(e.address);
            assertThat(row.card().branch()).isEqualTo(e.branch);
            var dispatcher = mock(NaverDiscoveryDispatcher.class);
            String query = e.name + " " + row.card().region();
            var expected = local(e.registered,e.returned);
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq(query),isNull(),anyLong(),any(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(expected),List.of(),1,0,null));
            var lookup = new NaverEntryDiscoveryService(dispatcher);
            assertThat(lookup.discoverOcr(mock(AdmissionLease.class),row,Long.MAX_VALUE,()->false,()->true,t->false)
                    .candidates()).as(e.name).extracting(NaverEntryDiscoveryService.Candidate::place).containsExactly(expected);
            verify(dispatcher).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq(query),isNull(),anyLong(),any(),any());
            verifyNoMoreInteractions(dispatcher);
            var other = new InstagramOcrEvidence.Photo(1,List.of(line(e.name,0,0),line("메뉴: 식사",190,40),line(label,190,e.gap)));
            assertThat(InstagramOcrEvidence.verify(List.of(proposal),List.of(other),null,true,null).getFirst().card()).isNull();
        }
    }

    @Test void conflictingBranchesInTheAddressDoNotProvideCardEvidence() {
        String address = "인천 서구 예시로 12 (논현점·2층) 검단점";
        for (boolean labelled : List.of(true, false)) {
            var title = line("원형가게", 0, 0);
            var lines = labelled
                    ? List.of(title, line("메뉴: 식사", 0, 40), line("주소: " + address, 0, 102))
                    : List.of(title, line(address, 0, 15));
            var photo = new InstagramOcrEvidence.Photo(1, lines);
            var proposal = new Proposal(1, quote(1, "원형가게"), null, null, labelled ? null : quote(2, address));
            var result = InstagramOcrEvidence.verify(List.of(proposal), List.of(photo), "인천 서구", true, null).getFirst();
            if (labelled) assertThat(result.card()).isNull();
            var dispatcher = mock(NaverDiscoveryDispatcher.class);
            when(dispatcher.dispatch(any(), any(), any(), isNull(), anyLong(), any(), any()))
                    .thenReturn(new PlaceDiscovery.Delivered(List.of(local("원형가게", "인천 검단구 예시로 12")),
                            List.of(), 1, 0, null));
            assertThat(new NaverEntryDiscoveryService(dispatcher).discoverOcr(mock(AdmissionLease.class), result,
                    Long.MAX_VALUE, () -> false, () -> true, ignored -> false).candidates()).isEmpty();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 11, 20})
    void oneWideMenuAndAddressCannotBelongToTwoColumnHeadings(int rightTitleY) {
        var photo = new InstagramOcrEvidence.Photo(1,List.of(line("왼쪽가게",0,0),line("오른쪽가게",140,rightTitleY),
                new Line("메뉴: 합성 메뉴",List.of(new Point(0,40),new Point(260,40),new Point(260,50),new Point(0,50))),
                new Line("주소: 서울 강남구 예시로 10 강남점",
                        List.of(new Point(0,98),new Point(260,98),new Point(260,108),new Point(0,108)))));
        var rows = InstagramOcrEvidence.verify(List.of(new Proposal(1,quote(1,"왼쪽가게"),null,null,null),
                new Proposal(1,quote(2,"오른쪽가게"),null,null,null)),List.of(photo),null,true,null);
        assertThat(rows).hasSize(2).allSatisfy(row -> assertThat(row.card()).isNull());
    }

    @Test void staggeredIndependentMenusCannotClaimASharedAddress() {
        var photo = new InstagramOcrEvidence.Photo(1,List.of(line("왼쪽가게",0,0),line("메뉴: 식사",0,40),
                line("오른쪽가게",140,52),line("메뉴: 디저트",140,73),new Line("주소: 서울 강남구 예시로 12 강남점",
                List.of(new Point(0,100),new Point(260,100),new Point(260,110),new Point(0,110)))));
        var rows = InstagramOcrEvidence.verify(List.of(new Proposal(1,quote(1,"왼쪽가게"),null,null,null),
                new Proposal(1,quote(3,"오른쪽가게"),null,null,null)),List.of(photo),null,true,null);
        assertThat(rows).hasSize(2).allSatisfy(row -> assertThat(row.card()).isNull());
    }

    @Test void recoveredAlternativesNeverReplaceAnOrdinaryMatchOrAlterItsOrdering() {
        String address = "서울 강남구 예시로 12";
        var card = new InstagramOcrEvidence.Card(address,"서울 강남구","강남점");
        var e = new InstagramOcrEvidence.Place(1,1,"예시식당",null,"서울 강남구",address,null,true,card,true);
        var exact = local("예시식당",address);
        var other = local("예시식당","서울 강남구 예시로 11");
        var recovered = local("강남 예시식당",address);
        for (var items : List.of(List.of(other,recovered,exact),List.of(exact,recovered,other))) {
            var dispatcher = mock(NaverDiscoveryDispatcher.class);
            when(dispatcher.dispatch(any(),any(),any(),isNull(),anyLong(),any(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(items,List.of(),items.size(),0,null));
            var service = new NaverEntryDiscoveryService(dispatcher);
            var selected = service.discoverOcr(mock(AdmissionLease.class),e,Long.MAX_VALUE,()->false,()->true,t->false);
            assertThat(selected.candidates()).extracting(NaverEntryDiscoveryService.Candidate::place).containsExactly(exact,other);
            var known = java.util.Set.of(
                    com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(exact.name(),exact.roadAddress(),null),
                    com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(other.name(),other.roadAddress(),null));
            assertThat(service.discoverOcr(mock(AdmissionLease.class),e,Long.MAX_VALUE,()->false,()->true,known::contains)
                    .candidates()).isEmpty();
        }
    }

    @Test void exceptionalBranchMatchesRequireOneCompleteBuildingAndCompatibleUnits() {
        var card = new InstagramOcrEvidence.Card("서울 강남구 예시로7번길 12-2 2층 201호","서울 강남구","강남점");
        var row = new InstagramOcrEvidence.Place(1,1,"원형가게",null,null,null,null,false,card,true);
        var name = "강남 원형가게";
        for (var items : List.of(List.of(local(name,"서울 강남구 예시로7번길 12")),
                List.of(local(name,"서울 강남구 예시로7번길 12-3")),List.of(local(name,"서울 강남구 예시로 12-2")),
                List.of(local(name,"서울 강남구 예시로7번길 12-2 3층")),List.of(local(name,"서울 강남구 예시로7번길 12-2 202호")),
                List.of(local("강남 원형가게 별관",card.address())),List.of(local(name,"서울 강북구 예시로7번길 12-2")),
                List.of(local(name,card.address()), local(name,"서울 강남구 예시로7번길 12-2 별동")))) {
            var dispatcher = mock(NaverDiscoveryDispatcher.class);
            when(dispatcher.dispatch(any(),any(),any(),isNull(),anyLong(),any(),any()))
                    .thenReturn(new PlaceDiscovery.Delivered(items,List.of(),items.size(),0,null));
            var service = new NaverEntryDiscoveryService(dispatcher);
            assertThat(service.discoverOcr(mock(AdmissionLease.class),row,Long.MAX_VALUE,()->false,()->true,t->false)
                    .candidates()).isEmpty();
        }
    }

    @Test void exceptionsRequireAgreementAcrossRoadAndLotEvenWithPunctuatedUnits() {
        record Case(String before, String after, String branch, String registeredName) { }
        for (var example : List.of(new Case("서울 강남구","서울 강남구","강남점","강남 원형가게"),
                new Case("인천 서구","인천 검단구","검단점","원형가게 검단점"),
                new Case("서울 강남구","서울 강남구","합성백화점 강남점","합성백화점 강남 원형가게"),
                new Case("인천 서구","인천 검단구","합성백화점 검단점","원형가게 합성백화점 검단점"))) {
            String road = example.after + " 예시로 12-2";
            String lot = example.after + " 예시동 5";
            var card = new InstagramOcrEvidence.Card(example.before + " 예시로 12-2 2층 201호", example.before,example.branch);
            var row = new InstagramOcrEvidence.Place(1,1,"원형가게",null,null,null,null,false,card,true);
            record Result(String roadSuffix, String lotSuffix, boolean eligible) { }
            for (var sample : List.of(new Result(""," 3층 301호",false),new Result(" 3층(301호)","",false),
                    new Result(""," 2층(301호)",false),new Result(" 2층"," 지하2층",false),
                    new Result(" 2층"," (201호)",true),new Result(" 2층(201호)","",true),
                    new Result(" 2층(201호) 논현점","",false),
                    new Result(" 2층201호 (논현점)","",false),
                    new Result(" (논현점) 2층 201호","",false),
                    new Result("(논현점) 2층 201호","",false),
                    new Result("(논현점·2층)","",false),
                    new Result("(논현점ㆍ2층)","",false),
                    new Result("(논현점+2층)","",false),
                    new Result(" 논현점,","",false),
                    new Result("","(청라점)",false),
                    new Result("","(청라점·201호)",false),
                    new Result("","（청라점·201호）",false),
                    new Result("","·청라점",false),
                    new Result("","·201호·청라점",false),
                    new Result(""," 청라점 201호",false),
                    new Result(""," (청라점)",false),
                    new Result(" "+example.branch+", 논현점 2층","",false),
                    new Result(" "+example.branch+" 2층201호","",true),
                    new Result("("+example.branch+") 2층 201호","",true),
                    new Result("("+example.branch+"·2층)","",true),
                    new Result("（"+example.branch+"·2층）","·"+example.branch,true),
                    new Result(", "+example.branch+" 2층 201호","",true),
                    new Result(" 2층 "+example.branch," ("+example.branch+")",true))) {
                var place = new PlaceDiscovery.Place(example.registeredName,road + sample.roadSuffix,lot + sample.lotSuffix,
                        "카페",null,null,null,null);
                var dispatcher = mock(NaverDiscoveryDispatcher.class);
                when(dispatcher.dispatch(any(),any(),any(),isNull(),anyLong(),any(),any()))
                        .thenReturn(new PlaceDiscovery.Delivered(List.of(place),List.of(),1,0,null));
                var result = new NaverEntryDiscoveryService(dispatcher).discoverOcr(mock(AdmissionLease.class),row,
                        Long.MAX_VALUE,()->false,()->true,t->false);
                assertThat(result.candidates()).as("%s %s",example,sample).hasSize(sample.eligible ? 1 : 0);
                verify(dispatcher).dispatch(any(),any(),any(),isNull(),anyLong(),any(),any());
            }
        }
    }

    private static PlaceDiscovery.Place local(String name, String address) {
        return new PlaceDiscovery.Place(name,address,null,"카페",null,null,null,null);
    }

    static Line line(String text, int x, int y) {
        return new Line(text, List.of(new Point(x,y), new Point(x+120,y),
                new Point(x+120,y+10), new Point(x,y+10)));
    }

    private static Quote quote(int line, String text) { return new Quote(line, text); }
}
