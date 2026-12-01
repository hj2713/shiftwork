package com.shiftwork.document.core;

import com.shiftwork.domain.DocumentType;

/**
 * Normalized document payload extracted by a {@link DocumentHandler}.
 */
public record ParsedDocument(
	DocumentType type,
	String title,
	String normalizedText,
	int characterCount,
	boolean truncated
) {}
