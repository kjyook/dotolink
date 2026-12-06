package com.pinpop.auth.api.security;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.CredentialSource;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.JsonNode;

/** Selects cookie XOR Bearer and installs the exact internal RequestPrincipal. */
public final class AccessAuthenticationFilter extends OncePerRequestFilter {

	private final AuthRuntimeSettings settings;

	private final ObjectProvider<ResolveSessionUseCase> resolver;

	private final AuthSecurityCookies cookies;

	private final AuthRequestSecurity requestSecurity;

	private final AuthProblemWriter problems;

	private final AuthCookieWriter cookieWriter;

	private final AuthJsonRequestDecoder json;

	private static final String SAVED_PLACE_BATCH =
			"/api/v1/saved-place-cards/batch";

	private static final String SAVED_PLACE_CARDS =
			"/api/v1/saved-place-cards";

	private static final String SAVED_PLACE_MAP_PINS =
			"/api/v2/saved-place-map-pins";
	private static final String SAVED_PLACE_WALKING_ROUTES =
			"/api/v2/saved-place-walking-routes";

	private static final String EXTRACTION_JOBS = "/api/v1/extraction-jobs";
	private static final String NATIVE_NOTIFICATIONS = "/api/v1/native-notifications";
	private static final String NATIVE_SHARE_GRANTS = "/api/v1/native-share-ingestion/grants";
	private static final Set<String> SYNC_EXTRACTION_POSTS = Set.of(
			"/api/v1/extraction-previews",
			"/api/v1/place-candidate-resolutions",
			"/api/v2/place-candidate-resolutions", "/api/v3/place-candidate-resolutions",
								"/api/v2/place-candidate-resolutions/quality",
								"/api/v2/place-searches", "/api/v3/place-searches",
            "/api/v2/map-place-searches", "/api/v3/map-place-searches",
            "/api/v2/saved-place-cards/from-map", "/api/v3/saved-place-cards/from-map",
                                "/api/v2/place-address-searches", "/api/v3/place-address-searches",
								"/api/v2/place-selection-proofs", "/api/v3/place-selection-proofs");

	public AccessAuthenticationFilter(AuthRuntimeSettings settings,
			ObjectProvider<ResolveSessionUseCase> resolver, AuthSecurityCookies cookies,
			AuthRequestSecurity requestSecurity, AuthProblemWriter problems,
			AuthCookieWriter cookieWriter, AuthJsonRequestDecoder json) {
		this.settings = settings;
		this.resolver = resolver;
		this.cookies = cookies;
		this.requestSecurity = requestSecurity;
		this.problems = problems;
		this.cookieWriter = cookieWriter;
		this.json = json;
	}

