package com.shiftwork.document.core;

import com.shiftwork.domain.DocumentType;

/**
 * Excerpt prepared for agent Q&A or task prompt injection.
 */
public record DocumentContextExcerpt(
	String title,
	DocumentType type,
	String excerpt,
	boolean truncated
) {}
