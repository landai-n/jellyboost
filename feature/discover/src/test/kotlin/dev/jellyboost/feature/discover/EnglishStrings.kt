package dev.jellyboost.feature.discover

import org.w3c.dom.Element
import java.io.File
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The module's own English copy, read from `values/strings.xml`, so the wording tests pin what ships rather than a
 * copy of it. Plurals take `one` for 1 and `other` for anything else, as English does.
 */
internal object EnglishStrings : DiscoverStrings {
    private val document =
        DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml"))

    private val strings: Map<String, String> =
        document.getElementsByTagName("string").let { nodes ->
            (0 until nodes.length).associate { i ->
                val element = nodes.item(i) as Element
                element.getAttribute("name") to element.textContent
            }
        }

    private val plurals: Map<String, Map<String, String>> =
        document.getElementsByTagName("plurals").let { nodes ->
            (0 until nodes.length).associate { i ->
                val element = nodes.item(i) as Element
                val items = element.getElementsByTagName("item")
                element.getAttribute("name") to
                    (0 until items.length).associate { j ->
                        val item = items.item(j) as Element
                        item.getAttribute("quantity") to item.textContent
                    }
            }
        }

    private fun nameOf(
        type: Class<*>,
        id: Int,
    ): String = type.fields.first { it.getInt(null) == id }.name

    override fun get(
        id: Int,
        vararg args: Any,
    ): String = String.format(Locale.US, unescape(strings.getValue(nameOf(R.string::class.java, id))), *args)

    override fun plural(
        id: Int,
        count: Int,
        vararg args: Any,
    ): String {
        val forms = plurals.getValue(nameOf(R.plurals::class.java, id))
        val form = if (count == 1) forms["one"] ?: forms.getValue("other") else forms.getValue("other")
        return String.format(Locale.US, unescape(form), *args)
    }

    private fun unescape(text: String) = text.replace("\\'", "'").replace("\\\"", "\"")
}

/** English dates in UTC, with the patterns a 24-hour `en-US` device gives for `jmm`, `EEEjmm` and `MMMMd`. */
internal val UtcDates =
    DiscoverDates(
        zone = ZoneOffset.UTC,
        time = DateTimeFormatter.ofPattern("HH:mm", Locale.US),
        weekdayTime = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.US),
        dayMonth = DateTimeFormatter.ofPattern("MMMM d", Locale.US),
    )
