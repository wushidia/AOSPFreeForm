package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.*
import android.util.Log
import android.view.SurfaceControl
import kotlin.math.*

enum class Mode {
    NORMAL,
    MINI,
    PINNED,
}

data class Transform(
    val sc: SurfaceControl,
    val x: Float,
    val y: Float,
    val sx: Float,
    val sy: Float,
    val shadow: Float,
    val layer: Int,
    val crop: Rect,
    val radius: Float,
    val alpha: Float,
    val visible: Boolean,
) {
    fun applyTo(t: SurfaceControl.Transaction) {
        if (!sc.isValid) return
        t.setCrop(sc, crop)
            .setScale(sc, sx, sy)
            .setPosition(sc, x, y)
            .setLayer(sc, layer)
            .setAlpha(sc, alpha)
            .setVisibility(sc, visible)
        t.call("setCornerRadius", sc, radius * 2 / (sx + sy))
        t.call("setShadowRadius", sc, shadow)
    }
}

class FloatingTask(val host: Windows, var info: RunningTaskInfo, var leash: SurfaceControl) {
    val id = info.taskId
    val temporary = info.baseIntent.temporaryWindow
    val token = info.tokenHandle
    val caption = TaskCaption(this)
    val icon = info.baseActivity?.let { host.app.packageManager.getApplicationIcon(it.packageName) }
    var mode = Mode.NORMAL
    var from = Mode.NORMAL
    var right = true
    var opening = false
        private set

    var notificationIcon: android.graphics.drawable.Drawable? = null
        private set

    var notificationOpening = false
        private set

    var expanding = false
        private set

    var exiting = false
    var moving = false
    var alpha = 1f
    val box = RectF()
    val normal = RectF()
    // The client lays out across the entire frame, including its local bar insets.
    val logical = Rect()
    private val captionHeight
        get() = if (expanding) 0 else logical.captionHeight(host.density)

    val contentBounds
        get() = if (expanding) logical else host.contentBounds(logical)

    private var fullFrame = 0f
    private val captionSpace
        get() = visual.height() * captionHeight / logical.height() * (1 - border) * (1 - fullFrame)

    val topSpace
        get() = captionSpace * (26f / 42)

    val bottomSpace
        get() = captionSpace - topSpace

    private var changed = SystemClock.uptimeMillis()
    val follow = Follow(box, render = ::render)
    private val motion = Motion()
    private var shellFinish: (() -> Unit)? = null
    var cover = 0f
    var border = 0f
    var decorAlpha = 1f
    var radius = dp(18).toFloat()
    var barFraction = .32f
    var cornerRight = true
    var corner = 0f
    var hold = 0f
    private val hint = Motion()
    private val press = Motion()
    private val showTip = Runnable {
        cornerRight = box.centerX() <= host.screen.exactCenterX() + 1.5f
        corner(true)
    }
    private val hideTip = Runnable { corner(false) }

    private fun tip() {
        host.main.removeCallbacks(showTip)
        host.main.removeCallbacks(hideTip)
        host.main.postDelayed(showTip, 450)
    }

    fun corner(show: Boolean, pressed: Boolean = false) {
        host.main.removeCallbacks(showTip)
        host.main.removeCallbacks(hideTip)
        val initial = corner
        hint.play(320) { s, end ->
            corner = mix(initial, if (show) 1f else 0f, if (end) 1f else sine(s / .2f))
            host.decor.invalidate()
        }
        val before = hold
        press.play(300) { s, end ->
            hold = mix(before, if (pressed) 1f else 0f, if (end) 1f else spring(s, .95f, .25f))
            host.decor.invalidate()
        }
        if (show && !pressed) host.main.postDelayed(hideTip, 3000)
    }

    val miniScale
        get() = host.miniScaleFor(logical)

    val scale
        get() = box.width() / logical.width()

    val landscape
        get() = logical.width() > logical.height()

    val immersive
        get() = (info.field("requestedVisibleTypes") as Int) and localBarTypes == 0

    private var lastDirection: Int? = null

    private var pinningNow = false
    var snapshot: Bitmap? = null
        private set

    var snapshotAlpha = 0f
        private set

