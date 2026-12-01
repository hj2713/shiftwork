package com.shiftwork.document.core;

import com.shiftwork.domain.DocumentType;

/**
 * Extensible contract for reading, normalizing, and querying documents of a specific {@link DocumentType}.
 * Future formats (PDF, DOCX, CSV, HTML) implement this contract without changing caller services.
 */
public interface DocumentHandler {

	DocumentType supportedType();

	ParsedDocument parse(String title, byte[] rawBytes);

	String extractText(String rawContent);

	String normalizeForStorage(String rawContent);

	DocumentContextExcerpt extractContextForQuery(String title, String content, String query, int maxChars);
}
