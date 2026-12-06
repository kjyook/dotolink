package com.pinpop.extractionjob.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.pinpop.extractionjob.benchmark.comparison.ComparisonRuntimeTestSupport;

class CapacityComparisonResultTest {
    @Test void concurrentJobsHaveIndependentOriginalEvidence()throws Exception{ComparisonRuntimeTestSupport.independentParallelVersions();}
    @Test void futureCancellationDoesNotProveDatabaseQuiescence()throws Exception{ComparisonRuntimeTestSupport.cancelledFutureRetainsActualTail();}
    @Test void nestedCacheTasksRetainOriginalTokenUntilTheirFinally()throws Exception{ComparisonRuntimeTestSupport.nestedTasksKeepOriginalToken();}
    @Test void activeOriginalAdmissionLeaseCannotBeReplacedByAnIdleSummary(){ComparisonRuntimeTestSupport.activeOriginalLeaseFailsClosed();}
    @Test void naverDiscoveryActivationDelegatesSameOriginalLease(){ComparisonRuntimeTestSupport.naverActivationUsesOriginalLease();}
    @Test void realNaverCoordinatorActivationKeepsOriginalStageRules(){ComparisonRuntimeTestSupport.realNaverCoordinatorStages();}
    @Test void flightsRequireOriginalLeaderAndDefiniteTerminal(){ComparisonRuntimeTestSupport.originalFlightsRemainOwnedUntilDefiniteSettlement();}
    @Test void saturatedActorStartDoesNotBlockAnotherJobsCleanup()throws Exception{ComparisonRuntimeTestSupport.saturatedJobCannotBlockAnotherJobsCleanup();}
    @Test void unclaimedDeadlineIsARealFailureWithoutFabricatedExecution(){ComparisonRuntimeTestSupport.unclaimedDeadlineKeepsKnownTerminal();}
    @Test void naverAndTavilyFailureEvidenceRetainsClosedCategories(@TempDir java.nio.file.Path directory)throws Exception{ComparisonRuntimeTestSupport.naverFailureCategories(directory);}
    @Test void actualTavilyExtractAndLocalKeywordHaveSeparateOperationCounters()throws Exception {
        var mapper=new tools.jackson.databind.ObjectMapper();
        var plan=mapper.valueToTree(java.util.Map.of("providerConcurrentCap",java.util.Map.of("apify",1,"gemini",1,"naver-local",1,"tavily",1),
            "providerDelayMillis",java.util.Map.of("apify",0,"gemini",0,"naver-local",0,"tavily",0)));
        try(var providers=new CapacityComparisonProviders(plan);var http=java.net.http.HttpClient.newHttpClient()) {
            var extract=java.net.http.HttpRequest.newBuilder(providers.origin().resolve("/extract")).POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"urls\":[\"https://search.naver.com/search.naver?query=fixture\"]}")).build();
            org.junit.jupiter.api.Assertions.assertEquals(200,http.send(extract,java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
            var local=java.net.http.HttpRequest.newBuilder(providers.origin().resolve("/search/v1/local?query=fixture")).GET().build();
            org.junit.jupiter.api.Assertions.assertEquals(200,http.send(local,java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
            org.junit.jupiter.api.Assertions.assertEquals(1,providers.counts().get("tavily.extract"));
            org.junit.jupiter.api.Assertions.assertFalse(providers.counts().containsKey("tavily.keyword"));
            org.junit.jupiter.api.Assertions.assertEquals(1,providers.counts().get("naver-local.keyword"));
        }
    }
}