    internal val settleTarget = RectF()
    val inMotion
        get() = moving || !settleTarget.isEmpty || exiting || pinningNow

    private val settle = Runnable {
        host.iconLaunches.remove(id)
        render()
        if (mode == Mode.MINI) releaseFocus()
    }
    private var pendingShare = false
    private val shareEntry =
        info.baseIntent.component.takeIf {
            info.baseIntent.identifier == SHARE_RELAY_ID
        }
    private val showTranslucentSheet = Runnable {
        if (pendingShare) {
            if (info.field("isTopActivityTransparent") == true) caption.shareBackground()
            revealShare()
        }
    }

    fun onSharePageChanged() {
        if (!pendingShare || !info.isVisible || info.topActivity == null) return
        // An opaque child over the original relay may finish back into it
        // during process startup. Wait for the relay to yield the task.
        if (info.baseActivity != shareEntry && info.field("isTopActivityTransparent") == false)
            revealShare()
    }

    private fun revealShare() {
        host.main.removeCallbacks(showTranslucentSheet)
        pendingShare = false
        animate(RectF(normal), 380, launch = true)
        tip()
    }

    val visible
        get() = !pendingShare && mode != Mode.PINNED && info.isVisible

    fun settled() = SystemClock.uptimeMillis() - changed > 450

    fun dp(n: Int) = host.dp(n)

    // Move the complete frame with the keyboard, keeping the saved position and
    // client layout intact. Scale only if the area above the IME is too short.
    val visual: RectF
        get() {
            val r = RectF(box)
            if (host.ime == 0 || mode != Mode.NORMAL || !info.focused || exiting) return r
            val limit = host.ime - dp(8)
            if (r.bottom <= limit) return r
            val top = host.safe.top
            val room = (limit - top).toFloat()
            if (room < r.height()) {
                // On phones in landscape the IME can take most of the height. Let
                // the client pan its editor rather than reducing the task to a mini.
                val height = max(room, r.height() * .82f)
                val width = r.width() * height / r.height()
                val left = if (r.centerX() > host.screen.exactCenterX()) r.right - width else r.left
                r.set(left, r.top, left + width, r.top + height)
            }
            r.offset(0f, max(top - r.top, limit - r.bottom))
            return r
        }

