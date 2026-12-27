// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.util.HashMap;
import java.util.Map;

/** Les toppnivået i ei XML-plist. Nøsta verdiar blir hoppa over. */
final class Plist {

	private Plist() {
	}

	static Map<String, String> topLevel(byte[] xml) throws IOException {
		try {
			var factory = DocumentBuilderFactory.newInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
			factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
			factory.setExpandEntityReferences(false);
			var builder = factory.newDocumentBuilder();
			builder.setErrorHandler(null);
			// DOCTYPE-en i plist peikar til apple.com. Han skal aldri hentast.
			builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
			Element root = builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
			Element dict = firstElement(root.getFirstChild());
			var values = new HashMap<String, String>();
			if (dict == null || !dict.getTagName().equals("dict")) {
				return values;
			}
			Element key = firstElement(dict.getFirstChild());
			while (key != null) {
				Element value = firstElement(key.getNextSibling());
				if (value == null) {
					break;
				}
				switch (value.getTagName()) {
					case "string", "integer", "real", "date" -> values.put(key.getTextContent(), value.getTextContent());
					case "true", "false" -> values.put(key.getTextContent(), value.getTagName());
					default -> {
					}
				}
				key = firstElement(value.getNextSibling());
			}
			return values;
		} catch (ParserConfigurationException | SAXException e) {
			throw new IOException("Fekk ikkje tolka plist", e);
		}
	}

	private static Element firstElement(Node node) {
		while (node != null && !(node instanceof Element)) {
			node = node.getNextSibling();
		}
		return (Element) node;
	}

	static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
