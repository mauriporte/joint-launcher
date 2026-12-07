package com.mau.hub

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.Collator

/**
 * The phone's Home, in the way of Pro Launcher: the flip clock and weather on top, your Home apps as a centred list
 * (A to Z, text or LineX icons), a row of shortcuts at the bottom. Swipe up for every app, sorted into your categories;
 * the widget page and Beeper are a swipe right and left away (see [Gestures]). Hold empty space for Settings.
 */
class PhoneHome(private val a: MainActivity) {
    private val p get() = a.hub.prefs
    private val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    // the shortcuts: up to 5 pages side by side; swipe the row sideways for the next one (it snaps to a page)
    private val dock = LinearLayout(a)
    private val dockScroll = object : HorizontalScrollView(a) {
        private var flung = false
        private var downX = 0f
        private var downPage = 0
        override fun fling(velocityX: Int) { flung = true; snap(page() + if (velocityX > 0) 1 else -1) }
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            flung = false
            val handled = super.onTouchEvent(e) // a quick swipe calls fling() from in here (but not past either end)
            if ((e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) && !flung) snap(page())
            return handled
        }
        // past either end it wraps around: right from the first page → the last page with shortcuts, left from the last → the first.
        // Watched here, not in onTouchEvent: the icon under the finger takes the touch's start, so onTouchEvent never sees it
        override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) { downX = e.x; downPage = page() }
            val handled = super.dispatchTouchEvent(e)
            if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                val dx = e.x - downX
                if (kotlin.math.abs(dx) >= a.dp(48)) when {
                    downPage == 0 && dx > 0 -> snap(lastFullPage)
                    downPage == dock.childCount - 1 && dx < 0 -> snap(0)
                }
            }
            return handled
        }
        fun page() = (scrollX + width / 2) / maxOf(1, width)
        fun snap(p: Int) {
            val target = p.coerceIn(0, maxOf(0, dock.childCount - 1))
            smoothScrollTo(target * width, 0)
        }
    }.apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(dock) }
    private val date = a.text(15f, TEXT_SOFT).apply { gravity = Gravity.CENTER; setShadowLayer(8f, 0f, 1f, 0xCC000000.toInt()) }
    private val clock = FlipClock(a, 144) // big: two cards fill most of the phone's width
    private val iconsButton = a.iconButton(R.drawable.ic_apps, "Icons on Home") { if (lockedNote()) return@iconButton; icons = !icons; render() }.apply {
        setPadding(a.dp(11), a.dp(11), a.dp(11), a.dp(11)); background = a.bareButton()
    }
    val drawer = AllApps(a)
    val nowPanel = NowPanel(a)
    val weatherPanel = WeatherPanel(a)
    // one remote on each side of the clock, icon only (its name, from Settings → Remotes, is for TalkBack)
    private val remoteButtons: List<ImageView> = listOf(1, 2).map { n ->
        a.iconButton(R.drawable.ic_remote, "Remote $n") { (if (n == 1) a.remote1 else a.remote2).toggle(remoteButtons[n - 1]) }.apply {
            setPadding(a.dp(11), a.dp(11), a.dp(11), a.dp(11)); background = a.bareButton()
        }
    }
    private val musicButton: ImageView = a.iconButton(R.drawable.ic_ha_music, "Now playing") { nowPanel.open(from = musicButton) }.apply {
        setPadding(a.dp(11), a.dp(11), a.dp(11), a.dp(11)); background = a.bareButton()
    }

    private val sides = mutableListOf<View>() // the buttons and weather either side of the clock

    val view: View = FrameLayout(a).apply {
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            // top: the big flip clock in the middle, the date and weather under it; each opens its app (hold: pick another)
            addView(FrameLayout(a).apply {
                addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                // top left, in the clock's margin: names/icons (like the tablet's and TV's button), and under it the music
                // note that pops out Now Playing, then Remote 1
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(iconsButton, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
                    addView(musicButton, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
                    addView(remoteButtons[0], LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
                }.also { sides += it }, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = a.dp(2) })
                // right, in the clock's other margin: the weather; a tap pops out the forecast (hold still picks the weather app)
                // right, in the clock's other margin: the weather (a tap pops out the forecast, hold picks the weather app)
                // and under it Remote 2 (Remote 1 is on the left), each popping out its Joint Remote card
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    a.topBar.takeWeather()?.let { w ->
                        (w as? TextView)?.apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 0); setLineSpacing(a.dp(10).toFloat(), 1f) } // icon over the degrees, the degrees a little lower (midway to the remote)
                        addView(w, LinearLayout.LayoutParams(-1, a.dp(88))) // as tall as the two buttons opposite, so the remotes line up
                        w.setOnClickListener { weatherPanel.open(from = w) }
                    }
                    addView(remoteButtons[1], LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
                }.also { sides += it }, FrameLayout.LayoutParams(a.dp(52), -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = a.dp(2) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(18) })
            addView(date, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(8) })
            addView(android.widget.ScrollView(a).apply {
                isVerticalScrollBarEnabled = false; isFillViewport = true
                addView(FrameLayout(a).apply {
                    addView(list, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
                    setOnLongClickListener { a.actions.settings(); true } // hold empty space: Settings, as in Pro Launcher
                })
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(dockScroll, LinearLayout.LayoutParams(-1, a.dp(56)).apply { bottomMargin = a.dp(10) })
        }, FrameLayout.LayoutParams(-1, -1))
        addView(nowPanel.view, FrameLayout.LayoutParams(-1, -1))
        addView(weatherPanel.view, FrameLayout.LayoutParams(-1, -1))
        addView(drawer.view, FrameLayout.LayoutParams(-1, -1))
    }

    init {
        nowPanel.coverTo = date; weatherPanel.coverTo = date; a.remote1.coverTo = date; a.remote2.coverTo = date
        a.topBar.opensApp(clock, "clock", "clock", listOf("clock", "reloj"))
        a.topBar.opensApp(date, "calendar", "date", listOf("calendar", "calendario", "agenda"))
        if (p.getBoolean("phone_dock_hidden", false)) dockScroll.visibility = View.GONE
        // pages are as wide as the dock was when they were made: turning the phone sideways and back makes them again
        dockScroll.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (ol != or && r - l != or - ol) dockScroll.post(::render) }
        if (p.getBoolean("phone_clean", false)) showClean(true)
    }

    /** Two fingers up on Home: only the flip clock (the buttons, weather, date and Home apps hide), or everything back. Remembered. */
    fun toggleClean() = showClean(!p.getBoolean("phone_clean", false)).also { p.edit().putBoolean("phone_clean", it).apply() }

    // invisible, not gone: the clock stays where it is, and holding the empty space still opens Settings
    private fun showClean(clean: Boolean): Boolean {
        (sides + date + list).forEach { it.visibility = if (clean) View.INVISIBLE else View.VISIBLE }
        return clean
    }

    /** Two fingers down on Home: hide the shortcuts, or bring them back. Remembered. */
    fun toggleDock() {
        val hide = dockScroll.visibility == View.VISIBLE
        dockScroll.visibility = if (hide) View.GONE else View.VISIBLE
        p.edit().putBoolean("phone_dock_hidden", hide).apply()
    }

    var icons: Boolean
        get() = p.getBoolean("phone_icons", false)
        set(v) = p.edit().putBoolean("phone_icons", v).apply()

    /** Home: "pkg" or "cat:<category>", one per line. */
    fun home(): List<String> = p.getString("phone_home", "").orEmpty().split('\n').filter { it.isNotEmpty() }
    fun setHome(keys: List<String>) = p.edit().putString("phone_home", keys.distinct().joinToString("\n")).apply()
    fun dockApps(): List<String> = (0 until DOCK_PAGES).flatMap(::dockPage)
    /** Shortcut page i (0-4), left to right. Page 0 keeps the name the Pro Launcher import writes. */
    fun dockPage(i: Int): List<String> = p.getString(dockKey(i), "").orEmpty().split('\n').filter { it.isNotEmpty() }
    fun setDockPage(i: Int, keys: List<String>) = p.edit().putString(dockKey(i), keys.distinct().joinToString("\n")).apply()
    private fun dockKey(i: Int) = if (i == 0) "phone_dock" else "phone_dock_$i"
    fun removeFromDock(pkg: String) = (0 until DOCK_PAGES).forEach { i -> dockPage(i).let { if (pkg in it) setDockPage(i, it - pkg) } }

    /** Asks which shortcut page to put an app on (the ones in use, plus the next empty one). */
    fun addToDock(pkg: String) {
        val used = (0 until DOCK_PAGES).count { dockPage(it).isNotEmpty() }
        val pages = (0 until minOf(DOCK_PAGES, used + 1)).toList()
        android.app.AlertDialog.Builder(a).setTitle("Add to which shortcut page?")
            .setItems(pages.map { i -> "Page ${i + 1}" + dockPage(i).size.let { if (it == 0) " (new)" else " · $it apps" } }.toTypedArray()) { _, w ->
                removeFromDock(pkg); setDockPage(pages[w], dockPage(pages[w]) + pkg); render()
            }.show()
    }

    fun render() {
        // the button shows what a tap switches to
        iconsButton.setImageResource(if (icons) R.drawable.ic_text_fields else R.drawable.ic_apps)
        remoteButtons.forEachIndexed { i, b -> b.contentDescription = (if (i == 0) a.remote1 else a.remote2).name }
        iconsButton.contentDescription = if (icons) "Names only on Home" else "Icons on Home"
        val cal = java.util.Calendar.getInstance()
        date.text = android.text.format.DateFormat.format("EEE d MMM", cal).toString().replaceFirstChar { it.uppercase() }
        clock.timeZone = p.getString("clock_tz", null)
        a.hub.diskPool.execute {
            val byKey = a.apps.all().associateBy { it.key }
            // A to Z by the name shown, as in Pro Launcher (the # category comes first by itself)
            val entries = home().mapNotNull { k ->
                // a category flips like an app: its name in names mode (the emoji while it has none), its emoji in icon mode
                // and keeps its place: both modes sort by the name
                if (k.startsWith("cat:")) k.removePrefix("cat:").let { c -> k to (categoryName(c) ?: c) }
                else byKey[k]?.let { k to it.label }
            }.sortedWith(compareBy(Collator.getInstance()) { it.second })
                .map { (k, name) -> k to (if (icons && k.startsWith("cat:")) k.removePrefix("cat:") else name) }
            // pages up to the last one with apps (at least one); an emptied page in between stays, so the others don't move
            // the pages in use, plus one empty page to swipe to (5 at most): the row always slides sideways, so a swipe on it
            // changes shortcut page and never Home's (widgets, Beeper)
            val pages = (0 until DOCK_PAGES).map { i -> dockPage(i).filter { it in byKey || it.startsWith("cat:") } }.let { all -> all.take(minOf(DOCK_PAGES, all.indexOfLast { it.isNotEmpty() } + 2)) }
            a.hub.main.post { fill(entries, byKey); fillDock(pages) }
        }
    }

    private fun fill(entries: List<Pair<String, String>>, byKey: Map<String, SideApp>) {
        list.removeAllViews()
        if (entries.isEmpty()) list.addView(a.text(15f, TEXT_SOFT).apply {
            gravity = Gravity.CENTER; setPadding(a.dp(32), a.dp(24), a.dp(32), 0)
            text = "Swipe up for your apps; hold one and choose “Add to Home”. Or Settings (hold empty space) → Import from Pro Launcher."
        })
        entries.forEach { (key, label) ->
            val app = byKey[key]
            list.addView(entry(label, if (icons) app?.pkg else null, category = key.startsWith("cat:")).apply {
                setOnClickListener { if (app != null) a.apps.launch(key) else drawer.open(key.removePrefix("cat:")) }
                setOnLongClickListener {
                    hold(this, listOfNotNull(
                        if (app != null) "Rename" to { a.apps.rename(a, app) { render() } }
                            else "Name" to { nameCategory(key.removePrefix("cat:")) { render() } },
                        app?.let { "Change icon" to { IconPicker.forApp(a, it) { render(); drawer.refresh() } ?: Unit } },
                        "Remove from Home" to { setHome(home() - key); render() },
                        app?.pkg?.let { pkg -> "App info" to { appInfo(pkg) } },
                    )); true
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL }) // only the name is pressable; the space either side stays for swipes
        }
    }

    /** One line on Home: the name, or in icon mode the app's LineX icon instead of it (categories keep their name). */
    private fun entry(label: String, iconPkg: String?, category: Boolean) = LinearLayout(a).apply {
        gravity = Gravity.CENTER
        setPadding(a.dp(20), a.dp(6), a.dp(20), a.dp(6))
        background = a.bareButton(); isClickable = true; contentDescription = label // TalkBack still says the name
        if (iconPkg != null) { addView(ImageView(a).apply { a.apps.iconInto(iconPkg, this) }, LinearLayout.LayoutParams(a.dp(40), a.dp(40))); return@apply }
        addView(a.text(if (category && icons) 30f else 21f, Color.WHITE).apply { // one size for every name; in icon mode the emoji is the icon
            text = label; letterSpacing = 0.03f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setShadowLayer(10f, 0f, 1f, 0xCC000000.toInt())
        })
    }

    private var lastFullPage = 0 // the last shortcut page with something on it (where a swipe right from the first lands)

    private fun fillDock(pages: List<List<String>>) {
        dock.removeAllViews()
        lastFullPage = pages.indexOfLast { it.isNotEmpty() }.coerceAtLeast(0)
        val w = dockScroll.width.takeIf { it > 0 } ?: a.resources.displayMetrics.widthPixels
        pages.forEachIndexed { i, keys ->
            dock.addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER; setPadding(a.dp(12), 0, a.dp(12), 0)
                keys.forEach { pkg -> addView(dockIcon(i, pkg), LinearLayout.LayoutParams(0, a.dp(52), 1f)) }
                // an empty page: + opens the app list, where holding an app offers "Add to the shortcuts"
                if (keys.isEmpty()) addView(a.text(26f, TEXT_SOFT).apply {
                    text = "+"; gravity = Gravity.CENTER; background = a.bareButton(); contentDescription = "Add shortcuts to page ${i + 1}"
                    setOnClickListener { drawer.open(); a.toast("Hold an app → Add to the shortcuts → Page ${i + 1}") }
                }, LinearLayout.LayoutParams(a.dp(52), a.dp(52)))
            }, LinearLayout.LayoutParams(w, -1))
        }
        val now = dockScroll.page().coerceIn(0, pages.size - 1)
        dockScroll.post { dockScroll.scrollTo(now * dockScroll.width, 0) }
    }

    // an app's icon, or a category's emoji (a tap opens the app list on it)
    private fun dockIcon(page: Int, pkg: String): View = (if (pkg.startsWith("cat:")) a.text(26f, Color.WHITE).apply {
        text = pkg.removePrefix("cat:").trim(); gravity = Gravity.CENTER; contentDescription = catLabel(pkg.removePrefix("cat:"))
    } else ImageView(a).apply { a.apps.iconInto(pkg, this); setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10)) }).apply {
        background = a.bareButton()
        setOnClickListener { if (pkg.startsWith("cat:")) drawer.open(pkg.removePrefix("cat:")) else a.apps.launch(pkg) }
        setOnLongClickListener {
            fun move(by: Int) = setDockPage(page, dockPage(page).toMutableList().apply {
                val i = indexOf(pkg); if (i + by in indices) { removeAt(i); add(i + by, pkg) }
            })
            hold(this, listOf(
                "Move left" to { move(-1); render() },
                "Move right" to { move(1); render() },
                "Move to another page" to { addToDock(pkg) },
                "Remove from the shortcuts" to { removeFromDock(pkg); render() },
            )); true
        }
    }

    companion object { const val DOCK_PAGES = 5 }

    /** Settings → Lock the layout: holding apps, categories and shortcuts (and the names/icons button) changes nothing. */
    var locked: Boolean
        get() = p.getBoolean("phone_locked", false)
        set(v) = p.edit().putBoolean("phone_locked", v).apply()
    /** True (and says so) while locked. */
    fun lockedNote() = locked.also { if (it) a.toast("Layout locked · hold empty space → Settings to unlock") }
    /** The hold menu, unless the layout is locked. */
    fun hold(anchor: View, options: List<Pair<String, () -> Unit>>) { if (!lockedNote()) MoveMode.holdMenu(a, anchor, beside = false, options) }

    fun appInfo(pkg: String) {
        runCatching { a.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) }
    }

    // ---- categories (from Pro Launcher; yours to change from an app's menu) ----

    fun categories(): List<String> = p.getString("phone_categories", "").orEmpty().split('\n').filter { it.isNotEmpty() }
    fun category(pkg: String): String? = p.getString("app_cat_$pkg", null)
    fun setCategory(pkg: String, cat: String?) = p.edit().apply {
        if (cat == null) remove("app_cat_$pkg") else putString("app_cat_$pkg", cat)
        if (cat != null && cat !in categories()) putString("phone_categories", (categories() + cat).joinToString("\n"))
    }.apply()

    /**
     * Settings → Sort apps into categories: every visible app without one gets [AutoCategory]'s guess; apps you placed keep theirs.
     * Returns the report: the new categories, how many apps were placed, and the count in every category.
     */
    fun autoCategorize(): String {
        val hidden = a.apps.hidden()
        val apps = a.apps.all().filter { it.key !in hidden && it.pkg != null }
        val placed = apps.mapNotNull { app -> category(app.key)?.let { app.key to it } }.toMap()
        val before = categories().toSet()
        var added = 0
        apps.filter { it.key !in placed }.forEach { app ->
            val declared = if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { a.packageManager.getApplicationInfo(app.pkg!!, 0).category }.getOrDefault(-1) else -1
            setCategory(app.key, AutoCategory.guess(app.pkg!!, app.label, declared, placed)); added++
        }
        if (categoryName(AutoCategory.UNSORTED) == null && apps.any { category(it.key) == AutoCategory.UNSORTED })
            p.edit().putString("cat_name_${AutoCategory.UNSORTED}", "To sort").apply()
        val counts = apps.groupingBy { category(it.key)!! }.eachCount()
        val fresh = categories().filter { it !in before }
        return buildString {
            append("$added apps placed (${placed.size} you'd already placed stay where they were).\n\n")
            append(if (fresh.isEmpty()) "No new categories." else "New: " + fresh.joinToString(", ") { catLabel(it).trim() }); append("\n\n")
            categories().filter { it in counts }.forEach { append("${catLabel(it).trim()}: ${counts[it]}\n") }
        }.trim()
    }

    /** A category's own name beside its emoji ("🍥" → "Social"), or null. */
    fun categoryName(cat: String): String? = p.getString("cat_name_$cat", null)
    /** What Home shows for a category: "🍥  Social", or just the emoji while it has no name. */
    fun catLabel(cat: String) = categoryName(cat)?.let { "${cat.trim()}  $it" } ?: cat
    fun nameCategory(cat: String, done: () -> Unit) {
        val input = EditText(a).apply { hint = "e.g. Social"; isSingleLine = true; setText(categoryName(cat).orEmpty()) }
        android.app.AlertDialog.Builder(a).setTitle("Name for ${cat.trim()}").setView(input)
            .setPositiveButton("Save") { _, _ ->
                val n = input.text.toString().trim()
                p.edit().apply { if (n.isEmpty()) remove("cat_name_$cat") else putString("cat_name_$cat", n) }.apply(); done()
            }
            .setNegativeButton("Cancel", null).show()
    }
}