    fun begin(mini: Boolean, saved: Bundle?, source: Launch?) {
        if (shareEntry != null && info.baseActivity == shareEntry)
            host.relays[id] = Relay(shareEntry, caption)
        else if (temporary && info.field("isTopActivityTransparent") == true)
            info.topActivity?.let { host.relays[id] = Relay(it, caption) }
        if (saved != null) {
            mode = Mode.valueOf(saved.getString("mode")!!)
            from = Mode.valueOf(saved.getString("from")!!)
            right = saved.getBoolean("right")
            lastDirection = saved.getInt("direction").takeIf { it != 0 }
            box.set(saved.getParcelable("box", RectF::class.java)!!)
            normal.set(saved.getParcelable("normal", RectF::class.java)!!)
            logical.set(saved.getParcelable("logical", Rect::class.java)!!)
            configure()
        } else {
            val orientation =
                (info.field("topActivityInfo") as? android.content.pm.ActivityInfo)
                    ?.screenOrientation
            lastDirection = requestedDirection(orientation)
            val bounds = host.frameFor(info)
            val a = host.safe
            val scale = host.initialScale(bounds.width(), bounds.height())
            logical.set(bounds)
            val stagger = (host.tasks.size - 1) * dp(14)
            val dx = if (!host.wideScreen) 0 else if (host.dockRight) -stagger else stagger
            normal.set(
                bounds.left + dx.toFloat(),
                bounds.top + stagger.toFloat(),
                bounds.left + dx + bounds.width() * scale,
                bounds.top + stagger + bounds.height() * scale,
            )
            if (source?.drop != null)
                normal.offsetTo(
                    source.drop.x - normal.width() / 2,
                    source.drop.y - normal.height() / 2,
                )
            clamp(normal)
            syncBounds()
            mode = if (mini) Mode.MINI else Mode.NORMAL
            box.set(if (mini) miniBox(true, a.top.toFloat()) else normal)
            if (source?.origin != Origin.HOT) configure()
        }
        stableStyle()
        if (saved == null) {
            val target = RectF(box)
            if (source?.origin == Origin.HOT) {
                // The task starts at its final scale underneath the moving preview.
                box.set(source.rect)
            } else if (source?.origin == Origin.FULL) {
                box.set(source.rect)
                fullFrame = 1f
                radius = 0f
                decorAlpha = 0f
                animate(target, 684, .95f, .32f, previous = source.frame, linkage = true)
            } else if (source?.notification == true) {
                box.set(source.rect)
                radius = dp(20).toFloat()
                alpha = 0f
                decorAlpha = 0f
                cover = 1f
                notificationIcon = source.notificationIcon
                animate(target, 526, .88f, .38f, .95f, .34f, launch = true, notification = true)
            } else if (source == null && !mini) {
                // A link has no sidebar icon. Reveal the client only inside its final crop.
                box.inset(box.width() * .075f, box.height() * .075f)
                alpha = 0f
                decorAlpha = 0f
                // Start on the destination page. A translucent sheet that never
                // starts another activity still needs to become interactive.
                pendingShare = info.baseIntent.shareRequest && host.relays.containsKey(id)
                if (pendingShare) host.main.postDelayed(showTranslucentSheet, 1500)
                else animate(target, 380, launch = true)
            } else {
                box.set(source?.rect ?: RectF(host.screen))
                cover = if (source?.icon == true) 1f else 0f
                alpha = if (source == null) 1f else 0f
                decorAlpha = 0f
                // Project the destination radius into the icon. The first app buffer may
                // retain the local radius from this frame even after the leash has grown.
                radius =
                    when {
                        source == null -> 0f
                        source.icon ->
                            radius *
                                (box.width() / target.width() + box.height() / target.height()) / 2
                        else -> dp(12).toFloat()
                    }
                animate(
                    target,
                    if (mini) 520 else 660,
                    if (source?.icon == false) .82f else .95f,
                    .40f,
                    previous = host.split.takeFrame(id),
                    launch = source?.icon == true,
                )
            }
        }
        if (mode == Mode.NORMAL && !pendingShare) tip()
        render()
        host.main.postDelayed(settle, 680)
    }

    private fun configure() {
        val density = host.app.resources.displayMetrics.densityDpi * host.config.density / 100
        change(token) {
            bounds(contentBounds)
            dpi(density)
            fullscreenActivities(true)
            noPip(true)
            top(this@FloatingTask.mode != Mode.PINNED)
            focus(this@FloatingTask.mode == Mode.NORMAL)
        }
    }

    fun reconfigure(rotated: Boolean = false) {
        if (exiting) return
        cancel()
        val bounds = host.launchBounds(lastDirection == 2)
        val s = host.initialScale(bounds.width(), bounds.height())
        logical.set(bounds)
        normal.set(
            normal.left,
            normal.top,
            normal.left + logical.width() * s,
            normal.top + logical.height() * s,
        )
        if (rotated) normal.offsetTo(bounds.left.toFloat(), bounds.top.toFloat())
        clamp(normal)
        syncBounds()
        configure()
        animate(destination(), 453, pinning = mode == Mode.PINNED)
    }

    fun orientation(direction: Int) {
        val orientation = requestedDirection(direction) ?: return
        if (exiting || lastDirection == orientation) return
        lastDirection = orientation
        if ((orientation == 2) == landscape) return
        val previous = if (visible && host.decor.isShown) taskSnapshot(id) else null
        if (previous == null) {
            rotateTo(direction, orientation, null)
            return
        }
        // Keep the old buffer on screen until Controls has actually submitted its copy.
        motion.stop()
        snapshot = previous
        snapshotAlpha = 1f
        host.decor.viewTreeObserver.registerFrameCommitCallback {
            if (snapshot !== previous) return@registerFrameCommitCallback
            if (lastDirection == orientation) rotateTo(direction, orientation, previous)
            else {
                snapshot = null
                host.decor.invalidate()
            }
        }
        host.decor.invalidate()
    }

