package com.pinpop.extractionjob.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extractionjob.application.port.in.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

class NaverPlaceContractRequestEnvelopeTest {
    private static final UUID OWNER=UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID JOB=UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final String HEADER="X-PinPop-Place-Contract";
    enum Route { CREATE, RETRY, RESULT, SHARE }
    @Test void hybridOptInIsExactAndIsNeverSilentlyDowngraded(){
        for(var route:Route.values())for(var values:List.of(List.of(""),List.of("hybrid-v2"),List.of(" hybrid-v1"),List.of("hybrid-v1,hybrid-v1"),List.of("hybrid-v1","hybrid-v1"))){
            var f=new Fixture();var request=request(route);request.addHeader(HEADER,"neutral-v2");values.forEach(v->request.addHeader(ExtractionCompletionHeader.NAME,v));
            assertThat(f.call(route,request).getStatusCode().value()).isEqualTo(400);verifyNoInteractions(f.jobs,f.results);
        }
        for(var route:List.of(Route.CREATE,Route.RETRY,Route.SHARE))for(boolean hybrid:List.of(false,true)){
            var f=new Fixture();var request=request(route);request.addHeader(HEADER,"neutral-v2");if(hybrid)request.addHeader(ExtractionCompletionHeader.NAME,"hybrid-v1");f.call(route,request);
            switch(route){case CREATE->verify(f.jobs).create(argThat(c->c.hybridCompletion()==hybrid));case RETRY->verify(f.jobs).retry(argThat(c->c.hybridCompletion()==hybrid));case SHARE->verify(f.jobs).createFromExtension(argThat(c->c.hybridCompletion()==hybrid));default->throw new AssertionError();}
        }
    }
    @Test void malformedBytesFailBeforeAnyUseCaseOrPaidAdmission() {
        for (var route:Route.values()) for (var header:List.of("", " ", "neutral v2", "neutral-v2,", "\tneutral-v2", "neutral/v2", "neutral-v2\u00a0")) {
            var f=new Fixture(); var request=request(route); request.addHeader(HEADER,header);
            var response=f.call(route,request);
            assertThat(response.getStatusCode().value()).as(route+" malformed").isEqualTo(400);
            assertThat(new String(response.getBody(),StandardCharsets.UTF_8)).contains("\"code\":\"REQUEST_INVALID\"");
            verifyNoInteractions(f.jobs,f.results);
        }
    }
    @Test void missingUnsupportedAndDuplicateWellFormedContractsRemain409AndAreNotForwarded() {
        for (var route:Route.values()) for(var headers:List.of(List.<String>of(),List.of("neutral-v3"),List.of("neutral-v2, neutral-v2"),List.of("neutral-v2","neutral-v2"))) {
            var f=new Fixture();var request=request(route);headers.forEach(value->request.addHeader(HEADER,value));
            var response=f.call(route,request);
            assertThat(response.getStatusCode().value()).as(route+" unsupported "+new String(response.getBody(),StandardCharsets.UTF_8)).isEqualTo(409);
            f.verifyForwarded(route,null);
        }
    }
    @Test void supportedContractsAreForwardedWithoutFallback() {
        for(var route:Route.values()) for(var header:List.of("neutral-v1","neutral-v2")) {
            var f=new Fixture();var request=request(route);request.addHeader(HEADER,header);
            var response=f.call(route,request);
            assertThat(response.getStatusCode().value()).as(route+" supported "+new String(response.getBody(),StandardCharsets.UTF_8)).isEqualTo(409); // Synthetic application rejection only.
            f.verifyForwarded(route,header);
        }
    }
    private static MockHttpServletRequest request(Route route) {
        var request=new MockHttpServletRequest(route==Route.RESULT?"GET":"POST",switch(route){
            case CREATE->"/api/v3/extraction-jobs";case RETRY->"/api/v3/extraction-jobs/"+JOB+"/retries";
            case RESULT->"/api/v3/extraction-jobs/"+JOB+"/result";case SHARE->"/api/v3/native-share-ingestions";
        });
        if(route!=Route.RESULT){
            request.setContentType("application/json");
            String body = route==Route.RETRY ? "{\"clientRequestId\":\"30000000-0000-4000-8000-000000000003\"}" :
                "{\"url\":\"https://www.instagram.com/p/ABCDE/\",\"clientRequestId\":\"30000000-0000-4000-8000-000000000003\"}";
            if(route!=Route.SHARE)body=body.substring(0,body.length()-1)+",\"deviceRegistrationId\":null}";
            request.setContent(body.getBytes(StandardCharsets.UTF_8));
        }
        if(route==Route.SHARE)request.setAttribute(NativeShareIngestionController.GRANT_CONTEXT,new NativeExtractionAccessUseCase.GrantAuthenticated(OWNER,UUID.randomUUID(),UUID.randomUUID(),1,null,null));
        return request;
    }
    private static final class Fixture {
        final NaverExtractionJobUseCase jobs=mock(NaverExtractionJobUseCase.class);
        final ExtractionJobResultUseCase results=mock(ExtractionJobResultUseCase.class);
        final ExtractionJobController controller;
        final NativeShareIngestionController share;
        @SuppressWarnings("unchecked") Fixture(){
            ObjectProvider<ExtractionJobUseCase> old=mock(ObjectProvider.class);
            ObjectProvider<NaverExtractionJobUseCase> naver=mock(ObjectProvider.class);
            ObjectProvider<ExtractionJobResultUseCase> resultProvider=mock(ObjectProvider.class);
            when(naver.getIfAvailable()).thenReturn(jobs);when(resultProvider.getIfAvailable()).thenReturn(results);
            controller=new ExtractionJobController(old,resultProvider,Clock.systemUTC());ReflectionTestUtils.setField(controller,"naverUseCases",naver);
            share=new NativeShareIngestionController(old,Clock.systemUTC(),ObserveExtractionJobAdmissionUseCase.noOp(),naver);
            var denied=new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.PLACE_CONTRACT_REQUIRED);
            when(jobs.create(any())).thenReturn(denied);when(jobs.retry(any())).thenReturn(denied);when(jobs.createFromExtension(any())).thenReturn(denied);
            when(results.readV3(eq(OWNER),eq(JOB),nullable(String.class))).thenReturn(new ExtractionJobResultUseCase.Rejected(ExtractionJobResultUseCase.Reason.PLACE_CONTRACT_REQUIRED));
        }
        ResponseEntity<byte[]> call(Route route,MockHttpServletRequest request) {
            var auth=UsernamePasswordAuthenticationToken.authenticated(RequestPrincipal.user(OWNER,UUID.randomUUID()),null,List.of());
            return switch(route){case CREATE->controller.create(request,auth);case RETRY->controller.retry(JOB.toString(),request,auth);case RESULT->controller.result(JOB.toString(),request,auth);case SHARE->share.create(request);};
        }
        void verifyForwarded(Route route,String contract) {
            switch(route){
                case CREATE->verify(jobs).create(argThat(c->java.util.Objects.equals(c.placeContract(),contract)));
                case RETRY->verify(jobs).retry(argThat(c->java.util.Objects.equals(c.placeContract(),contract)));
                case SHARE->verify(jobs).createFromExtension(argThat(c->java.util.Objects.equals(c.placeContract(),contract)));
                case RESULT->verify(results).readV3(OWNER,JOB,contract);
            }
        }
    }
}
