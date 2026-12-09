package com.pocketagent.app.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.pocketagent.app.ui.theme.CodeColors

/** Tiny regex-based syntax highlighter (no external dependency). */
object Highlighter {
    private val cLike = setOf("kt", "kts", "java", "js", "jsx", "ts", "tsx", "c", "h", "cpp", "hpp", "cc", "cs", "go", "rs", "swift", "dart", "scala", "groovy", "gradle", "php")
    private val hashComment = setOf("py", "sh", "bash", "rb", "yaml", "yml", "toml", "properties", "r", "pl", "dockerfile", "mk", "makefile", "ini", "conf", "gitignore")
    private val markup = setOf("xml", "html", "htm", "svg", "vue")

    private val keywords = ("abstract actual annotation as async await break by case catch class companion const constructor continue crossinline " +
        "data def default defer del delegate do dynamic elif else enum except expect export extends extension external false final finally " +
        "fn for from fun func function get go if impl implements import in infix init inline inner instanceof interface internal is lambda " +
        "lateinit let match mod module mut namespace native new nil none None not null object open operator or out override package pass " +
        "private protected pub public raise readonly record reified return sealed select self Self set static struct super suspend switch " +
        "synchronized tailrec this throw throws trait true True False try type typealias typeof union unsafe use using val var vararg void " +
        "volatile when where while with yield and assert global nonlocal echo fi then esac done local const char int long float double boolean bool string").split(" ").toSet()

    private val cRe = Regex("(//[^\\n]*|/\\*[\\s\\S]*?(?:\\*/|$))|(\"\"\"[\\s\\S]*?(?:\"\"\"|$)|\"(?:\\\\.|[^\"\\\\\\n])*\"?|'(?:\\\\.|[^'\\\\\\n])*'?|`[^`]*`?)|(\\b\\d[\\d_]*(?:\\.\\d+)?[fFLdDuU]?\\b|\\b0x[0-9a-fA-F]+\\b)|(@?\\b[A-Za-z_][A-Za-z0-9_]*\\b)")
    private val hashRe = Regex("(#[^\\n]*)|(\"\"\"[\\s\\S]*?(?:\"\"\"|$)|\"(?:\\\\.|[^\"\\\\\\n])*\"?|'(?:\\\\.|[^'\\\\\\n])*'?)|(\\b\\d+(?:\\.\\d+)?\\b)|(\\b[A-Za-z_][A-Za-z0-9_]*\\b)")
    private val xmlRe = Regex("(<!--[\\s\\S]*?(?:-->|$))|(\"[^\"]*\"?|'[^']*'?)|(</?[A-Za-z_][\\w:.-]*|/?>)|(\\b[A-Za-z_][\\w:.-]*(?==))")
    private val jsonRe = Regex("()(\"(?:\\\\.|[^\"\\\\\\n])*\"(?=\\s*:))|(\"(?:\\\\.|[^\"\\\\\\n])*\"?)|(-?\\b\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?\\b|\\btrue\\b|\\bfalse\\b|\\bnull\\b)")
    private val mdRe = Regex("(^#{1,6} [^\\n]*)|(`[^`\\n]*`)|(\\*\\*[^*\\n]+\\*\\*)|(^\\s*[-*+] |^\\s*\\d+\\. )", RegexOption.MULTILINE)

    fun highlight(text: String, ext: String): AnnotatedString {
        val e = ext.lowercase()
        if (text.length > 200_000) return AnnotatedString(text)
        return buildAnnotatedString {
            append(text)
            fun span(r: IntRange, s: SpanStyle) { if (!r.isEmpty()) addStyle(s, r.first, r.last + 1) }
            val kw = SpanStyle(color = CodeColors.keyword, fontWeight = FontWeight.SemiBold)
            val str = SpanStyle(color = CodeColors.string)
            val com = SpanStyle(color = CodeColors.comment, fontStyle = FontStyle.Italic)
            val num = SpanStyle(color = CodeColors.number)
            val typ = SpanStyle(color = CodeColors.type)
            val tag = SpanStyle(color = CodeColors.tag)
            when {
                e in cLike || e in hashComment -> {
                    val re = if (e in cLike) cRe else hashRe
                    re.findAll(text).forEach { m ->
                        val g = m.groups
                        when {
                            g[1] != null -> span(g[1]!!.range, com)
                            g[2] != null -> span(g[2]!!.range, str)
                            g[3] != null -> span(g[3]!!.range, num)
                            g[4] != null -> {
                                val w = g[4]!!.value
                                if (w.startsWith("@")) span(g[4]!!.range, typ)
                                else if (w in keywords) span(g[4]!!.range, kw)
                                else if (w[0].isUpperCase()) span(g[4]!!.range, typ)
                            }
                        }
                    }
                }
                e in markup -> xmlRe.findAll(text).forEach { m ->
                    val g = m.groups
                    when {
                        g[1] != null -> span(g[1]!!.range, com)
                        g[2] != null -> span(g[2]!!.range, str)
                        g[3] != null -> span(g[3]!!.range, tag)
                        g[4] != null -> span(g[4]!!.range, typ)
                    }
                }
                e == "json" -> jsonRe.findAll(text).forEach { m ->
                    val g = m.groups
                    when {
                        g[2] != null -> span(g[2]!!.range, kw)
                        g[3] != null -> span(g[3]!!.range, str)
                        g[4] != null -> span(g[4]!!.range, num)
                    }
                }
                e == "md" || e == "markdown" -> mdRe.findAll(text).forEach { m ->
                    val g = m.groups
                    when {
                        g[1] != null -> span(g[1]!!.range, kw)
                        g[2] != null -> span(g[2]!!.range, str)
                        g[3] != null -> span(g[3]!!.range, typ)
                        g[4] != null -> span(g[4]!!.range, num)
                    }
                }
            }
        }
    }
}

class HighlightTransformation(private val ext: String) : VisualTransformation {
    private var lastText: String? = null
    private var last: AnnotatedString? = null
    override fun filter(text: AnnotatedString): TransformedText {
        val hl = if (text.text == lastText && last != null) last!! else Highlighter.highlight(text.text, ext).also { lastText = text.text; last = it }
        return TransformedText(hl, OffsetMapping.Identity)
    }
}
