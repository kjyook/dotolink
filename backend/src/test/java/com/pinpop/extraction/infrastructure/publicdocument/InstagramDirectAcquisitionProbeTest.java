package com.pinpop.extraction.infrastructure.publicdocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;
class InstagramDirectAcquisitionProbeTest {
    @TempDir Path root;
    @Test void noArgumentsIsDryRunWithoutTransport()throws Exception{InstagramDirectAcquisitionProbe.main(new String[0]);}
    @Test void wrongManifestCannotReachTransportOrCreateResult()throws Exception{
        Path p=root.resolve("input.json");Files.writeString(p,"[]");
        assertThatThrownBy(()->InstagramDirectAcquisitionProbe.main(new String[]{"live",p.toString(),InstagramDirectAcquisitionProbe.INPUT_SHA,root.resolve("result").toString(),"a".repeat(40),"before","local-mac-network"})).isInstanceOf(IllegalArgumentException.class);
        assertThat(root.resolve("result")).doesNotExist();
    }
    @Test void invalidModeOrSourceCannotReachTransport() {
        assertThatThrownBy(()->InstagramDirectAcquisitionProbe.main(new String[]{"retry","ignored","ignored","ignored","bad","before","local"})).isInstanceOf(IllegalArgumentException.class);
    }
}