	@Override
	protected boolean shouldNotFilterAsyncDispatch() {
		return false;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		if (request.getDispatcherType() == jakarta.servlet.DispatcherType.ASYNC) {
			return !(naverBookmarkImportRoute(request) || operatorEnrichmentRoute(request));
		}
		String path = request.getRequestURI();
		String method = request.getMethod();
		return !(naverBookmarkImportRoute(request) || recommendationRoute(request) || announcementSupportPrivateRoute(request)
                || petCompanionRoute(request) || extractionHistoryRoute(request)
                || "POST".equals(method) && SYNC_EXTRACTION_POSTS.contains(path)
				|| "POST".equals(method) && SAVED_PLACE_WALKING_ROUTES.equals(path)
				|| extractionJobPath(path, method)
				|| "GET".equals(method) && ("/api/v1/auth/me".equals(path)
				|| savedPlaceQueryPath(path))
				|| "POST".equals(method) && ("/api/v1/auth/native-sessions/confirm".equals(path)
						|| "/api/v1/auth/policy-acceptances".equals(path)
						|| (SAVED_PLACE_BATCH.equals(path) || ("/api/v2/saved-place-cards/batch".equals(path)||"/api/v3/saved-place-cards/batch".equals(path)) || ("/api/v2/saved-place-cards/source-information-comparisons".equals(path)||"/api/v3/saved-place-cards/source-information-comparisons".equals(path))))
				|| "DELETE".equals(method) && ("/api/v1/auth/sessions/current".equals(path)
						|| "/api/v1/auth/sessions".equals(path)
						|| "/api/v1/auth/account".equals(path)));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		CredentialSource source = null;
        if (announcementSupportPrivateRoute(request) || extractionHistoryRoute(request)) {
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Referrer-Policy", "no-referrer");
        }
		try {
			if (!this.settings.enabled()) {
				throw new AuthSessionException(Code.AUTH_DISABLED);
			}
			validateEnvelope(request);
			String accessCookie = this.cookies.selected(request, AuthSecurityCookies.ACCESS)
					.orElse(null);
			String authorization = this.cookies.singleHeader(request, "Authorization")
					.orElse(null);
			if (accessCookie != null && authorization != null) {
				throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
			}
			String credential;
			if (accessCookie != null) {
				source = CredentialSource.COOKIE;
				credential = accessCookie;
			}
			else if (authorization != null) {
				if (!authorization.startsWith("Bearer ")
						|| authorization.length() <= "Bearer ".length()
						|| authorization.substring("Bearer ".length()).contains(" ")) {
					throw new AuthSessionException(Code.AUTH_CREDENTIAL_MALFORMED);
				}
				if (this.cookies.hasAnyCookie(request)) {
					throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
				}
				source = CredentialSource.BEARER;
				credential = authorization.substring("Bearer ".length());
			}
			else {
				throw new AuthSessionException(Code.AUTH_ACCESS_MISSING);
			}
			if (extractionJobPath(request.getRequestURI(), request.getMethod())
					&& !browserExtractionJobPath(request.getRequestURI())
					&& source != CredentialSource.BEARER) {
				throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
			}
			if ((petCompanionRoute(request) || retentionResolveRoute(request) || extractionHistoryRoute(request)) && source != CredentialSource.BEARER) {
				throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
			}
			if ((operatorPhotoRepairRoute(request) || operatorEnrichmentRoute(request) || operatorCommunityRoute(request) || retentionOperatorRoute(request)) && source != CredentialSource.COOKIE) {
                throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
            }
            boolean unsafe = !List.of("GET", "HEAD", "OPTIONS").contains(request.getMethod());
			String csrf = source == CredentialSource.COOKIE && unsafe
					? this.requestSecurity.requireWebMutation(request) : null;
			ResolveSessionUseCase useCase = this.resolver.getIfAvailable();
			if (useCase == null) {
				throw new AuthSessionException(Code.AUTH_DISABLED);
			}
			AccessSession session = useCase.resolve(
					new ResolveAccessCommand(credential, source, csrf != null, csrf));
			enforceRestrictedRoutes(session, request);
			if ((petCompanionRoute(request) || retentionResolveRoute(request) || extractionHistoryRoute(request)) && session.channel() != ResolveSessionUseCase.Channel.NATIVE) {
				throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
			}
			if (source == CredentialSource.COOKIE) {
				request.setAttribute(AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION, true);
			}
			RequestPrincipal principal = session.principal();
			var authentication = UsernamePasswordAuthenticationToken.authenticated(principal,
					null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
			authentication.setDetails(session);
			SecurityContextHolder.getContext().setAuthentication(authentication);
			chain.doFilter(request, response);
		}
        catch (AuthSessionException failure) {
            project(request, response, source, failure);
        }
        catch (ServletException wrapped) {
            Throwable cause = wrapped;
            for (int i = 0; i < 16 && cause != null; i++, cause = cause.getCause()) {
                if (cause instanceof AuthSessionException failure) {
                    project(request, response, source, failure);
                    return;
                }
            }
            throw wrapped;
        }
		catch (DataAccessException | TransactionException failure) {
			this.problems.write(request, response, Code.AUTH_INTERNAL_RETRYABLE);
		}
	}

    private void project(HttpServletRequest request, HttpServletResponse response, CredentialSource source, AuthSessionException failure) throws IOException {
        if (source == CredentialSource.COOKIE && terminal(failure.code())) this.cookieWriter.clearAll(response);
        this.problems.write(request, response, failure);
    }

    /** Exact raw method/segment admission, shared by the Auth filter and stateless chain. */
    public static boolean announcementSupportPrivateRoute(HttpServletRequest request) {
        String p=request.getRequestURI(),m=request.getMethod();
        if (!rawFeaturePath(p)) return false;
        if (retentionResolveRoute(request) || retentionOperatorRoute(request)) return true;
        if (p.equals("/api/v1/support/tickets")) return m.equals("GET")||m.equals("POST");
        if (singleChild(p,"/api/v1/support/tickets/")) return m.equals("GET");
        if (operatorPhotoRepairRoute(request)) return true;
        if (operatorEnrichmentRoute(request)) return true;
        if (operatorCommunityRoute(request)) return true;
        if (p.equals("/api/v1/ops/capabilities")) return m.equals("GET");
        if (p.equals("/api/v1/ops/support/tickets")) return m.equals("GET");
        String prefix="/api/v1/ops/support/tickets/";
        if (singleChild(p,prefix)) return m.equals("GET");
        if (p.startsWith(prefix)) {
            String[] parts=p.substring(prefix.length()).split("/",-1);
            if(parts.length==2&&!parts[0].isEmpty()&&m.equals("POST"))
                return Set.of("reply","acknowledgement","notification-retries").contains(parts[1]);
        }
        if(p.equals("/api/v1/ops/announcements")) return m.equals("GET")||m.equals("POST");
        return m.equals("PATCH")&&singleChild(p,"/api/v1/ops/announcements/");
    }
    private static boolean retentionResolveRoute(HttpServletRequest request) {
        return "POST".equals(request.getMethod())
            && "/api/v1/native-retention-notifications/resolve".equals(request.getRequestURI());
    }

    private static boolean retentionOperatorRoute(HttpServletRequest request) {
        String path = request.getRequestURI(), method = request.getMethod();
        return "/api/v1/ops/retention-notifications/previews".equals(path) && "POST".equals(method)
            || "/api/v1/ops/retention-notifications/batches".equals(path)
                && ("POST".equals(method) || "GET".equals(method));
    }

    /** Community review queue and decisions: exact paths, cookie operator session only. */
    private static boolean operatorCommunityRoute(HttpServletRequest request) {
        String path = request.getRequestURI(), method = request.getMethod();
        return "/api/v1/ops/community/reports".equals(path) && "GET".equals(method)
                || "/api/v1/ops/community/moderations".equals(path) && "POST".equals(method);
    }
    private static boolean operatorPhotoRepairRoute(HttpServletRequest request) {
        return "/api/v1/ops/place-photo-repairs".equals(request.getRequestURI())
                && ("GET".equals(request.getMethod()) || "POST".equals(request.getMethod()));
    }

    /** Only the four raw methods and canonical UUID path segments use the operator session. */
    static boolean operatorEnrichmentRoute(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        String places = "/api/v1/ops/places";
        String retries = "/api/v1/ops/place-enrichment-retries";
        if ("POST".equals(method)) return retries.equals(path);
        if (!"GET".equals(method)) return false;
        String prefix = "[0-9a-f]{8}-[0-9a-f]{4}-";
        String suffix = "[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
        return places.equals(path)
                || path.startsWith(places + "/") && path.matches(places + "/" + prefix + "5" + suffix + "/enrichment")
                || path.startsWith(retries + "/") && path.matches(retries + "/" + prefix + "4" + suffix);
    }

    /** Raw, exact admission also used on ASYNC redispatch; no path normalization here. */
    public static boolean naverBookmarkImportRoute(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) return false;
        String path = request.getRequestURI();
        return Set.of("/api/v3/naver-bookmark-imports/preview",
                "/api/v3/naver-bookmark-imports/resolve",
                "/api/v3/naver-bookmark-imports/save-batches",
                "/api/v3/saved-place-cards/enrichment-intents/query").contains(path)
            || path.matches("/api/v3/saved-place-cards/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/enrichment-intents/retry");
    }

