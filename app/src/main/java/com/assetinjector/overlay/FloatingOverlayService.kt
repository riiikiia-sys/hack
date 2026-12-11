package com.assetinjector.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingOverlayService : Service() {

    companion object {
        const val ACTION_SHOW_BUBBLE = "com.assetinjector.overlay.ACTION_SHOW_BUBBLE"
        const val ACTION_HIDE_BUBBLE = "com.assetinjector.overlay.ACTION_HIDE_BUBBLE"
        const val ACTION_RUN_INJECT = "com.assetinjector.overlay.ACTION_RUN_INJECT"
        const val ACTION_EXIT_SERVICE = "com.assetinjector.overlay.ACTION_EXIT_SERVICE"
        const val ACTION_APP_EXIT = "com.assetinjector.overlay.ACTION_APP_EXIT"
        const val EXTRA_INJECTION_MODE = "extra_injection_mode"

        private const val NOTIFICATION_CHANNEL_ID = "asset_overlay_service_channel"
        private const val NOTIFICATION_ID = 1001
    }

    private lateinit var windowManager: WindowManager
    private var rootView: View? = null
    private var bubbleContainer: View? = null
    private var menuContainer: View? = null

    private lateinit var rootParams: WindowManager.LayoutParams

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var injectJob: Job? = null
    private var isMenuExpanded = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForegroundCompat()
        initUnifiedOverlayView()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_EXIT_SERVICE -> {
                exitCompletely()
                return START_NOT_STICKY
            }
            ACTION_HIDE_BUBBLE -> {
                hideFloatingUi()
            }
            ACTION_RUN_INJECT -> {
                showBubble()
                expandMenu()
                val modeName = intent.getStringExtra(EXTRA_INJECTION_MODE)
                val mode = modeName?.let {
                    runCatching { FileInjector.InjectionMode.valueOf(it) }.getOrNull()
                } ?: FileInjector.InjectionMode.ACTIVATE
                performInjection(mode)
            }
            ACTION_SHOW_BUBBLE, null -> {
                showBubble()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        removeAllOverlayViews()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val notification = buildServiceNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildServiceNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val showBubblePendingIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingOverlayService::class.java).apply {
                action = ACTION_SHOW_BUBBLE
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val exitPendingIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingOverlayService::class.java).apply {
                action = ACTION_EXIT_SERVICE
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_upload)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_running_text))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.action_show_bubble), showBubblePendingIntent)
            .addAction(0, getString(R.string.action_exit_completely), exitPendingIntent)
            .build()
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility", "RtlHardcoded")
    private fun initUnifiedOverlayView() {
        val inflater = LayoutInflater.from(this)
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val root = inflater.inflate(R.layout.overlay_root, null)
        val bubble = root.findViewById<View>(R.id.bubbleContainer)
        val menu = root.findViewById<View>(R.id.menuContainer)

        // Ensure circular outline clipping on the 36dp bubble
        bubble.clipToOutline = true

        val density = resources.displayMetrics.density
        rootParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = (16 * density).toInt()
            y = (160 * density).toInt()
        }

        // Dragging the circular bubble moves the entire unified root (bubble + open menu) together smoothly
        attachUnifiedDragListener(
            dragTarget = bubble,
            touchSlop = touchSlop,
            onTap = { toggleMenu() }
        )

        // Dragging the menu header also moves the unified root smoothly
        val dragHandle = menu.findViewById<View>(R.id.menuDragHeader)
        attachUnifiedDragListener(
            dragTarget = dragHandle,
            touchSlop = touchSlop,
            onTap = null
        )

        setupMenuActions(menu)

        menu.visibility = View.GONE
        rootView = root
        bubbleContainer = bubble
        menuContainer = menu

        try {
            windowManager.addView(root, rootParams)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                getString(R.string.toast_overlay_required),
                Toast.LENGTH_LONG
            ).show()
            stopSelf()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachUnifiedDragListener(
        dragTarget: View,
        touchSlop: Int,
        onTap: (() -> Unit)?
    ) {
        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var isDragging = false

        dragTarget.setOnTouchListener { _, event ->
            val root = rootView ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = rootParams.x
                    startY = rootParams.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()

                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }

                    if (isDragging) {
                        val density = resources.displayMetrics.density
                        val fallbackSize = (36 * density).toInt()
                        val (clampedX, clampedY) = clampToScreenBounds(
                            x = startX + dx,
                            y = startY + dy,
                            viewWidth = root.width.coerceAtLeast(fallbackSize),
                            viewHeight = root.height.coerceAtLeast(fallbackSize)
                        )
                        rootParams.x = clampedX
                        rootParams.y = clampedY
                        safeUpdateViewLayout(root, rootParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        onTap?.invoke()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun setupMenuActions(menu: View) {
        val btnActivate = menu.findViewById<Button>(R.id.btnOverlayActivate)
        val btnDeactivate = menu.findViewById<Button>(R.id.btnOverlayDeactivate)
        val btnCollapseMenu = menu.findViewById<Button>(R.id.btnOverlayCollapse)
        val btnHideBubble = menu.findViewById<ImageButton>(R.id.btnOverlayHideBubble)
        val btnExit = menu.findViewById<Button>(R.id.btnOverlayExit)

        btnActivate.setOnClickListener {
            performInjection(FileInjector.InjectionMode.ACTIVATE)
        }

        btnDeactivate.setOnClickListener {
            performInjection(FileInjector.InjectionMode.DEACTIVATE)
        }

        btnCollapseMenu.setOnClickListener {
            collapseMenu()
        }

        btnHideBubble.setOnClickListener {
            hideFloatingUi()
            Toast.makeText(this, getString(R.string.toast_floating_hidden), Toast.LENGTH_SHORT).show()
        }

        btnExit.setOnClickListener {
            exitCompletely()
        }
    }

    private fun performInjection(mode: FileInjector.InjectionMode) {
        val menu = menuContainer ?: return
        val btnActivate = menu.findViewById<Button>(R.id.btnOverlayActivate)
        val btnDeactivate = menu.findViewById<Button>(R.id.btnOverlayDeactivate)
        val tvStatus = menu.findViewById<TextView>(R.id.tvOverlayStatus)

        if (injectJob?.isActive == true) return

        btnActivate.isEnabled = false
        btnDeactivate.isEnabled = false
        tvStatus.text = getString(R.string.status_injecting, mode.labelAr)
        tvStatus.setTextColor(ContextCompat.getColor(this, R.color.overlay_text_muted))

        injectJob = serviceScope.launch {
            val result = withContext(Dispatchers.IO) {
                FileInjector.injectAsset(applicationContext, mode)
            }

            btnActivate.isEnabled = true
            btnDeactivate.isEnabled = true

            when (result) {
                is FileInjector.InjectionResult.Success -> {
                    val message = if (result.replacedExisting) {
                        getString(R.string.status_inject_replaced, result.mode.labelAr, result.bytesWritten)
                    } else {
                        getString(R.string.status_inject_success, result.mode.labelAr, result.bytesWritten)
                    }
                    tvStatus.text = message
                    tvStatus.setTextColor(ContextCompat.getColor(this@FloatingOverlayService, R.color.status_success))
                    Toast.makeText(this@FloatingOverlayService, message, Toast.LENGTH_LONG).show()
                }

                is FileInjector.InjectionResult.NeedsSafPermission -> {
                    tvStatus.text = result.reason
                    tvStatus.setTextColor(ContextCompat.getColor(this@FloatingOverlayService, R.color.status_warning))
                    val safIntent = Intent(this@FloatingOverlayService, SafGrantActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(SafGrantActivity.EXTRA_INJECTION_MODE, result.mode.name)
                    }
                    startActivity(safIntent)
                }

                is FileInjector.InjectionResult.AssetMissing -> {
                    val message = getString(
                        R.string.status_inject_asset_missing,
                        result.mode.labelAr,
                        result.assetPath
                    )
                    tvStatus.text = message
                    tvStatus.setTextColor(ContextCompat.getColor(this@FloatingOverlayService, R.color.status_error))
                    Toast.makeText(this@FloatingOverlayService, message, Toast.LENGTH_LONG).show()
                }

                is FileInjector.InjectionResult.ScopedStorageRestricted -> {
                    tvStatus.text = result.reason
                    tvStatus.setTextColor(ContextCompat.getColor(this@FloatingOverlayService, R.color.status_warning))
                    Toast.makeText(this@FloatingOverlayService, result.reason, Toast.LENGTH_LONG).show()
                }

                is FileInjector.InjectionResult.IoError -> {
                    val message = getString(R.string.status_inject_io_error, result.reason)
                    tvStatus.text = message
                    tvStatus.setTextColor(ContextCompat.getColor(this@FloatingOverlayService, R.color.status_error))
                    Toast.makeText(this@FloatingOverlayService, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun toggleMenu() {
        if (isMenuExpanded) {
            collapseMenu()
        } else {
            expandMenu()
        }
    }

    private fun expandMenu() {
        val root = rootView ?: return
        val menu = menuContainer ?: return
        isMenuExpanded = true
        menu.visibility = View.VISIBLE
        root.post {
            val (clampedX, clampedY) = clampToScreenBounds(
                x = rootParams.x,
                y = rootParams.y,
                viewWidth = root.width.coerceAtLeast(1),
                viewHeight = root.height.coerceAtLeast(1)
            )
            rootParams.x = clampedX
            rootParams.y = clampedY
            safeUpdateViewLayout(root, rootParams)
        }
    }

    private fun collapseMenu() {
        isMenuExpanded = false
        menuContainer?.visibility = View.GONE
    }

    private fun showBubble() {
        rootView?.visibility = View.VISIBLE
        bubbleContainer?.visibility = View.VISIBLE
    }

    private fun hideFloatingUi() {
        collapseMenu()
        rootView?.visibility = View.GONE
    }

    private data class ScreenMetrics(
        val usableWidth: Int,
        val usableHeight: Int,
        val insetLeft: Int,
        val insetTop: Int
    )

    private fun getUsableScreenMetrics(): ScreenMetrics {
        val windowMetrics = windowManager.currentWindowMetrics
        val bounds = windowMetrics.bounds
        val insets = windowMetrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars()
        )
        val usableWidth = (bounds.width() - insets.left - insets.right).coerceAtLeast(1)
        val usableHeight = (bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
        return ScreenMetrics(usableWidth, usableHeight, insets.left, insets.top)
    }

    private fun clampToScreenBounds(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int
    ): Pair<Int, Int> {
        val metrics = getUsableScreenMetrics()
        val minX = metrics.insetLeft
        val minY = metrics.insetTop
        val maxX = (metrics.insetLeft + metrics.usableWidth - viewWidth).coerceAtLeast(minX)
        val maxY = (metrics.insetTop + metrics.usableHeight - viewHeight).coerceAtLeast(minY)
        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun removeAllOverlayViews() {
        val root = rootView
        if (root != null && root.isAttachedToWindow) {
            try {
                windowManager.removeViewImmediate(root)
            } catch (_: IllegalArgumentException) {
            }
        }
        rootView = null
        bubbleContainer = null
        menuContainer = null
    }

    private fun exitCompletely() {
        injectJob?.cancel()
        removeAllOverlayViews()

        sendBroadcast(
            Intent(ACTION_APP_EXIT).apply {
                setPackage(packageName)
            }
        )

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
