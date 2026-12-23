package com.motoeuicc.diagnostic

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private val logBuf = StringBuilder()
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    @Volatile private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (14 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun mkBtn(text: String, op: () -> Unit): Button =
            Button(this).apply { this.text = text; setOnClickListener { op() } }

        root.addView(TextView(this).apply {
            text = "MotoEuiccDiagnostic · 只读诊断版\n目标: XT2611-1 内置 eUICC (cardId=0)\n本工具不执行任何 Profile 下载/删除/修改"
            textSize = 15f
        })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(mkBtn("Shizuku 授权") { ShizukuShell.requestPermission() })
        row1.addView(mkBtn("运行诊断") { runDiag() })
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(mkBtn("导出日志") { exportLog() })
        row2.addView(mkBtn("分享日志") { shareLog() })
        root.addView(row1)
        root.addView(row2)

        logView = TextView(this).apply {
            textSize = 11.5f
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this)
        scroll.addView(logView)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)

        log("== MotoEuiccDiagnostic (Diagnostic 只读版 v1.0) ==")
        log("Shizuku 状态: pingBinder=${ShizukuShell.available()} version=${ShizukuShell.version()}")
        if (!ShizukuShell.available()) {
            log("提示: 请先启动 Shizuku 应用并完成授权，再点击[运行诊断]")
        }
        log("")
    }

    private fun log(line: String) {
        runOnUiThread {
            logBuf.appendLine(line)
            logView.text = logBuf.toString()
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun runDiag() {
        if (running) { toast("诊断进行中，请稍候"); return }
        if (!ShizukuShell.available()) { toast("Shizuku binder 不可用，请先启动 Shizuku"); return }
        if (ShizukuShell.permission() != 0) { toast("尚未获得 Shizuku 授权，请先点击[Shizuku 授权]"); ShizukuShell.requestPermission(); return }
        running = true
        log(">>> 开始诊断 ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} <<<")
        thread(name = "diag") {
            try {
                Probes.runAll(applicationContext) { log(it) }
            } catch (t: Throwable) {
                log("[致命异常] ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                running = false
            }
        }
    }

    private fun exportLog() {
        val f = File(getExternalFilesDir("logs"), "diag_${System.currentTimeMillis()}.log")
        f.writeText(logBuf.toString())
        toast("已导出: ${f.absolutePath}")
    }

    private fun shareLog() {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, logBuf.toString())
            putExtra(Intent.EXTRA_TITLE, "MotoEuiccDiagnostic 日志")
        }
        try { startActivity(Intent.createChooser(i, "分享诊断日志")) }
        catch (t: Throwable) { toast("无可用分享目标") }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT)
        .apply { setGravity(Gravity.CENTER, 0, 0); show() }
}
