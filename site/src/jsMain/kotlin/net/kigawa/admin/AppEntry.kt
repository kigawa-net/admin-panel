package net.kigawa.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.varabyte.kobweb.core.App
import com.varabyte.kobweb.silk.SilkApp
import com.varabyte.kobweb.silk.components.layout.Surface
import com.varabyte.kobweb.silk.style.common.SmoothColorStyle
import com.varabyte.kobweb.silk.style.toModifier
import com.varabyte.kobweb.compose.ui.modifiers.minHeight
import kotlinx.browser.window
import org.jetbrains.compose.web.css.vh

/**
 * 未捕捉例外を「読める形」でコンソールに出す。
 *
 * リリースビルドの Kotlin/JS 例外はスタックが空で、Firefox のコンソールには
 * `Object { stack: "", … }` としか出ない(メッセージは折りたたまれて見えない)。
 * Compose がコンポジション中の例外を捕捉して再スローした場合も同じ形で出るため、
 * 発生源を特定するには例外の toString と独自プロパティを明示的に出力する必要がある。
 */
private fun describeThrown(value: dynamic): String {
    if (value == null) return "null"
    // Kotlin 例外なら "クラス名: message"、JS の Error なら "Name: message" になる
    val head = try {
        value.toString()
    } catch (e: Throwable) {
        "<toString failed: ${e.message}>"
    }
    // Firefox は message/stack/name を折りたたむので独自プロパティを全部列挙する
    val props = StringBuilder()
    try {
        val names = js("Object.getOwnPropertyNames")(value)
        val len: Int = names.length
        for (i in 0 until len) {
            val key = names[i] as String
            val propValue: String = try {
                val raw = value[key]
                if (raw == null) "null" else raw.toString()
            } catch (e: Throwable) {
                "<getter threw: ${e.message}>"
            }
            if (props.isNotEmpty()) props.append(", ")
            props.append(key).append('=').append(propValue)
        }
    } catch (e: Throwable) {
        props.append("<getOwnPropertyNames failed: ${e.message}>")
    }
    return "$head { $props }"
}

private fun logUncaught(text: String) {
    // console.error を直接参照する(println は console.log になりエラー色にならない)
    val consoleError: dynamic = js("console.error")
    consoleError("[admin-panel uncaught]", text)
}

private fun installUncaughtErrorReporter() {
    window.addEventListener("error", { event ->
        val dynamic = event.asDynamic()
        logUncaught(
            "error: " + describeThrown(dynamic.error) +
                " | message=" + dynamic.message +
                " | at " + dynamic.filename + ":" + dynamic.lineno + ":" + dynamic.colno
        )
    })
    window.addEventListener("unhandledrejection", { event ->
        logUncaught("unhandledrejection: " + describeThrown(event.asDynamic().reason))
    })
}

@App
@Composable
fun AppEntry(content: @Composable () -> Unit) {
    // 初回コンポジションの前に登録する(コンポジション中の例外もここで拾える)
    remember { installUncaughtErrorReporter() }
    SilkApp {
        Surface(SmoothColorStyle.toModifier().minHeight(100.vh)) {
            content()
        }
    }
}
