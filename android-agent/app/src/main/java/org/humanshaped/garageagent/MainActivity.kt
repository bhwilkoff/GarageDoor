package org.humanshaped.garageagent

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.graphics.Rect
import android.view.View
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Setup and health in one list: each check says what it is, why it matters,
 * whether it is done, and offers the one action that fixes it. The door moves
 * from Apple Home, never from here. What each row says is decided in Checklist.kt.
 */
class MainActivity : Activity() {
    companion object {
        const val ISSUE_URL = "https://github.com/bhwilkoff/GarageDoor/issues/new?template=problem.md"

        /** Lets the screen tests and the capture build show a state made up by hand. Ignored by release builds. */
        var inputsForTest: (() -> Inputs)? = null
    }

    /** Only text that differs is set, so a screen reader is not told the same thing every second. */
    private fun TextView.say(s: String?) {
        val t = s.orEmpty()
        if (text.toString() != t) text = t
        val v = if (t.isEmpty()) View.GONE else View.VISIBLE
        if (visibility != v) visibility = v
    }

    private fun View.describe(s: String) {
        if (contentDescription?.toString() != s) contentDescription = s
    }

    private fun View.shown(on: Boolean) {
        val v = if (on) View.VISIBLE else View.GONE
        if (visibility != v) visibility = v
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    /** A step's buttons, with its question between the first one and the answers. */
    private inner class Buttons(parent: LinearLayout, filledFirst: Boolean) {
        private val buttons = List(4) { n ->
            if (n == 0 && filledFirst) Button(this@MainActivity, null, 0, android.R.style.Widget_DeviceDefault_Button_Colored)
            else Button(this@MainActivity)
        }
        private val question = text(16f, bold = true)
        private var actions = emptyList<Action>()

        init {
            buttons.forEachIndexed { n, b ->
                b.setOnClickListener { actions.getOrNull(n)?.let { perform(it.act) } }
                parent.addView(b)
                if (n == 0) parent.addView(question)
            }
        }

        fun show(list: List<Action>, asked: String?) {
            actions = list
            question.say(asked)
            buttons.forEachIndexed { n, b ->
                val a = list.getOrNull(n)
                b.shown(a != null)
                if (a == null) return@forEachIndexed
                b.say(a.label)
                b.describe(a.spoken)
                if (b.isEnabled != a.enabled) b.isEnabled = a.enabled
                if (a.act == Act.DISCONNECT_HOME) b.setTextColor(attentionColor)
            }
        }
    }

    private inner class Row(parent: LinearLayout, val number: Int) {
        val head = LinearLayout(this@MainActivity)
        val title = text(17f, bold = true)
        val state = text(14f, bold = true)
        val body = column()
        val why = text(14f, secondary = true)
        val detail = text(14f)
        val note = text(14f, bold = true)
        val codeLabel = text(14f, bold = true)
        val code = text(34f, bold = true).apply { typeface = Typeface.MONOSPACE }
        val buttons: Buttons

        init {
            val box = column().apply { setPadding(0, pad / 2, 0, pad / 4) }
            head.orientation = LinearLayout.HORIZONTAL
            head.minimumHeight = 3 * pad
            head.gravity = android.view.Gravity.CENTER_VERTICAL
            head.isFocusable = true
            head.isScreenReaderFocusable = true
            head.isAccessibilityHeading = true
            head.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            head.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(state)
            title.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            state.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            head.setOnClickListener {
                if (!opened.remove(number)) opened.add(number)
                render()
            }
            body.addView(why); body.addView(detail); body.addView(note); body.addView(codeLabel); body.addView(code)
            buttons = Buttons(body, filledFirst = false)
            box.addView(head); box.addView(body)
            parent.addView(box)
        }

        /** The step at the top of the screen shows only its title and status here, so nothing is said twice. */
        fun show(s: Step, atTop: Boolean) {
            title.say(s.title)
            state.say(s.status.words)
            state.setTextColor(when (s.status) { Status.Done -> okColor; Status.NeedsYou -> attentionColor; else -> secondaryColor })
            head.describe(s.spokenTitle)
            // Only a row that is closed or moved to the top has anything to open.
            val folds = atTop || s.status == Status.Done && s.note == null
            if (head.isClickable != folds) head.isClickable = folds
            val open = number in opened || s.status != Status.Done || s.note != null
            body.shown(open && (!atTop || number in opened))
            why.say(s.why)
            detail.say(if (atTop) null else s.detail)
            note.say(if (atTop) null else s.note)
            codeLabel.say(if (atTop || s.code == null) null else "Apple Home setup code")
            code.say(if (atTop) null else s.code)
            buttons.show(if (atTop) emptyList() else s.actions, if (atTop) null else s.question)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { render(); handler.postDelayed(this, 1000) } }
    private var pad = 0
    private var primary = Color.WHITE
    private var secondaryColor = Color.GRAY
    private var okColor = Color.GREEN
    private var attentionColor = Color.RED
    private lateinit var scroll: ScrollView
    private lateinit var door: TextView
    private lateinit var checked: TextView
    private lateinit var intro: TextView
    private lateinit var top: LinearLayout
    private lateinit var topTitle: TextView
    private lateinit var topDetail: TextView
    private lateinit var topCodeLabel: TextView
    private lateinit var topCode: TextView
    private lateinit var topButtons: Buttons
    private lateinit var calm: TextView
    private lateinit var update: LinearLayout
    private lateinit var updateText: TextView
    private val rows = mutableListOf<Row>()
    private val opened = mutableSetOf<Int>()
    private lateinit var logView: TextView

    /** The dialog on screen, and how links are opened; the screen tests read one and replace the other. */
    internal var dialog: AlertDialog? = null
        private set
    internal var launcher: (Intent) -> Unit = { startActivity(it) }

    private fun text(size: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(this).apply {
        textSize = size
        setTextColor(if (secondary) secondaryColor else primary)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, pad / 4, 0, pad / 4)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        if (madeUp() == null) Agent.start(this)
        savedInstanceState?.getIntArray("opened")?.let { opened.addAll(it.toList()) }
        pad = (16 * resources.displayMetrics.density).toInt()
        val ta = obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary, android.R.attr.textColorSecondary))
        primary = ta.getColor(0, Color.WHITE); secondaryColor = ta.getColor(1, Color.GRAY)
        ta.recycle()
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        okColor = if (night) Color.parseColor("#81C995") else Color.parseColor("#137333")
        attentionColor = if (night) Color.parseColor("#F6AEA9") else Color.parseColor("#B3261E")
        // The theme leaves the clock and the status icons white on a light screen.
        val dark = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (night) 0 else dark, dark)