    public static boolean announcementPublicRoute(HttpServletRequest request) {
        String p=request.getRequestURI();
        return request.getMethod().equals("GET")&&rawFeaturePath(p)
            &&(p.equals("/api/v1/announcements")||singleChild(p,"/api/v1/announcements/"));
    }
    private static boolean rawFeaturePath(String path) {
        return path.indexOf('%')<0&&path.indexOf(';')<0&&path.indexOf('\\')<0&&!path.contains("//")
            &&!path.contains("/./")&&!path.contains("/../");
    }
    private static boolean singleChild(String path,String prefix) {
        return path.startsWith(prefix)&&path.length()>prefix.length()&&path.indexOf('/',prefix.length())<0;
    }

    public static boolean extractionHistoryRoute(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        return request.getDispatcherType() != jakarta.servlet.DispatcherType.ASYNC && rawFeaturePath(path)
                && ("GET".equals(method) || "HEAD".equals(method))
                && (path.equals("/api/v3/extraction-history")
                    || singleChild(path, "/api/v3/extraction-history/sources/"));
    }

    /** Pet companion API: exact Native Bearer routes; the pet feature owns query and body validation. */
    public static boolean petCompanionRoute(HttpServletRequest request) {
        String path = request.getRequestURI(), method = request.getMethod();
        return request.getDispatcherType() != jakarta.servlet.DispatcherType.ASYNC && rawFeaturePath(path)
            && ("GET".equals(method) && "/api/v1/pet/quota".equals(path)
                || "POST".equals(method) && "/api/v1/pet/interpretations".equals(path));
    }

