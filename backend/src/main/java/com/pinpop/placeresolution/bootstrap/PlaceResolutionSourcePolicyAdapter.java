package com.pinpop.placeresolution.bootstrap;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.port.in.YoutubeVideoUrl;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionSourcePolicy;
import java.util.Enumeration;

public final class PlaceResolutionSourcePolicyAdapter implements PlaceResolutionSourcePolicy {
    @Override
    public String contractHeader() {
        return SocialSourceContract.HEADER;
    }

    @Override
    public Contract negotiate(Enumeration<String> headers) {
        var contract = SocialSourceContract.parse(headers);
        return new Contract(contract.wire(), contract == SocialSourceContract.MALFORMED,
                contract.includesTikTok(), contract.includesYoutube());
    }

    @Override
    public YoutubeLink classifyYoutubeLink(String rawUrl) {
        var video = YoutubeVideoUrl.parse(rawUrl);
        if (video.isEmpty()) return YoutubeLink.NONE;
        return video.get().canonicalUrl().equals(rawUrl) ? YoutubeLink.CANONICAL : YoutubeLink.ALIAS;
    }
}
