package com.pinpop.savedplacecard.integration;
import com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController;
import com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch;
import com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase;
import java.util.*;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class SharedImageHttpBoundaryTest {
 @Test void distantFiniteRightsStillStreamBoundedNoStoreBytes()throws Exception{
  var owner=UUID.randomUUID();var card=UUID.randomUUID();var id=UUID.randomUUID();var service=mock(SharedSavedPlaceEnrichmentUseCase.class);var objects=mock(ReadSharedImageObjectUseCase.class);var now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);var data="RIFF0000WEBPsynthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
  when(service.image(owner,card,id)).thenReturn(new SharedSavedPlaceEnrichmentUseCase.ImageGrant(UUID.randomUUID(),"synthetic",now,Instant.parse("9999-12-31T23:59:59Z")));when(objects.ready()).thenReturn(true);when(objects.read(eq(id),eq("synthetic"),any())).thenReturn(data);
  var beans=new org.springframework.beans.factory.support.StaticListableBeanFactory();beans.addBean("service",service);beans.addBean("objects",objects);var controller=new SharedSavedPlaceEnrichmentController(beans.getBeanProvider(SharedSavedPlaceEnrichmentUseCase.class),new org.springframework.mock.env.MockEnvironment(),beans.getBeanProvider(ReadSharedImageObjectUseCase.class));
  var async=mock(jakarta.servlet.AsyncContext.class);doAnswer(i->{((Runnable)i.getArgument(0)).run();return null;}).when(async).start(any());
  var request=new org.springframework.mock.web.MockHttpServletRequest(){@Override public jakarta.servlet.AsyncContext startAsync(){return async;}};request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.addHeader("X-PinPop-Enrichment-Contract","shared-place-v1");
  var bytes=new java.io.ByteArrayOutputStream();var response=new org.springframework.mock.web.MockHttpServletResponse(){@Override public jakarta.servlet.ServletOutputStream getOutputStream(){return new jakarta.servlet.ServletOutputStream(){public boolean isReady(){return true;}public void write(int value){bytes.write(value);}public void setWriteListener(jakarta.servlet.WriteListener listener){try{listener.onWritePossible();}catch(java.io.IOException e){throw new IllegalStateException(e);}}};}};
  controller.image(card.toString(),id.toString(),request,response,new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(new PlaceImageBatch.Principal(owner),null,List.of()));
  assertThat(response.getStatus()).isEqualTo(200);assertThat(response.getHeader("Cache-Control")).isEqualTo("private, no-store");assertThat(bytes.toByteArray()).isEqualTo(data);verify(async).complete();verify(service,times(2)).image(owner,card,id);
 }
}
