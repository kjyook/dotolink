package com.pinpop.extraction.bootstrap;

import com.pinpop.extraction.api.BoundedRequestBodyReader;
import com.pinpop.extraction.api.ExtractionPreviewController;
import com.pinpop.extraction.api.ExtractionPreviewRequestDecoder;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.context.annotation.Import;

/** Servlet-only extraction inbound adapters. */
@ApiRuntime
@Import({ BoundedRequestBodyReader.class, ExtractionPreviewController.class,
		ExtractionPreviewRequestDecoder.class })
public class ExtractionApiBootstrapConfiguration { }
