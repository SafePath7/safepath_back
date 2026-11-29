package com.safepath.backend.session.exception;

public final class ActiveSessionConflictException extends IllegalStateException {
	public ActiveSessionConflictException(String message) {
		super(message);
	}
}
