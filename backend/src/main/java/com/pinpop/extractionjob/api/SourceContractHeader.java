package com.pinpop.extractionjob.api;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

final class SourceContractHeader {
    private SourceContractHeader() {}

    static SocialSourceContract read(HttpServletRequest request) {
        return SocialSourceContract.parse(request.getHeaders(SocialSourceContract.HEADER));
    }

    static boolean tiktok(HttpServletRequest request) {
        return read(request).includesTikTok();
    }

    static ResponseEntity<byte[]> echo(HttpServletRequest request, ResponseEntity<byte[]> response) {
        String selector = read(request).wire();
        if (selector == null || !response.getStatusCode().is2xxSuccessful()) return response;
        var headers = new HttpHeaders();
        headers.putAll(response.getHeaders());
        headers.set(SocialSourceContract.HEADER, selector);
        return new ResponseEntity<>(response.getBody(), headers, response.getStatusCode());
    }

    static boolean invalid(HttpServletRequest request) {
        return read(request) == SocialSourceContract.MALFORMED;
    }
}
