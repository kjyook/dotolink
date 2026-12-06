package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.*;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.GZIPOutputStream;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.extraction.infrastructure.publicdocument.InstagramStructuredCaptionParserTest.document;
import static com.pinpop.extraction.infrastructure.publicdocument.InstagramStructuredCaptionParserTest.media;
import static com.pinpop.extraction.infrastructure.publicdocument.InstagramStructuredCaptionParserTest.xdt;

class InstagramPublicDocumentAcquisitionTest {
    private static final String PATH="/p/TestCode123/";
    private static final DnsResolver LOOPBACK=new DnsResolver(){
        public InetAddress[] resolve(String host)throws UnknownHostException{return new InetAddress[]{InetAddress.getByName("127.0.0.1")};}
        public String resolveCanonicalHostname(String host){return host;}
    };
    @Test void anonymousRedirectDoesNotReplaySetCookieAndKeepsOneExactSource()throws Exception {
        var calls=new AtomicInteger();var headers=new CopyOnWriteArrayList<Map<String,List<String>>>();
        try(var fixture=new Fixture(exchange->{
            headers.add(new HashMap<>(exchange.getRequestHeaders()));
            if(calls.incrementAndGet()==1){exchange.getResponseHeaders().add("Set-Cookie","sessionid=private-sentinel; Path=/");exchange.getResponseHeaders().add("Location",PATH);exchange.sendResponseHeaders(302,-1);exchange.close();}
            else reply(exchange,200,html(),"text/html; charset=UTF-8",false);
        });var transport=fixture.transport()) {
            var result=transport.acquire(fixture.command());
            assertThat(result.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.ACCEPTED);
            assertThat(result.observation().caption()).isEqualTo("synthetic caption 끝");
            assertThat(result.physicalGets()).isEqualTo(2);assertThat(result.taskTerminated()).isTrue();
            assertThat(headers).hasSize(2);
            for(var h:headers){
                assertThat(h.keySet()).noneMatch(k->Set.of("cookie","authorization","referer").contains(k.toLowerCase(Locale.ROOT)));
                assertThat(h.entrySet()).anyMatch(e->e.getKey().equalsIgnoreCase("Accept-Language")&&e.getValue().equals(List.of("en-US")));
            }
        }
    }
    @Test void gzipIsDecodedOnceAndOversizedDecodedOrWireBodiesAreRejected()throws Exception {
        try(var fixture=new Fixture(e->reply(e,200,gzip(html()),"text/html",true));var transport=fixture.transport()) {
            var result=transport.acquire(fixture.command());assertThat(result.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.ACCEPTED);
            assertThat(result.decodedBytes()).isEqualTo(html().length);assertThat(result.wireBytes()).isLessThan(result.decodedBytes());
        }
        byte[] large="x".repeat(2*1024*1024+1).getBytes(StandardCharsets.UTF_8);
        for(boolean compressed:List.of(false,true))try(var fixture=new Fixture(e->reply(e,200,compressed?gzip(large):large,"text/html",compressed));var transport=fixture.transport()) {
            assertThat(transport.acquire(fixture.command()).reason()).isEqualTo(PublicDocumentAcquisition.Reason.BODY_LIMIT);
        }
    }
    @Test void rejectsTruncatedGzipInvalidUtf8AndAmbiguousContentType()throws Exception {
        for(String type:List.of("application/json","text/html; charset=latin1","text/html; charset=UTF-8; charset=UTF-8"))
            try(var fixture=new Fixture(e->reply(e,200,html(),type,false));var transport=fixture.transport()){
                assertThat(transport.acquire(fixture.command()).reason()).isEqualTo(PublicDocumentAcquisition.Reason.CONTENT_TYPE);
            }
        try(var fixture=new Fixture(e->reply(e,200,new byte[]{(byte)0xc3,0x28},"text/html",false));var transport=fixture.transport()) {
            assertThat(transport.acquire(fixture.command()).reason()).isEqualTo(PublicDocumentAcquisition.Reason.INVALID_ENCODING);
        }
        byte[] zipped=gzip(html());
        try(var fixture=new Fixture(e->reply(e,200,Arrays.copyOf(zipped,zipped.length-1),"text/html",true));var transport=fixture.transport()) {
            assertThat(transport.acquire(fixture.command()).reason()).isEqualTo(PublicDocumentAcquisition.Reason.INVALID_ENCODING);
        }
    }
    @Test void rateLimitRestrictionAndLoginRemainDifferentTerminalOutcomes()throws Exception {
        for(int status:List.of(429,404,410,401,403,503,304))try(var fixture=new Fixture(e->reply(e,status,new byte[0],"text/html",false));var transport=fixture.transport()) {
            var result=transport.acquire(fixture.command());
            var expected=switch(status){case 429->PublicDocumentAcquisition.Outcome.RATE_LIMITED;case 404,410->PublicDocumentAcquisition.Outcome.BLOCKED;case 401,403->PublicDocumentAcquisition.Outcome.UNCERTAIN;default->PublicDocumentAcquisition.Outcome.FAILED;};
            assertThat(result.outcome()).isEqualTo(expected);assertThat(result.taskTerminated()).isTrue();assertThat(result.physicalGets()).isOne();
        }
    }
    @Test void redirectsAreBoundedAndOffTargetIsNotFetched()throws Exception {
        var count=new AtomicInteger();
        try(var fixture=new Fixture(e->{count.incrementAndGet();e.getResponseHeaders().add("Location",PATH);e.sendResponseHeaders(302,-1);e.close();});var transport=fixture.transport()) {
            assertThat(transport.acquire(fixture.command()).reason()).isEqualTo(PublicDocumentAcquisition.Reason.TARGET_MISMATCH);assertThat(count).hasValue(3);
        }
        count.set(0);
        try(var fixture=new Fixture(e->{count.incrementAndGet();e.getResponseHeaders().add("Location","https://attacker.test/p/TestCode123/");e.sendResponseHeaders(302,-1);e.close();});var transport=fixture.transport()) {
            assertThat(transport.acquire(fixture.command()).reason()).isEqualTo(PublicDocumentAcquisition.Reason.TARGET_MISMATCH);assertThat(count).hasValue(1);
        }
    }
    @Test void challengeRedirectWithQueryIsBlockedBeforeAnySecondRequest() throws Exception {
        for(String path:List.of("/challenge/?next=%2Fp%2FTestCode123%2F", "/captcha/?x=1", "/accounts/suspended/?x=1")) {
            var count=new AtomicInteger();
            try(var fixture=new Fixture(e->{count.incrementAndGet();e.getResponseHeaders().add("Location","https://www.instagram.com"+path);e.sendResponseHeaders(302,-1);e.close();});
                var transport=new InstagramPublicDocumentAcquisition(Clock.systemUTC(),(uri,target)->{
                    if(!"127.0.0.1".equals(uri.getHost()))InstagramPublicDocumentAcquisition.validate(uri,publicTarget());
                },LOOPBACK)) {
                var result=transport.acquire(fixture.command());
                assertThat(result.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.BLOCKED);
                assertThat(result.reason()).isEqualTo(PublicDocumentAcquisition.Reason.RESTRICTED);
                assertThat(result.taskTerminated()).isTrue();assertThat(count).hasValue(1);
            }
        }
    }
    @Test void forbiddenResponseInspectsExplicitRestrictionButCanNeverAcceptCaption()throws Exception {
        for(int status:List.of(401,403))for(String title:List.of("Challenge • Instagram","CAPTCHA • Instagram","This Account is Private • Instagram","Login • Instagram","")) {
            byte[] body=InstagramMetadataCaptionParserTest.document("caption").replace("<head>","<head><title>"+title+"</title>").getBytes(StandardCharsets.UTF_8);
            try(var fixture=new Fixture(e->reply(e,status,body,"text/html",false));var transport=fixture.transport()) {
                var result=transport.acquire(fixture.command());
                assertThat(result.outcome()).isEqualTo(title.isEmpty()||title.startsWith("Login")?PublicDocumentAcquisition.Outcome.UNCERTAIN:PublicDocumentAcquisition.Outcome.BLOCKED);
                assertThat(result.observation()).isNull();assertThat(result.taskTerminated()).isTrue();
            }
        }
    }
    @Test void entityEncodedRestrictionBodyNeverBecomesFallbackOnOkOrForbidden()throws Exception {
        for(int status:List.of(200,403)) {
            byte[] body=InstagramMetadataCaptionParserTest.document("caption").replace("<body>","<body>Sorry, this page isn&#39;t available.").getBytes(StandardCharsets.UTF_8);
            try(var fixture=new Fixture(e->reply(e,status,body,"text/html",false));var transport=fixture.transport()) {
                assertThat(transport.acquire(fixture.command()).outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.BLOCKED);
            }
        }
    }
    @Test void dnsChecksEveryAddressAndReturnsTheExactValidatedSet()throws Exception {
        var publicIp=InetAddress.getByAddress(new byte[]{8,8,8,8});var privateIp=InetAddress.getByAddress(new byte[]{10,0,0,1});
        assertThatThrownBy(()->InstagramPublicDocumentAcquisition.checkedAddresses(new InetAddress[]{publicIp,privateIp})).isInstanceOf(UnknownHostException.class);
        assertThatThrownBy(()->InstagramPublicDocumentAcquisition.checkedAddresses(new InetAddress[]{privateIp,publicIp})).isInstanceOf(UnknownHostException.class);
        assertThatThrownBy(()->InstagramPublicDocumentAcquisition.checkedAddresses(new InetAddress[0])).isInstanceOf(UnknownHostException.class);
        var supplied=new InetAddress[]{publicIp};var pinned=InstagramPublicDocumentAcquisition.checkedAddresses(supplied);supplied[0]=privateIp;
        assertThat(pinned).containsExactly(publicIp);
    }
    @Test void slowBodyUsesOneDeadlineAndNoAcceptedLateCaption()throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var fixture=new Fixture(e->{e.getResponseHeaders().set("Content-Type","text/html");e.sendResponseHeaders(200,0);e.getResponseBody().write('<');e.getResponseBody().flush();entered.countDown();await(release);e.close();});var transport=fixture.transport()){
            var command=new PublicDocumentAcquisition.Command(fixture.target(),Duration.ofMillis(150),()->false);
            var result=transport.acquire(command);assertThat(entered.getCount()).isZero();assertThat(result.observation()).isNull();assertThat(result.durationNanos()).isLessThan(Duration.ofSeconds(2).toNanos());
        }finally{release.countDown();}
    }
    @Test void uninterruptibleDnsLikeTaskRetainsCapacityAndNeverClaimsTermination()throws Exception {
        var entered=new CountDownLatch(4);var release=new CountDownLatch(1);
        var validator=(InstagramPublicDocumentAcquisition.TargetValidator)(uri,target)->{entered.countDown();await(release);};
        var transport=new InstagramPublicDocumentAcquisition(Clock.systemUTC(),validator,LOOPBACK);
        try(var callers=Executors.newFixedThreadPool(4)) {
            List<Future<PublicDocumentAcquisition.Result>> results=new ArrayList<>();
            for(int i=0;i<4;i++)results.add(callers.submit(()->transport.acquire(new PublicDocumentAcquisition.Command(publicTarget(),Duration.ofMillis(200),()->false))));
            assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
            for(var future:results){var result=future.get(2,TimeUnit.SECONDS);assertThat(result.taskTerminated()).isFalse();assertThat(result.reason()).isEqualTo(PublicDocumentAcquisition.Reason.TERMINATION_UNKNOWN);}
            // All four execution slots remain occupied. A queued timeout performs no HTTP.
            var queued=transport.acquire(new PublicDocumentAcquisition.Command(publicTarget(),Duration.ofMillis(50),()->false));
            assertThat(queued.taskTerminated()).isTrue();assertThat(queued.physicalGets()).isZero();
        }finally{release.countDown();transport.close();}
    }
    @Test void preCancelledRequestDoesNotReachDnsOrHttp() {
        try(var transport=new InstagramPublicDocumentAcquisition(Clock.systemUTC(),(u,t)->{throw new AssertionError("dispatch");},LOOPBACK)) {
            var result=transport.acquire(new PublicDocumentAcquisition.Command(publicTarget(),Duration.ofSeconds(5),()->true));
            assertThat(result.reason()).isEqualTo(PublicDocumentAcquisition.Reason.CANCELLED);assertThat(result.physicalGets()).isZero();
        }
    }
    @Test void productionTargetAndAddressPolicyRejectsPrivateReservedAndRedirectEscapes()throws Exception {
        for(String address:List.of("127.0.0.1","10.0.0.1","169.254.169.254","100.64.0.1","192.0.2.1","192.88.99.1","3fff::1","198.51.100.1","203.0.113.1","::1","fc00::1","fe80::1","2001:db8::1","2002::1"))
            assertThat(InstagramPublicDocumentAcquisition.publicAddress(InetAddress.getByName(address))).as(address).isFalse();
        assertThat(InstagramPublicDocumentAcquisition.publicAddress(InetAddress.getByName("8.8.8.8"))).isTrue();
        for(String url:List.of("http://www.instagram.com/p/TestCode123/","https://www.instagram.com.attacker.test/p/TestCode123/","https://www.instagram.com/p/OtherCode/","https://www.instagram.com:444/p/TestCode123/","https://u@www.instagram.com/p/TestCode123/","https://www.instagram.com/p/%54estCode123/","https://127.0.0.1/p/TestCode123/"))
            assertThatThrownBy(()->InstagramPublicDocumentAcquisition.validate(URI.create(url),publicTarget())).isInstanceOf(InstagramPublicDocumentAcquisition.Failure.class);
        InstagramPublicDocumentAcquisition.validate(URI.create("https://www.instagram.com/test.author/p/TestCode123/"),publicTarget());
    }
    @Test void presentationRedirectIsFetchedWithoutQueryOrFragment() throws Exception {
        var seen=new CopyOnWriteArrayList<String>();
        try(var fixture=new Fixture(e->{
            seen.add(e.getRequestURI().toASCIIString());
            if(seen.size()==1){e.getResponseHeaders().add("Location",PATH+"?igsh=x&img_index=1&utm_source=bench#view");e.sendResponseHeaders(302,-1);e.close();}
            else reply(e,200,html(),"text/html",false);
        });var transport=fixture.transport()) {
            var result=transport.acquire(fixture.command());
            assertThat(result.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.ACCEPTED);
            assertThat(seen).containsExactly(PATH,PATH);
            assertThat(result.physicalGets()).isEqualTo(2);
        }
    }
    @Test void queryNormalizationNeverWidensTheProductionNetworkTarget() throws Exception {
        String base=publicTarget().normalizedUrl();
        for(String suffix:List.of("?igsh=x","?igshid=x&img_index=1&utm_source=x&utm_medium=x&utm_campaign=x&utm_content=x&utm_term=%ED%95%9C&igsh=x#view","#view"))
            assertThat(InstagramPublicDocumentAcquisition.normalizeRedirect(URI.create(base+suffix),publicTarget(),InstagramPublicDocumentAcquisition::validate)).isEqualTo(URI.create(base));
        for(String suffix:List.of("?unknown=x","?igSh=x","?igsh=a&igsh=b","?igsh="+"x".repeat(257),"?igsh=x&igshid=x&img_index=x&utm_source=x&utm_medium=x&utm_campaign=x&utm_content=x&utm_term=x&igsh=x","?igsh=%00","?igsh=%C3%28","?igsh=%C2%80","?=x","?"))
            assertThatThrownBy(()->InstagramPublicDocumentAcquisition.normalizeRedirect(URI.create(base+suffix),publicTarget(),InstagramPublicDocumentAcquisition::validate)).isInstanceOf(InstagramPublicDocumentAcquisition.Failure.class);
        for(String bad:List.of("https://attacker.test/p/TestCode123/?igsh=x","https://www.instagram.com/reel/TestCode123/?igsh=x","https://www.instagram.com/p/Different/?igsh=x","https://www.instagram.com/p/%54estCode123/?igsh=x","https://u@www.instagram.com/p/TestCode123/?igsh=x","https://www.instagram.com:444/p/TestCode123/?igsh=x"))
            assertThatThrownBy(()->InstagramPublicDocumentAcquisition.normalizeRedirect(URI.create(bad),publicTarget(),InstagramPublicDocumentAcquisition::validate)).isInstanceOf(InstagramPublicDocumentAcquisition.Failure.class);
    }
    @Test void aliasSuccessDetailAppearsOnlyAfterCompleteCaptionAndIdentityValidation() throws Exception {
        byte[] alias=InstagramMetadataCaptionParserTest.document("caption").replace("https://www.instagram.com/p/", "https://www.instagram.com/reel/").getBytes(StandardCharsets.UTF_8);
        try(var fixture=new Fixture(e->reply(e,200,alias,"text/html",false));var transport=fixture.transport()) {
            var result=transport.acquire(fixture.command());
            assertThat(result.reason()).isEqualTo(PublicDocumentAcquisition.Reason.VERIFIED);
            assertThat(result.detail()).isEqualTo(PublicDocumentAcquisition.Detail.VERIFIED_ROUTE_ALIAS);
        }
        byte[] conflict=new String(alias,StandardCharsets.UTF_8).replace("</head>","<meta property='og:url' content='https://www.instagram.com/p/Different/'></head>").getBytes(StandardCharsets.UTF_8);
        try(var fixture=new Fixture(e->reply(e,200,conflict,"text/html",false));var transport=fixture.transport()) {
            var result=transport.acquire(fixture.command());
            assertThat(result.observation()).isNull();
            assertThat(result.detail()).isEqualTo(PublicDocumentAcquisition.Detail.IDENTITY_SHORTCODE_MISMATCH);
        }
    }
    @Test void directTransportHandsOffRawCaptionWithoutReformattingIt() throws Exception {
        String caption = "  카페 오츠 ☕️\r\n주소: \"한글\" &amp;  ";
        byte[] body = InstagramMetadataCaptionParserTest.rawDocument(caption).getBytes(StandardCharsets.UTF_8);
        try (var fixture = new Fixture(e -> reply(e, 200, body, "text/html", false));
             var transport = fixture.transport()) {
            var result = transport.acquire(fixture.command());
            assertThat(result.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.ACCEPTED);
            assertThat(result.physicalGets()).isOne();
            assertThat(result.observation().format()).isEqualTo(PublicDocumentAcquisition.CaptionFormat.RAW);
            assertThat(result.observation().caption()).isEqualTo(caption);
        }
    }
    @Test void primaryJsonRecoveryUsesExactlyOneAnonymousGetAndDoesNotProvidePreview() throws Exception {
        String caption = "  오츠 ☕️\r\n주소 &amp;  ";
        String page = document(xdt(media(1, caption))).replace("</head>",
                "<meta property='og:image' content='https://scontent.cdninstagram.com/preview.jpg'></head>");
        var calls = new AtomicInteger();
        var headers = new AtomicReference<Headers>();
        try (var fixture = new Fixture(e -> {
            calls.incrementAndGet();
            headers.set(e.getRequestHeaders());
            reply(e, 200, page.getBytes(StandardCharsets.UTF_8), "text/html", false);
        }); var transport = fixture.transport()) {
            var result = transport.acquire(fixture.command());
            assertThat(result.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.ACCEPTED);
            assertThat(result.reason()).isEqualTo(PublicDocumentAcquisition.Reason.VERIFIED);
            assertThat(result.detail()).isEqualTo(PublicDocumentAcquisition.Detail.VERIFIED_PRIMARY_JSON);
            assertThat(result.location()).isEqualTo(PublicDocumentAcquisition.Location.DOCUMENT);
            assertThat(result.observation().format()).isEqualTo(PublicDocumentAcquisition.CaptionFormat.PRIMARY_JSON);
            assertThat(result.observation().caption()).isEqualTo(caption);
            assertThat(result.observation().previewUrl()).isNull();
            assertThat(result.physicalGets()).isOne();
            assertThat(calls).hasValue(1);
            assertThat(headers.get()).doesNotContainKeys("Cookie", "Authorization");
        }
    }

    @Test void primaryAgeGateOverridesMetadataOnlyWhenBoundToTheRequestedPost() throws Exception {
        String media = "{\"code\":\"TestCode123\",\"gating_ruling\":{\"gating_type\":3,\"title\":\"Age-restricted content\"}}";
        String page = document("{\"data\":{\"xig_polaris_media\":" + media + "}}")
                .replace("</head>", "<link rel='canonical' href='https://www.instagram.com/p/TestCode123/'>"
                        + "<meta property='og:description' content='A public caption'></head>");
        var blocked = fetchPage(200, page);
        assertThat(blocked.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.BLOCKED);
        assertThat(blocked.reason()).isEqualTo(PublicDocumentAcquisition.Reason.INSTAGRAM_AGE_RESTRICTED);
        assertThat(blocked.observation()).isNull();
        assertThat(fetchPage(200, page.replace("\"code\"", "\"shortcode\"")).reason())
                .isEqualTo(PublicDocumentAcquisition.Reason.INSTAGRAM_AGE_RESTRICTED);
        for (String explicit : List.of("true", "null", "\"unknown\"")) {
            var privatePage = page.replace("\"gating_ruling\"", "\"user\":{\"is_private\":" + explicit + "},\"gating_ruling\"");
            assertThat(fetchPage(200, privatePage).reason()).isEqualTo(PublicDocumentAcquisition.Reason.RESTRICTED);
        }
        assertThat(fetchPage(200,page.replace("\"gating_ruling\"","\"user\":{\"is_private\":false},\"gating_ruling\"")).reason())
                .isEqualTo(PublicDocumentAcquisition.Reason.INSTAGRAM_AGE_RESTRICTED);
        String array = document("{\"data\":[{\"xig_polaris_media\":" + media + "}]}");
        assertThat(fetchPage(200,array).reason()).isEqualTo(PublicDocumentAcquisition.Reason.INSTAGRAM_AGE_RESTRICTED);
        assertThat(fetchPage(200,array.replace("\"gating_ruling\"","\"if_not_gated_logged_out\":{\"user\":{\"is_private\":true}},\"gating_ruling\"")).reason())
                .isEqualTo(PublicDocumentAcquisition.Reason.RESTRICTED);
        assertThat(fetchPage(200,array.replace("\"data\":[","\"suggested\":[" )).reason())
                .isNotEqualTo(PublicDocumentAcquisition.Reason.INSTAGRAM_AGE_RESTRICTED);
        String privatePrimary = "<script type='application/json'>{\"data\":{\"xig_polaris_media\":"
                + "{\"code\":\"TestCode123\",\"user\":{\"is_private\":true}}}}</script>";
        assertThat(fetchPage(200,page.replace("</body>",privatePrimary + "</body>")).reason())
                .isEqualTo(PublicDocumentAcquisition.Reason.RESTRICTED);
        for (String other : List.of(page.replace("\"TestCode123\"", "\"OtherCode\""),
                page.replace("\"gating_type\":3", "\"gating_type\":\"3\""), page.replace("Age-restricted content","Log in"),
                page.replace("\"gating_ruling\"", "\"seo_canonical_url\":\"https://www.instagram.com/p/OtherCode/\",\"gating_ruling\""),
                page.replace("xig_polaris_media","suggested_media"))) {
            assertThat(fetchPage(200, other).detail()).isEqualTo(PublicDocumentAcquisition.Detail.VERIFIED);
        }
        assertThat(fetchPage(403, page.replace("\"gating_type\":3","\"gating_type\":1")).reason())
                .isNotEqualTo(PublicDocumentAcquisition.Reason.INSTAGRAM_AGE_RESTRICTED);
    }

    @Test void identityDeclarationAlwaysKeepsTheExistingMetadataPath() throws Exception {
        String page = document(xdt(media(1, "json caption")));
        String metadata = "<meta property='og:description' content='metadata caption'>";
        String link = "<link rel='canonical' href='https://www.instagram.com/p/TestCode123/'>";
        var pages = new LinkedHashMap<String, PublicDocumentAcquisition.Detail>();
        pages.put(page.replace("</head>", metadata + link + "</head>")
                .replace("<script type=", "<script type='text/plain' type="), PublicDocumentAcquisition.Detail.VERIFIED);
        pages.put(page.replace("</head>", link + "</head>"), PublicDocumentAcquisition.Detail.CAPTION_CHANNEL_MISSING);
        pages.put(page.replace("</head>", metadata + link.replace("TestCode123", "OtherCode") + "</head>"),
                PublicDocumentAcquisition.Detail.IDENTITY_SHORTCODE_MISMATCH);
        pages.put(page.replace("</head>", metadata + "<meta property='og:url' content=''></head>"),
                PublicDocumentAcquisition.Detail.IDENTITY_URL_INVALID);
        for (var entry : pages.entrySet()) {
            var result = fetchPage(200, entry.getKey());
            assertThat(result.detail()).isEqualTo(entry.getValue());
            if (result.outcome() == PublicDocumentAcquisition.Outcome.ACCEPTED) {
                assertThat(result.observation().caption()).isEqualTo("metadata caption");
            } else {
                assertThat(result.observation()).isNull();
            }
        }
    }

    @Test void primaryJsonDoesNotRecoverHttpErrorsLoginRestrictionOrIncompleteDocuments() throws Exception {
        String json = xdt(media(1, "a caption"));
        String page = document(json);
        for (int status : List.of(401, 403, 429)) {
            assertThat(fetchPage(status, page).observation()).isNull();
        }
        assertThat(fetchPage(200, page.replace("</html>", "")).reason())
                .isEqualTo(PublicDocumentAcquisition.Reason.INCOMPLETE_DOCUMENT);
        assertThat(fetchPage(200, page.replace("</head>", "<title>Login • Instagram</title></head>")).reason())
                .isEqualTo(PublicDocumentAcquisition.Reason.LOGIN_SHELL);
        assertThat(fetchPage(200, page.replace("TestCode123", "OtherCode")).detail())
                .isEqualTo(PublicDocumentAcquisition.Detail.IDENTITY_TAG_MISSING);
        for (String restricted : List.of(
                json.replace("\"media_type\"", "\"user\":{\"is_private\":true},\"media_type\""),
                json.replace("\"media_type\"", "\"gating_ruling\":\"LIMITED\",\"media_type\""))) {
            var result = fetchPage(200, document(restricted));
            assertThat(result.outcome()).isEqualTo(PublicDocumentAcquisition.Outcome.BLOCKED);
            assertThat(result.reason()).isEqualTo(PublicDocumentAcquisition.Reason.RESTRICTED);
            assertThat(result.observation()).isNull();
        }
    }

    private static PublicDocumentAcquisition.Result fetchPage(int status, String page) throws Exception {
        var calls = new AtomicInteger();
        try (var fixture = new Fixture(e -> {
            calls.incrementAndGet();
            reply(e, status, page.getBytes(StandardCharsets.UTF_8), "text/html", false);
        }); var transport = fixture.transport()) {
            var result = transport.acquire(fixture.command());
            assertThat(result.physicalGets()).isOne();
            assertThat(calls).hasValue(1);
            return result;
        }
    }

    private static NormalizedInstagramUrl publicTarget(){return new NormalizedInstagramUrl("https://www.instagram.com"+PATH,"www.instagram.com",InputRouteKind.POST,"TestCode123");}
    private static byte[] html(){return InstagramMetadataCaptionParserTest.document("synthetic caption 끝").getBytes(StandardCharsets.UTF_8);}
    private static byte[] gzip(byte[] value)throws IOException{var out=new ByteArrayOutputStream();try(var gz=new GZIPOutputStream(out)){gz.write(value);}return out.toByteArray();}
    private static void reply(HttpExchange e,int status,byte[] bytes,String type,boolean gzip)throws IOException {
        e.getResponseHeaders().set("Content-Type",type);if(gzip)e.getResponseHeaders().set("Content-Encoding","gzip");e.sendResponseHeaders(status,bytes.length==0?-1:bytes.length);
        try(e){if(bytes.length>0)e.getResponseBody().write(bytes);}
    }
    private static void await(CountDownLatch latch){boolean interrupted=false;while(latch.getCount()!=0)try{latch.await();}catch(InterruptedException ignored){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
    @FunctionalInterface interface Handler{void handle(HttpExchange e)throws IOException;}
    private static final class Fixture implements AutoCloseable {
        final HttpServer server;final ExecutorService executor=Executors.newCachedThreadPool();
        Fixture(Handler handler)throws IOException{server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",handler::handle);server.setExecutor(executor);server.start();}
        NormalizedInstagramUrl target(){return new NormalizedInstagramUrl("http://127.0.0.1:"+server.getAddress().getPort()+PATH,"www.instagram.com",InputRouteKind.POST,"TestCode123");}
        PublicDocumentAcquisition.Command command(){return new PublicDocumentAcquisition.Command(target(),Duration.ofSeconds(5),()->false);}
        InstagramPublicDocumentAcquisition transport(){return new InstagramPublicDocumentAcquisition(Clock.systemUTC(),(u,t)->{
            if(!"127.0.0.1".equals(u.getHost())||u.getPort()!=server.getAddress().getPort()||!u.getPath().equals(PATH))throw new InstagramPublicDocumentAcquisition.Failure(PublicDocumentAcquisition.Reason.TARGET_MISMATCH);
        },LOOPBACK);}
        public void close(){server.stop(0);executor.shutdownNow();}
    }
}
