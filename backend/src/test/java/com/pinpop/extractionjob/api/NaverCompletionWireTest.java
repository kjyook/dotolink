package com.pinpop.extractionjob.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.domain.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class NaverCompletionWireTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final UUID OWNER=UUID.randomUUID(),JOB=UUID.randomUUID(),EPOCH=UUID.randomUUID();
    static final Instant START=Instant.parse("2026-11-06T00:00:00Z");
    static final Clock CLOCK=Clock.fixed(START.plusSeconds(70),ZoneOffset.UTC);
    static final ExtractionCompletion SAVED=new ExtractionCompletion(ExtractionCompletion.Mode.HYBRID,ExtractionCompletion.Outcome.AUTO_SAVED,null,2,1,1);
    static ExtractionJobView job(){return new ExtractionJobView(JOB,ExtractionJobStatus.READY,3,2,START,START.plusSeconds(900),START.plusSeconds(86400),START.plusSeconds(60),null,false,2,false,ExtractionResultProfile.NAVER_V1,EPOCH,null);}
    @Test void newJobAddsOnlyNegotiatedCompletionAndLegacyBytesRemainStable()throws Exception{
        byte[] before=ExtractionJobHttpResponses.neutralJob(200,job(),CLOCK).getBody();
        var hybrid=ExtractionJobHttpResponses.hybridJob(200,job(),SAVED,CLOCK);
        var body=JSON.readTree(hybrid.getBody());assertThat(body.path("schemaVersion").asString()).isEqualTo("extraction-job.v3");
        assertThat(body.path("completion").path("savedPlaceCount").asInt()).isEqualTo(2);
        assertThat(ExtractionJobHttpResponses.neutralJob(200,job(),CLOCK).getBody()).isEqualTo(before);
        assertThat(JSON.readTree(before).has("completion")).isFalse();
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("build/test-output"));java.nio.file.Files.write(java.nio.file.Path.of("build/test-output/auto-save-job.json"),hybrid.getBody());
    }
    @Test void selectionV5ChangesOnlyTheOuterEnvelopeAndKeepsTheInnerV4Exact(){
        var inner=Map.<String,Object>of("source",Map.of("title","synthetic"),"places",List.of());
        var found=new ExtractionJobResultUseCase.NaverFound(JOB,1,START.plusSeconds(86400),EPOCH,new ExtractionJobUseCase.Found(job(),false),inner,null,null);
        var before=JSON.readTree(ExtractionJobHttpResponses.neutralSelection(found,CLOCK).getBody());
        var after=JSON.readTree(ExtractionJobHttpResponses.hybridSelection(found,SAVED,CLOCK).getBody());
        assertThat(after.path("schemaVersion").asString()).isEqualTo("extraction-job-selection.v5");
        assertThat(after.path("result")).isEqualTo(before.path("result"));
        assertThat(after.path("result").path("schemaVersion").asString()).isEqualTo("extraction-job-selection.v4");
        assertThat(after.path("job").path("schemaVersion").asString()).isEqualTo("extraction-job.v3");
        var old=new ExtractionJobResultUseCase.NaverFound(JOB,1,found.expiresAt(),EPOCH,found.job(),inner,null,null,"extraction-job-selection.v3");
        assertThat(ExtractionJobHttpResponses.hybridSelection(old,SAVED,CLOCK).getStatusCode().is4xxClientError()).isTrue();
    }
    @Test @SuppressWarnings("unchecked") void concurrentJobCompletionReturnsTypedRetryableInsteadOfContradictory200(){
        var service=mock(NaverExtractionJobUseCase.class);var reader=mock(ReadExtractionCompletionUseCase.class);
        ObjectProvider<ExtractionJobUseCase> legacy=mock(ObjectProvider.class);ObjectProvider<ExtractionJobResultUseCase> results=mock(ObjectProvider.class);
        ObjectProvider<NaverExtractionJobUseCase> naver=mock(ObjectProvider.class);when(naver.getIfAvailable()).thenReturn(service);
        ObjectProvider<ReadExtractionCompletionUseCase> completions=mock(ObjectProvider.class);when(completions.getIfAvailable()).thenReturn(reader);
        var controller=new ExtractionJobController(legacy,results,CLOCK);ReflectionTestUtils.setField(controller,"naverUseCases",naver);ReflectionTestUtils.setField(controller,"completions",completions);
        var old=new ExtractionJobView(JOB,ExtractionJobStatus.PROCESSING,2,1,START,START.plusSeconds(900),START.plusSeconds(86400),null,null,false,null,false,ExtractionResultProfile.NAVER_V1,EPOCH,null);
        when(service.get(OWNER,JOB)).thenReturn(new ExtractionJobUseCase.Found(old,false));
        when(reader.read(OWNER,EPOCH,JOB)).thenReturn(new ReadExtractionCompletionUseCase.View("READY",3,SAVED));
        var request=new MockHttpServletRequest("GET","/api/v3/extraction-jobs/"+JOB);request.addHeader(ExtractionCompletionHeader.NAME,"hybrid-v1");request.addHeader("X-PinPop-Place-Contract","neutral-v2");
        var response=controller.get(JOB.toString(),request,authentication());
        assertThat(response.getStatusCode().isError()).isTrue();assertThat(new String(response.getBody(),java.nio.charset.StandardCharsets.UTF_8)).contains("INTERNAL_RETRYABLE");
    }
    @Test @SuppressWarnings("unchecked") void notificationReadsUseSnapshotAndRejectRacingItemOrSummary(){
        var service=mock(NaverExtractionNotificationUseCase.class);var reader=mock(ReadExtractionCompletionUseCase.class);
        when(reader.snapshot(any())).thenAnswer(i->((java.util.function.Supplier<?>)i.getArgument(0)).get());
        ObjectProvider<NaverExtractionNotificationUseCase> services=mock(ObjectProvider.class);when(services.getIfAvailable()).thenReturn(service);
        ObjectProvider<ReadExtractionCompletionUseCase> completions=mock(ObjectProvider.class);when(completions.getIfAvailable()).thenReturn(reader);
        var controller=new NaverExtractionNotificationController(services,CLOCK);ReflectionTestUtils.setField(controller,"completions",completions);
        var processing=new ExtractionNotificationUseCase.Item(JOB,1,ExtractionNotificationUseCase.Kind.PROCESSING,START,START,START.plusSeconds(86400),true);
        when(service.list(OWNER,20,null)).thenReturn(new NaverExtractionNotificationUseCase.Scoped<>(EPOCH,new ExtractionNotificationUseCase.Page(List.of(processing),null,null)));
        when(reader.read(OWNER,EPOCH,JOB)).thenReturn(new ReadExtractionCompletionUseCase.View("READY",3,SAVED));
        var list=new MockHttpServletRequest("GET","/api/v3/native-notifications/extractions");list.addHeader(ExtractionCompletionHeader.NAME,"hybrid-v1");list.addParameter("limit","20");
        var response=controller.list(list,authentication());assertThat(response.getStatusCode().isError()).isTrue();assertThat(new String(response.getBody(),java.nio.charset.StandardCharsets.UTF_8)).contains("INTERNAL_RETRYABLE");
        when(service.summary(OWNER)).thenReturn(new NaverExtractionNotificationUseCase.Scoped<>(EPOCH,new ExtractionNotificationUseCase.Summary(0,0,0,0,null,null)));
        when(reader.actionable(OWNER,EPOCH)).thenReturn(new ReadExtractionCompletionUseCase.Actionable(1,processing,ExtractionCompletion.action(ExtractionCompletion.Mode.HYBRID,ExtractionCompletion.Reason.PARTIAL_RESULT)));
        var summary=new MockHttpServletRequest("GET","/api/v3/native-notifications/extractions/summary");summary.addHeader(ExtractionCompletionHeader.NAME,"hybrid-v1");
        response=controller.summary(summary,authentication());assertThat(response.getStatusCode().isError()).isTrue();assertThat(new String(response.getBody(),java.nio.charset.StandardCharsets.UTF_8)).contains("INTERNAL_RETRYABLE");
        verify(reader,times(2)).snapshot(any());
    }
    static org.springframework.security.core.Authentication authentication(){return org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(com.pinpop.auth.application.port.in.session.RequestPrincipal.user(OWNER,UUID.randomUUID()),null,List.of());}
    @Test @SuppressWarnings("unchecked") void resolverReadsFreshCompletionButNeverAcknowledgesOrLoadsSelection(){
        var services=mock(NaverExtractionNotificationUseCase.class);var reader=mock(ReadExtractionCompletionUseCase.class);
        when(reader.snapshot(any())).thenAnswer(i->((java.util.function.Supplier<?>)i.getArgument(0)).get());
        ObjectProvider<NaverExtractionNotificationUseCase> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(services);
        ObjectProvider<ReadExtractionCompletionUseCase> completions=mock(ObjectProvider.class);when(completions.getIfAvailable()).thenReturn(reader);
        var controller=new NaverExtractionNotificationController(provider,CLOCK);ReflectionTestUtils.setField(controller,"completions",completions);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(com.pinpop.auth.application.port.in.session.RequestPrincipal.user(OWNER,UUID.randomUUID()),null,List.of());
        when(services.resolve(OWNER,"a".repeat(43))).thenReturn(new NaverExtractionNotificationUseCase.Scoped<>(EPOCH,new ExtractionNotificationUseCase.Resolution(JOB,null)));
        for(var completion:List.of(SAVED,ExtractionCompletion.action(ExtractionCompletion.Mode.HYBRID,ExtractionCompletion.Reason.PARTIAL_RESULT),ExtractionCompletion.unavailable(ExtractionCompletion.Mode.HYBRID))){
            when(reader.read(OWNER,EPOCH,JOB)).thenReturn(new ReadExtractionCompletionUseCase.View("READY",completion));
            var request=new MockHttpServletRequest("POST","/api/v3/native-notifications/resolutions");request.setContentType("application/json");request.addHeader(ExtractionCompletionHeader.NAME,"hybrid-v1");
            request.setContent(("{\"resumeId\":\""+"a".repeat(43)+"\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var response=controller.resolve(request,auth);assertThat(response.getStatusCode().value()).isEqualTo(200);
            var body=JSON.readTree(response.getBody());assertThat(body.path("target").asString()).isEqualTo(completion.outcome()==ExtractionCompletion.Outcome.UNAVAILABLE?"INBOX":"APP_ENTRY");assertThat(body.path("schemaVersion").asString()).isEqualTo("native-notification-resolution.v3");
        }
        verify(services,never()).markRead(any(),any(),anyLong());verify(services,never()).list(any(),anyInt(),any());verify(reader,never()).actionable(any(),any());
    }
}
