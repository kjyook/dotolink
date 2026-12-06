package com.pinpop.extractionjob.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.domain.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ExtractionJobAdmissionContractTest {
    @Test void absentOrUnknownNaverContractNeverEntersEvenACommittedReplay() {
        for(int operation=0;operation<3;operation++) for(String contract:Arrays.asList(null,"future-v3",""," neutral-v2")) {
            var f=new Fixture(false);
            assertThat(f.call(operation,contract)).as("operation %s contract %s",operation,contract)
                    .isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.PLACE_CONTRACT_REQUIRED));
            verifyNoInteractions(f.store);
        }
    }
    @Test void explicitV1AndV2CommittedReplaysSurviveProducerOffWhileOnlyV2MayProduceNew() {
        for(boolean producer:List.of(false,true)) for(int operation=0;operation<3;operation++) for(String contract:List.of("neutral-v1","neutral-v2")) {
            var f=new Fixture(producer);
            assertThat(f.call(operation,contract)).isInstanceOf(ExtractionJobUseCase.Found.class);
            var captured=org.mockito.ArgumentCaptor.forClass(ExtractionJobStore.AdmissionCommand.class);
            verify(f.store).admit(captured.capture());
            assertThat(captured.getValue().acceptingNaverNew()).isEqualTo(producer&&"neutral-v2".equals(contract));
            assertThat(captured.getValue().caller().resultProfile()).isEqualTo(ExtractionResultProfile.NAVER_V1);
        }
    }
    @Test void v1NewAdmissionStaysClosedAndHeaderlessLegacyReplayIsUnchanged() {
        for(int operation=0;operation<3;operation++) {
            var f=new Fixture(true);
            when(f.store.admit(any())).thenReturn(new ExtractionJobStore.Rejected(ExtractionJobUseCase.Reason.FEATURE_UNAVAILABLE));
            assertThat(f.call(operation,"neutral-v1")).isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.PLACE_CONTRACT_REQUIRED));
            verify(f.store).admit(argThat(command->!command.acceptingNaverNew()));
        }
        var f=new Fixture(false);
        assertThat(f.service.create(new ExtractionJobUseCase.CreateCommand(f.owner,f.session,Fixture.URL,f.request,null,ExtractionResultProfile.LEGACY_V1,null)))
                .isInstanceOf(ExtractionJobUseCase.Found.class);
        verify(f.store).admit(any());
    }
    @Test void usernameLinkReachesHostAndExtensionAdmissionWithExistingCanonicalAndNaverContract() {
        String raw="https://www.instagram.com/_ttochi__ct/p/DemoPlace1X/?igsh=fixture";
        for(boolean extension:List.of(false,true)) {
            var f=new Fixture(true);
            var result=extension
                    ? f.service.createFromExtension(new ExtractionJobUseCase.ExtensionCreateCommand(
                            f.owner,f.session,f.grant,1,null,null,raw,f.request,ExtractionResultProfile.NAVER_V1,"neutral-v2"))
                    : f.service.create(new ExtractionJobUseCase.CreateCommand(
                            f.owner,f.session,raw,f.request,null,ExtractionResultProfile.NAVER_V1,"neutral-v2"));
            assertThat(result).isInstanceOf(ExtractionJobUseCase.Found.class);
            var captured=org.mockito.ArgumentCaptor.forClass(ExtractionJobStore.AdmissionCommand.class);
            verify(f.store).admit(captured.capture());
            var command=captured.getValue();
            assertThat(command.submittedUrl()).isEqualTo(raw);
            assertThat(command.normalizedUrl()).isEqualTo("https://www.instagram.com/p/DemoPlace1X/");
            assertThat(command.clientRequestId()).isEqualTo(f.request);
            assertThat(command.caller().resultProfile()).isEqualTo(ExtractionResultProfile.NAVER_V1);
            assertThat(command.acceptingNaverNew()).isTrue();
        }
    }
    static final class Fixture {
        static final String URL="https://www.instagram.com/p/Boundary1/";
        final UUID owner=UUID.randomUUID(),session=UUID.randomUUID(),request=UUID.randomUUID(),parent=UUID.randomUUID(),grant=UUID.randomUUID();
        final ExtractionJobStore store=mock(ExtractionJobStore.class);
        final ExtractionJobService service;
        Fixture(boolean producer) {
            var clock=Clock.fixed(Instant.parse("2026-10-17T00:00:00Z"),ZoneOffset.UTC);
            var record=mock(ExtractionJobRecord.class);
            when(record.project(clock.instant())).thenReturn(mock(ExtractionJobView.class));
            when(store.admit(any())).thenReturn(new ExtractionJobStore.Replay(record));
            service=new ExtractionJobService(store,new com.pinpop.extraction.application.service.NormalizeInstagramUrlService(),
                    mock(ExtractionJobCursorCodec.class),clock,true,true).forNaver(mock(NaverResultAuthority.class),()->producer);
        }
        ExtractionJobUseCase.Result call(int operation,String contract) {
            return switch(operation) {
                case 0->service.create(new ExtractionJobUseCase.CreateCommand(owner,session,URL,request,null,ExtractionResultProfile.NAVER_V1,contract));
                case 1->service.retry(new ExtractionJobUseCase.RetryCommand(owner,session,parent,request,null,ExtractionResultProfile.NAVER_V1,contract));
                case 2->service.createFromExtension(new ExtractionJobUseCase.ExtensionCreateCommand(owner,session,grant,1,null,null,URL,request,ExtractionResultProfile.NAVER_V1,contract));
                default->throw new AssertionError(operation);
            };
        }
    }
}
