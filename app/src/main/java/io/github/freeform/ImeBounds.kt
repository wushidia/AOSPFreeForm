package io.github.freeform

import android.app.BroadcastOptions
import android.content.*
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.util.Log
import android.view.WindowInsets.Type
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal const val REQUEST_TASK_STATE = "$PACKAGE.REQUEST_TASK_STATE"
private const val IME_BOUNDS = "$PACKAGE.IME_BOUNDS"
private const val MINI_STATE = "$PACKAGE.MINI_STATE"
internal const val MIN_IME_SCALE = .82f
@Volatile private var receiver: TaskStateReceiver? = null

private fun FloatingTask.sendTaskState(intent: Intent) {
    intent.setPackage("android")
        .addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_RECEIVER_REGISTERED_ONLY)
        .putExtra("task", id)
    host.app.sendBroadcast(intent, "android.permission.STATUS_BAR_SERVICE",
        BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
}

internal fun FloatingTask.publishMiniState(minimized: Boolean) {
    sendTaskState(Intent(MINI_STATE).apply {
        putExtras(Bundle().apply { putBinder("token", token.call("asBinder") as IBinder) })
        putExtra("minimized", minimized)
    })
}

// Task bounds describe the unscaled client. Send the settled surface geometry
// when it changes, so an IME animation never needs a round trip to Shell.
internal fun FloatingTask.publishImeBounds() {
    if (mode != Mode.NORMAL || exiting || normal.isEmpty || logical.isEmpty) return
    val flyme = host.config.flyme
    val client = clientFrame
    val scale = normal.width() / logical.width()
    // Hyper can avoid the keyboard up to this point by moving and scaling.
    // Only the part still covered at minimum scale belongs to the client.
    val minimumHeight = normal.height() * MIN_IME_SCALE
    sendTaskState(Intent(IME_BOUNDS).apply {
        putExtra("flyme", flyme)
        putExtra("displayHeight", host.screen.height())
        putExtra("clientHeight", client?.height ?: logical.height())
        putExtra("bottom", if (flyme) client?.imeBounds(normal, scale)?.bottom ?: normal.bottom
            else host.safe.top + minimumHeight)
        putExtra("scale", if (flyme) scale else minimumHeight / logical.height())
    })
}

internal data class ImeBounds(val bottom: Float, val scale: Float) {
    fun local(bounds: Rect, frame: Rect): Rect {
        val overlap = (bottom - frame.top).coerceAtLeast(0f)
        val top = bounds.bottom - (overlap / scale).roundToInt()
        return Rect(bounds.left, top, bounds.right, bounds.bottom)
    }
}

internal fun imeBounds(task: Any, flyme: Boolean, display: Rect, client: Rect) =
    receiver?.bounds(task, flyme, display, client)

private class TaskStateReceiver(private val wm: Any) : BroadcastReceiver() {
    private val context = wm.field("mContext") as Context
    private val lock = wm.field("mGlobalLock")!!
    private data class Frame(val flyme: Boolean, val displayHeight: Int, val clientHeight: Int, val bounds: ImeBounds)
    private val frames = WeakHashMap<Any, Frame>()

    fun start() {
        val filter = IntentFilter(IME_BOUNDS).apply { addAction(MINI_STATE) }
        context.registerReceiver(this, filter, "android.permission.STATUS_BAR_SERVICE",
            wm.field("mH") as Handler, Context.RECEIVER_EXPORTED)
    }

    fun requestState() {
        context.sendBroadcast(Intent(REQUEST_TASK_STATE).apply {
            setPackage(SYSTEM_UI)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_RECEIVER_REGISTERED_ONLY)
        }, "android.permission.STATUS_BAR_SERVICE")
    }

    fun detach() = context.unregisterReceiver(this)

    fun bounds(task: Any, flyme: Boolean, display: Rect, client: Rect): ImeBounds? = synchronized(lock) {
        frames[task]?.takeIf {
            it.flyme == flyme && it.displayHeight == display.height() && it.clientHeight == client.height()
        }?.bounds
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (sentFromPackage != SYSTEM_UI) return
        val id = intent.getIntExtra("task", -1)
        if (id < 0) return
        if (intent.action == MINI_STATE) {
            val token = intent.extras?.getBinder("token") ?: return
            val minimized = intent.getBooleanExtra("minimized", false)
            // AudioService can call back into WM. Read playback before taking its lock.
            val players = if (minimized) activeMiniPlayers(context) else emptyList()
            runCatching {
                synchronized(lock) {
                    val task = wm.field("mRoot")!!.call("anyTaskForId", id, 0) ?: return
                    if (task.field("mRemoteToken") !== token) return
                    updateMiniState(task, minimized, players)
                }
            }.onFailure { Log.w(TAG, "Cannot update minimized MINI $id", it) }
            return
        }
        val bounds = ImeBounds(intent.getFloatExtra("bottom", 0f), intent.getFloatExtra("scale", 0f))
        if (bounds.scale <= 0f || !bounds.scale.isFinite() || !bounds.bottom.isFinite()) return
        val next = Frame(intent.getBooleanExtra("flyme", false),
            intent.getIntExtra("displayHeight", 0), intent.getIntExtra("clientHeight", 0), bounds)
        runCatching {
            synchronized(lock) {
                // MATCH_ATTACHED_TASK_ONLY. A late resize must never restore a recent task.
                val task = wm.field("mRoot")!!.call("anyTaskForId", id, 0) ?: return
                if (task.call("inFreeformWindowingMode") != true || frames.put(task, next) == next) return
                val window = task.call("topRunningActivity")?.call("findMainWindow") ?: return
                if (window.call("isRequestedVisible", Type.ime()) == true)
                    window.call("notifyInsetsChanged")
            }
        }.onFailure { Log.w(TAG, "Cannot update IME bounds for task $id", it) }
    }
}

internal fun XposedModule.installTaskState(wm: Class<*>) {
    fun attach(service: Any) {
        runCatching { TaskStateReceiver(service).also { it.start() } }
            .onSuccess { receiver = it }
            .onFailure { Log.w(TAG, "Cannot receive window state", it) }
    }
    val current = Class.forName("android.os.ServiceManager").call("checkService", Context.WINDOW_SERVICE)
    if (current != null) {
        attach(current)
        // SystemUI may already have restored its windows during a hot reload.
        receiver?.requestState()
    } else hook(wm.getDeclaredMethod("systemReady")).intercept { chain ->
        val result = chain.proceed()
        attach(chain.thisObject!!)
        result
    }
}

internal fun detachTaskState() {
    receiver?.detach()
    receiver = null
}
