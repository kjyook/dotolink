package com.pinpop.extraction.architecture.fixtures.registrationapimixed.controllerrepository.api;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Repository
@Profile("architecture-fixture")
public final class ControllerRepository {
}
