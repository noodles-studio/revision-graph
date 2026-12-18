package io.github.noodles_studio.revisiongraph.ui

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import io.github.noodles_studio.revisiongraph.RevisionGraphBundle.message
import java.awt.Color
import java.awt.Component
import java.awt.Font
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLayeredPane
import javax.swing.JPanel

internal class RevisionGraphArea(private val cards: JComponent) : JLayeredPane() {
    private val watermark = object : JPanel() {
        init {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(JBLabel(message("watermark.powered.by")).apply {
                alignmentX = Component.RIGHT_ALIGNMENT
                foreground = JBColor(Color(0x8C949E), Color(0x6F737A))
                font = font.deriveFont(Font.PLAIN, (font.size2D - 1f).coerceAtLeast(10f))
            })
            add(Box.createVerticalStrut(JBUI.scale(1)))
            add(JBLabel(message("watermark.built.with.codex")).apply {
                alignmentX = Component.RIGHT_ALIGNMENT
                foreground = JBColor(Color(0xA5ABB3), Color(0x5E6268))
                font = font.deriveFont(Font.PLAIN, (font.size2D - 2f).coerceAtLeast(9f))
            })
        }

        override fun contains(x: Int, y: Int): Boolean = false
    }

    init {
        add(cards)
        // add(component, Int) takes an index. Set the layer before insertion so Swing detects overlap.
        setLayer(watermark, PALETTE_LAYER)
        add(watermark)
    }

    override fun doLayout() {
        cards.setBounds(0, 0, width, height)
        val watermarkSize = watermark.preferredSize
        watermark.setBounds(
            (width - watermarkSize.width - JBUI.scale(12)).coerceAtLeast(0),
            (height - watermarkSize.height - JBUI.scale(10)).coerceAtLeast(0),
            watermarkSize.width,
            watermarkSize.height,
        )
    }
}