/** Every app, slid up from Home: your categories as icons across the top, a search box, the list A to Z. */
class AllApps(private val a: MainActivity) {
    private val home get() = a.phoneHome
    private var category: String? = null // null = all
    private var all: List<SideApp> = emptyList()
    private val chips = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(12), 0, a.dp(12), 0) }
    private val adapter = AppList()
    private val search = EditText(a).apply {
        hint = "Search apps"; isSingleLine = true; textSize = 17f
        setTextColor(Color.WHITE); setHintTextColor(TEXT_MUTED)
        background = GradientDrawable().apply { cornerRadius = a.dp(24).toFloat(); setColor(0x26FFFFFF) }
        setPadding(a.dp(20), 0, a.dp(20), 0)
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
        // Go opens the first match
        setOnEditorActionListener { _, _, _ -> adapter.shown.firstOrNull()?.let(::launch); true }
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(t: Editable?) {
                show(); recycler.scrollToPosition(0) // the best match first, wherever the list was scrolled
                // only one app left: open it straight away, like Olauncher / Pro Launcher
                if (!t.isNullOrBlank() && adapter.shown.size == 1) launch(adapter.shown[0])
            }
            override fun beforeTextChanged(t: CharSequence?, s: Int, c: Int, n: Int) = Unit
            override fun onTextChanged(t: CharSequence?, s: Int, b: Int, c: Int) = Unit
        })
    }
    private val recycler = RecyclerView(a).apply {
        layoutManager = LinearLayoutManager(a); adapter = this@AllApps.adapter
        isVerticalScrollBarEnabled = false; clipToPadding = false; setPadding(0, a.dp(4), 0, a.dp(24))
    }

    /** "Á" → "A", digits and symbols → "#": the letter an app is filed under. */
    private fun initial(label: String): String {
        val c = java.text.Normalizer.normalize(label.trim().take(1), java.text.Normalizer.Form.NFD).firstOrNull()?.uppercaseChar() ?: return "#"
        return if (c in 'A'..'Z') c.toString() else "#"
    }

    /**
     * The A–Z strip: small grey letters at rest; while a finger is on it the letters bend out from the edge in a wave
     * around the finger, the one under it bigger and in the accent colour, with a light tick on each new letter.
     */
    private val letters = object : View(a) {
        var keys: List<String> = emptyList()
        var left = false // which edge it sits on (Settings → A–Z letters in the list)
        private var touchY = -1f // finger position while touching, -1 = at rest
        private var wave = 0f // 0 = at rest, 1 = fully bent (eases in and out)
        private var active = -1
        private var anim: android.animation.ValueAnimator? = null
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER; typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setShadowLayer(4f, 0f, 1f, 0x99000000.toInt())
        }
        private val step get() = minOf(height.toFloat() / keys.size.coerceAtLeast(1), a.dp(22).toFloat())
        private val top get() = (height - step * keys.size) / 2 // the letters sit centred, not stretched to the ends

        override fun onDraw(c: android.graphics.Canvas) {
            if (keys.isEmpty()) return
            val edgeX = if (left) a.dp(14).toFloat() else width - a.dp(14).toFloat()
            val toward = if (left) 1 else -1 // the wave bends in, away from the edge
            keys.forEachIndexed { i, k ->
                val y = top + step * i + step / 2
                // how close this letter is to the finger: 1 under it, fading out over about three letters
                val near = if (touchY < 0) 0f else (1f - kotlin.math.abs(y - touchY) / (step * 3.5f)).coerceAtLeast(0f)
                val w = (kotlin.math.sin(near * Math.PI / 2).toFloat()) * wave
                paint.textSize = a.dp(11).toFloat() * (1f + 1.1f * w)
                paint.color = if (i == active && wave > 0f) ACCENT
                    else android.graphics.Color.argb((150 + 105 * w).toInt(), 255, 255, 255) // grey at rest, whiter near the finger
                c.drawText(k, edgeX + toward * a.dp(34) * w, y + paint.textSize / 3, paint)
            }
        }

        private fun ease(to: Float) {
            anim?.cancel()
            anim = android.animation.ValueAnimator.ofFloat(wave, to).setDuration(if (to > 0f) 120 else 220).apply {
                addUpdateListener { wave = it.animatedValue as Float; if (to == 0f && wave == 0f) touchY = -1f; invalidate() }
                start()
            }
        }

        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            if (keys.isEmpty()) return false
            parent.requestDisallowInterceptTouchEvent(true) // a drag here picks letters, it doesn't scroll or swipe the drawer
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> ease(1f)
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { ease(0f); performClick(); return true }
            }
            touchY = e.y.coerceIn(top, top + step * keys.size - 1)
            val i = ((touchY - top) / step).toInt().coerceIn(0, keys.size - 1)
            if (i != active) {
                active = i
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                val pos = adapter.shown.indexOfFirst { initial(it.label) == keys[i] }
                if (pos >= 0) (recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(pos, 0)
            }
            invalidate()
            return true
        }
        override fun performClick() = super.performClick()
    }

    val view: View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true // touches stay in the drawer, not on Home under it
        addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
            LinearLayout.LayoutParams(-1, a.dp(60)).apply { topMargin = a.dp(12) })
        // the search box, and beside it the list's icons on/off (names always stay), like Home's names/icons button
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(search, LinearLayout.LayoutParams(0, a.dp(48), 1f))
            addView(a.iconButton(R.drawable.ic_apps, "Icons in the list") {
                a.hub.prefs.edit().putBoolean("drawer_icons", !a.hub.prefs.getBoolean("drawer_icons", false)).apply(); show()
            }.apply { setPadding(a.dp(11), a.dp(11), a.dp(11), a.dp(11)); background = a.bareButton() },
                LinearLayout.LayoutParams(a.dp(44), a.dp(44)).apply { marginStart = a.dp(8) })
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(a.dp(20), a.dp(8), a.dp(12), a.dp(8)) })
        // the list, with the A–Z strip down its right side: touch or drag a letter to jump there
        addView(FrameLayout(a).apply {
            addView(recycler, FrameLayout.LayoutParams(-1, -1))
            addView(letters, FrameLayout.LayoutParams(a.dp(64), -1, Gravity.END).apply { setMargins(0, a.dp(8), 0, a.dp(24)) }) // wide enough for the wave
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        visibility = View.GONE
    }

    val isOpen get() = view.visibility == View.VISIBLE

    fun open(cat: String? = null, typing: Boolean = false) {
        category = cat
        search.setText("")
        refresh()
        if (isOpen) return
        // see-through as much as Settings says (0 = clear, the wallpaper shows; 100 = black)
        view.setBackgroundColor(android.graphics.Color.argb(a.hub.prefs.getInt("drawer_dim", 40) * 255 / 100, 5, 5, 5))
        view.visibility = View.VISIBLE
        view.translationY = a.window.decorView.height * 0.3f; view.alpha = 0f
        view.animate().translationY(0f).alpha(1f).setDuration(200).start()
        homeContent.animate().alpha(0f).setDuration(200).start() // only the wallpaper behind the list, not Home's names too
        recycler.scrollToPosition(0)
        if (typing || a.hub.prefs.getBoolean("phone_keyboard", false)) { search.requestFocus(); keyboard(true) }
    }

    fun close() {
        if (!isOpen) return
        keyboard(false); search.clearFocus()
        view.animate().translationY(a.window.decorView.height * 0.3f).alpha(0f).setDuration(180).withEndAction { view.visibility = View.GONE }.start()
        homeContent.animate().alpha(1f).setDuration(180).start()
    }

    private val homeContent get() = (home.view as ViewGroup).getChildAt(0) // Home's clock, list and shortcuts, under this list

    /** Is the list at its top (so a swipe down closes the drawer instead of scrolling)? */
    fun atTop() = !recycler.canScrollVertically(-1)

    fun refresh() = a.hub.diskPool.execute {
        val hidden = a.apps.hidden()
        val apps = a.apps.all().filter { it.key !in hidden }.sortedWith(compareBy(Collator.getInstance()) { it.label })
        a.hub.main.post { all = apps; drawChips(); show() }
    }

    private fun drawChips() {
        chips.removeAllViews()
        val used = all.mapNotNull { home.category(it.key) }.toSet()
        fun chip(cat: String?, v: View) = chips.addView(v.apply {
            setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6)); isClickable = true
            background = if (cat == category) GradientDrawable().apply { cornerRadius = a.dp(20).toFloat(); setStroke(a.dp(2), ACCENT); setColor(0x1AFFFFFF) } else a.bareButton()
            contentDescription = cat?.let(home::catLabel) ?: "All apps"
            setOnClickListener { category = cat; search.setText(""); drawChips(); show(); recycler.scrollToPosition(0) }
            // hold a category: put it on Home (a tap there opens the list on it) or give it a name
            if (cat != null) setOnLongClickListener {
                val key = "cat:$cat"; val onHome = key in home.home()
                home.hold(this, listOf(
                    (if (onHome) "Remove from Home" else "Add to Home") to { home.setHome(if (onHome) home.home() - key else home.home() + key); home.render() },
                    (if (key in home.dockApps()) "Remove from the shortcuts" else "Add to the shortcuts") to {
                        if (key in home.dockApps()) { home.removeFromDock(key); home.render() } else home.addToDock(key)
                    },
                    "Name" to { home.nameCategory(cat) { drawChips(); home.render() } },
                )); true
            }
        }, LinearLayout.LayoutParams(-2, a.dp(48)).apply { marginEnd = a.dp(4) })
        chip(null, ImageView(a).apply { setImageResource(R.drawable.ic_apps); setColorFilter(Color.WHITE); minimumWidth = a.dp(48) })
        home.categories().filter { it in used }.forEach { c ->
            chip(c, a.text(24f, Color.WHITE).apply { text = c.trim(); gravity = Gravity.CENTER; minWidth = a.dp(48) })
        }
    }

    /** A sideways swipe on the list: the next (1) or previous (-1) category; "all apps" counts as the first. */
    fun step(by: Int) {
        val cats = listOf<String?>(null) + home.categories().filter { c -> all.any { home.category(it.key) == c } }
        val i = (cats.indexOf(category).coerceAtLeast(0) + by).coerceIn(0, cats.size - 1)
        if (cats[i] == category) return
        category = cats[i]; search.setText(""); drawChips(); show(); recycler.scrollToPosition(0)
        chips.getChildAt(i)?.let { c -> (chips.parent as? HorizontalScrollView)?.smoothScrollTo(c.left - a.dp(48), 0) } // keep its icon in view
    }

    private fun show() {
        val q = search.text.toString()
        adapter.shown = if (q.isNotBlank()) Apps.matches(all, q) // searching looks through every app, whatever the category
            else category?.let { c -> all.filter { home.category(it.key) == c } } ?: all
        adapter.notifyDataSetChanged()
        // the strip only for the A–Z list (search results are ordered by best match), with the letters it has
        letters.keys = if (q.isNotBlank()) emptyList() else adapter.shown.map { initial(it.label) }.distinct()
        letters.visibility = if (letters.keys.size > 1) View.VISIBLE else View.GONE
        // left- or right-handed: Settings → A–Z letters in the list
        val left = a.hub.prefs.getBoolean("drawer_letters_left", false)
        letters.left = left
        (letters.layoutParams as? FrameLayout.LayoutParams)?.takeIf { (it.gravity == Gravity.START) != left }?.let {
            it.gravity = if (left) Gravity.START else Gravity.END; letters.layoutParams = it
        }
        letters.invalidate()
    }

    private fun launch(app: SideApp) { app.pkg?.let(a.apps::launch); close() }

    private fun keyboard(on: Boolean) {
        val imm = a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (on) search.post { imm.showSoftInput(search, 0) } else imm.hideSoftInputFromWindow(search.windowToken, 0)
    }

    private fun menu(anchor: View, app: SideApp) {
        val pkg = app.pkg ?: return
        val onHome = pkg in home.home()
        home.hold(anchor, listOf(
            (if (onHome) "Remove from Home" else "Add to Home") to { home.setHome(if (onHome) home.home() - pkg else home.home() + pkg); home.render() },
            (if (pkg in home.dockApps()) "Remove from the shortcuts" else "Add to the shortcuts") to {
                if (pkg in home.dockApps()) { home.removeFromDock(pkg); home.render() } else home.addToDock(pkg)
            },
            "Category" to { pickCategory(app) },
            "Rename" to { a.apps.rename(a, app) { refresh(); home.render() } },
            "Change icon" to { IconPicker.forApp(a, app) { refresh(); home.render() } ?: Unit },
            "Hide" to { a.apps.setHidden(pkg, true); refresh(); a.toast("${app.label} hidden · Settings → Hidden apps to bring it back") },
        ) + if (pkg.startsWith(Apps.PINNED)) listOf("Remove" to { a.apps.unpin(pkg); home.setHome(home.home() - pkg); refresh(); home.render() }) // a web app: unpin it
        else listOf(
            "App info" to { home.appInfo(pkg) },
            "Uninstall" to { runCatching { a.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))) }; Unit },
        ))
    }

    private fun pickCategory(app: SideApp) {
        val cats = home.categories()
        val now = home.category(app.key)
        android.app.AlertDialog.Builder(a).setTitle("Category of ${app.label}")
            .setItems((cats.map { if (it == now) "$it  ✓" else it } + "New category…" + "None").toTypedArray()) { _, i ->
                when (i) {
                    in cats.indices -> { home.setCategory(app.key, cats[i]); refresh() }
                    cats.size -> {
                        val input = EditText(a).apply { hint = "An emoji or a word"; isSingleLine = true }
                        android.app.AlertDialog.Builder(a).setTitle("New category").setView(input)
                            .setPositiveButton("Save") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { home.setCategory(app.key, it); refresh() } }
                            .setNegativeButton("Cancel", null).show()
                    }
                    else -> { home.setCategory(app.key, null); refresh() }
                }
            }.show()
    }

    private inner class Holder(v: View, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(v)

    private inner class AppList : RecyclerView.Adapter<Holder>() {
        var shown: List<SideApp> = emptyList()
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
            val icon = ImageView(a)
            val label = a.text(19f, Color.WHITE).apply {
                typeface = Typeface.create("sans-serif", Typeface.NORMAL); letterSpacing = 0.02f
                setShadowLayer(10f, 0f, 1f, 0xCC000000.toInt()) // readable over the wallpaper when the list is see-through
            }
            val row = LinearLayout(a).apply {
                gravity = Gravity.CENTER; setPadding(a.dp(20), a.dp(10), a.dp(20), a.dp(10)) // centred, like Home
                background = a.bareButton(); isClickable = true; isLongClickable = true
                addView(icon, LinearLayout.LayoutParams(a.dp(30), a.dp(30)).apply { marginEnd = a.dp(16) })
                addView(label)
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            }
            return Holder(row, icon, label)
        }
        override fun onBindViewHolder(h: Holder, i: Int) {
            val app = shown[i]
            h.label.text = app.label
            val icons = a.hub.prefs.getBoolean("drawer_icons", false) // the app list's own choice; Home's button doesn't change it
            h.icon.visibility = if (icons) View.VISIBLE else View.GONE
            h.icon.setImageDrawable(null)
            if (icons) app.pkg?.let { a.apps.iconInto(it, h.icon) }
            h.itemView.setOnClickListener { launch(app) }
            h.itemView.setOnLongClickListener { menu(it, app); true }
        }
    }
}