    private static boolean recommendationRoute(HttpServletRequest request) {
        String path=request.getRequestURI(),method=request.getMethod();
        return path.equals("/api/v1/recommendation-preferences")&&(method.equals("GET")||method.equals("PUT"))
            ||method.equals("POST")&&(path.equals("/api/v1/recommendations/my-places")||path.equals("/api/v1/recommendations/places")||path.equals("/api/v2/recommendations"));
    }

	private void validateEnvelope(HttpServletRequest request) throws IOException {
		String path = request.getRequestURI();
		// The saved-place adapter owns its exact query/media/decoded-body contract. Leaving the
		// stream untouched here lets authentication and Web CSRF run first without deserializing
		// or trusting any saved-place field in the auth feature.
		if (naverBookmarkImportRoute(request) || recommendationRoute(request) || announcementSupportPrivateRoute(request) || petCompanionRoute(request) || extractionHistoryRoute(request) || SYNC_EXTRACTION_POSTS.contains(path) || SAVED_PLACE_BATCH.equals(path)
				|| ("/api/v2/saved-place-cards/batch".equals(path)||"/api/v3/saved-place-cards/batch".equals(path))
				|| ("/api/v2/saved-place-cards/source-information-comparisons".equals(path)||"/api/v3/saved-place-cards/source-information-comparisons".equals(path))
				|| SAVED_PLACE_WALKING_ROUTES.equals(path) || savedPlaceQueryPath(path)
				|| extractionJobPath(path, request.getMethod())) {
			return;
		}
		if (request.getQueryString() != null) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
		if ("/api/v1/auth/policy-acceptances".equals(path)) {
			JsonNode root = this.json.object(request, 1_024,
					Set.of("termsVersion", "privacyVersion", "accepted"));
			this.json.text(root, "termsVersion");
			this.json.text(root, "privacyVersion");
			this.json.literalTrue(root, "accepted");
			return;
		}
		if ("/api/v1/auth/account".equals(path)) {
			JsonNode root = this.json.object(request, 64, Set.of("confirmed"));
			this.json.literalTrue(root, "confirmed");
			return;
		}
		if (request.getContentLengthLong() > 0 || request.getInputStream().read() != -1) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
	}