    private fun rotateTo(direction: Int, orientation: Int, previous: Bitmap?) {
        val old = if (mode == Mode.NORMAL) RectF(box) else RectF(normal)
        val target = host.launchBounds(orientation == 2)
        val s = host.initialScale(target.width(), target.height())
        val w = target.width() * s
        val h = target.height() * s
        normal.set(
            old.centerX() - w / 2,
            old.centerY() - h / 2,
            old.centerX() + w / 2,
            old.centerY() + h / 2,
        )
        clamp(normal)
        logical.set(target)
        syncBounds()
        change(token) { bounds(contentBounds) }
        Log.i(TAG, "orientation $id $direction $old -> $normal logical=$logical")
        animate(destination(), 453, .95f, .36f, pinning = mode == Mode.PINNED, previous = previous)
    }

    private fun syncBounds() {
        logical.offsetTo(normal.left.roundToInt(), normal.top.roundToInt())
    }

    private fun destination() =
        when (mode) {
            Mode.NORMAL -> RectF(normal)
            Mode.MINI -> miniBox(right, box.top)
            Mode.PINNED -> bubbleBox(right, box.centerY())
        }

    private fun stableStyle() {
        border = if (mode == Mode.MINI) 1f else 0f
        cover = if (mode == Mode.PINNED) 1f else 0f
        radius = dp(if (mode == Mode.MINI) 12 else 18).toFloat()
        decorAlpha = if (mode == Mode.NORMAL) 1f else 0f
        barFraction = if (landscape) .21f else .32f
    }

    fun clamp(r: RectF) {
        val a = host.safe
        r.offsetTo(
            r.left.coerceIn(a.left.toFloat(), max(a.left.toFloat(), a.right - r.width())),
            r.top.coerceIn(a.top.toFloat(), max(a.top.toFloat(), a.bottom - r.height())),
        )
    }

    fun miniBox(onRight: Boolean, top: Float) = host.miniDestination(logical, onRight, top, this)

    fun bubbleBox(onRight: Boolean, center: Float): RectF {
        val a = host.safe
        val d = dp(64).toFloat()
        val x = if (onRight) host.screen.width() - dp(24).toFloat() else -dp(40).toFloat()
        val y = (center - d / 2).coerceIn(a.top.toFloat(), a.bottom - d)
        return RectF(x, y, x + d, y + d)
    }

    fun render() {
        if (!leash.isValid || host.tasks[id] !== this) return
        val w = logical.width()
        val h = logical.height()
        val frame = visual
        val sx = frame.width() / w
        val sy = frame.height() / h
        // The app has already laid out for the destination. Reveal it without stretching.
        val zoom = max(sx, sy)
        val crop = Rect(0, 0, w, h)
        val cropToFrame = expanding || notificationOpening
        if (cropToFrame)
            crop.inset(
                ((w - box.width() / zoom) / 2).roundToInt(),
                ((h - box.height() / zoom) / 2).roundToInt(),
            )
        val t =
            Transform(
                leash,
                frame.left - crop.left * zoom,
                frame.top - crop.top * zoom,
                if (cropToFrame) zoom else sx,
                if (cropToFrame) zoom else sy,
                if (host.relays.containsKey(id)) 0f
                else
                    dp(60) *
                        (1 + border / 3) *
                        (1 - cover) *
                        alpha *
                        host.recents.reveal(id) *
                        (1 - caption.backdropAlpha),
                200 + host.tasks.keys.indexOf(id) * 10,
                crop,
                radius,
                alpha,
                visible || exiting,
            )
        host.transforms[id] = t
        val transaction = SurfaceControl.Transaction()
        t.applyTo(transaction)
        caption.apply(transaction, t)
        if (
            snapshot == null && !notificationOpening && host.recents.reveal(id) == 1f ||
                host.decor.rootSurfaceControl?.applyTransactionOnDraw(transaction) != true
        )
            transaction.use { it.apply() }
        host.decor.changed()
    }

    fun startDrag() {
        if (pinningNow && mode == Mode.NORMAL) change(token) { focus(true) }
        cancel()
        stableStyle()
        moving = true
    }

