package dev.mesquita.oraclechat.ui

import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColorUtil
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.MarkdownParser
import javax.swing.JEditorPane
import javax.swing.event.HyperlinkEvent

/** Renders markdown as HTML. Each fenced code block gets "Insert into editor" / "Copy" links. */
class MarkdownView(private val onCodeAction: (action: String, code: String) -> Unit) : JEditorPane() {
    private var codeBlocks: List<String> = emptyList()

    init {
        editorKit = HTMLEditorKitBuilder().withWordWrapViewFactory().build()
        isEditable = false
        isOpaque = false
        border = JBUI.Borders.empty()
        putClientProperty(HONOR_DISPLAY_PROPERTIES, true)
        font = UIUtil.getLabelFont()
        addHyperlinkListener { e ->
            if (e.eventType != HyperlinkEvent.EventType.ACTIVATED) return@addHyperlinkListener
            val (action, index) = e.description.split(":", limit = 2).let { it[0] to it.getOrNull(1)?.toIntOrNull() }
            val code = index?.let { codeBlocks.getOrNull(it) }
            if (code != null) onCodeAction(action, code) else e.url?.let { com.intellij.ide.BrowserUtil.browse(it) }
        }
    }

    fun setMarkdown(markdown: String) {
        codeBlocks = FENCE.findAll(markdown).map { it.groupValues[1].trimEnd() }.toList()
        text = "<html><head><style>${css()}</style></head><body>${toHtml(markdown)}</body></html>"
    }

    private fun toHtml(markdown: String): String {
        val flavour = GFMFlavourDescriptor()
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(markdown)
        var html = HtmlGenerator(markdown, tree, flavour).generateHtml()
            .removePrefix("<body>").removeSuffix("</body>")

        // Only add links when every <pre> corresponds to a fenced block we extracted, so indexes line up.
        if (codeBlocks.isNotEmpty() && StringUtil.getOccurrenceCount(html, "</pre>") == codeBlocks.size) {
            var index = 0
            html = html.appendAfterEach("</pre>") {
                val i = index++
                "<div class='code-actions'><a href='insert:$i'>Insert into editor</a> &nbsp;·&nbsp; <a href='copy:$i'>Copy</a></div>"
            }
        }
        return html
    }

    private fun css(): String {
        val codeBackground = ColorUtil.toHtmlColor(JBUI.CurrentTheme.CustomFrameDecorations.paneBackground())
        val muted = ColorUtil.toHtmlColor(UIUtil.getContextHelpForeground())
        return """
            body { margin: 0; }
            p { margin-top: 2px; margin-bottom: 6px; }
            pre { background-color: $codeBackground; padding: 6px; margin: 4px 0 0 0; }
            code { font-family: ${UIUtil.getFontWithFallback("JetBrains Mono", 0, 12).family}, monospace; }
            table { border-collapse: collapse; margin: 4px 0; }
            th, td { border: 1px solid $muted; padding: 2px 6px; }
            .code-actions { font-size: 90%; margin-bottom: 6px; }
        """.trimIndent()
    }

    private fun String.appendAfterEach(target: String, transform: () -> String): String {
        val result = StringBuilder()
        var from = 0
        while (true) {
            val at = indexOf(target, from)
            if (at < 0) break
            result.append(this, from, at).append(target).append(transform())
            from = at + target.length
        }
        return result.append(substring(from)).toString()
    }

    companion object {
        private val FENCE = Regex("```[^\\n]*\\n([\\s\\S]*?)```")
    }
}