	private static boolean savedPlaceQueryPath(String path) {
        if (path.equals("/api/v2/saved-place-card-details") || path.startsWith("/api/v2/saved-place-card-details/")) return true;
		if (SAVED_PLACE_CARDS.equals(path) || SAVED_PLACE_MAP_PINS.equals(path)) {
			return true;
		}
		String prefix = SAVED_PLACE_CARDS + "/";
		return path.startsWith(prefix) && path.length() > prefix.length()
				&& path.indexOf('/', prefix.length()) < 0;
	}

	private static boolean browserExtractionJobPath(String path) {
		return path.equals("/api/v3/extraction-jobs")
				|| path.startsWith("/api/v3/extraction-jobs/");
	}

	private static boolean extractionJobPath(String path, String method) {
		if (path.startsWith(NATIVE_SHARE_GRANTS + "/")) {
			return "PUT".equals(method) || "DELETE".equals(method);
		}
		if (path.startsWith(NATIVE_NOTIFICATIONS + "/")||path.startsWith("/api/v3/native-notifications/")) {
			return "GET".equals(method) || "POST".equals(method)
					|| "PUT".equals(method) || "DELETE".equals(method);
		}
		if (path.startsWith("/api/v3/extraction-jobs")) path="/api/v1/extraction-jobs"+path.substring("/api/v3/extraction-jobs".length());
        if (path.startsWith("/api/v2/extraction-jobs")) path = "/api/v1/extraction-jobs" + path.substring("/api/v2/extraction-jobs".length());
        if (EXTRACTION_JOBS.equals(path)) {
			return "GET".equals(method) || "POST".equals(method);
		}
		String suffix = path.startsWith(EXTRACTION_JOBS + "/")
				? path.substring(EXTRACTION_JOBS.length() + 1) : "";
		if (suffix.isEmpty()) return false;
		int slash = suffix.indexOf('/');
		if (slash < 0) return "GET".equals(method);
		String tail = suffix.substring(slash + 1);
		return "result".equals(tail) && "GET".equals(method)
				|| "retries".equals(tail) && "POST".equals(method)
				|| "dismissal".equals(tail) && "PUT".equals(method);
	}

	private static void enforceRestrictedRoutes(AccessSession session,
			HttpServletRequest request) {
		String path = request.getRequestURI();
		if (session.state() == ResolveSessionUseCase.State.PENDING_CONFIRMATION
				&& !("/api/v1/auth/native-sessions/confirm".equals(path)
						|| "/api/v1/auth/sessions/current".equals(path))) {
			throw new AuthSessionException(Code.AUTH_SESSION_CONFIRMATION_REQUIRED);
		}
		if (session.policyAcceptanceRequired()
				&& !("/api/v1/auth/me".equals(path)
						|| "/api/v1/auth/native-sessions/confirm".equals(path)
						|| "/api/v1/auth/policy-acceptances".equals(path)
						|| "/api/v1/auth/sessions/current".equals(path)
						|| "/api/v1/auth/sessions".equals(path)
						|| "/api/v1/auth/account".equals(path))) {
			throw new AuthSessionException(Code.AUTH_POLICY_ACCEPTANCE_REQUIRED);
		}
	}

	private static boolean terminal(Code code) {
		return switch (code) {
			case AUTH_SESSION_REVOKED, AUTH_REFRESH_REUSED,
					AUTH_REFRESH_AMBIGUOUS_EXPIRED, AUTH_REFRESH_EXPIRED,
					AUTH_ACCOUNT_DISABLED -> true;
			default -> false;
		};
	}
}