/**
 * Settings → Import from Pro Launcher: its backup (the .zip from Pro Launcher's Settings → Backup) brings your Home
 * list, the names you gave apps, their categories, hidden apps, the bottom shortcuts and the swipe-left app.
 * Only these are read; nothing else in the backup (purchases, usage) is kept.
 */
object ProLauncherImport {
    /** What the backup says, ready to save; null if it isn't a Pro Launcher backup. */
    class Result(
        val home: List<String>, val names: Map<String, String>, val cats: Map<String, String>, val catOrder: List<String>,
        val hidden: Set<String>, val dock: List<String>, val swipeLeft: String?,
    )

    // Pro Launcher's own word categories from older versions, folded into your emoji ones
    private val OLD_CATEGORIES = mapOf("Productivity" to "⚙️", "Social" to "🍥", "Music" to "🎵", "Game" to "🎮")

    fun read(zip: ByteArray): Result? {
        val files = HashMap<String, String>()
        java.util.zip.ZipInputStream(zip.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name in setOf("apps.json", "shared_prefs.json", "datastore.json")) files[e.name] = z.readBytes().toString(Charsets.UTF_8)
            }
        }
        val apps = files["apps.json"]?.let { org.json.JSONArray(it) } ?: return null
        val prefs = files["shared_prefs.json"]?.let { org.json.JSONObject(it) } ?: org.json.JSONObject()
        val store = files["datastore.json"]?.let { org.json.JSONObject(it) } ?: org.json.JSONObject()
        fun arr(o: org.json.JSONObject, k: String) = o.opt(k).let { v -> (v as? org.json.JSONArray) ?: (v as? String)?.let { runCatching { org.json.JSONArray(it) }.getOrNull() } }
        fun obj(o: org.json.JSONObject, k: String) = o.opt(k).let { v -> (v as? org.json.JSONObject) ?: (v as? String)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } }

        val names = HashMap<String, String>(); val cats = HashMap<String, String>(); val hidden = HashSet<String>()
        fun takeApp(m: org.json.JSONObject) {
            if (m.optString("appType", "app_model") != "app_model") return // web shortcuts: not apps
            val pkg = m.optString("packageName").takeIf { it.isNotEmpty() } ?: return
            (m.optString("homeRename").takeIf { it.isNotBlank() } ?: m.optString("labelRename").takeIf { it.isNotBlank() })?.let { names[pkg] = it.trim() }
            m.optString("appCategory").trim().takeIf { it.isNotEmpty() && it != "null" }?.let { cats[pkg] = OLD_CATEGORIES[it] ?: it }
            if (m.optBoolean("hidden")) hidden += pkg
        }
        for (i in 0 until apps.length()) apps.optJSONObject(i)?.let(::takeApp)

        // Home: apps and categories, in Pro Launcher's order (Joint Launcher shows them A to Z anyway)
        val home = arr(prefs, "HOME_ITEMS")?.let { h ->
            (0 until h.length()).mapNotNull { h.optJSONObject(it) }.sortedBy { it.optInt("homePos") }.mapNotNull { item ->
                item.optJSONObject("appModel")?.let { m -> takeApp(m); m.optString("packageName").takeIf { it.isNotEmpty() } }
                    ?: item.optJSONObject("categoryInfoModel")?.optString("name")?.takeIf { it.isNotEmpty() }?.let { "cat:$it" }
            }
        }.orEmpty()
        // its own category order, without its built-in "All apps" and "Uncategorized"
        val catOrder = arr(prefs, "APP_CATEGORIES")?.let { c -> (0 until c.length()).map { c.optString(it).trim() } }.orEmpty()
            .filter { it.isNotEmpty() && it != "All apps" && it != "Uncategorized" }
        // the bottom shortcuts it shows, left to right (its list runs right to left)
        val dock = arr(store, "HOME_ACTIONS")?.let { d ->
            (0 until d.length()).mapNotNull { d.optJSONObject(it) }.filter { it.optBoolean("show") }
                .mapNotNull { it.optJSONObject("appModel")?.optString("packageName")?.takeIf(String::isNotEmpty) }.reversed()
        }.orEmpty()
        val swipeLeft = obj(store, "SWIPE_LEFT_APP")?.optString("packageName")?.takeIf { it.isNotEmpty() && store.optString("SWIPE_LEFT") == "OPEN_APP" }
        return Result(home, names, cats.mapValues { it.value }, catOrder, hidden, dock, swipeLeft)
    }

    /** Saves it: Home, names, categories, hidden apps and shortcuts are replaced by the backup's. */
    fun apply(a: MainActivity, r: Result) {
        val e = a.hub.prefs.edit()
        r.names.forEach { (pkg, name) -> e.putString("label_$pkg", name) }
        a.hub.prefs.all.keys.filter { it.startsWith("app_cat_") }.forEach(e::remove)
        r.cats.forEach { (pkg, c) -> e.putString("app_cat_$pkg", c) }
        // categories it uses that aren't in its list (left over from older versions) go at the end
        e.putString("phone_categories", (r.catOrder + r.cats.values.distinct().filter { it !in r.catOrder }).joinToString("\n"))
        e.putStringSet("hidden_apps", a.apps.hidden() + r.hidden)
        e.putString("phone_home", r.home.joinToString("\n"))
        e.putString("phone_dock", r.dock.joinToString("\n"))
        r.swipeLeft?.let { e.putString(Gestures.SWIPE_LEFT, "app:$it") }
        e.apply()
        a.apps.forgetList()
    }
}

