package com.safepath.backend.session.exception;

import com.safepath.backend.session.controller.SafeReturnSessionController;
import com.safepath.backend.session.controller.SessionSafetyStatusController;
import com.safepath.backend.monitoring.controller.GuardianMonitoringController;
import org.springframework.http.converter.HttpMessageNotReadableException;
import com.safepath.backend.session.dto.SessionApiErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.util.NoSuchElementException;

@RestControllerAdvice(assignableTypes = {SafeReturnSessionController.class, GuardianMonitoringController.class, SessionSafetyStatusController.class})
public class SafeReturnSessionExceptionHandler {

	private static final Logger LOGGER = LoggerFactory.getLogger(SafeReturnSessionExceptionHandler.class);

	@ExceptionHandler(AuthenticationException.class)
	public ResponseEntity<SessionApiErrorResponse> handleAuthenticationFailure(AuthenticationException exception) {
		return error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required.");
	}

	@ExceptionHandler(AccessDeniedException.class)
	public ResponseEntity<SessionApiErrorResponse> handleAccessDenied(AccessDeniedException exception) {
		return error(HttpStatus.FORBIDDEN, "USER_NOT_REGISTERED", "A registered user account is required.");
	}

	@ExceptionHandler(GuardianSelectionDeniedException.class)
	public ResponseEntity<SessionApiErrorResponse> handleGuardianSelectionDenied(GuardianSelectionDeniedException exception) {
		return error(HttpStatus.FORBIDDEN, "GUARDIAN_SELECTION_DENIED", "Check the selected guardians and their location permissions.");
	}

	@ExceptionHandler(MethodArgumentTypeMismatchException.class)
	public ResponseEntity<SessionApiErrorResponse> handleInvalidPathParameter(
			MethodArgumentTypeMismatchException exception) {
		return error(HttpStatus.BAD_REQUEST, "INVALID_SESSION_ID", "The session ID is invalid.");
	}

	@ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
	public ResponseEntity<SessionApiErrorResponse> handleInvalidRequest(Exception exception) {
		return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request is invalid.");
	}

	@ExceptionHandler({NoSuchElementException.class, SecurityException.class})
	public ResponseEntity<SessionApiErrorResponse> handleUnavailableSession(RuntimeException exception) {
		return error(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "The active session was not found.");
	}

	@ExceptionHandler(ActiveSessionConflictException.class)
	public ResponseEntity<SessionApiErrorResponse> handleSessionConflict(ActiveSessionConflictException exception) {
		return error(HttpStatus.CONFLICT, "ACTIVE_SESSION_CONFLICT", "The user already has an active session.");
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<SessionApiErrorResponse> handleUnexpectedFailure(Exception exception) {
		LOGGER.error("Unexpected error while handling a safe-return session request", exception);
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An internal error occurred.");
	}

	private ResponseEntity<SessionApiErrorResponse> error(HttpStatus status, String code, String message) {
		return ResponseEntity.status(status).body(new SessionApiErrorResponse(code, message));
	}
}
