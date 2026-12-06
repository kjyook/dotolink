package com.pinpop.announcements.api;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases.Failure;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
@RestControllerAdvice(basePackageClasses=AnnouncementController.class)
public final class AnnouncementExceptionHandler {
    @ExceptionHandler(Failure.class) ResponseEntity<byte[]> failure(Failure failure) { return new AnnouncementWire().failure(failure); }
}
