package net.kigawa.admin.networkmap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.math.hypot

// Fixed categorical order (dataviz palette slots) — never reassigned per device identity.
private val TUNNEL_INTERFACE_KEYWORDS = listOf("wg", "wireguard", "tun", "vxlan", "gre")

/** 接続がトンネル(WireGuard等)かどうか判定 */
private fun isTunnelConnection(connection: NetworkConnection): Boolean {
    // `interface` はKotlinの予約語のため、バッククォートでエスケープして参照する
    val iface = connection.`interface`?.lowercase() ?: return false
    return TUNNEL_INTERFACE_KEYWORDS.any { iface.contains(it) }
}

private fun colorForType(type: DeviceType): Int = when (type) {
    DeviceType.INTERNET -> Color.rgb(0x60, 0x7D, 0x8B) // neutral: outside the LAN, not a categorical entity
    DeviceType.ROUTER -> Color.rgb(0x2A, 0x78, 0xD6) // slot 1: blue
    DeviceType.CONTROL_PLANE -> Color.rgb(0x00, 0x83, 0x00) // slot 2: green
    DeviceType.PC -> Color.rgb(0xE8, 0x7B, 0xA4) // slot 3: magenta
    DeviceType.WORKER -> Color.rgb(0x1B, 0xAF, 0x7A) // slot 5: aqua
    DeviceType.GATEWAY -> Color.rgb(0xEB, 0x68, 0x34) // slot 6: orange
}

class NetworkMapSurfaceView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {

    var topology: NetworkTopology = NetworkTopology(emptyList(), emptyList())
        set(value) {
            field = value
            render()
        }

    var onDeviceSelected: (NetworkDevice?) -> Unit = {}

    private val density = context.resources.displayMetrics.density
    private val nodeRadiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 26f, context.resources.displayMetrics)
    private val touchSlopPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 8f, context.resources.displayMetrics)

    private var panX = 0f
    private var panY = 0f
    private var selectedId: String? = null

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragged = false

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x9E, 0x9E, 0x9E)
        strokeWidth = 4f * density
        style = Paint.Style.STROKE
    }
    private val nodeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3f * density
        style = Paint.Style.STROKE
    }
    private val selectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xFF, 0xEB, 0x3B)
        strokeWidth = 6f * density
        style = Paint.Style.STROKE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
    }
    private val tunnelLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x7C, 0x4D, 0xFF)
        strokeWidth = 5f * density
        style = Paint.Style.STROKE
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(12f * density, 6f * density), 0f)
    }
    private val tunnelLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x7C, 0x4D, 0xFF)
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        isFakeBoldText = true
    }
    private val backgroundColor = Color.rgb(0xFA, 0xFA, 0xFA)

    init {
        holder.addCallback(this)
        isFocusable = true
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        render()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        render()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit

    private fun nodeCenter(device: NetworkDevice): Pair<Float, Float> {
        return device.x * width to device.y * height
    }

    private fun render() {
        val canvas: Canvas = holder.lockCanvas() ?: return
        try {
            canvas.drawColor(backgroundColor)
            canvas.save()
            canvas.translate(panX, panY)

            for (connection in topology.connections) {
                val from = topology.devices.find { it.id == connection.fromId } ?: continue
                val to = topology.devices.find { it.id == connection.toId } ?: continue
                val (fx, fy) = nodeCenter(from)
                val (tx, ty) = nodeCenter(to)
                val isTunnel = isTunnelConnection(connection)
                if (isTunnel) {
                    canvas.drawLine(fx, fy, tx, ty, tunnelLinePaint)
                    // トンネル接続の場合、中間に「WG」ラベルを表示
                    val mx = (fx + tx) / 2f
                    val my = (fy + ty) / 2f
                    canvas.drawText("WG", mx, my - 8f * density, tunnelLabelPaint)
                } else {
                    canvas.drawLine(fx, fy, tx, ty, linePaint)
                }
            }

            for (device in topology.devices) {
                val (cx, cy) = nodeCenter(device)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorForType(device.type)
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(cx, cy, nodeRadiusPx, paint)
                canvas.drawCircle(cx, cy, nodeRadiusPx, nodeStrokePaint)
                if (device.id == selectedId) {
                    canvas.drawCircle(cx, cy, nodeRadiusPx + 6f * density, selectedStrokePaint)
                }
                canvas.drawText(device.name, cx, cy + nodeRadiusPx + 14f * density, labelPaint)
            }

            canvas.restore()
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                dragged = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (!dragged && hypot(event.x - downX, event.y - downY) > touchSlopPx) {
                    dragged = true
                }
                if (dragged) {
                    panX += dx
                    panY += dy
                    render()
                }
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragged) {
                    val worldX = event.x - panX
                    val worldY = event.y - panY
                    val tapped = topology.devices.firstOrNull { device ->
                        val (cx, cy) = nodeCenter(device)
                        hypot((worldX - cx).toDouble(), (worldY - cy).toDouble()) <= nodeRadiusPx
                    }
                    selectedId = tapped?.id
                    onDeviceSelected(tapped)
                    render()
                }
                dragged = false
            }
        }
        return true
    }
}
