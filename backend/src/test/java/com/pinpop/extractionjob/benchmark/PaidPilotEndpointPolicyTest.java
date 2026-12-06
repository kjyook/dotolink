package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.extractionjob.benchmark.PaidPilotHttpAdmission.Operation.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PaidPilotEndpointPolicyTest {
    // Independent literal oracle: do not import the production projection.
    private static final String RESULT_FIELDS =
            "type,shortCode,caption,url,inputUrl,productType,displayUrl,error,errorDescription,requestErrorMessages";
    private final PaidPilotEndpointPolicy policy = new PaidPilotEndpointPolicy(
            Map.of("apify", "fixture-a", "gemini", "fixture-g", "kakao", "fixture-k"), "fixture-build", new BigDecimal("0.01"), "fixture-model");
    private final PaidPilotEndpointPolicy.RunTargets run = new PaidPilotEndpointPolicy.RunTargets("owned-run", "owned-data", "owned-store", "owned-queue");
    private static HttpRequest request(String url, String method, String header, String key) {
        return HttpRequest.newBuilder(URI.create(url)).header(header, key).method(method, HttpRequest.BodyPublishers.noBody()).build();
    }
    private static HttpRequest apify(String path, String method) {
        return request("https://api.apify.com/v2" + path, method, "Authorization", "Bearer fixture-a");
    }
    @Test void actualMethodQueryAndCapturedRemoteIdentitySelectOneClosedOperation() throws Exception {
        assertThat(policy.classify("apify", apify("/acts/apify~instagram-scraper/runs?build=fixture-build&timeout=45&waitForFinish=5&maxTotalChargeUsd=0.010&restartOnError=false", "POST"), null)).isEqualTo(CREATE);
        assertThat(policy.classify("apify", apify("/actor-runs/owned-run?waitForFinish=5", "GET"), run)).isEqualTo(OBSERVE);
        assertThat(policy.classify("apify", apify("/actor-runs/owned-run?waitForFinish=2", "GET"), run)).isEqualTo(CLEANUP_OBSERVE);
        assertThat(policy.classify("apify", apify("/actor-runs/owned-run/abort?gracefully=false", "POST"), run)).isEqualTo(ABORT);
        assertThat(policy.classify("apify", apify("/datasets/owned-data/items?limit=2&fields=type%2CshortCode%2Ccaption%2Curl%2CinputUrl%2CproductType%2CdisplayUrl%2Cerror%2CerrorDescription%2CrequestErrorMessages", "GET"), run)).isEqualTo(RESULT);
        assertThat(policy.classify("apify", apify("/actor-runs/owned-run", "DELETE"), run)).isEqualTo(DELETE_RUN);
        assertThat(policy.classify("apify", apify("/datasets/owned-data", "DELETE"), run)).isEqualTo(DELETE_DATASET);
        assertThat(policy.classify("apify", apify("/key-value-stores/owned-store", "DELETE"), run)).isEqualTo(DELETE_STORE);
        assertThat(policy.classify("apify", apify("/request-queues/owned-queue", "DELETE"), run)).isEqualTo(DELETE_QUEUE);
        assertThat(policy.classify("gemini", request("https://generativelanguage.googleapis.com/v1beta/models/fixture-model:generateContent", "POST", "x-goog-api-key", "fixture-g"), null)).isEqualTo(GENERATE);
        assertThat(policy.classify("kakao", request("https://dapi.kakao.com/v2/local/search/keyword.json?query=fixture&page=1&size=5&sort=accuracy", "GET", "Authorization", "KakaoAK fixture-k"), null)).isEqualTo(KEYWORD);
    }
    @Test void eachTimeoutBindingAcceptsExactlyItsOneLiteralAndTheOldConstructorKeeps45() throws Exception {
        var keys = Map.of("apify", "fixture-a", "gemini", "fixture-g", "kakao", "fixture-k");
        for (int timeout : new int[]{45, 60}) {
            var exact = new PaidPilotEndpointPolicy(keys, "fixture-build", new BigDecimal("0.01"), "fixture-model", timeout);
            String path = "/acts/apify~instagram-scraper/runs?build=fixture-build&timeout=" + timeout
                    + "&waitForFinish=5&maxTotalChargeUsd=0.01&restartOnError=false";
            assertThat(exact.classify("apify", apify(path, "POST"), null)).isEqualTo(CREATE);
            for (String invalid : new String[]{String.valueOf(timeout == 45 ? 60 : 45), "44", "61", "060", "60.0", "+60"}) {
                assertThatThrownBy(() -> exact.classify("apify",
                        apify(path.replace("timeout=" + timeout, "timeout=" + invalid), "POST"), null))
                        .isInstanceOf(IOException.class);
            }
            for (String invalid : new String[]{path.replace("timeout=" + timeout + "&", ""),
                    path + "&timeout=" + timeout, path + "&timeout=" + (timeout == 45 ? 60 : 45)}) {
                assertThatThrownBy(() -> exact.classify("apify", apify(invalid, "POST"), null)).isInstanceOf(IOException.class);
            }
            if (timeout == 60)
                assertThatThrownBy(() -> policy.classify("apify", apify(path, "POST"), null)).isInstanceOf(IOException.class);
        }
        for (int invalid : new int[]{44, 61})
            assertThatThrownBy(() -> new PaidPilotEndpointPolicy(keys, "fixture-build", new BigDecimal("0.01"), "fixture-model", invalid))
                    .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void resultProjectionRejectsLegacyPartialReorderedUnknownOrDuplicateFieldsBeforeGrant() {
        String legacy = "type,shortCode,caption,url,inputUrl,productType,displayUrl,error";
        for (String fields : new String[] {
                legacy,
                legacy + ",errorDescription",
                legacy + ",requestErrorMessages",
                legacy + ",requestErrorMessages,errorDescription",
                RESULT_FIELDS + ",unknownField",
                RESULT_FIELDS + ",errorDescription",
                "type,shortCode,caption,url,inputUrl,productType,displayUrl,error,error,errorDescription,requestErrorMessages",
                "*" }) {
            assertThatThrownBy(() -> policy.classify("apify", apify(resultPath(fields), "GET"), run))
                    .isInstanceOf(IOException.class);
        }
    }
    @Test void exactResultProjectionStillRequiresOwnedDatasetMethodLimitAndUniqueQueryKeys() throws Exception {
        String path = resultPath(RESULT_FIELDS);
        assertThat(policy.classify("apify", apify(path, "GET"), run)).isEqualTo(RESULT);
        for (String invalid : new String[] {
                path.replace("limit=2", "limit=1"),
                path.replace("limit=2", "limit=3"),
                path + "&limit=2",
                path + "&fields=" + RESULT_FIELDS.replace(",", "%2C"),
                path + "&extra=ignored",
                path.replace("owned-data", "other-data") }) {
            assertThatThrownBy(() -> policy.classify("apify", apify(invalid, "GET"), run))
                    .isInstanceOf(IOException.class);
        }
        for (String method : new String[] { "POST", "DELETE" }) {
            assertThatThrownBy(() -> policy.classify("apify", apify(path, method), run))
                    .isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> policy.classify("apify", apify(path, "GET"), null))
                .isInstanceOf(IOException.class);
        var noDataset = new PaidPilotEndpointPolicy.RunTargets("owned-run", null, "owned-store", "owned-queue");
        assertThatThrownBy(() -> policy.classify("apify", apify(path, "GET"), noDataset))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> policy.classify("apify", request("https://api.apify.com/v2" + path,
                "GET", "Authorization", "Bearer changed-key"), run)).isInstanceOf(IOException.class);
    }
    private static String resultPath(String fields) {
        return "/datasets/owned-data/items?limit=2&fields=" + fields.replace(",", "%2C");
    }
    @Test void wrongOriginCredentialModelOrUnownedRemoteResourceIsRejectedBeforeGrant() {
        for (String path : new String[] { "/actor-runs/other-run?waitForFinish=5", "/actor-runs/owned-run?waitForFinish=5&waitForFinish=2",
                "/datasets/other-data/items?limit=2", "/actor-runs/owned%2Drun?waitForFinish=5" })
            assertThatThrownBy(() -> policy.classify("apify", apify(path, "GET"), run)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> policy.classify("apify", apify("/actor-runs/owned-run?waitForFinish=5", "GET"), null)).isInstanceOf(IOException.class);
        for (String url : new String[] { "http://api.apify.com/v2/actor-runs/owned-run?waitForFinish=5",
                "https://api.apify.com.invalid/v2/actor-runs/owned-run?waitForFinish=5",
                "https://api.apify.com:444/v2/actor-runs/owned-run?waitForFinish=5" })
            assertThatThrownBy(() -> policy.classify("apify", request(url, "GET", "Authorization", "Bearer fixture-a"), run)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> policy.classify("gemini", request("https://generativelanguage.googleapis.com/v1beta/models/other-model:generateContent", "POST", "x-goog-api-key", "fixture-g"), null)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> policy.classify("apify", request("https://api.apify.com/v2/actor-runs/owned-run?waitForFinish=5", "GET", "Authorization", "Bearer changed-key"), run)).isInstanceOf(IOException.class);
        assertThat(policy.toString()).doesNotContain("fixture-a", "fixture-g", "fixture-k");
        assertThat(run.toString()).doesNotContain("owned-run", "owned-data");
    }
}