    private fun cancel() {
        pendingShare = false
        opening = false
        notificationOpening = false
        motion.stop()
        finishTransition()
        follow.stop()
        settleTarget.setEmpty()
        snapshot = null
        fullFrame = 0f
        pinningNow = false
        alpha = 1f
        moving = false
    }

    private fun animate(
        target: RectF,
        ms: Long = 420,
        z: Float = .95f,
        r: Float = .35f,
        sizeZ: Float = z,
        sizeR: Float = r,
        pinning: Boolean = false,
        fade: Boolean = false,
        previous: Bitmap? = null,
        linkage: Boolean = false,
        launch: Boolean = false,
        notification: Boolean = false,
        transitionFinish: (() -> Unit)? = null,
        done: () -> Unit = {},
    ) {
        val initialFull = fullFrame
        val beginAlpha = if (cover == 1f && !pinning) 0f else alpha
        cancel()
        shellFinish = transitionFinish
        opening = launch
        notificationOpening = notification
        pinningNow = pinning
        snapshot = previous
        val to = RectF(target)
        settleTarget.set(to)
        val start = RectF(box)
        val initialCover = cover
        val initialBorder = border
        val initialDecor = decorAlpha
        val initialRadius = radius
        val initialBar = barFraction
        val small = mode == Mode.MINI && !pinning
        val show = mode == Mode.NORMAL && !exiting && !pinning
        motion.play(
            ms,
            {
                pinningNow = false
                finishTransition()
                done()
            },
        ) { s, end ->
            if (end) {
                settleTarget.setEmpty()
                opening = false
                notificationOpening = false
                notificationIcon = null
            }
            snapshotAlpha =
                if (linkage) (1 - spring(s, .90f, .30f)).coerceIn(0f, 1f)
                else 1 - sine((s - .035f) / .19f)
            if (snapshotAlpha == 0f || end) snapshot = null
            val p = if (end) 1f else spring(s, z, r)
            val size = if (end) 1f else spring(s, sizeZ, sizeR)
            fullFrame = initialFull * (1 - size)
            box.interpolate(start, to, p, size)
            cover =
                mix(
                    initialCover,
                    if (pinning) 1f else 0f,
                    if (end) 1f else spring(if (launch) max(0f, s - .075f) else s, .95f, .30f),
                )
            border = mix(initialBorder, if (small) 1f else 0f, size)
            radius =
                if (notification) mix(initialRadius, dp(18).toFloat(), size)
                else if (launch) dp(18) * min(box.width() / to.width(), box.height() / to.height())
                else
                    mix(
                        initialRadius,
                        if (exiting) 0f else dp(if (small) 12 else 18).toFloat(),
                        size,
                    )
            barFraction = mix(initialBar, if (landscape) .21f else .32f, size)
            decorAlpha =
                mix(
                    initialDecor,
                    if (show) 1f else 0f,
                    if (end) 1f
                    else ((s - if (show && beginAlpha < 1) .10f else 0f) / .15f).coerceIn(0f, 1f),
                )
            alpha =
                when {
                    notification -> sine((s - .035f) / .14f)
                    fade -> beginAlpha * (1 - sine(s / .30f))
                    pinning -> 1 - cover
                    else -> mix(beginAlpha, 1f, sine(s / .15f))
                }
            render()
        }
    }

    fun rollback(origin: RectF) = animate(origin, pinning = mode == Mode.PINNED)

    fun enterOverview() {
        if (mode != Mode.NORMAL || !visible || exiting || pinningNow) return
        mini(true, host.safe.top.toFloat(), true)
    }

    fun mini(onRight: Boolean, top: Float, overview: Boolean = false) {
        changed = SystemClock.uptimeMillis()
        mode = Mode.MINI
        right = onRight
        change(token) {
            focus(false)
            top(true)
            if (!overview) order(true)
        }
        if (!overview) releaseFocus()
        animate(miniBox(right, top), if (overview) 468 else 510, .95f, .40f)
    }

    fun releaseFocus() {
        val list = host.recentTasks()
        if (list.none { it.taskId == id && it.focused }) return
        val next = list.firstOrNull {
            it.taskId != id &&
                it.isVisible &&
                (it.mode == 1 || host.tasks[it.taskId]?.mode == Mode.NORMAL)
        }
        if (next != null) atm.call("setFocusedTask", next.taskId)
    }

