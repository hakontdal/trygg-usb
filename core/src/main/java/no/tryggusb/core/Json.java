// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import com.fasterxml.jackson.core.Base64Variants;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/** Streng JSON-lesing. Bytar er base64url utan utfylling. */
final class Json {

	static final ObjectMapper MAPPER = JsonMapper.builder(JsonFactory.builder() //
					// ikkje la Jackson ta vare på bufferar som kan innehalda hovudnøkkelen
					.disable(JsonFactory.Feature.USE_THREAD_LOCAL_FOR_BUFFER_RECYCLING) //
					.streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxStringLength(512 * 1024).build()) //
					.build()) //
			.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION) //
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, //
					DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES) //
			.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT) //
			.disable(MapperFeature.ALLOW_COERCION_OF_SCALARS) //
			.defaultBase64Variant(Base64Variants.MODIFIED_FOR_URL) //
			.build();

	private Json() {
	}
}
