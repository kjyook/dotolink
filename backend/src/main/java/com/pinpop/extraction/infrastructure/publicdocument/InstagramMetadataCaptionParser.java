package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition.CaptionFormat;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition.Detail;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition.Location;
import com.pinpop.extraction.application.port.out.PreviewContract;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.Month;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/** Reads caption metadata without imposing XML layout rules on the surrounding HTML. */
final class InstagramMetadataCaptionParser {
    static final String PROFILE = "SERVER_META_CAPTION_EN_V2";
    enum Reason { UNSUPPORTED_METADATA, TARGET_MISMATCH, INCOMPLETE_DOCUMENT, CAPTION_LIMIT, INVALID_ENCODING, LOGIN_SHELL, RESTRICTED, INSTAGRAM_AGE_RESTRICTED, DEADLINE }
    static final class Rejected extends Exception {
        private final Reason reason;
        private final Detail detail;
        private final Location location;
        Rejected(Reason reason) { this(reason, Detail.DETAIL_NOT_EVALUATED, Location.NOT_EVALUATED); }
        Rejected(Reason reason, Detail detail, Location location) { super(reason.name()); this.reason=reason; this.detail=detail; this.location=location; }
        Detail detail() { return detail; }
        Location location() { return location; }
        Reason reason() { return reason; }
    }
    record Parsed(String caption, String previewUrl, boolean routeAlias, CaptionFormat format) {
        @Override public String toString() { return "ParsedInstagramCaption[redacted]"; }
    }
    private record Wrapper(String author, LocalDate date, String caption) {
        @Override public String toString() { return "CaptionWrapper[redacted]"; }
    }
    record Tag(String name, boolean closing, boolean selfClosing, Map<String, String> attributes) { }
    private record CaptionMeta(String value, Set<String> channels, boolean standardOpenGraph) {
        @Override public String toString() { return "CaptionMeta[redacted]"; }
    }
    private record CaptionText(String text, String author, CaptionFormat format) {
        @Override public String toString() { return "CaptionText[redacted]"; }
    }
    private record Document(Map<String, List<String>> metas, List<CaptionMeta> captions,
                            List<String> identities, List<String> scripts) { }
    private record Identity(String author, boolean routeAlias) { }
    private static final Set<String> CAPTION_CHANNELS = Set.of("description", "og:description", "twitter:description");
    private static final Set<String> VOID = Set.of("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr");
    private static final Set<String> RAW = Set.of("script", "style", "title", "textarea", "noscript");
    private static final Pattern WRAPPER = Pattern.compile(
            "(?:(?:[0-9][0-9.,]*[KMB]?) likes?(?:, (?:[0-9][0-9.,]*[KMB]?) comments?)? - )?"
            + "([A-Za-z0-9._]{1,30}) (?:-|on) (January|February|March|April|May|June|July|August|September|October|November|December) "
            + "([0-9]{1,2}), ([0-9]{4})[\\u200e\\u200f]*: \"(.*)\"\\.?[\\s\\u200e\\u200f]*", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern WRAPPER_PREFIX = Pattern.compile(
            "(?:[0-9][0-9.,]*[KMB]? likes?(?:, [0-9][0-9.,]*[KMB]? comments?)? - "
            + "|[A-Za-z0-9._]{1,30} (?:-|on) (?:January|February|March|April|May|June|July|August|September|October|November|December) [0-9])",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> GENERIC_DESCRIPTION = Set.of("instagram", "log in • instagram",
            "login • instagram", "instagram • log in", "see instagram photos and videos",
            "create an account or log in to instagram",
            "create an account or log in to instagram - share what you're into with the people who get you.",
            "인스타그램");
    private static final Pattern IDENTITY = Pattern.compile("/(?:([A-Za-z0-9._]{1,30})/)?(p|reel|reels)/([A-Za-z0-9_-]{5,64})/?");

    Parsed parse(String html, NormalizedInstagramUrl target, long deadline) throws Rejected {
        Document document = verifiedGateDocument(html, target, deadline, true);
        requireIdentities(document);
        CaptionText caption = metadataCaption(document, deadline, false);
        if (caption == null) throw captionFailure(Detail.CAPTION_CHANNEL_MISSING);
        boolean routeAlias = validateCaptionIdentities(document.identities(), target, caption.author());
        String preview = null;
        List<String> images = document.metas().get("og:image");
        if (images != null && images.size() == 1) {
            try { preview = PreviewContract.requireSourcePreviewUrl(images.getFirst(), "source preview"); }
            catch (IllegalArgumentException invalid) { /* Optional preview never changes caption eligibility. */ }
        }
        check(deadline);
        return new Parsed(caption.text(), preview, routeAlias, caption.format());
    }

    Parsed parseWithPrimaryJson(String html, NormalizedInstagramUrl target, long deadline) throws Rejected {
        try {
            return parse(html, target, deadline);
        } catch (Rejected metadataFailure) {
            if (metadataFailure.detail() != Detail.IDENTITY_TAG_MISSING) throw metadataFailure;
            try {
                Document document = scan(html, deadline, true);
                String caption = new InstagramStructuredCaptionParser().parse(document.scripts(), target, deadline);
                return new Parsed(caption, null, false, CaptionFormat.PRIMARY_JSON);
            } catch (Rejected recoveryFailure) {
                if (recoveryFailure.reason() == Reason.RESTRICTED
                        || recoveryFailure.reason() == Reason.DEADLINE
                        || recoveryFailure.reason() == Reason.LOGIN_SHELL) throw recoveryFailure;
                throw metadataFailure;
            }
        }
    }

    InstagramStructuredPhotoParser.Post parsePhotos(String html, NormalizedInstagramUrl target, long deadline)
            throws Rejected {
        Document document = verifiedGateDocument(html, target, deadline, false);
        requireIdentities(document);
        var post = new InstagramStructuredPhotoParser().parse(document.scripts(), target, deadline);
        for (String value : document.identities()) {
            if (identity(value, target, post.author()))
                throw identityFailure(Detail.IDENTITY_ROUTE_MISMATCH);
        }
        try {
            CaptionText caption = metadataCaption(document, deadline, true);
            if (caption == null) return post;
            if (caption.author() != null && !caption.author().equals(post.author()))
                throw identityFailure(Detail.IDENTITY_AUTHOR_MISMATCH);
            if (post.explicitCaption() && caption.text().equals(post.caption())) return post;
        } catch (Rejected rejected) {
            if (rejected.location() != Location.CAPTION) throw rejected;
        }
        return post.withoutCaption();
    }

    private Document verifiedGateDocument(String html, NormalizedInstagramUrl target, long deadline, boolean metadataOnly) throws Rejected {
        Document document = scan(html, deadline, true, metadataOnly);
        try {
            new InstagramStructuredCaptionParser().checkAgeRestriction(document.scripts(), target, deadline);
        } catch (Rejected restriction) {
            if (restriction.reason() == Reason.INSTAGRAM_AGE_RESTRICTED)
                for (String identity : document.identities()) parseIdentity(identity, target);
            throw restriction;
        }
        return document;
    }

    private Document scan(String html, long deadline, boolean collectScripts) throws Rejected {
        return scan(html, deadline, collectScripts, false);
    }

    private Document scan(String html, long deadline, boolean collectScripts, boolean metadataOnly) throws Rejected {
        check(deadline);
        if (html == null || html.length() > 2 * 1024 * 1024) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
        unicode(html);
        if (html.getBytes(StandardCharsets.UTF_8).length > 2 * 1024 * 1024) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
        var scan = new Scanner(html, deadline);
        var stack = new ArrayDeque<String>();
        var metas = new HashMap<String, List<String>>();
        var captions = new ArrayList<CaptionMeta>();
        var canonicals = new ArrayList<String>();
        var scripts = new ArrayList<String>();
        boolean hadHtml = false, hadHead = false, hadBody = false, finished = false;
        int templates = 0;
        String title = null;
        while (!scan.end()) {
            check(deadline);
            String text = scan.text();
            if (!text.isBlank() && (stack.isEmpty() || stack.peek().equals("head"))) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
            if (templates == 0 && stack.contains("body") && text.length() <= 512 && Set.of("Sorry, this page isn't available.", "This account is private", "This content isn't available in your region", "Complete the CAPTCHA to continue").contains(decode(text, deadline).strip()))
                throw new Rejected(Reason.RESTRICTED);
            if (scan.end()) break;
            if (scan.commentOrDoctype()) continue;
            Tag tag = scan.tag(!hadHead || stack.contains("head"), collectScripts, metadataOnly);
            String name = tag.name();
            if (finished) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
            // Body layout, SVG, optional end tags and unrelated attributes do not
            // determine the caption. Continue scanning raw elements and access
            // markers, but do not validate the body's decorative tree as XML.
            if (hadBody) {
                if (name.equals("template")) templates = Math.max(0, templates + (tag.closing() ? -1 : 1));
                if (templates == 0 && tag.closing() && name.equals("html")) { stack.clear(); finished = true; }
                else if (templates == 0 && tag.closing() && name.equals("body") && "body".equals(stack.peek())) stack.pop();
                else if (!tag.closing() && !tag.selfClosing() && RAW.contains(name)) {
                    String value = scan.raw(name);
                    if (collectScripts && templates == 0 && isJsonScript(tag)) scripts.add(value);
                }
                continue;
            }
            if (tag.closing()) {
                if (stack.isEmpty() || !stack.pop().equals(name)) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                if (name.equals("template")) templates--;
                if (name.equals("html")) finished = true;
                continue;
            }
            if (name.equals("html")) {
                if (hadHtml || !stack.isEmpty()) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                hadHtml = true;
            } else if (name.equals("head")) {
                if (hadHead || !"html".equals(stack.peek()) || hadBody) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                hadHead = true;
            } else if (name.equals("body")) {
                if (hadBody || !hadHead || !"html".equals(stack.peek())) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                hadBody = true;
            } else if (stack.isEmpty()) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
            if (stack.contains("head") && templates == 0 && !Set.of("base", "link", "meta", "title", "script", "style", "noscript", "template").contains(name))
                throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
            boolean inHead = "head".equals(stack.peek()) && templates == 0;
            if (inHead && name.equals("link")) {
                String rel = tag.attributes().getOrDefault("rel", "");
                if (Arrays.stream(rel.toLowerCase(Locale.ROOT).split("[\\t\\n\\f\\r ]+")).anyMatch("canonical"::equals))
                    canonicals.add(required(tag, "href"));
            }
            if (inHead && name.equals("meta")) {
                String property = tag.attributes().get("property"), metaName = tag.attributes().get("name");
                var keys = new LinkedHashSet<String>();
                if (property != null) keys.add(property.toLowerCase(Locale.ROOT));
                if (metaName != null) keys.add(metaName.toLowerCase(Locale.ROOT));
                var channels = new HashSet<>(keys);
                channels.retainAll(CAPTION_CHANNELS);
                if (!channels.isEmpty()) {
                    String content = tag.attributes().get("content");
                    if (content == null) throw captionFailure(Detail.CAPTION_CONTENT_MISSING);
                    captions.add(new CaptionMeta(content, Set.copyOf(channels), "og:description".equalsIgnoreCase(property)));
                }
                for (String key : keys) {
                    if (Set.of("og:url", "og:image").contains(key))
                        metas.computeIfAbsent(key, ignored -> new ArrayList<>()).add(required(tag, "content"));
                    if (key.equals("instagram:caption:truncated") && "true".equalsIgnoreCase(tag.attributes().get("content")))
                        throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                }
            }
            if (RAW.contains(name)) {
                if (tag.selfClosing()) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                String value = scan.raw(name);
                if (collectScripts && inHead && isJsonScript(tag)) scripts.add(value);
                if (inHead && name.equals("title")) {
                    title = decode(value, deadline);
                    if (Set.of("Page Not Found • Instagram", "This Account is Private • Instagram", "Challenge • Instagram", "CAPTCHA • Instagram").contains(title))
                        throw new Rejected(Reason.RESTRICTED);
                }
            } else if (!VOID.contains(name)) {
                if (tag.selfClosing()) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                stack.push(name);
                if (name.equals("template")) templates++;
                if (stack.size() > 64) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
            }
        }
        if (!finished || !hadHtml || !hadHead || !hadBody || !stack.isEmpty()) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
        if (Set.of("Login • Instagram", "Log in • Instagram", "Instagram • Log in").contains(Objects.toString(title, "")))
            throw new Rejected(Reason.LOGIN_SHELL);
        if (Set.of("Page Not Found • Instagram", "This Account is Private • Instagram", "Challenge • Instagram").contains(Objects.toString(title, "")))
            throw new Rejected(Reason.RESTRICTED);
        // Either real identity tag can bind the document. Any supplied identity
        // still has to agree; duplicated identical tags are harmless.
        var identities = new ArrayList<String>(canonicals);
        identities.addAll(metas.getOrDefault("og:url", List.of()));
        return new Document(metas, captions, identities, scripts);
    }

    private static void requireIdentities(Document document) throws Rejected {
        if (document.identities().isEmpty()) throw identityFailure(Detail.IDENTITY_TAG_MISSING);
    }

    private static boolean isJsonScript(Tag tag) {
        return tag.name().equals("script") && !tag.attributes().containsKey("src")
                && "application/json".equalsIgnoreCase(tag.attributes().get("type"));
    }

    private static CaptionText metadataCaption(Document document, long deadline, boolean allowEmpty) throws Rejected {
        if (document.captions().isEmpty()) return null;
        String text = null;
        Wrapper wrapper = null;
        boolean hasRaw = false;
        boolean hasOpenGraph = false;
        var independentlyDeclaredChannels = new HashSet<String>();
        for (CaptionMeta tag : document.captions()) {
            check(deadline);
            String value = tag.value();
            if (value.length() > 65_536) throw new Rejected(Reason.CAPTION_LIMIT);
            var match = WRAPPER.matcher(value);
            String candidate;
            if (match.matches()) {
                final LocalDate date;
                try {
                    date = LocalDate.of(Integer.parseInt(match.group(4)),
                            Month.valueOf(match.group(2).toUpperCase(Locale.ROOT)), Integer.parseInt(match.group(3)));
                } catch (RuntimeException invalid) {
                    throw captionFailure(Detail.CAPTION_DATE_INVALID);
                }
                if (date.getYear() < 1) throw captionFailure(Detail.CAPTION_DATE_INVALID);
                candidate = validateCaptionText(match.group(5), deadline, allowEmpty);
                var current = new Wrapper(match.group(1).toLowerCase(Locale.ROOT), date, candidate);
                if (wrapper != null && !wrapper.equals(current)) throw captionFailure(Detail.CAPTION_CHANNEL_CONFLICT);
                wrapper = current;
            } else {
                if (WRAPPER_PREFIX.matcher(value).lookingAt()) throw captionFailure(Detail.CAPTION_WRAPPER_UNSUPPORTED);
                candidate = validateCaptionText(value, deadline, false);
                if (GENERIC_DESCRIPTION.contains(candidate.strip().toLowerCase(Locale.ROOT)))
                    throw captionFailure(Detail.CAPTION_WRAPPER_UNSUPPORTED);
                hasRaw = true;
            }
            if (text != null && !text.equals(candidate)) throw captionFailure(Detail.CAPTION_CHANNEL_CONFLICT);
            text = candidate;
            hasOpenGraph |= tag.standardOpenGraph();
            if (tag.channels().size() == 1) independentlyDeclaredChannels.add(tag.channels().iterator().next());
        }
        if (hasRaw && !hasOpenGraph && independentlyDeclaredChannels.size() < 2)
            throw captionFailure(Detail.CAPTION_WRAPPER_UNSUPPORTED);
        return new CaptionText(text, wrapper == null ? null : wrapper.author(),
                hasRaw ? CaptionFormat.RAW : CaptionFormat.ENGLISH_WRAPPER);
    }

    static String validatePrimaryJsonCaption(String caption, long deadline) throws Rejected {
        String forValidation = PreviewContract.trimContractWhitespace(caption);
        String text = validateCaptionText(caption, forValidation, deadline, false);
        if (GENERIC_DESCRIPTION.contains(forValidation.toLowerCase(Locale.ROOT))) {
            throw captionFailure(Detail.CAPTION_WRAPPER_UNSUPPORTED);
        }
        return text;
    }

    private static String validateCaptionText(String caption, long deadline, boolean allowEmpty) throws Rejected {
        return validateCaptionText(caption, caption.stripTrailing(), deadline, allowEmpty);
    }

    private static String validateCaptionText(String caption, String tail, long deadline, boolean allowEmpty) throws Rejected {
        if (PreviewContract.trimContractWhitespace(caption).isEmpty()) {
            if (!allowEmpty) throw captionFailure(Detail.CAPTION_EMPTY);
            return "";
        }
        if (tail.endsWith("…") || tail.endsWith("...")) throw captionFailure(Detail.CAPTION_TRUNCATION_MARKER);
        unicode(caption);
        if (caption.getBytes(StandardCharsets.UTF_8).length > PreviewContract.CAPTION_MAX_BYTES)
            throw new Rejected(Reason.CAPTION_LIMIT);
        check(deadline);
        return caption;
    }

    private static boolean validateCaptionIdentities(List<String> values, NormalizedInstagramUrl target,
                                                     String knownAuthor) throws Rejected {
        boolean routeAlias = false;
        boolean hasAuthorFreeIdentity = false;
        String author = knownAuthor;
        for (String value : values) {
            var identity = parseIdentity(value, target);
            routeAlias |= identity.routeAlias();
            if (identity.author() == null) {
                hasAuthorFreeIdentity = true;
            } else {
                requireMatchingAuthor(identity.author(), author);
                author = identity.author();
            }
        }
        if (knownAuthor == null && !hasAuthorFreeIdentity) throw identityFailure(Detail.IDENTITY_AUTHOR_MISMATCH);
        return routeAlias;
    }

    static boolean identity(String value, NormalizedInstagramUrl target, String author) throws Rejected {
        var identity = parseIdentity(value, target);
        requireMatchingAuthor(identity.author(), author);
        return identity.routeAlias();
    }

    static String primaryJsonAuthor(String value, NormalizedInstagramUrl target, String author) throws Rejected {
        var identity = parseIdentity(value, target);
        requireMatchingAuthor(identity.author(), author);
        return identity.author() == null ? author : identity.author().toLowerCase(Locale.ROOT);
    }

    private static void requireMatchingAuthor(String claimed, String known) throws Rejected {
        if (claimed != null && known != null && !claimed.equalsIgnoreCase(known))
            throw identityFailure(Detail.IDENTITY_AUTHOR_MISMATCH);
    }

    private static Identity parseIdentity(String value, NormalizedInstagramUrl target) throws Rejected {
        final URI uri;
        try { uri = new URI(value); }
        catch (Exception invalid) { throw identityFailure(Detail.IDENTITY_URL_INVALID); }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !PreviewContract.ALLOWED_INSTAGRAM_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))
                || uri.getRawUserInfo() != null || uri.getPort() != -1 && uri.getPort() != 443)
            throw identityFailure(Detail.IDENTITY_URL_INVALID);
        var match = IDENTITY.matcher(uri.getRawPath());
        String route = URI.create(target.normalizedUrl()).getRawPath().split("/")[1];
        if (!match.matches() || ".".equals(match.group(1)) || "..".equals(match.group(1)))
            throw identityFailure(Detail.IDENTITY_URL_INVALID);
        if (!match.group(3).equals(target.shortcode())) throw identityFailure(Detail.IDENTITY_SHORTCODE_MISMATCH);
        if (!Set.of("p", "reel", "reels").contains(route)) throw identityFailure(Detail.IDENTITY_ROUTE_MISMATCH);
        return new Identity(match.group(1), !match.group(2).equals(route));
    }

    private static Rejected captionFailure(Detail detail) {
        return new Rejected(Reason.UNSUPPORTED_METADATA, detail, Location.CAPTION);
    }
    private static Rejected identityFailure(Detail detail) { return new Rejected(Reason.TARGET_MISMATCH, detail, Location.IDENTITY); }
    private static String required(Tag tag, String key) throws Rejected {
        String value = tag.attributes().get(key);
        if (value == null) throw new Rejected(Reason.UNSUPPORTED_METADATA);
        return value;
    }
    private static String decode(String raw, long deadline) throws Rejected {
        // Decode supported entities once; preserve literal ampersands and unknown names.
        var result = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length();) {
            check(deadline);
            char c = raw.charAt(i);
            if (c != '&') { result.append(c); i++; continue; }
            boolean numeric = raw.startsWith("&#", i);
            boolean named = i + 1 < raw.length() && (raw.charAt(i + 1) >= 'A' && raw.charAt(i + 1) <= 'Z' || raw.charAt(i + 1) >= 'a' && raw.charAt(i + 1) <= 'z');
            int semicolon = raw.indexOf(';', i + 1);
            if (semicolon < 0 || semicolon - i > 40) {
                if (numeric) throw new Rejected(Reason.INVALID_ENCODING);
                if (named && unterminatedEntity(raw, i)) throw new Rejected(Reason.UNSUPPORTED_METADATA);
                result.append(c); i++; continue;
            }
            String entity = raw.substring(i, semicolon + 1);
            if (!entity.matches("&(?:#[xX][0-9a-fA-F]+|#[0-9]+|[A-Za-z][A-Za-z0-9]*);")) {
                if (numeric) throw new Rejected(Reason.INVALID_ENCODING);
                if (named && unterminatedEntity(raw, i)) throw new Rejected(Reason.UNSUPPORTED_METADATA);
                result.append(c); i++; continue;
            }
            String decoded;
            try {
                if (entity.startsWith("&#")) {
                    boolean hex = entity.charAt(2) == 'x' || entity.charAt(2) == 'X';
                    int point = Integer.parseInt(entity.substring(hex ? 3 : 2, entity.length() - 1), hex ? 16 : 10);
                    if (point == 0 || point >= 0x80 && point <= 0x9f || point >= 0xd800 && point <= 0xdfff || !Character.isValidCodePoint(point))
                        throw new IllegalArgumentException();
                    decoded = new String(Character.toChars(point));
                } else decoded = entity.equals("&apos;") ? "'" : HtmlUtils.htmlUnescape(entity);
            } catch (IllegalArgumentException invalid) { throw new Rejected(Reason.INVALID_ENCODING); }
            unicode(decoded); result.append(decoded); i = semicolon + 1;
        }
        return result.toString();
    }
    private static boolean unterminatedEntity(String value, int offset) {
        for (String name : List.of("amp", "quot", "apos", "lt", "gt")) {
            if (!value.startsWith("&" + name, offset)) continue;
            int after = offset + name.length() + 1;
            if (after == value.length()) return true;
            char next = value.charAt(after);
            if (!(next >= 'A' && next <= 'Z' || next >= 'a' && next <= 'z'
                    || next >= '0' && next <= '9' || next == '=')) return true;
        }
        return false;
    }
    private static void unicode(String value) throws Rejected {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == 0 || Character.isLowSurrogate(c)) throw new Rejected(Reason.INVALID_ENCODING);
            if (Character.isHighSurrogate(c) && (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))))
                throw new Rejected(Reason.INVALID_ENCODING);
        }
    }
    static void check(long deadline) throws Rejected {
        if (Thread.currentThread().isInterrupted() || deadline - System.nanoTime() <= 0) throw new Rejected(Reason.DEADLINE);
    }

    static final class Scanner {
        private final String text;
        private final long deadline;
        private int offset;
        Scanner(String text, long deadline) { this.text = text; this.deadline = deadline; this.offset = text.startsWith("\ufeff") ? 1 : 0; }
        boolean end() { return offset == text.length(); }
        String text() {
            int next = text.indexOf('<', offset);
            if (next < 0) next = text.length();
            String value = text.substring(offset, next); offset = next; return value;
        }
        boolean commentOrDoctype() throws Rejected {
            if (text.startsWith("<!--", offset)) {
                int end = text.indexOf("-->", offset + 4);
                if (end < 0) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                offset = end + 3; return true;
            }
            if (text.regionMatches(true, offset, "<!doctype html>", 0, 15)) { offset += 15; return true; }
            return false;
        }
        Tag tag() throws Rejected { return tag(true, false, false); }
        Tag tag(boolean decodeAttributes, boolean structuredScripts) throws Rejected {
            return tag(decodeAttributes, structuredScripts, false);
        }
        Tag tag(boolean decodeAttributes, boolean structuredScripts, boolean metadataOnly) throws Rejected {
            check(deadline);
            offset++;
            boolean closing = take('/');
            String name = name().toLowerCase(Locale.ROOT);
            boolean strict = decodeAttributes || structuredScripts && name.equals("script");
            var attrs = new HashMap<String, String>();
            boolean self = false;
            while (true) {
                check(deadline);
                boolean whitespace = whitespace();
                if (take('>')) break;
                if (take('/')) { if (!take('>')) throw new Rejected(Reason.INCOMPLETE_DOCUMENT); self = true; break; }
                if (closing || !whitespace) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                String key = name().toLowerCase(Locale.ROOT);
                int afterKey = offset;
                whitespace(); String value = "";
                if (take('=')) {
                    whitespace();
                    if (offset == text.length()) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                    char quote = text.charAt(offset); int start;
                    if (quote == '\'' || quote == '"') {
                        start = ++offset; int end = text.indexOf(quote, offset);
                        if (end < 0) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                        value = text.substring(start, end); offset = end + 1;
                    } else {
                        start = offset;
                        while (offset < text.length() && !space(text.charAt(offset)) && text.charAt(offset) != '>') {
                            if ("\"'<`=".indexOf(text.charAt(offset)) >= 0) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                            offset++;
                        }
                        if (offset == start) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                        value = text.substring(start, offset);
                    }
                }
                else { offset = afterKey; }
                String decoded = strict ? decode(value, deadline) : value;
                String previous = attrs.putIfAbsent(key, decoded);
                if (strict && previous != null && !previous.equals(decoded)) {
                    if (metadataOnly && !decodeAttributes && name.equals("script")) attrs.put("type", "unusable");
                    else throw new Rejected(Reason.UNSUPPORTED_METADATA, Detail.DUPLICATE_ATTRIBUTE_CONFLICT, Location.DOCUMENT);
                }
            }
            return new Tag(name, closing, self, attrs);
        }
        String raw(String tag) throws Rejected {
            int start = offset;
            while (true) {
                check(deadline);
                int end = text.indexOf("</", offset);
                if (end < 0) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                offset = end;
                if (text.regionMatches(true, end + 2, tag, 0, tag.length())) {
                    int after = end + 2 + tag.length();
                    if (after < text.length() && (text.charAt(after) == '>' || space(text.charAt(after)))) {
                        Tag close = tag();
                        if (!close.closing() || !close.name().equals(tag)) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
                        return text.substring(start, end);
                    }
                }
                offset = end + 2;
            }
        }
        String name() throws Rejected {
            int start = offset;
            while (offset < text.length()) {
                char c = text.charAt(offset);
                if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == ':' || c == '_' || c == '-' || c == '.')) break;
                offset++;
            }
            if (start == offset) throw new Rejected(Reason.INCOMPLETE_DOCUMENT);
            return text.substring(start, offset);
        }
        boolean whitespace() { int start = offset; while (offset < text.length() && space(text.charAt(offset))) offset++; return offset != start; }
        boolean take(char c) { if (offset < text.length() && text.charAt(offset) == c) { offset++; return true; } return false; }
        static boolean space(char c) { return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f'; }
    }
}
