package com.pinpop.support.api;
import com.pinpop.support.application.port.in.SupportUseCases.Failure;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
@RestControllerAdvice(basePackageClasses=SupportController.class)
public final class SupportExceptionHandler {
    @ExceptionHandler(Failure.class) ResponseEntity<byte[]> failure(Failure failure) { return new SupportWire().failure(failure); }
}
