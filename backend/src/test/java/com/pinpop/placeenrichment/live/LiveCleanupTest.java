package com.pinpop.placeenrichment.live;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class LiveCleanupTest {
 @Test void normalProcessingFailureCanStillConfirmAllResourceShutdown()throws Exception {
  var cleanup=new LiveCleanup();try(var resource=cleanup.own(()->(AutoCloseable)()->{})){assertThat(cleanup.confirmed()).isFalse();}assertThat(cleanup.confirmed()).isTrue();
 }
 @Test void failingResourceShutdownIsNeverConfirmed()throws Exception {
  var cleanup=new LiveCleanup();assertThatThrownBy(()->{try(var resource=cleanup.own(()->(AutoCloseable)()->{throw new Exception();})) {}}).isInstanceOf(Exception.class);assertThat(cleanup.confirmed()).isFalse();
 }
 @Test void failingConstructorOrChildShutdownRemainUnknown()throws Exception {
  var cleanup=new LiveCleanup();assertThatThrownBy(()->cleanup.own(()->{throw new Exception();})).isInstanceOf(Exception.class);assertThat(cleanup.confirmed()).isFalse();
  var child=new LiveCleanup();try(var resource=child.own(()->(AutoCloseable)()->{})){}child.unconfirmed();assertThat(child.confirmed()).isFalse();
 }
}
