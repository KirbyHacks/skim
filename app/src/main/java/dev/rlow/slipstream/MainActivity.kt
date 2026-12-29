package dev.rlow.slipstream

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import dev.rlow.slipstream.access.AccessState

class MainActivity : AppCompatActivity() {
    private lateinit var coordinator: SessionCoordinator
    private lateinit var powerButton: View
    private lateinit var powerLabel: TextView
    private lateinit var statusText: TextView
    private lateinit var statusDetail: TextView
    private lateinit var homeNotice: TextView
    private lateinit var notificationRow: View
    private lateinit var notificationStatus: TextView
    private lateinit var notificationCheck: ImageView
    private lateinit var overlayRow: View
    private lateinit var overlayStatus: TextView
    private lateinit var overlayCheck: ImageView

    private val handler = Handler(Looper.getMainLooper())
    private var noticeHideRunnable: Runnable? = null
    private val observer: (CoordinatorState) -> Unit = { state -> render(state) }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        setContentView(R.layout.activity_main)

        coordinator = SessionCoordinator.get(applicationContext)

        powerButton = findViewById(R.id.powerButton)
        powerLabel = findViewById(R.id.powerLabel)
        statusText = findViewById(R.id.statusText)
        statusDetail = findViewById(R.id.statusDetail)
        homeNotice = findViewById(R.id.homeNotice)
        notificationRow = findViewById(R.id.notificationRow)
        notificationStatus = findViewById(R.id.notificationStatus)
        notificationCheck = findViewById(R.id.notificationCheck)
        overlayRow = findViewById(R.id.overlayRow)
        overlayStatus = findViewById(R.id.overlayStatus)
        overlayCheck = findViewById(R.id.overlayCheck)

        val root = findViewById<View>(R.id.homeRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        val controller = WindowCompat.getInsetsController(window, root)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        powerButton.setOnClickListener {
            val current = coordinator.currentState()
            val notificationGranted = AccessState.notificationAccessGranted(this)
            val overlayGranted = AccessState.overlayGranted(this)
            if (!current.overlayEnabled && (!notificationGranted || !overlayGranted)) {
                showHomeNotice(R.string.notice_permissions_required)
            }
            coordinator.onPowerTapped()
        }
        notificationRow.setOnClickListener {
            if (!AccessState.openNotificationAccessSettings(this)) {
                showHomeNotice(R.string.notice_settings_unavailable)
            }
        }
        overlayRow.setOnClickListener {
            if (!AccessState.openOverlaySettings(this)) {
                showHomeNotice(R.string.notice_settings_unavailable)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        coordinator.addObserver(observer)
    }

    override fun onResume() {
        super.onResume()
        coordinator.onHostResumed()
    }

    override fun onStop() {
        coordinator.removeObserver(observer)
        super.onStop()
    }

    override fun onDestroy() {
        noticeHideRunnable?.let { handler.removeCallbacks(it) }
        noticeHideRunnable = null
        super.onDestroy()
    }

    private fun render(state: CoordinatorState) {
        val enabled = state.overlayEnabled
        val powerRes = if (enabled) R.string.power_pause else R.string.power_start
        powerLabel.setText(powerRes)
        powerButton.contentDescription = getString(powerRes)

        val statusRes = when (state.sessionState) {
            SessionState.OFF -> if (state.notificationAccess && state.overlayAccess) {
                R.string.status_paused
            } else {
                R.string.status_access_needed
            }
            SessionState.NEEDS_ACCESS -> R.string.status_access_needed
            SessionState.CONNECTING -> R.string.status_connecting
            SessionState.READY -> R.string.status_active
            SessionState.LOCKED -> R.string.status_locked
            SessionState.DISCONNECTED -> R.string.status_disconnected
            SessionState.ERROR -> R.string.status_error
        }
        statusText.setText(statusRes)
        findViewById<View>(R.id.homeExplanation).visibility =
            if (state.notificationAccess && state.overlayAccess) View.GONE else View.VISIBLE

        val detailRes = when {
            state.sessionState != SessionState.ERROR -> null
            state.error == ErrorKind.NATIVE_UNAVAILABLE -> R.string.error_native_unavailable
            state.error == ErrorKind.OVERLAY -> R.string.error_overlay
            state.error == ErrorKind.REDUCER -> R.string.error_reducer
            else -> null
        }
        if (detailRes != null) {
            statusDetail.visibility = View.VISIBLE
            statusDetail.setText(detailRes)
        } else {
            statusDetail.visibility = View.GONE
            statusDetail.text = ""
        }

        bindPermission(
            notificationRow,
            notificationStatus,
            notificationCheck,
            state.notificationAccess,
            R.string.permission_notification_access,
        )
        bindPermission(
            overlayRow,
            overlayStatus,
            overlayCheck,
            state.overlayAccess,
            R.string.permission_overlay,
        )
    }

    private fun bindPermission(
        row: View,
        status: TextView,
        check: ImageView,
        granted: Boolean,
        @StringRes labelRes: Int,
    ) {
        val statusRes = if (granted) R.string.permission_allowed else R.string.permission_allow
        status.setText(statusRes)
        status.visibility = if (granted) View.GONE else View.VISIBLE
        check.visibility = if (granted) View.VISIBLE else View.GONE
        val descriptionRes = if (granted) {
            R.string.permission_row_accessibility_granted
        } else {
            R.string.permission_row_accessibility_missing
        }
        row.contentDescription = getString(descriptionRes, getString(labelRes), getString(statusRes))
    }

    private fun showHomeNotice(@StringRes res: Int) {
        noticeHideRunnable?.let { handler.removeCallbacks(it) }
        homeNotice.visibility = View.VISIBLE
        homeNotice.setText(res)
        val runnable = Runnable {
            homeNotice.visibility = View.GONE
            homeNotice.text = ""
            noticeHideRunnable = null
        }
        noticeHideRunnable = runnable
        handler.postDelayed(runnable, 3000L)
    }
}