    fun restore(previous: Boolean = false) {
        if (mode == Mode.MINI && host.recents.leaveOverview(id)) return
        changed = SystemClock.uptimeMillis()
        val oldMode = mode
        mode = if (previous) from else Mode.NORMAL
        if (oldMode == Mode.MINI && mode == Mode.NORMAL) {
            normal.offsetTo(
                if (right) box.right - normal.width() else box.left,
                box.centerY() - normal.height() / 2,
            )
            clamp(normal)
        }
        change(token) {
            top(true)
            focus(this@FloatingTask.mode == Mode.NORMAL)
            order(true)
        }
        host.raise(this, false)
        if (mode == Mode.NORMAL) {
            atm.call("setFocusedTask", id)
            tip()
        }
        animate(destination(), if (previous) 540 else 390, .95f, if (previous) .4f else .3f)
    }

    fun pin(onRight: Boolean, center: Float) {
        if (!host.config.edge && mode != Mode.PINNED) return
        right = onRight
        val target = bubbleBox(right, center)
        val edge = host.sidebar.handleRect
        if (host.dockRight == right && RectF.intersects(target, edge)) {
            val top =
                if (edge.bottom + dp(70) < host.safe.bottom) edge.bottom + dp(6)
                else edge.top - dp(70)
            target.offsetTo(target.left, top)
        }
        val others =
            host.tasks.values.filter { it !== this && it.mode == Mode.PINNED && it.right == right }
        for (i in 1..others.size) {
            if (others.none { RectF.intersects(it.box, target) }) break
            target.offset(0f, dp(70).toFloat())
            if (target.bottom > host.safe.bottom)
                target.offsetTo(target.left, host.safe.top.toFloat())
        }
        if (mode == Mode.PINNED) {
            animate(target, 520, .78f, .6f, 1f, .35f, pinning = true)
            return
        }
        from = mode
        changed = SystemClock.uptimeMillis()
        change(token) { focus(false) }
        animate(target, if (from == Mode.MINI) 710 else 835, .78f, .60f, 1f, .35f, pinning = true) {
            mode = Mode.PINNED
            alpha = 1f
            render()
            change(token) {
                top(false)
                order(false)
            }
        }
    }

    fun resizeTo(rect: RectF, reshape: Boolean) {
        clamp(rect)
        normal.set(rect)
        if (reshape) {
            logical.bottom =
                logical.top + (rect.height() * logical.width() / rect.width()).roundToInt()
            change(token) { bounds(contentBounds) }
        }
        animate(normal, if (reshape) 180 else 345, .95f, .28f)
    }

    fun fling(origin: RectF) {
        val width = origin.width() * .2f
        val height = origin.height() * .2f
        val top = origin.top + (box.width() - width) / 2
        exit(
            true,
            end =
                RectF(
                    origin.centerX() - width / 2,
                    top,
                    origin.centerX() + width / 2,
                    top + height,
                ),
        )
    }

    private fun finishTransition() {
        val done = shellFinish ?: return
        shellFinish = null
        done()
    }

    fun closeFromShell(done: () -> Unit) {
        exiting = true
        val end = RectF(box).apply { inset(width() * .2f, height() * .2f) }
        animate(end, 300, .95f, .34f, fade = true, transitionFinish = done)
    }

    fun exit(close: Boolean, animated: Boolean = true, end: RectF? = null, split: Int? = null) {
        if (exiting) return
        if (close && visible && !temporary) host.recents.background(this)
        exiting = true
        val target =
            end
                ?: if (close) RectF(box).apply { inset(width() * .2f, height() * .2f) }
                else RectF(host.screen)
        val finish = finish@{
            if (temporary && close) {
                // Leave the leash hidden until Shell reports the removal. Resetting
                // it to full opacity here exposes the relay for one more frame.
                change(token) { remove() }
                return@finish
            }
            host.transforms.remove(id)
            val reset =
                Change(token).apply {
                    focus(true)
                    top(false)
                    noPip(false)
                    fullscreenActivities(split != null)
                    dpi(0)
                    mode(0)
                    bounds(Rect())
                    if (split == null) order(!close)
                }
            if (split != null) host.split.enter(info, split, target, reset) else reset.commit()
            dispose()
        }
        when {
            !animated || mode == Mode.PINNED -> finish()
            close ->
                animate(
                    target,
                    if (mode == Mode.MINI) 470 else 300,
                    .95f,
                    .34f,
                    fade = true,
                    done = finish,
                )
            else -> {
                val old = if (visible) taskSnapshot(id) else null
                expanding = true
                target.round(logical)
                change(token) {
                    bounds(contentBounds)
                    dpi(0)
                }
                animate(
                    target,
                    if (split == null) 620 else 420,
                    .85f,
                    .55f,
                    .95f,
                    .38f,
                    previous = old,
                    done = finish,
                )
            }
        }
    }

