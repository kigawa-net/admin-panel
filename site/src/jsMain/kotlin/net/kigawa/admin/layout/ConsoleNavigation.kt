package net.kigawa.admin.layout

import androidx.compose.runtime.Composable
import com.varabyte.kobweb.compose.css.Cursor
import com.varabyte.kobweb.compose.css.FontSize
import com.varabyte.kobweb.compose.css.FontWeight
import com.varabyte.kobweb.compose.foundation.layout.Column
import com.varabyte.kobweb.compose.foundation.layout.Row
import com.varabyte.kobweb.compose.ui.Modifier
import com.varabyte.kobweb.compose.ui.graphics.Colors
import com.varabyte.kobweb.compose.ui.modifiers.*
import com.varabyte.kobweb.silk.components.text.SpanText
import kotlinx.browser.window
import net.kigawa.admin.auth.RbacPermissions
import net.kigawa.admin.integrations.ConsoleLink
import net.kigawa.admin.integrations.buildConsoleRootLink
import org.jetbrains.compose.web.css.Color
import org.jetbrains.compose.web.css.px

/**
 * サイドバーの外部Consoleランチャー(#257)。
 *
 * - 表示はUXのみ。移動先Consoleの認証・Resource認可は移動先が独自に検証する
 * - 検証済みroot URLだけを新しいタブ(`noopener noreferrer` 相当)で開く
 * - 未設定・無効・capability未公開はリンクにせず、理由付きで無効表示する
 * - 現在の環境(main/stg)を常に表示し、環境取り違えを防ぐ
 */
@Composable
internal fun ConsoleNavigation(
    items: List<ConsoleNavItem>,
    rbac: RbacPermissions,
) {
    val visible = items.filter { it.entry.visibility.isVisibleTo(rbac) }
    if (visible.isEmpty()) return

    Column(modifier = Modifier.fillMaxWidth().padding(top = 12.px)) {
        SpanText(
            "外部 Console",
            modifier = Modifier
                .padding(leftRight = 20.px, topBottom = 6.px)
                .fontSize(FontSize.Small)
                .fontWeight(FontWeight.Bold)
                .color(Colors.Gray)
        )
        visible.forEach { item ->
            val entry = item.entry
            val link = buildConsoleRootLink(entry, rbac)
            val envLabel = entry.environment.label
            when (link) {
                is ConsoleLink.Available -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(leftRight = 20.px, topBottom = 10.px)
                            .cursor(Cursor.Pointer)
                            .onClick {
                                // rel="noopener noreferrer" 相当。認証情報やtokenはURLに含めない。
                                window.open(link.url, "_blank", "noopener,noreferrer")
                            }
                    ) {
                        SpanText(
                            entry.displayName,
                            modifier = Modifier
                                .fontSize(FontSize.Small)
                                .color(Colors.Black)
                        )
                        SpanText(
                            " ($envLabel)",
                            modifier = Modifier
                                .fontSize(FontSize.Small)
                                .color(Colors.Gray)
                        )
                    }
                }
                is ConsoleLink.Disabled -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(leftRight = 20.px, topBottom = 8.px)
                    ) {
                        SpanText(
                            "${entry.displayName} ($envLabel)",
                            modifier = Modifier
                                .fontSize(FontSize.Small)
                                .color(Colors.Gray)
                        )
                        SpanText(
                            link.reason,
                            modifier = Modifier
                                .fontSize(FontSize.Small)
                                .color(Color("#999999"))
                        )
                    }
                }
            }
        }
    }
}
