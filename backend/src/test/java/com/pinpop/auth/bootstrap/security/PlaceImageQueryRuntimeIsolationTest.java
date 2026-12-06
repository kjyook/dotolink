package com.pinpop.auth.bootstrap.security;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.PinpopBackendApplication;
import com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(classes = PinpopBackendApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "pinpop.place-images.query-enabled=true")
@ActiveProfiles("api")
class PlaceImageQueryRuntimeIsolationTest {
    @Autowired ConfigurableApplicationContext context;
    @Test void explicitFlagRegistersTheImageSurfaceEvenWhenOptionalStorageIsMissing() {
        assertThat(context.getBeanNamesForType(PlaceImageBatchController.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(QueryPlaceImagesUseCase.class)).hasSize(1);
        assertThat(context.containsBean("placeImageQuerySecurityFilterChain")).isTrue();
        assertThat(paths(context)).containsExactly(PlaceImageBatchController.PATH);
        assertThat(context.getBean(QueryPlaceImagesUseCase.class).query(
            new PlaceImageBatch.Query(UUID.randomUUID(), List.of(UUID.randomUUID()))))
            .isEqualTo(PlaceImageBatch.Rejected.UNAVAILABLE);
    }
    static List<String> paths(ConfigurableApplicationContext app) {
        return app.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                .getHandlerMethods().keySet().stream().flatMap(mapping -> mapping.getPatternValues().stream())
                .filter(path -> path.startsWith("/api/v2/saved-place-card-images")).toList();
    }
}

@SpringBootTest(classes = PinpopBackendApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("api")
class PlaceImageQueryDefaultOffRuntimeTest {
    @Autowired ConfigurableApplicationContext context;
    @Test void defaultOffKeepsAuthenticatedRouteShellWithoutImageProcessing() {
        assertThat(context.getBeanNamesForType(PlaceImageBatchController.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(QueryPlaceImagesUseCase.class)).hasSize(1);
        assertThat(context.containsBean("placeImageQuerySecurityFilterChain")).isTrue();
        assertThat(PlaceImageQueryRuntimeIsolationTest.paths(context)).containsExactly(PlaceImageBatchController.PATH);
        assertThat(context.getBean(QueryPlaceImagesUseCase.class).query(
                new PlaceImageBatch.Query(UUID.randomUUID(),List.of(UUID.randomUUID()))))
                .isEqualTo(PlaceImageBatch.Rejected.UNAVAILABLE);
        assertThat(context.getBeanNamesForType(com.pinpop.placeimage.application.port.in.PlaceImageQueryUseCase.class)).isEmpty();
        assertThat(context.getBeanNamesForType(com.pinpop.placeimage.application.port.in.CollectNeutralPlaceImagesUseCase.class)).isEmpty();
    }
}