    private fun clearHint() {
        caption.release()
        host.main.removeCallbacks(showTranslucentSheet)
        host.main.removeCallbacks(showTip)
        host.main.removeCallbacks(hideTip)
        host.main.removeCallbacks(settle)
        hint.stop()
        press.stop()
    }

    fun save(): Bundle {
        clearHint()
        if (pinningNow && mode != Mode.PINNED) {
            mode = Mode.PINNED
            change(token) {
                top(false)
                order(false)
            }
        }
        if (moving || exiting) box.set(destination())
        if (!settleTarget.isEmpty && !exiting)
            box.set(if (mode == Mode.NORMAL) normal else settleTarget)
        cancel()
        return Bundle().apply {
            putParcelable("info", info)
            putParcelable("leash", leash)
            putString("mode", mode.name)
            putString("from", from.name)
            putBoolean("right", right)
            putInt("direction", lastDirection ?: 0)
            putParcelable("box", box)
            putParcelable("normal", normal)
            putParcelable("logical", logical)
        }
    }

    fun dispose() {
        host.relays.remove(id)
        host.iconLaunches.remove(id)
        cancel()
        clearHint()
        host.transforms.remove(id)
        host.tasks.remove(id)
        host.recents.sync()
        if (leash.isValid && !(temporary && exiting && !expanding))
            SurfaceControl.Transaction().use {
                it.setLayer(leash, 0)
                    .setScale(leash, 1f, 1f)
                    .setAlpha(leash, 1f)
                    .setCrop(leash, null)
                    .setPosition(leash, 0f, 0f)
                it.call("setCornerRadius", leash, 0f)
                it.call("setShadowRadius", leash, 0f)
                if (mode == Mode.PINNED) it.setVisibility(leash, true)
                it.apply()
            }
        leash.release()
        host.decor.forget(this)
    }
}

fun Windows.miniScaleFor(logical: Rect) =
    minOf(.25f, safe.width() * .46f / logical.width(), safe.height() * .55f / logical.height())

fun Windows.miniDestination(
    logical: Rect,
    onRight: Boolean,
    top: Float,
    task: FloatingTask? = null,
): RectF {
    val a = safe
    val s = miniScaleFor(logical)
    val w = logical.width() * s
    val h = logical.height() * s
    val x = if (onRight) a.right - dp(6) - w else a.left + dp(6).toFloat()
    val maxTop =
        max(
            a.top.toFloat(),
            min(a.bottom, if (ime > 0) ime else a.bottom) - dp(10) - h,
        )
    var y = top.coerceIn(a.top.toFloat(), maxTop)
    val occupied =
        tasks.values.filter { it !== task && it.mode == Mode.MINI && it.right == onRight }
    for (other in
        occupied
            .map { it.settleTarget.takeUnless { r -> r.isEmpty } ?: it.box }
            .sortedBy { it.top }) {
        if (y < other.bottom && y + h > other.top) y = other.bottom + dp(17)
    }
    if (y > maxTop) y = top.coerceIn(a.top.toFloat(), maxTop)
    val edge = sidebar.handleRect
    if (onRight == dockRight && y < edge.bottom && y + h > edge.top) {
        y =
            if (edge.bottom + dp(10) <= maxTop) edge.bottom + dp(10)
            else max(a.top.toFloat(), edge.top - h - dp(10))
    }
    return RectF(x, y, x + w, y + h)
}
