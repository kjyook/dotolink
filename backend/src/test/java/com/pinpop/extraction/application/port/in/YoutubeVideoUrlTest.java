package com.pinpop.extraction.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class YoutubeVideoUrlTest {
    private static final String VIDEO = "DemoPlace5_";
    private static final String CANONICAL = "https://www.youtube.com/watch?v=" + VIDEO;

    @Test
    void acceptedAliasesHaveTheSameCanonicalVideoAndSourceKey() {
        for (String alias : List.of(CANONICAL, "https://m.youtube.com/watch?t=10&v=" + VIDEO + "&si=share",
                "HTTPS://YOUTUBE.COM:443/shorts/" + VIDEO + "?si=share#fragment", "https://youtu.be/" + VIDEO + "?t=7")) {
            var video = YoutubeVideoUrl.parse(alias).orElseThrow();
            assertThat(video.videoId()).isEqualTo(VIDEO);
            assertThat(video.canonicalUrl()).isEqualTo(CANONICAL);
            assertThat(video.sourceEventKey()).isEqualTo("YOUTUBE:" + VIDEO);
        }
        assertThat(YoutubeVideoUrl.parseCanonical(CANONICAL)).isPresent();
        assertThat(YoutubeVideoUrl.parseCanonical("https://youtu.be/" + VIDEO)).isEmpty();
        assertThat(YoutubeVideoUrl.parse("https://youtu.be/DemoPlace7X")).isNotEqualTo(YoutubeVideoUrl.parse(CANONICAL));
    }

    @Test
    void rejectsAmbiguousAndNonVideoInputs() {
        for (String invalid : List.of(
                CANONICAL + " https://youtu.be/" + VIDEO,
                CANONICAL + "&v=" + VIDEO,
                CANONICAL + "&%76=" + VIDEO,
                CANONICAL + "&v",
                "http://youtu.be/" + VIDEO,
                "https://www.youtube.com.example.org/watch?v=" + VIDEO,
                "https://example.org@www.youtube.com/watch?v=" + VIDEO,
                "https://www.youtube.com:444/watch?v=" + VIDEO,
                "https://www.youtube.com:0443/watch?v=" + VIDEO,
                "https://www.youtube.com/watch?v=DemoPlace5%5F",
                "https://www.youtube.com/watch?v=DemoPlace5",
                "https://www.youtube.com/watch?v=DemoPlace5é",
                "https://youtu.be/" + VIDEO + "/extra",
                "https://www.youtube.com/shorts/" + VIDEO + "?v=" + VIDEO,
                "https://www.youtube.com/playlist?list=" + VIDEO,
                "https://www.youtube.com/live/" + VIDEO)) {
            assertThat(YoutubeVideoUrl.parse(invalid)).as(invalid).isEmpty();
        }
    }
}