/**
 * Settings → Sort apps into categories: puts every app without a category into one, leaving the ones you placed alone.
 * It guesses from (1) other apps by the same developer you already placed, (2) words in the name or package,
 * (3) the category the app declares to Android. What it can't place goes to [UNSORTED] for you to sort.
 */
object AutoCategory {
    const val UNSORTED = "❓"

    // what a guess means → the emoji used for it (an existing category of yours when it has this emoji, else a new one)
    private val WORDS = listOf(
        "⌚" to listOf("watchface", "watch face", "wear", "stopwatch", "clock", "timer", "alarm"),
        "🎮" to listOf("game", "games", "puzzle", "solitaire", "chess", "mahjong", "sudoku", "arcade", "emulator", "retroarch"),
        "🎵" to listOf("music", "spotify", "radio", "podcast", "audio", "sound", "deezer", "tidal", "shazam", "soundcloud", "equalizer", "viper"),
        "🎬" to listOf("video", "netflix", "youtube", "movie", "cinema", "prime video", "hbo", "max", "disney", "plex", "jellyfin", "stremio", "twitch", "iptv", "tv"),
        "📸" to listOf("camera", "photo", "gallery", "wallpaper", "snapseed", "lightroom", "picture"),
        "🍥" to listOf("whatsapp", "telegram", "messenger", "instagram", "facebook", "twitter", "threads", "chat", "signal", "discord",
            "reddit", "tiktok", "snapchat", "linkedin", "dating", "tinder", "bumble", "hinge", "beeper", "social", "mastodon", "bluesky"),
        "💱" to listOf("bank", "banco", "pay", "finance", "money", "crypto", "wallet", "wise", "revolut", "bbva", "santander", "caixa",
            "sabadell", "openbank", "n26", "invest", "broker", "trade"),
        "🛒" to listOf("shop", "amazon", "aliexpress", "temu", "ebay", "shein", "wallapop", "vinted", "ikea", "store", "market", "glovo", "uber eats", "deliveroo"),
        "🏠" to listOf("homeassistant", "home assistant", "immich", "jellyseerr", "sonarr", "radarr", "qbit", "torrent", "tailscale", "syncthing", "nas", "server", "ssh", "paperless", "proxmox", "portainer", "pihole", "adguard"),
        "⚡" to listOf("smart", "tuya", "iot", "bulb", "led", "plug", "tapo", "kasa", "hue", "xiaomi home", "mi home"),
        "🌎" to listOf("maps", "travel", "flight", "booking", "airbnb", "weather", "uber", "cabify", "bolt", "transit", "metro", "train", "renfe"),
        "📰" to listOf("news", "noticias", "rss", "reader", "feedly", "magazine"),
        "⚙️" to listOf("vpn", "file", "files", "scanner", "scan", "keyboard", "calculator", "notes", "translate", "terminal", "termux",
            "browser", "backup", "cleaner", "launcher", "settings", "tool", "utility", "authenticator", "password", "bitwarden", "mail", "office"),
    )

