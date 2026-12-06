package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class NaverSourceCandidateMatchTest {
    @ParameterizedTest
    @CsvSource({
        "이지지커피, , 이지지 커피(egg coffee)",
        "이지지커피, , 이지지 커피（EGG COFFEE）",
        "이지지커피, 성수점, 이지지 커피 성수점(egg coffee)",
        "이지지커피, 성수점, 이지지 커피(성수점)(egg coffee)",
        "이지지커피 성수점, , 이지지 커피 성수점(egg coffee)",
        "이지지커피, , 이지지 커피 성수점(egg coffee)",
        "이지지커피, 성수점, 이지지 커피 성수점",
        "이지지커피, Seongsu, 이지지 커피(Seongsu)",
        "이지지커피, , 이지지 커피",
        "아뜰리에호수, , 반지공방 아뜰리에호수 대구",
        "아뜰리에호수, , 대구 반지공방 아뜰리에 호수",
        "아뜰리에호수, 성수점, 반지공방 아뜰리에호수 성수점",
        "아뜰리에호수, 성수점, 반지공방 아뜰리에호수 성수점(atelier lake)",
        "이지지커피, , 이지지 커피하우스(egg coffee)",
        "이지지커피, , 이지지 커피(강남)",
        "이지지커피, , 이지지 커피(egg coffee)별관",
        "egg coffee, , egg coffee(reserve)"
    })
    void retrievesContainedNamesWhileRequiringAnyExplicitBranch(String name,String branch,String observed) {
        assertThat(NaverSourceCandidateMatch.matches(name,branch,observed)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "이지지커피, 성수점, 이지지 커피 강남점(egg coffee)",
        "이지지커피 성수점, , 이지지 커피 강남점(egg coffee)",
        "이지지커피, 성수점, 이지지 커피(egg coffee)",
        "이지지커피, Seongsu, 이지지 커피(Hongdae)",
        "이지지커피, Seongsu, 이지지 커피(egg coffee Seongsu)",
        "이지지커피, , 다른 커피(egg coffee)",
        "이지지커피, 성수점, 이지지 커피(egg coffee 강남점)",
        "아뜰리에호수, 성수점, 반지공방 아뜰리에호수 강남점",
        "아뜰리에호수 성수점, , 반지공방 아뜰리에호수 강남점",
        "아뜰리에호수, 성수점, 반지공방 아뜰리에호수 신성수점",
        "아뜰리에호수, 성수점, 반지공방 아뜰리에호수 대구",
        "아뜰리에호수, , 반지공방 다른 호수 대구"
    })
    void retainsExplicitBranchConflictsAndRejectsNamesWithoutContainment(String name,String branch,String observed) {
        assertThat(NaverSourceCandidateMatch.matches(name,branch,observed)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "헤이트커피, 헤이트커피", "헤이트커피, 헤이트 커피 교동점",
        "헤이트커피, 헤이트커피 강남점", "페이지커피, 페이지커피하우스",
        "Cafe, CAFE（다른지점）"
    })
    void automaticSourceMatchesTheWholeBaseNameWithoutAnySeparateBranch(String name,String observed) {
        assertThat(NaverSourceCandidateMatch.sourceNameMatches(name,observed)).isTrue();
        assertThat(NaverSourceCandidateMatch.sourceNameMatches(name,"다른업체")).isFalse();
    }

}
