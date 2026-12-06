package com.pinpop.savedplacecard.api.query.mappreviewv2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;

/** Exact bare-first-page or single-cursor continuation decoder. */
final class SavedPlaceMapPreviewRequestDecoder {

	static final String COLLECTION = "/api/v2/saved-place-map-pins";
	private static final int RAW_QUERY_MAX_BYTES = 2_048;
	private static final int CURSOR_MAX_BYTES = 512;

	private SavedPlaceMapPreviewRequestDecoder() {
	}

	static Result decode(HttpServletRequest request) {
		if (!COLLECTION.equals(request.getRequestURI()) || hasBody(request)
				|| request.getHeader("Content-Type") != null
				|| request.getHeader("Content-Encoding") != null
				|| request.getHeader("Transfer-Encoding") != null) {
			return new Rejected();
		}
		String raw = request.getQueryString();
		if (raw == null) {
			return new Accepted(null);
		}
        if (raw.isEmpty() || raw.length()>RAW_QUERY_MAX_BYTES || !ascii(raw) || raw.indexOf('+')>=0) return new Rejected();
        var values = new java.util.HashMap<String,String>();
        for (String part : raw.split("&",-1)) {
            int separator=part.indexOf('=');
            if (separator<=0 || separator==part.length()-1 || part.indexOf('=',separator+1)>=0) return new Rejected();
            String name=part.substring(0,separator), value=percentDecode(part.substring(separator+1));
            if (!java.util.Set.of("cursor","includeUserConfirmed","includeAddress","includeMapSaved").contains(name) || value==null || value.isEmpty() || values.putIfAbsent(name,value)!=null) return new Rejected();
        }
        if (values.containsKey("includeUserConfirmed") && !"true".equals(values.get("includeUserConfirmed"))) return new Rejected();
        if (values.containsKey("includeMapSaved") && !"true".equals(values.get("includeMapSaved"))) return new Rejected();
        if (values.containsKey("includeAddress") && !"true".equals(values.get("includeAddress"))) return new Rejected();
        String cursor=values.get("cursor");
        if (cursor!=null && (cursor.length()>CURSOR_MAX_BYTES || !ascii(cursor))) return new Rejected();
        return new Accepted(cursor,values.containsKey("includeUserConfirmed"),values.containsKey("includeAddress"), values.containsKey("includeMapSaved"));
	}

	private static boolean hasBody(HttpServletRequest request) {
		try {
			return request.getContentLengthLong() > 0 || request.getInputStream().read() != -1;
		}
		catch (IOException failure) {
			return true;
		}
	}

	private static String percentDecode(String raw) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length());
		for (int index = 0; index < raw.length(); index++) {
			char current = raw.charAt(index);
			if (current == '%') {
				if (index + 2 >= raw.length()) {
					return null;
				}
				int high = Character.digit(raw.charAt(index + 1), 16);
				int low = Character.digit(raw.charAt(index + 2), 16);
				if (high < 0 || low < 0) {
					return null;
				}
				bytes.write((high << 4) | low);
				index += 2;
			}
			else {
				bytes.write(current);
			}
		}
		try {
			CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes.toByteArray()));
			return decoded.toString();
		}
		catch (CharacterCodingException failure) {
			return null;
		}
	}

	private static boolean ascii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}

	sealed interface Result permits Accepted, Rejected {
	}

	record Accepted(String cursor, boolean includeUserConfirmed, boolean includeAddress, boolean includeMapSaved) implements Result {
        public Accepted(String cursor) { this(cursor, false, false, false); }
        public Accepted(String cursor, boolean inclusive) { this(cursor, inclusive, false, false); }
        public Accepted(String cursor, boolean inclusive, boolean address) { this(cursor, inclusive, address, false); }
    }

	record Rejected() implements Result {
	}
}
