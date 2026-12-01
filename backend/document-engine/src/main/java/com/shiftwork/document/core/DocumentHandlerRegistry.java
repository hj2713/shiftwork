package com.shiftwork.document.core;

import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.domain.DocumentType;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves the {@link DocumentHandler} for a {@link DocumentType} or filename/content-type.
 */
public class DocumentHandlerRegistry {

	private final Map<DocumentType, DocumentHandler> handlers = new EnumMap<>(DocumentType.class);
	private final DocumentHandler fallbackHandler;

	public DocumentHandlerRegistry(List<DocumentHandler> registered, DocumentHandler fallbackHandler) {
		for (DocumentHandler handler : CollectionUtils.safeCopy(registered)) {
			handlers.put(handler.supportedType(), handler);
		}
		this.fallbackHandler = fallbackHandler;
	}

	public DocumentHandler resolve(DocumentType type) {
		if (type != null && handlers.containsKey(type)) {
			return handlers.get(type);
		}
		return fallbackHandler;
	}

	public DocumentHandler resolve(String filenameOrTitle, String contentType) {
		return resolve(DocumentType.detect(filenameOrTitle, contentType));
	}
}
