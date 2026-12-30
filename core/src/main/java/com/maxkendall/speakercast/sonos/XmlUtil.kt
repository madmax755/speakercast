package com.maxkendall.speakercast.sonos

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

object XmlUtil {
    fun escape(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (c in text) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /** Parses [xml] without namespace processing; element names keep their prefixes. */
    fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isExpandEntityReferences = false
        // Not every parser (e.g. Android's) knows these hardening features; best effort.
        for (feature in listOf("http://apache.org/xml/features/disallow-doctype-decl")) {
            try {
                factory.setFeature(feature, true)
            } catch (_: Exception) {
            }
        }
        try {
            return factory.newDocumentBuilder().parse(InputSource(StringReader(xml.trim().removePrefix("﻿"))))
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Malformed XML: ${e.message}", e)
        }
    }

    /** Local part of an element name ("u:PlayResponse" -> "PlayResponse"). */
    fun localName(node: Node): String = node.nodeName.substringAfter(':')

    fun children(element: Element): List<Element> {
        val out = ArrayList<Element>()
        val nodes = element.childNodes
        for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.let(out::add)
        return out
    }

    /** All descendant elements whose local name is [name], in document order. */
    fun descendants(root: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        fun walk(e: Element) {
            for (child in children(e)) {
                if (localName(child) == name) out.add(child)
                walk(child)
            }
        }
        if (localName(root) == name) out.add(root)
        walk(root)
        return out
    }

    fun firstText(root: Element, name: String): String? =
        descendants(root, name).firstOrNull()?.textContent?.trim()
}
