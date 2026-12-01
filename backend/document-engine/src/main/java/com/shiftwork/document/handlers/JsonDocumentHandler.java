package com.shiftwork.document.handlers;

import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.document.core.AbstractTextDocumentHandler;
import com.shiftwork.domain.DocumentType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Handler for structured JSON ({@code .json}) documents with validation and canonical formatting.
 */
public final class JsonDocumentHandler extends AbstractTextDocumentHandler {

	private final JsonMapper json;

	public JsonDocumentHandler(JsonMapper json) {
		this.json = NullSafe.requireNonNull(json, "json");
	}

	@Override
	public DocumentType supportedType() {
		return DocumentType.JSON;
	}

	@Override
	public String normalizeForStorage(String rawContent) {
		String base = super.normalizeForStorage(rawContent);
		if (TextUtils.isBlank(base)) return "{}";
		try {
			JsonNode tree = json.readTree(base);
			return json.writerWithDefaultPrettyPrinter().writeValueAsString(tree);
		} catch (RuntimeException ex) {
			throw new IllegalArgumentException("Document content is not valid JSON", ex);
		}
	}
}
