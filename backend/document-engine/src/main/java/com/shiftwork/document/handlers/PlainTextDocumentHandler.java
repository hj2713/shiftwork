package com.shiftwork.document.handlers;

import com.shiftwork.document.core.AbstractTextDocumentHandler;
import com.shiftwork.domain.DocumentType;

/**
 * Handler for plain text ({@code .txt}) documents.
 */
public final class PlainTextDocumentHandler extends AbstractTextDocumentHandler {

	@Override
	public DocumentType supportedType() {
		return DocumentType.PLAIN_TEXT;
	}
}
