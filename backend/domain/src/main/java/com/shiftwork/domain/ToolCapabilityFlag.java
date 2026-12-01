package com.shiftwork.domain;

public final class ToolCapabilityFlag {
	private ToolCapabilityFlag() {}

	public static final long GMAIL_READ_METADATA = 1L;
	public static final long GMAIL_READ_BODY = 2L;
	public static final long GMAIL_READ_ALL = GMAIL_READ_METADATA | GMAIL_READ_BODY;

	public static boolean hasCapability(long capabilityMask, long requiredBit) {
		return requiredBit != 0L && (capabilityMask & requiredBit) == requiredBit;
	}

	public static boolean isSupportedGmailMask(long capabilityMask) {
		return capabilityMask == GMAIL_READ_METADATA || capabilityMask == GMAIL_READ_ALL;
	}
}
