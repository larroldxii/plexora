package com.plexora.core

import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** The attributes of every element called [name]. */
internal fun xmlTags(xml: String, name: String): List<(String) -> String> {
    val found = try {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml))).getElementsByTagName(name)
    } catch (e: org.xml.sax.SAXException) {
        throw PlexException("The answer couldn't be read.", e)
    }
    return List(found.length) { i -> { a: String -> (found.item(i) as org.w3c.dom.Element).getAttribute(a) } }
}

/**
 * The text of the first element called [name], "" when there's none. Speakers send small, flat XML
 * that isn't always well formed, so it's only looked through.
 */
internal fun xmlText(xml: String, name: String): String {
    val e = Regex("<$name(?:\\s[^>]*)?(?:/>|>(.*?)</$name>)", RegexOption.DOT_MATCHES_ALL).find(xml) ?: return ""
    return xmlPlain(e.groupValues[1].trim())
}

internal fun xmlEscape(s: String): String =
    s.filterNot { it.isISOControl() }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

internal fun xmlPlain(s: String): String =
    s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")
