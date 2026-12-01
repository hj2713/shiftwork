package com.shiftwork.document.handlers;

import com.shiftwork.document.core.AbstractTextDocumentHandler;
import com.shiftwork.domain.DocumentType;

/**
 * Handler for Markdown ({@code .md}) company documents.
 */
public final class MarkdownDocumentHandler extends AbstractTextDocumentHandler {

	@Override
	public DocumentType supportedType() {
		return DocumentType.MARKDOWN;
	}
}
