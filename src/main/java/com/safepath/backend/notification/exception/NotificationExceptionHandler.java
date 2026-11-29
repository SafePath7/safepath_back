package com.safepath.backend.notification.exception;

import com.google.firebase.messaging.FirebaseMessagingException;
import com.safepath.backend.notification.NotificationController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice(assignableTypes = NotificationController.class)
public class NotificationExceptionHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(NotificationExceptionHandler.class);

	@ExceptionHandler(FirebaseMessagingException.class)
	ProblemDetail handleMessagingFailure(FirebaseMessagingException exception) {
		log.warn("SOS notification delivery failed. errorCode={}", exception.getMessagingErrorCode());
		ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
				"알림 서비스에 전송하지 못했습니다.");
		detail.setProperty("code", "NOTIFICATION_DELIVERY_FAILED");
		return detail;
	}
}