    // Android's own categories (ApplicationInfo.CATEGORY_GAME = 0 … CATEGORY_ACCESSIBILITY = 8)
    private val DECLARED = mapOf(0 to "🎮", 1 to "🎵", 2 to "🎬", 3 to "📸", 4 to "🍥", 5 to "📰", 6 to "🌎", 7 to "⚙️", 8 to "⚙️")

    // package prefixes shared by unrelated apps: the same "developer" says nothing about the category
    private val SHARED = setOf("com.google", "com.android", "com.microsoft", "com.miui", "com.xiaomi", "com.samsung", "com.mi",
        "com.mau", "me.mauri", "org.lineageos", "com.oneplus", "com.amazon", "app.revanced", "org.microg")

    // the owner's own apps (this launcher's family and the rest of his projects)
    private val OWN = listOf("com.mau.", "me.mauri.", "io.github.mauriporte.")

    private fun prefix(pkg: String) = pkg.split('.').take(2).joinToString(".")

    /** The category for one uncategorized app; [placed] is every app you already put somewhere, pkg → category. */
    fun guess(pkg: String, label: String, declared: Int, placed: Map<String, String>): String {
        if (OWN.any { pkg.startsWith(it) }) return "🏠" // the owner's own apps sit with the homelab
        prefix(pkg).takeIf { it !in SHARED && it.contains('.') }?.let { pre ->
            placed.filterKeys { it != pkg && prefix(it) == pre }.values.toSet().singleOrNull()?.let { return it }
        }
        val text = "${label.lowercase()} ${pkg.lowercase().replace('.', ' ').replace('_', ' ')}"
        val words = text.split(' ', '-', ':').filter { it.isNotEmpty() }.toSet()
        WORDS.firstOrNull { (_, keys) -> keys.any { k -> if (' ' in k || k.length >= 5) k in text else k in words } }?.let { return it.first } // short words whole only ("tv", "led")
        return DECLARED[declared] ?: UNSORTED
    }
}
