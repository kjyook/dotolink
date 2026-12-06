package com.pinpop.extraction.application.port.in;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TikTokPostUrlTest {

    @Test
    void normalizesPostAndShortIdentitiesWithoutEquatingThem() {
        var video = (TikTokPostUrl.Post) TikTokPostUrl.parse(
                "HTTPS://M.TIKTOK.COM:443/@sample.Name/video/7694871619164032276/?source=share#copy").orElseThrow();
        var photo = TikTokPostUrl.parseCanonical(
                "https://www.tiktok.com/@renamed/photo/7694871619164032276").orElseThrow();
        assertThat(video.normalizedUrl()).isEqualTo("https://www.tiktok.com/@sample.Name/video/7694871619164032276");
        assertThat(video.sourceEventKey()).isEqualTo(photo.sourceEventKey());
        assertThat(video.route()).isEqualTo(TikTokPostUrl.Route.VIDEO);
        assertThat(photo.route()).isEqualTo(TikTokPostUrl.Route.PHOTO);
        assertThat(TikTokPostUrl.parse("https://VT.TIKTOK.COM/SuB-1/?share=yes"))
                .get().satisfies(url -> assertThat(url.normalizedUrl()).isEqualTo("https://vt.tiktok.com/SuB-1"));
        assertThat(TikTokPostUrl.parse("https://tiktok.com/t/aBc/"))
                .get().satisfies(url -> assertThat(url.normalizedUrl()).isEqualTo("https://tiktok.com/t/aBc"));
        assertThat(TikTokPostUrl.parseCanonical("https://tiktok.com/t/aBc")).isEmpty();
    }

    @Test
    void rejectsNonPostRoutesAndAmbiguousOrOversizedInputs() {
        for (String url : new String[] {
                "https://www.tiktok.com.example.test/@sample/video/1",
                "http://www.tiktok.com/@sample/video/1",
                "https://www.tiktok.com:80/@sample/video/1",
                "https://www.tiktok.com/name@www.tiktok.com/@sample/video/1",
                "https://www.tiktok.com/@sample%2e/video/1",
                "https://www.tiktok.com/@sample./video/1",
                "https://www.tiktok.com/@sample/video/01",
                "https://www.tiktok.com/@sample/video/1/../2",
                "https://www.tiktok.com/@sample//video/1",
                "https://www.tiktok.com/short",
                "https://vt.tiktok.com/t/short",
                "https://vm.tiktok.com/@sample/video/1",
                "https://www.tiktok.com/@sample/video/1\nhttps://other.test",
                "https://www.tiktok.com/@sample/video/1?x=" + "가".repeat(700)
        }) {
            assertThat(TikTokPostUrl.parse(url)).as(url).isEmpty();
        }
    }
}