        val col = column().apply { setPadding(pad, pad, pad, pad) }
        door = text(28f, bold = true).apply {
            isAccessibilityHeading = false
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also { col.addView(it) }
        checked = text(14f, secondary = true).also { col.addView(it) }
        intro = text(16f, secondary = true).apply {
            text = "This phone presses the button in myQ whenever Apple Home asks it to. Set it up once, and it runs on its own after that."
        }.also { col.addView(it) }
        calm = text(17f).apply { setTextColor(okColor) }.also { col.addView(it) }
        top = column().apply { setPadding(0, pad / 2, 0, pad / 2) }
        topTitle = text(20f, bold = true).also { top.addView(it) }
        topDetail = text(16f).also { top.addView(it) }
        topCodeLabel = text(14f, bold = true).also { top.addView(it) }
        topCode = text(34f, bold = true).apply { typeface = Typeface.MONOSPACE }.also { top.addView(it) }
        topButtons = Buttons(top, filledFirst = true)
        col.addView(top)
        update = column().apply { setPadding(0, pad / 2, 0, pad / 2); visibility = View.GONE }
        updateText = text(16f, bold = true).also { update.addView(it) }
        update.addView(text(14f, secondary = true).apply {
            text = "Download it, open it, and tap Update. Your Apple Home pairing and settings stay just as they are."
        })
        update.addView(Button(this).apply {
            text = "Download update"
            setOnClickListener { open(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateCheck.DOWNLOAD_URL))) }
        })
        col.addView(update)
        for (n in 1..7) rows.add(Row(col, n))

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, pad, 0, 0) }
        tools.addView(Button(this).apply { text = "Get help"; setOnClickListener { getHelp() } })
        logView = text(11f).apply { typeface = Typeface.MONOSPACE; visibility = View.GONE }
        tools.addView(Button(this).apply {
            text = "Show log"
            setOnClickListener {
                val show = logView.visibility != View.VISIBLE
                logView.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "Hide log" else "Show log"
                render()
            }
        })
        col.addView(tools)
        col.addView(logView)

        scroll = ScrollView(this).apply { addView(col) }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putIntArray("opened", opened.toIntArray())
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
        UpdateCheck.maybeCheck(packageManager.getPackageInfo(packageName, 0).versionName ?: "0")
    }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun madeUp(): Inputs? =
        inputsForTest?.takeIf { applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }?.invoke()

    private fun inputs(): Inputs = madeUp() ?: readInputs(this)

    internal fun render() {
        val model = buildChecklist(inputs())
        val next = model.next
        door.say(model.headline)
        checked.say(model.checked)
        intro.shown(model.toFix > 0)
        calm.say(if (next == null) model.calm else null)
        calm.setTextColor(if (model.allDone) okColor else primary)
        top.shown(next != null)
        if (next != null) {
            topTitle.say(next.name)
            topDetail.say(next.detail)
            topCodeLabel.say(if (next.code == null) null else "Apple Home setup code")
            topCode.say(next.code)
            topButtons.show(next.actions, next.question)
        }
        val newer = UpdateCheck.newer
        update.shown(newer != null)
        if (newer != null) updateText.say("Version $newer of Garage Agent is ready.")
        model.steps.forEachIndexed { i, s -> rows[i].show(s, atTop = s.number == next?.number) }
        if (logView.visibility == View.VISIBLE) {
            val log = Agent.recentLog(40).reversed().joinToString("\n")
            if (logView.text.toString() != log) logView.text = log
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun open(intent: Intent) {
        try {
            launcher(intent)
        } catch (e: ActivityNotFoundException) {
            toast("No app can open this link.")
        }
    }

    private fun settings(action: String) {
        try {
            launcher(Intent(action))
        } catch (e: ActivityNotFoundException) {
            open(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun perform(act: Act) {
        val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${MyqDriver.MYQ}"))
        when (act) {
            Act.GET_MYQ, Act.PLAY_STORE -> open(store)
            Act.OPEN_MYQ, Act.SIGN_IN -> packageManager.getLaunchIntentForPackage(MyqDriver.MYQ)?.let { open(it) }
            Act.AUTO_UPDATE_OFF -> getSharedPreferences("agent", MODE_PRIVATE).edit().putBoolean("autoUpdateAnswered", true).apply()
            Act.ABOUT_PHONE -> settings(Settings.ACTION_DEVICE_INFO_SETTINGS)
            Act.DEV_OPTIONS -> settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            Act.ALLOW_NOTIFICATIONS -> open(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
            )
            Act.PAIR -> confirm(
                "Pair the agent",
                "Tap Wireless debugging, then Pair device with pairing code. Swipe down to type the code.",
                "Open settings",
            ) {
                PairingFlow.start(this)
                settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            }
            Act.CANCEL_PAIRING -> PairingFlow.cancel(this)
            Act.GRANT -> Setup.grant(this)
            Act.BATTERY_SETTINGS -> settings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            Act.ACCESSIBILITY_SETTINGS -> settings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            Act.START -> Setup.startDisplay(this)
            Act.CHECK_NOW -> Agent.checkNow()
            Act.SAME_DOOR -> Agent.acceptRename()
            Act.DIFFERENT_DOOR -> Agent.rejectRename()
            Act.REMOVE_DOOR -> Agent.removableDoor()?.let { gone ->
                confirm("Remove ${gone.label} from Apple Home?", null, "Remove") { Agent.forgetDoor(gone.slot) }
            }
            Act.DISCONNECT_HOME -> confirm(
                "Disconnect Apple Home?", "The door stops working in Home until you add it again.", "Disconnect",
            ) {
                Agent.resetPairing()
                render()
                // The new setup code is far above the button just tapped.
                val code = if (topCode.visibility == View.VISIBLE) topCode else rows.last().head
                code.post { code.requestRectangleOnScreen(Rect(0, 0, code.width, code.height), true) }
            }
        }
        render()
    }

    private fun confirm(title: String, message: String?, yes: String, run: () -> Unit) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(yes) { _, _ -> run(); render() }
            .show()
    }

    internal fun getHelp() {
        val id = Agent.identity
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        val input = inputs()
        val report = buildString {
            appendLine("Garage Agent report")
            appendLine("Agent $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("myQ ${input.myqVersion ?: "not installed"}")
            appendLine()
            buildChecklist(input).steps.forEach { s ->
                val words = listOfNotNull(s.detail, s.question, s.note).filter { it.isNotEmpty() }.joinToString(" ")
                appendLine("[${s.status.words}] ${s.title}: $words")
            }
            appendLine()
            val now = System.currentTimeMillis()
            Agent.doors().forEach { d ->
                val x = d.snapshot
                appendLine("Door ${d.slot} (${d.label}): ${x.phase} raw=\"${x.rawText}\" seen=${if (x.seenAt == 0L) "never" else agoWords(x.seenAt, now)} fault=${x.fault}")
            }
            Agent.screenProblem?.let { appendLine("Problem: $it") }
            appendLine("Apple Home: paired=${id.isPaired} devices=${id.pairings.size} sessions=${Agent.controllerSessions()}")
            appendLine("Wireless debugging on=${AdbSelf.wirelessDebuggingOn(this@MainActivity)} lastShellOk=${AdbSelf.lastShellOk}")
            appendLine()
            appendLine("Recent log:")
            Agent.recentLog(80).forEach { appendLine(it) }
            appendLine()
            appendLine("myQ screen outline (layout and door states; other text removed):")
            append(Agent.driver?.outline() ?: "(the agent cannot see myQ right now)")
        }
        val names = Agent.realDoors().flatMap { listOfNotNull(it.myqName, Agent.doorLabel(it.slot)) }
        preview(Redact.report(report, names, id.setupCode))
    }

    /** Shows exactly what will be shared, before anything leaves the phone. */
    private fun preview(report: String) {
        val side = obtainStyledAttributes(intArrayOf(android.R.attr.dialogPreferredPadding)).run {
            getDimensionPixelSize(0, pad).also { recycle() }
        }
        val body = column().apply { setPadding(side, 0, side, 0) }
        body.addView(text(14f).apply { this.text = "Passwords, codes, door names, and addresses are left out." })
        body.addView(text(11f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); this.text = report })
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setTitle("Get help")
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Garage Agent report")
                    .putExtra(Intent.EXTRA_TEXT, report)
                open(Intent.createChooser(send, "Share report"))
            }
            .setPositiveButton("Copy and open GitHub") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Garage Agent report", report))
                open(Intent(Intent.ACTION_VIEW, Uri.parse(ISSUE_URL)))
            }
            .show()
    }
}
