package com.shiftwork.adapter.cli;

/**
 * Callback listener notified as a local CLI login flow emits URLs/codes and completes.
 */
public interface CliLoginListener {
	default void onAuthorizeUrl(String authorizeUrl) {}
	default void onDeviceVerificationPrompt(String verificationUrl, String userCode) {}
	void onCompleted(boolean succeeded, String errorMessage);
}
