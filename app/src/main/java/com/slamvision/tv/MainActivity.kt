package com.slamvision.tv

import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity(), GuideView.Listener, OnDemandView.Listener, ArchiveSearchView.Listener, ExitMenuView.Listener {

    companion object {
        private const val TAG = "SlamVision"
        private const val PREFS = "slamvision"
        private const val KEY_LAST_CHANNEL = "last_channel"
        private const val KEY_SKIP_UPDATE = "skip_update_version"
        private const val FLIP_DEBOUNCE_MS = 550L
        private const val DIGIT_TIMEOUT_MS = 1600L
        // archive.org MP4s keep their index ("moov") at the front and it can be 10-25 MB, so the first
        // load may take a while on slow connections. We only declare NO SIGNAL when bytes stop flowing.
        private const val STALL_CHECK_MS = 20_000L
        const val BUFFER_MIN_MS = 60_000
        const val BUFFER_MAX_MS = 120_000
        const val BUFFER_BYTES = 64 * 1024 * 1024
        private const val MAX_TUNE_WAIT_MS = 150_000L
        private const val BANNER_MS = 6_000L
        private const val MAX_FAIL_STREAK = 8
        private const val GUIDE_MAX_AGE_MS = 60_000L
        /** Same cadence as the website's guide (refetch every 60 s while it is on screen). */
        private const val GUIDE_REFRESH_MS = 60_000L
        /** While watching live TV, keep the banner's "now playing" data current. */
        private const val GUIDE_BACKGROUND_MAX_AGE_MS = 10 * 60_000L
        /** Retry sooner after a failed guide fetch. */
        private const val GUIDE_RETRY_MS = 15_000L
        private const val VOD_SAVE_MS = 15_000L
        private const val SKIP_MS = 30_000L
        private const val JUMP_MS = 120_000L
        private const val REQ_VOICE = 41
        private const val REQ_VOICE_ARCHIVE = 42
    }

    private val main = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newFixedThreadPool(5)

    private lateinit var playerView: PlayerView
    private lateinit var noSignal: NoSignalView
    private lateinit var status: TextView
    private lateinit var digits: TextView
    private lateinit var banner: View
    private lateinit var bannerNum: TextView
    private lateinit var bannerChannel: TextView
    private lateinit var bannerTitle: TextView
    private lateinit var bannerEpisode: TextView
    private lateinit var bannerClock: TextView
    private lateinit var bannerTime: TextView
    private lateinit var bannerLeft: TextView
    private lateinit var bannerHint: TextView
    private lateinit var bannerProgress: ProgressBar
    private lateinit var bannerReport: TextView
    private var reportBannerFocus = false
    private val dialogKeys = DialogKeyGate()
    private lateinit var guideView: GuideView
    private lateinit var odView: OnDemandView
    private lateinit var bookmarks: Bookmarks
    private lateinit var reports: Reports
    private lateinit var confirmView: ConfirmView
    private lateinit var supportView: SupportView
    private lateinit var supportNoteView: SupportNoteView
    private lateinit var archiveView: ArchiveSearchView
    private lateinit var archiveLater: ArchiveWatchLater
    private lateinit var exitMenu: ExitMenuView
    private var launchNotePending = false
    private var launchNoteConsidered = false
    private var ratings: List<RatingRow> = emptyList()
    private var ratingsFetchedAt = 0L
    private var pendingReport: ReportTarget? = null

    private data class ReportTarget(val channelId: String, val identifier: String, val channelName: String, val title: String, val channelNumber: Int? = null) {
        val key: String get() = "$channelId|$identifier"
    }

    // Anonymous Nielsen pings, matching the website: a view after 30s of playback, then minutes every 5.
    private var pingChannelId: String? = null
    private var pingKind = "live"
    private var pingProgramId: String? = null
    private var pingViewSent = false
    private var pingMinutes = 0
    private val pingArmRunnable = Runnable { armRatingsView() }
    private val pingTickRunnable = Runnable { tickRatingsPing() }
    private lateinit var prefs: SharedPreferences
    private lateinit var timeFmt: DateFormat

    private var player: ExoPlayer? = null
    private var channels: List<Channel> = emptyList()
    private var index = 0              // channel shown in the banner / being tuned
    private var tunedIndex = -1        // channel actually tuned
    private var previousIndex = -1     // for the LAST/Previous channel key
    private var nowPlaying: NowPlaying? = null
    private var nowPlayingFor: String? = null
    private var playing: Slot? = null
    private var playingIsFill = false  // jumped ahead to the next show because the current tape was dead
    private var token = 0
    private var attemptsOnChannel = 0
    private var failStreak = 0
    private var halted = false
    private var visible = false
    private var isTv = true
    private var guide: Guide? = null
    private var guideFetchedAt = 0L
    private var guideLoading = false
    private var digitBuffer = ""
    private var bannerSlot: Slot? = null
    private var bannerFill = false
    private var retryAction: (() -> Unit)? = null
    private val consumedDown = HashSet<Int>()

    // On Demand
    private var vodTape: Tape? = null
    /** The tape playing came from Search Archive.org: BACK returns to its details, one retry on the sharp copy. */
    private var vodFromArchive = false
    private var archiveHq = ""
    private var archiveTriedHq = false
    private var vodFails = 0
    private var wrestlersLoading = false
    private val vodSaveRunnable = object : Runnable {
        override fun run() {
            saveVodBookmark()
            if (vodTape != null) main.postDelayed(this, VOD_SAVE_MS)
        }
    }

    private val tuneRunnable = Runnable { tune(index) }
    private val programEndRunnable = Runnable { tune(tunedIndex.takeIf { it >= 0 } ?: index) }
    private val bytesLoaded = java.util.concurrent.atomic.AtomicLong(0)
    private var stallLastBytes = 0L
    private var stallStartedAt = 0L
    private var stallChannelNumber = 0

    private val stallRunnable = Runnable { checkStall() }

    // Lighter copy switch: the same file from a faster Archive.org server when a tape keeps stalling
    private val fast = StallSwitcher()
    private val longStallRunnable = Runnable { if (player?.playbackState == Player.STATE_BUFFERING) requestFaster() }
    private val slowStartRunnable = Runnable { if (!fast.played) requestFaster() }

    private fun fastReset(url: String?) {
        fast.reset(url)
        main.removeCallbacks(longStallRunnable)
        main.removeCallbacks(slowStartRunnable)
        if (fast.base != null) main.postDelayed(slowStartRunnable, StallSwitcher.SLOW_START_MS)
    }

    private fun requestFaster() {
        val p = player ?: return
        val url = fast.base ?: return
        if (!fast.canSwitch() || !visible || p.playbackState == Player.STATE_IDLE) return  // stopped: nothing to rescue
        fast.busy = true
        val at = p.currentPosition / 1000
        val myToken = token
        io.execute {
            val res = runCatching { Api.faster(url, at) }
            main.post {
                fast.busy = false
                if (myToken != token || fast.base != url || isFinishing) return@post
                res.onFailure { Log.w(TAG, "faster check failed", it) }
                val s = res.getOrNull()?.let { fast.pick(it) } ?: return@post
                switchSource(s)
            }
        }
    }

    /** Same tape, same spot, new server (or Archive's smaller file of the same upload). */
    private fun switchSource(s: FastSource) {
        val p = player ?: return
        val idx = p.currentMediaItemIndex
        if (idx !in 0 until p.mediaItemCount) return
        val pos = p.currentPosition
        val items = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }.toMutableList()
        items[idx] = items[idx].buildUpon().setUri(s.url).build()
        Log.i(TAG, "faster source ${s.host} (${s.mbps} Mbps)${if (s.lighter) " lighter ${s.label}" else ""} @ ${pos / 1000}s")
        p.setMediaItems(items, idx, pos)
        p.prepare()
        p.playWhenReady = true
        armStallWatchdog()
        main.removeCallbacks(longStallRunnable)
        main.removeCallbacks(slowStartRunnable)
        main.postDelayed(slowStartRunnable, StallSwitcher.SLOW_START_MS)
        showStatus(if (s.lighter) "SLOW TAPE · SWITCHED TO A LIGHTER COPY" else "SLOW ARCHIVE SERVER · SWITCHED TO A FASTER ONE", 5_000)
    }

    private fun armStallWatchdog() {
        main.removeCallbacks(stallRunnable)
        stallLastBytes = bytesLoaded.get()
        stallStartedAt = System.currentTimeMillis()
        main.postDelayed(stallRunnable, STALL_CHECK_MS)
    }

    private fun checkStall() {
        val p = player ?: return
        if (p.playbackState != Player.STATE_BUFFERING) return
        val bytes = bytesLoaded.get()
        val waited = System.currentTimeMillis() - stallStartedAt
        if (bytes > stallLastBytes + 64 * 1024 && waited < MAX_TUNE_WAIT_MS) {
            // Still downloading (usually the big index at the start of the file): keep waiting.
            val mb = (bytes - stallLastBytes) / 1_000_000.0
            Log.i(TAG, "still loading: +%.1f MB in last check".format(Locale.US, mb))
            if (status.visibility == View.VISIBLE && status.text.startsWith("TUNING")) {
                showStatus("TUNING CH $stallChannelNumber…  LOADING TAPE")
            } else if (vodTape == null && p.currentPosition > 5_000 && findQueryForPlaying() != null) {
                showStatus("BUFFERING…  BACK › FIND ANOTHER COPY")  // a slow Archive server mid-show: point at other uploads
            }
            stallLastBytes = bytes
            main.postDelayed(stallRunnable, STALL_CHECK_MS)
            return
        }
        onStreamFailed("stream stalled (pos=${p.currentPosition} buffered=${p.bufferedPosition} waited=${waited}ms)")
    }
    private val retryRunnable = Runnable { retryAction?.invoke() }
    private val hideBannerRunnable = Runnable {
        reportBannerFocus = false
        if (::bannerReport.isInitialized) styleReportBanner()
        banner.visibility = View.GONE
    }
    private val hideStatusRunnable = Runnable { status.visibility = View.GONE }
    private val digitsRunnable = Runnable { commitDigits() }
    private val loadChannelsRunnable = Runnable { loadChannels() }
    private val bannerTicker = object : Runnable {
        override fun run() {
            if (banner.visibility == View.VISIBLE) {
                updateBannerTimes()
                main.postDelayed(this, 1000)
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        timeFmt = android.text.format.DateFormat.getTimeFormat(this)
        isTv = (getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

        playerView = findViewById(R.id.player)
        noSignal = findViewById(R.id.noSignal)
        status = findViewById(R.id.status)
        digits = findViewById(R.id.digits)
        banner = findViewById(R.id.banner)
        bannerNum = findViewById(R.id.bannerNum)
        bannerChannel = findViewById(R.id.bannerChannel)
        bannerTitle = findViewById(R.id.bannerTitle)
        bannerEpisode = findViewById(R.id.bannerEpisode)
        bannerClock = findViewById(R.id.bannerClock)
        bannerTime = findViewById(R.id.bannerTime)
        bannerLeft = findViewById(R.id.bannerLeft)
        bannerHint = findViewById(R.id.bannerHint)
        bannerProgress = findViewById(R.id.bannerProgress)
        bannerReport = findViewById(R.id.bannerReport)
        bannerReport.typeface = Fonts.bold(this)
        guideView = findViewById(R.id.guide)
        guideView.listener = this
        bookmarks = Bookmarks(prefs)
        reports = Reports(prefs)
        OdCache.init(cacheDir)
        confirmView = ConfirmView(this).also { box ->
            box.visibility = View.GONE
            box.listener = object : ConfirmView.Listener {
                override fun onConfirm() = submitWrongChannel()
                override fun onCancel() { pendingReport = null; box.visibility = View.GONE }
            }
            val root = guideView.parent as FrameLayout
            root.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        supportView = SupportView(this).also { box ->
            box.visibility = View.GONE
            box.listener = object : SupportView.Listener {
                override fun onClose() { box.visibility = View.GONE }
            }
            val root = guideView.parent as FrameLayout
            root.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        supportNoteView = SupportNoteView(this).also { box ->
            box.visibility = View.GONE
            box.listener = object : SupportNoteView.Listener {
                override fun onClose() { box.visibility = View.GONE }
            }
            val root = guideView.parent as FrameLayout
            root.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        odView = findViewById(R.id.ondemand)
        odView.listener = this
        odView.bookmarks = bookmarks
        odView.voiceAvailable = voiceIntent().resolveActivity(packageManager) != null
        archiveLater = ArchiveWatchLater(prefs)
        odView.archiveLater = archiveLater
        archiveView = ArchiveSearchView(this, io).also { v ->
            v.visibility = View.GONE
            v.listener = this
            v.watchLater = archiveLater
            v.voiceAvailable = odView.voiceAvailable
            val root = odView.parent as FrameLayout
            root.addView(v, root.indexOfChild(odView) + 1, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        exitMenu = ExitMenuView(this).also { v ->
            v.visibility = View.GONE
            v.listener = this
            val root = guideView.parent as FrameLayout
            root.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        val bold = Fonts.bold(this)
        val regular = Fonts.regular(this)
        listOf(bannerNum, bannerTitle, bannerClock, digits, status).forEach { it.typeface = bold }
        listOf(bannerChannel, bannerEpisode, bannerTime, bannerLeft, bannerHint).forEach { it.typeface = regular }
        bannerHint.text = liveHint()

        launchNotePending = SupportNote.onAppStart(prefs)
        setupTouch()
        hideSystemUi()
        loadChannels()
        main.postDelayed({ checkForUpdate() }, 8_000)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        ensurePlayer()
        startGuideRefresh()
        val t = vodTape
        when {
            t != null -> startVod(t, resume = true)
            odVisible() || archiveVisible() -> Unit
            channels.isNotEmpty() -> tune(index)
        }
    }

    override fun onStop() {
        visible = false
        main.removeCallbacks(guideRefreshRunnable)
        saveVodBookmark()
        stopRatingsSession(flush = true)
        main.removeCallbacks(vodSaveRunnable)
        token++
        cancelPlaybackTimers()
        main.removeCallbacks(tuneRunnable)
        player?.release()
        player = null
        playerView.player = null
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    // ------------------------------------------------------------------ player

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Api.USER_AGENT)
            .setAllowCrossProtocolRedirects(true) // archive.org/download -> iaXXXX.us.archive.org
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setTransferListener(object : androidx.media3.datasource.TransferListener {
                override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
                override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
                override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                    bytesLoaded.addAndGet(bytesTransferred.toLong())
                }
                override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
            })
        // Archive.org sends each file as-is from one server, and some are slow: read up to 2 minutes ahead (capped at 64 MB
        // so a 1080p tape can't run a Fire TV Stick out of memory) and, after a stall, wait for 6 s before resuming so the
        // picture doesn't stop-start.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(BUFFER_MIN_MS, BUFFER_MAX_MS, 2_500, 6_000)
            .setTargetBufferBytes(BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setLoadControl(loadControl)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                Log.i(TAG, "player state=$state pos=${p.currentPosition} buffered=${p.bufferedPosition}")
                when (state) {
                    Player.STATE_BUFFERING -> {
                        armStallWatchdog()
                        if (fast.onStall()) requestFaster()
                        else if (fast.stallCounts()) {
                            main.removeCallbacks(longStallRunnable)
                            main.postDelayed(longStallRunnable, StallSwitcher.LONG_STALL_MS)
                        }
                    }
                    Player.STATE_READY -> {
                        main.removeCallbacks(stallRunnable)
                        fast.played = true
                        main.removeCallbacks(longStallRunnable)
                        main.removeCallbacks(slowStartRunnable)
                        vodFails = 0
                        if (status.text.startsWith("TUNING") || status.text.startsWith("LOADING TAPE") || status.text.startsWith("BUFFERING")) status.visibility = View.GONE
                        noSignal.visibility = View.GONE
                        attemptsOnChannel = 0
                        failStreak = 0
                    }
                    Player.STATE_ENDED -> {
                        main.removeCallbacks(stallRunnable)
                        if (vodTape != null) onVodEnded() else onPlaybackEnded()
                    }
                    else -> main.removeCallbacks(stallRunnable)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // the next part of a tape started by itself: its own link, a fresh start for the switch
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) fastReset(mediaItem?.localConfiguration?.uri?.toString())
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "playback error ${error.errorCodeName}", error)
                onStreamFailed(error.errorCodeName)
            }
        })
        player = p
        playerView.player = p
        return p
    }

    // ------------------------------------------------------------------ data + tuning

    private fun loadChannels() {
        main.removeCallbacks(loadChannelsRunnable)
        showStatus("CONNECTING TO SLAMVISION…")
        io.execute {
            val result = runCatching { Api.channels() }
            main.post {
                if (isFinishing) return@post
                result.onSuccess { list ->
                    if (list.isEmpty()) {
                        showNoSignal("NO SIGNAL", "SlamVision has no channels right now. Retrying…")
                        main.postDelayed(loadChannelsRunnable, 15_000)
                        return@onSuccess
                    }
                    channels = list
                    val last = prefs.getString(KEY_LAST_CHANNEL, null)
                    index = list.indexOfFirst { it.id == last }.takeIf { it >= 0 } ?: 0
                    odView.setChannels(list)
                    if (visible && vodTape == null && !odVisible()) tune(index)
                    fetchGuide(applyToView = false)
                    prefetchOnDemand()
                }.onFailure {
                    Log.w(TAG, "channels failed", it)
                    showNoSignal("NO SIGNAL", "Can't reach SlamVision. Check your internet. Retrying…")
                    hideStatus()
                    main.postDelayed(loadChannelsRunnable, 10_000)
                }
            }
        }
    }

    private fun cancelPlaybackTimers() {
        main.removeCallbacks(programEndRunnable)
        main.removeCallbacks(stallRunnable)
        main.removeCallbacks(longStallRunnable)
        main.removeCallbacks(slowStartRunnable)
        main.removeCallbacks(retryRunnable)
        retryAction = null
    }

    private fun tune(i: Int) {
        if (channels.isEmpty() || vodTape != null || odVisible() || archiveVisible()) return
        main.removeCallbacks(tuneRunnable)
        index = i.mod(channels.size)
        if (tunedIndex != index) {
            if (tunedIndex >= 0) previousIndex = tunedIndex
            tunedIndex = index
            attemptsOnChannel = 0
        }
        halted = false
        val ch = channels[index]
        prefs.edit().putString(KEY_LAST_CHANNEL, ch.id).apply()
        val myToken = ++token
        cancelPlaybackTimers()
        stopRatingsSession(flush = true)
        showStatus("TUNING CH ${ch.number}…")
        if (banner.visibility != View.VISIBLE || bannerNum.text != ch.number.toString()) showBanner(ch, guideSlotFor(ch.id), false)
        io.execute {
            val result = runCatching { Api.now(ch.id) }
            main.post {
                if (myToken != token || !visible) return@post
                result.onSuccess { playNow(ch, it) }
                    .onFailure {
                        Log.w(TAG, "now failed for ${ch.id}", it)
                        onStreamFailed("schedule unavailable")
                    }
            }
        }
    }

    private fun playNow(ch: Channel, np: NowPlaying) {
        nowPlaying = np
        nowPlayingFor = ch.id
        val slot = np.current
        val now = ServerClock.now()
        if (slot == null || slot.program.streamUrl.isNullOrBlank()) {
            val next = np.upNext.firstOrNull()
            standBy(ch, next, next?.startMs ?: (now + 60_000))
            return
        }
        val offset = (now - slot.startMs).coerceAtLeast(0)
        val durMs = (slot.program.durationSec * 1000).toLong()
        if (durMs > 0 && offset >= durMs - 3_000) {
            // The tape is shorter than its slot and has already finished: wait for the next show.
            standBy(ch, np.upNext.firstOrNull(), slot.endMs)
            return
        }
        startPlayback(ch, slot, offset, fill = false)
    }

    private fun standBy(ch: Channel, next: Slot?, retuneAt: Long) {
        stopRatingsSession(flush = true)
        player?.stop()
        hideStatus()
        val sub = if (next != null) "Up next on CH ${ch.number}: ${next.program.title} at ${fmt(next.startMs)}"
        else "CH ${ch.number} will be right back"
        showNoSignal("STAND BY", sub)
        main.removeCallbacks(programEndRunnable)
        main.postDelayed(programEndRunnable, (retuneAt - ServerClock.now() + 1_500).coerceIn(2_000, 30 * 60_000L))
    }

    private fun startPlayback(ch: Channel, slot: Slot, offsetMs: Long, fill: Boolean) {
        val url = slot.program.streamUrl ?: return onStreamFailed("no stream url")
        val p = ensurePlayer()
        playing = slot
        playingIsFill = fill
        Log.i(TAG, "CH ${ch.number} ${slot.program.title} @ ${offsetMs / 1000}s fill=$fill")
        val item = MediaItem.Builder().setUri(url).setMediaId(slot.program.id).build()
        p.setMediaItem(item, offsetMs)
        p.prepare()
        p.playWhenReady = true
        fastReset(url)
        startRatingsSession(ch.id, "live", slot.program.id.ifBlank { null })
        showBanner(ch, slot, fill)
        main.removeCallbacks(programEndRunnable)
        if (!fill) main.postDelayed(programEndRunnable, (slot.endMs - ServerClock.now() + 1_500).coerceAtLeast(2_000))
        stallChannelNumber = ch.number
        armStallWatchdog()
        maybeShowLaunchNote()
    }

    private fun onPlaybackEnded() {
        val slot = playing
        if (slot == null || playingIsFill || channels.isEmpty()) {
            tune(index)
            return
        }
        if (slot.endMs - ServerClock.now() > 5_000) {
            // File ran out before its scheduled slot did; programEndRunnable will retune on time.
            val ch = channels[tunedIndex.coerceAtLeast(0)]
            val next = nowPlaying?.takeIf { nowPlayingFor == ch.id }?.upNext?.firstOrNull()
            standBy(ch, next, slot.endMs)
        } else {
            tune(index)
        }
    }

    private fun scheduleRetry(delayMs: Long, action: () -> Unit) {
        val myToken = token
        retryAction = { if (myToken == token && visible) action() }
        main.removeCallbacks(retryRunnable)
        main.postDelayed(retryRunnable, delayMs)
    }

    /** NO SIGNAL handling: retry once, then skip ahead to the next show, then move to the next channel. Never crashes. */
    private fun onStreamFailed(reason: String) {
        if (vodTape != null) { onVodFailed(reason); return }
        if (!visible || channels.isEmpty()) return
        Log.w(TAG, "stream failed: $reason")
        main.removeCallbacks(stallRunnable)
        main.removeCallbacks(longStallRunnable)
        main.removeCallbacks(slowStartRunnable)
        main.removeCallbacks(programEndRunnable)
        runCatching { player?.stop() }
        hideStatus()
        failStreak++
        attemptsOnChannel++
        val ci = if (tunedIndex in channels.indices) tunedIndex else index
        val ch = channels[ci]
        if (failStreak >= MAX_FAIL_STREAK) {
            halted = true
            showNoSignal("NO SIGNAL", if (isTv) "Nothing is coming in. Press OK to try again." else "Nothing is coming in. Tap to try again.")
            return
        }
        val np = nowPlaying?.takeIf { nowPlayingFor == ch.id }
        val fill = np?.upNext?.firstOrNull { !it.program.streamUrl.isNullOrBlank() && it.program.id != playing?.program?.id }
        when {
            attemptsOnChannel <= 1 -> {
                showNoSignal("NO SIGNAL", "Trying CH ${ch.number} again…")
                scheduleRetry(3_000) { tune(ci) }
            }
            attemptsOnChannel == 2 && fill != null -> {
                showNoSignal("NO SIGNAL", "This tape won't play. Skipping ahead to ${fill.program.title}…")
                scheduleRetry(3_000) { startPlayback(ch, fill, 0, fill = true) }
            }
            else -> {
                val next = (ci + 1).mod(channels.size)
                showNoSignal("NO SIGNAL", "Switching to CH ${channels[next].number}…")
                scheduleRetry(3_500) { tune(next) }
            }
        }
    }

    private fun retryFromHalt() {
        failStreak = 0
        attemptsOnChannel = 0
        if (channels.isEmpty()) loadChannels() else tune(index)
    }

    // ------------------------------------------------------------------ guide

    private fun guideSlotFor(channelId: String): Slot? {
        val now = ServerClock.now()
        return guide?.rows?.firstOrNull { it.channel.id == channelId }?.slots?.firstOrNull { it.contains(now) }
    }

    private fun guideIsFresh(): Boolean {
        val g = guide ?: return false
        // Must still cover a full 2-hour grid from now, plus a little slack.
        return System.currentTimeMillis() - guideFetchedAt < GUIDE_MAX_AGE_MS && ServerClock.now() < g.windowEndMs - 150 * 60_000L
    }

    /**
     * Keeps the guide current like the website does: every 60 s while the guide is open, and every
     * 10 minutes in the background so the banner's show title never goes stale. A failed fetch retries
     * after 15 s instead of leaving an old (empty-looking) grid up.
     */
    private val guideRefreshRunnable = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (!visible || isFinishing) return
            val age = System.currentTimeMillis() - guideFetchedAt
            val g = guide
            val runningOut = g == null || ServerClock.now() > g.windowEndMs - 150 * 60_000L
            val open = guideView.visibility == View.VISIBLE
            if (open || runningOut || age >= GUIDE_BACKGROUND_MAX_AGE_MS) fetchGuide(applyToView = open)
            main.postDelayed(this, GUIDE_REFRESH_MS)
        }
    }

    private fun startGuideRefresh() {
        main.removeCallbacks(guideRefreshRunnable)
        main.postDelayed(guideRefreshRunnable, GUIDE_REFRESH_MS)
    }

    private fun fetchGuide(applyToView: Boolean) {
        if (guideLoading) return
        guideLoading = true
        io.execute {
            val result = runCatching { Api.guide() }
            main.post {
                guideLoading = false
                if (isFinishing) return@post
                result.onSuccess { guide = Api.withChannelInfo(it, channels); guideFetchedAt = System.currentTimeMillis() }
                    .onFailure {
                        Log.w(TAG, "guide failed", it)
                        main.removeCallbacks(guideRefreshRunnable)
                        if (visible) main.postDelayed(guideRefreshRunnable, GUIDE_RETRY_MS)
                    }
                if (guideView.visibility == View.VISIBLE && (applyToView || !guideView.hasGuide())) {
                    val g = guide
                    if (g != null) guideView.setGuide(g, channels.getOrNull(tunedIndex)?.id, keepPlace = guideView.hasGuide())
                    else guideView.showMessage("GUIDE UNAVAILABLE · PRESS BACK")
                }
            }
        }
    }

    private fun openGuide() {
        banner.visibility = View.GONE
        hideStatus()
        guideView.visibility = View.VISIBLE
        guideView.requestFocus()
        guideView.setRatings(ratings)
        refreshRatings()
        val g = guide
        if (g != null && guideIsFresh()) {
            guideView.setGuide(g, channels.getOrNull(tunedIndex)?.id)
        } else {
            guideView.showMessage("LOADING GUIDE…")
            fetchGuide(applyToView = true)
        }
    }

    private fun closeGuide(showInfo: Boolean) {
        guideView.visibility = View.GONE
        if (showInfo && channels.isNotEmpty()) showBanner(channels[index], playing, playingIsFill)
    }

    override fun onTune(channelId: String) {
        val idx = channels.indexOfFirst { it.id == channelId }
        closeGuide(showInfo = false)
        if (idx < 0) return
        if (idx == tunedIndex && !halted && player?.isPlaying == true) showBanner(channels[idx], playing, playingIsFill)
        else tune(idx)
    }

    override fun onClose() = closeGuide(showInfo = true)

    override fun onOnDemand() {
        guideView.visibility = View.GONE
        openOnDemand()
    }

    override fun onSupport() {
        supportView.show()
    }

    /**
     * One shot per process, only at launch, never mid-session on a channel change.
     * Live TV is already playing underneath; OK/BACK just hide the card.
     */
    private fun maybeShowLaunchNote() {
        if (launchNoteConsidered || !launchNotePending) return
        launchNoteConsidered = true
        if (guideView.visibility == View.VISIBLE || odVisible() || archiveVisible() || vodTape != null) return
        if (confirmView.visibility == View.VISIBLE || supportView.visibility == View.VISIBLE) return
        SupportNote.markShown(prefs)
        launchNotePending = false
        supportNoteView.show()
    }

    internal fun debugShowSupportNote() {
        supportNoteView.show()
    }

    internal fun debugNoteVisible() = ::supportNoteView.isInitialized && supportNoteView.visibility == View.VISIBLE
    internal fun debugGuideVisible() = ::guideView.isInitialized && guideView.visibility == View.VISIBLE
    internal fun debugOdVisible() = odVisible()
    internal fun debugConfirmVisible() = ::confirmView.isInitialized && confirmView.visibility == View.VISIBLE

    override fun onReportWrongChannel() {
        openWrongChannelConfirm()
    }


    // ------------------------------------------------------------------ On Demand

    private fun odVisible() = ::odView.isInitialized && odView.visibility == View.VISIBLE
    private fun archiveVisible() = ::archiveView.isInitialized && archiveView.visibility == View.VISIBLE
    internal fun debugArchiveVisible() = archiveVisible()
    internal fun debugExitMenuVisible() = ::exitMenu.isInitialized && exitMenu.visibility == View.VISIBLE

    /** Stops live TV and opens Search Archive.org (from the On Demand rail or the BACK menu); [saved] = the Watch later list. */
    private fun openArchiveSearch(saved: Boolean = false) {
        token++
        cancelPlaybackTimers()
        main.removeCallbacks(tuneRunnable)
        stopRatingsSession(flush = true)
        runCatching { player?.stop() }
        banner.visibility = View.GONE
        noSignal.visibility = View.GONE
        guideView.visibility = View.GONE
        hideStatus()
        odView.visibility = View.GONE
        archiveView.show(saved)
        if (!shortcutsLoaded) {
            shortcutsLoaded = true
            io.execute { runCatching { ArchiveApi.shortcuts() }.getOrNull()?.let { s -> main.post { archiveView.shortcuts = s } } }
        }
    }
    private var shortcutsLoaded = false

    override fun onOpenArchiveSearch() = openArchiveSearch()

    override fun onOpenArchiveLater() = openArchiveSearch(saved = true)

    override fun onArchiveClose() {
        archiveView.visibility = View.GONE
        openOnDemand()
    }

    override fun onArchiveVoice() {
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(voiceIntent(), REQ_VOICE_ARCHIVE)
        }.onFailure { showStatus("VOICE SEARCH ISN'T AVAILABLE ON THIS TV", 2_500) }
    }

    override fun onArchivePlay(item: ArchiveItem, episode: ArchiveEpisode?) {
        val tape = ArchiveApi.asTape(item, episode)
        if (!tape.playable) { showStatus("CAN'T PLAY HERE", 2_500); return }
        archiveHq = episode?.videoUrlHq ?: item.videoUrlHq
        archiveTriedHq = false
        vodFromArchive = true
        archiveView.visibility = View.GONE
        vodFails = 0
        startVod(tape, resume = true)
    }

    // ------------------------------------------------------------------ BACK menu on live TV

    private fun openExitMenu() {
        banner.visibility = View.GONE
        dialogKeys.reset()
        exitMenu.show(findQueryForPlaying())
    }

    /** The site's "find another copy" search, only while the tape it describes is the one on screen. */
    private fun findQueryForPlaying(): String? {
        val np = nowPlaying ?: return null
        val on = playing?.program?.id ?: return null
        return np.findQuery?.takeIf { np.current?.program?.id == on }
    }

    internal fun debugOpenExitMenu(find: String?) { dialogKeys.reset(); exitMenu.show(find) }
    internal fun debugArchiveAltMode() = archiveView.debugAltMode()
    internal fun debugArchiveQuery() = archiveView.debugQuery()

    override fun onExitMenuChoice(choice: ExitMenuView.Choice) {
        exitMenu.visibility = View.GONE
        when (choice) {
            ExitMenuView.Choice.ON_DEMAND -> openOnDemand()
            ExitMenuView.Choice.SEARCH -> openArchiveSearch()
            ExitMenuView.Choice.FIND_COPY -> {
                val q = exitMenu.findQuery
                openArchiveSearch()
                if (q != null) archiveView.findCopy(q)
            }
            ExitMenuView.Choice.LEAVE -> finish()
            ExitMenuView.Choice.KEEP_WATCHING -> Unit
        }
    }

    /** Stops live TV and shows the tape library. Lists are kept between visits; Continue watching is rebuilt. */
    private fun openOnDemand() {
        token++
        cancelPlaybackTimers()
        main.removeCallbacks(tuneRunnable)
        runCatching { player?.stop() }
        banner.visibility = View.GONE
        noSignal.visibility = View.GONE
        hideStatus()
        if (channels.isEmpty()) odView.showMessage("LOADING THE TAPE LIBRARY…")
        odView.open(bookmarks.continueWatching())
        odView.visibility = View.VISIBLE
        odView.requestFocus()
        loadWrestlers()
    }

    /** Pull Just Added and the wrestler list in the background so On Demand can open from cache. */

    private fun refreshRatings(force: Boolean = false) {
        if (!force && ratings.isNotEmpty() && System.currentTimeMillis() - ratingsFetchedAt < 10 * 60_000L) {
            guideView.setRatings(ratings)
            return
        }
        io.execute {
            val result = runCatching { Api.ratingsTop() }
            main.post {
                result.onSuccess {
                    ratings = it
                    ratingsFetchedAt = System.currentTimeMillis()
                    guideView.setRatings(it)
                }.onFailure { Log.w(TAG, "ratings failed", it) }
            }
        }
    }

    private fun liveHint() = if (isTv) "▲▼ CHANNELS  ·  OK GUIDE  ·  ▼ WRONG CHANNEL?  ·  BACK ON DEMAND" else "SWIPE ▲▼ CHANNELS  ·  TAP GUIDE"

    private fun currentReportTarget(): ReportTarget? {
        val vod = vodTape
        if (vod != null && vod.identifier.isNotBlank()) {
            val ch = channels.firstOrNull { it.id == vod.channelId }
            val name = ch?.displayName() ?: vod.channelId
            return ReportTarget(vod.channelId, vod.identifier, name, vod.title, ch?.number)
        }
        if (guideView.visibility == View.VISIBLE && guideView.onProgramRow()) {
            val ch = guideView.selectedChannel() ?: return null
            val p = guideView.selectedProgram() ?: return null
            val id = p.id.ifBlank { return null }
            return ReportTarget(ch.id, id, ch.displayName(), p.title, ch.number)
        }
        if (vod == null && !odVisible() && !archiveVisible()) {
            val ch = channels.getOrNull(index) ?: return null
            val p = nowPlaying?.current?.program ?: playingProgram()
            val id = p?.id?.ifBlank { null } ?: return null
            return ReportTarget(ch.id, id, ch.displayName(), p.title, ch.number)
        }
        return null
    }

    private fun playingProgram(): Program? = nowPlaying?.current?.program

    private fun openWrongChannelConfirm() {
        val t = currentReportTarget() ?: run {
            showStatus("NOTHING TO REPORT ON THIS SCREEN", 2_000)
            return
        }
        pendingReport = t
        val already = reports.already(t.key)
        val where = if (t.channelNumber != null) "CH ${t.channelNumber} ${t.channelName}" else t.channelName
        val body = if (already) "You already flagged \"${t.title}\" on $where."
        else "\"${t.title}\" is on $where. Report this tape as being on the wrong channel?"
        dialogKeys.reset()
        confirmView.showPrompt(if (already) "ALREADY REPORTED" else "WRONG CHANNEL?", body, already)
    }

    private fun submitWrongChannel() {
        val t = pendingReport
        confirmView.visibility = View.GONE
        pendingReport = null
        if (t == null) return
        if (reports.already(t.key)) { showStatus("ALREADY REPORTED", 2_000); return }
        showStatus("REPORTING…")
        io.execute {
            val result = runCatching { Api.reportWrongChannel(t.channelId, t.identifier, t.channelName, t.title) }
            main.post {
                result.onSuccess {
                    reports.mark(t.key)
                    showStatus((it.ifBlank { "THANKS, REPORTED" }).uppercase(Locale.US), 2_500)
                }.onFailure {
                    Log.w(TAG, "report failed", it)
                    showStatus("COULDN'T SEND THE REPORT. TRY AGAIN IN A MOMENT.", 2_500)
                }
            }
        }
    }

    private fun startRatingsSession(channelId: String?, kind: String, programId: String?) {
        stopRatingsSession(flush = true)
        if (channelId.isNullOrBlank()) return
        pingChannelId = channelId
        pingKind = kind
        pingProgramId = programId
        pingViewSent = false
        pingMinutes = 0
        main.removeCallbacks(pingArmRunnable)
        main.removeCallbacks(pingTickRunnable)
        main.postDelayed(pingArmRunnable, 30_000)
        main.postDelayed(pingTickRunnable, 60_000)
    }

    private fun stopRatingsSession(flush: Boolean) {
        main.removeCallbacks(pingArmRunnable)
        main.removeCallbacks(pingTickRunnable)
        if (flush && pingMinutes > 0 && pingChannelId != null) {
            val ch = pingChannelId!!
            val kind = pingKind
            val mins = pingMinutes
            io.execute { runCatching { Api.ratingsPing(ch, kind, view = false, minutes = mins, programId = null) } }
        }
        pingChannelId = null
        pingProgramId = null
        pingViewSent = false
        pingMinutes = 0
    }

    private fun armRatingsView() {
        val ch = pingChannelId ?: return
        if (player?.isPlaying != true) return
        if (pingViewSent) return
        pingViewSent = true
        val kind = pingKind
        val prog = pingProgramId
        io.execute { runCatching { Api.ratingsPing(ch, kind, view = true, minutes = 0, programId = prog) } }
    }

    private fun tickRatingsPing() {
        main.postDelayed(pingTickRunnable, 60_000)
        if (player?.isPlaying != true) return
        pingMinutes += 1
        if (pingMinutes >= 5 && pingChannelId != null) {
            val ch = pingChannelId!!
            val kind = pingKind
            val mins = pingMinutes
            pingMinutes = 0
            io.execute { runCatching { Api.ratingsPing(ch, kind, view = false, minutes = mins, programId = null) } }
        }
    }

    private fun prefetchOnDemand() {
        refreshRatings()
        loadWrestlers()
        io.execute {
            val url = Api.onDemandNewUrl(40)
            runCatching {
                val text = Api.getText(url)
                OdCache.put(url, text)
            }.onFailure { Log.w(TAG, "prefetch just added failed", it) }
        }
    }

    private var wrestlersFetchedAt = 0L

    private fun loadWrestlers() {
        if (wrestlersLoading) return
        if (!odView.hasWrestlers()) {
            OdCache.get(Api.onDemandWrestlersUrl())?.let { cached ->
                runCatching { Api.parseWrestlers(cached.text) }.getOrNull()?.let { odView.setWrestlers(it) }
            }
        }
        if (odView.hasWrestlers() && wrestlersFetchedAt > 0 &&
            System.currentTimeMillis() - wrestlersFetchedAt < OdLoader.STALE_MS
        ) return
        wrestlersLoading = true
        io.execute {
            val url = Api.onDemandWrestlersUrl()
            val result = runCatching {
                val text = Api.getText(url)
                OdCache.put(url, text)
                Api.parseWrestlers(text)
            }
            main.post {
                wrestlersLoading = false
                if (isFinishing) return@post
                result.onSuccess {
                    wrestlersFetchedAt = System.currentTimeMillis()
                    odView.setWrestlers(it)
                }.onFailure { Log.w(TAG, "wrestlers failed", it) }
            }
        }
    }

    private fun voiceIntent() = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a wrestler, show or year")
        .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    override fun onVoiceSearch() {
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(voiceIntent(), REQ_VOICE)
        }.onFailure { showStatus("VOICE SEARCH ISN'T AVAILABLE ON THIS TV", 2_500) }
    }

    @Deprecated("Activity result API needs androidx; this app is dependency-light.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if ((requestCode != REQ_VOICE && requestCode != REQ_VOICE_ARCHIVE) || resultCode != RESULT_OK) return
        val said = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (said.isNullOrBlank()) return
        if (requestCode == REQ_VOICE_ARCHIVE) archiveView.search(said) else odView.setQuery(said)
    }

    override fun onCloseOnDemand() {
        odView.visibility = View.GONE
        if (channels.isEmpty()) loadChannels() else tune(index)
    }


    override fun onLoadList(list: OdList) {
        io.execute {
            // Page 1: show any cached tapes immediately, then always hit the site so new content appears.
            val refresh = list.refreshing || list.needsRefresh || list.nextPage == 1
            if (refresh && list.query.kind != OdQuery.Kind.CONTINUE) {
                OdLoader.readCached(list, 1)?.let { cached ->
                    main.post {
                        if (isFinishing) return@post
                        if (list.nextPage == 1 || list.needsRefresh || list.items.isEmpty()) {
                            OdLoader.applyCached(list, cached)
                            odView.listUpdated()
                        }
                    }
                }
            }
            val result = runCatching { OdLoader.fetch(list, forceNetwork = refresh) }
            main.post {
                if (isFinishing) return@post
                result.onFailure { Log.w(TAG, "on demand list ${list.query.id} failed", it) }
                OdLoader.apply(list, result, channels)
                odView.listUpdated()
            }
        }
    }

    override fun onPlayTape(tape: Tape, resume: Boolean) {
        if (!tape.playable) { showStatus("THIS TAPE ISN'T AVAILABLE TO STREAM", 2_500); return }
        vodFromArchive = false
        if (!resume) bookmarks.set(tape, 0)
        odView.visibility = View.GONE
        vodFails = 0
        startVod(tape, resume)
    }

    private fun startVod(tape: Tape, resume: Boolean) {
        vodTape = tape
        token++
        cancelPlaybackTimers()
        main.removeCallbacks(tuneRunnable)
        noSignal.visibility = View.GONE
        val startSec = if (resume) bookmarks.get(tape.key).toDouble() else 0.0
        val (part, pos) = tape.locate(startSec)
        Log.i(TAG, "VOD '${tape.title}' parts=${tape.parts.size} from ${startSec.toInt()}s (part ${part + 1} @ ${pos.toInt()}s)")
        val p = ensurePlayer()
        val items = tape.parts.mapIndexed { i, pt -> MediaItem.Builder().setUri(pt.url).setMediaId("${tape.key}#$i").build() }
        p.setMediaItems(items, part, (pos * 1000).toLong())
        p.prepare()
        p.playWhenReady = true
        fastReset(tape.parts.getOrNull(part)?.url)
        startRatingsSession(tape.channelId, "vod", tape.identifier.ifBlank { null })
        showStatus(if (startSec > 0) "LOADING TAPE · RESUMING AT ${OnDemandView.hms(startSec)}" else "LOADING TAPE…")
        stallChannelNumber = 0
        armStallWatchdog()
        showVodBanner()
        main.removeCallbacks(vodSaveRunnable)
        main.postDelayed(vodSaveRunnable, VOD_SAVE_MS)
    }

    private fun vodElapsedSec(): Double? {
        val t = vodTape ?: return null
        val p = player ?: return null
        if (p.playbackState == Player.STATE_IDLE) return null
        return t.elapsedSec(p.currentMediaItemIndex, p.currentPosition / 1000.0)
    }

    private fun saveVodBookmark() {
        val t = vodTape ?: return
        val e = vodElapsedSec() ?: return
        bookmarks.set(t, e.toInt())
    }

    /** Back from a tape: save the spot and return to the library. */
    private fun closeVod(save: Boolean = true) {
        if (save) saveVodBookmark()
        stopRatingsSession(flush = true)
        vodTape = null
        main.removeCallbacks(vodSaveRunnable)
        main.removeCallbacks(stallRunnable)
        main.removeCallbacks(retryRunnable)
        runCatching { player?.stop() }
        banner.visibility = View.GONE
        noSignal.visibility = View.GONE
        hideStatus()
        if (vodFromArchive) {
            vodFromArchive = false
            archiveView.showDetails()
        } else openOnDemand()
    }

    private fun onVodEnded() {
        val t = vodTape ?: return
        bookmarks.set(t, 0) // finished: drop from Continue watching
        closeVod(save = false)
    }

    /** NO SIGNAL for a tape: retry once, then skip to the next part, then go back to the library. Never crashes. */
    private fun onVodFailed(reason: String) {
        val t = vodTape ?: return
        if (!visible) return
        Log.w(TAG, "vod failed: $reason")
        main.removeCallbacks(stallRunnable)
        main.removeCallbacks(longStallRunnable)
        main.removeCallbacks(slowStartRunnable)
        val p = player
        val part = p?.currentMediaItemIndex ?: 0
        val posMs = p?.currentPosition ?: 0L
        runCatching { p?.stop() }
        hideStatus()
        if (vodFromArchive) {
            // Archive.org search: the TV-friendly copy failed, try the sharp copy once, then give up gracefully.
            val hq = archiveHq
            if (!archiveTriedHq && hq.isNotBlank() && hq != t.parts.firstOrNull()?.url) {
                archiveTriedHq = true
                val sharp = t.copy(parts = t.parts.map { it.copy(url = hq) })
                vodTape = sharp
                showNoSignal("NO SIGNAL", "Trying the sharper copy…")
                scheduleRetry(2_000) { restartVodAt(sharp, part, posMs) }
            } else {
                showNoSignal("CAN'T PLAY HERE", "This video won't play on this TV. Back to your search…")
                scheduleRetry(3_000) { closeVod(save = false) }
            }
            return
        }
        vodFails++
        when {
            vodFails <= 1 -> {
                showNoSignal("NO SIGNAL", "Trying this tape again…")
                scheduleRetry(3_000) { restartVodAt(t, part, posMs) }
            }
            part < t.parts.lastIndex -> {
                showNoSignal("NO SIGNAL", "Part ${part + 1} won't play. Skipping to part ${part + 2}…")
                scheduleRetry(3_000) { vodFails = 1; restartVodAt(t, part + 1, 0) }
            }
            else -> {
                showNoSignal("NO SIGNAL", "This tape won't play right now. Back to the library…")
                scheduleRetry(3_500) { closeVod(save = false) }
            }
        }
    }

    private fun restartVodAt(t: Tape, part: Int, posMs: Long) {
        if (vodTape !== t) return
        noSignal.visibility = View.GONE
        val pl = ensurePlayer()
        val items = t.parts.mapIndexed { i, pt -> MediaItem.Builder().setUri(pt.url).setMediaId("${t.key}#$i").build() }
        pl.setMediaItems(items, part.coerceIn(0, items.lastIndex), posMs)
        pl.prepare()
        pl.playWhenReady = true
        fastReset(t.parts.getOrNull(part.coerceIn(0, items.lastIndex))?.url)
        showStatus("LOADING TAPE…")
        armStallWatchdog()
    }

    private fun vodSeekBy(deltaMs: Long) {
        val t = vodTape ?: return
        val p = player ?: return
        val cur = vodElapsedSec() ?: return
        val target = (cur + deltaMs / 1000.0).coerceIn(0.0, (t.durationSec - 5).coerceAtLeast(0.0))
        val (part, pos) = t.locate(target)
        fast.seeking()
        p.seekTo(part, (pos * 1000).toLong())
        showVodBanner()
    }

    private fun toggleVodPause() {
        val p = player ?: return
        if (p.isPlaying) { p.pause(); showStatus("❚❚  PAUSED") } else { hideStatus(); p.play() }
        showVodBanner()
    }

    private fun showVodBanner() {
        val t = vodTape ?: return
        bannerNum.text = "OD"
        val ch = channels.firstOrNull { it.id == t.channelId }
        bannerChannel.text = listOfNotNull(if (vodFromArchive) "ARCHIVE.ORG" else "ON DEMAND", ch?.let { "CH ${it.number} ${it.displayName()}" }).joinToString("  ·  ").uppercase(Locale.US)
        bannerTitle.text = t.title
        bannerEpisode.text = listOf(t.episode, if (t.episode.contains(t.year)) "" else t.year, if (t.parts.size > 1) "${t.parts.size} PARTS" else "")
            .filter { it.isNotBlank() }.distinct().joinToString("  ·  ")
        bannerHint.text = when {
            !isTv -> "SWIPE ◀ ▶ 30 SEC  ·  TAP PAUSE"
            vodFromArchive -> "◀ ▶ 30 SEC  ·  PLAY/PAUSE  ·  BACK DETAILS"
            else -> "◀ ▶ 30 SEC  ·  PLAY/PAUSE  ·  ▼ WRONG CHANNEL?  ·  BACK LIBRARY"
        }
        bannerSlot = null
        updateBannerTimes()
        bannerReport.visibility = if (t.identifier.isNotBlank()) android.view.View.VISIBLE else android.view.View.GONE
        reportBannerFocus = false
        styleReportBanner()
        banner.visibility = View.VISIBLE
        main.removeCallbacks(hideBannerRunnable)
        main.postDelayed(hideBannerRunnable, BANNER_MS)
        main.removeCallbacks(bannerTicker)
        main.postDelayed(bannerTicker, 1000)
    }

    private fun handleVodKey(keyCode: Int, event: KeyEvent): Boolean {
        val first = event.repeatCount == 0
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> vodSeekBy(-SKIP_MS)
            KeyEvent.KEYCODE_DPAD_RIGHT -> vodSeekBy(SKIP_MS)
            KeyEvent.KEYCODE_MEDIA_REWIND -> vodSeekBy(-JUMP_MS)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> vodSeekBy(JUMP_MS)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY -> if (first) {
                val p = player
                if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && p?.isPlaying == false) Unit
                else if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && p?.isPlaying == true) Unit
                else toggleVodPause()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> if (first) {
                if (noSignal.visibility == View.VISIBLE) Unit
                else if (reportBannerFocus) openWrongChannelConfirm()
                else if (banner.visibility == View.VISIBLE) toggleVodPause() else showVodBanner()
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (reportButtonShowing() && !reportBannerFocus) {
                    reportBannerFocus = true; styleReportBanner()
                    main.removeCallbacks(hideBannerRunnable)
                    main.postDelayed(hideBannerRunnable, BANNER_MS)
                } else showVodBanner()
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (reportBannerFocus) { reportBannerFocus = false; styleReportBanner() }
                else showVodBanner()
            }
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> showVodBanner()
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_MENU -> if (first) {
                if (reportBannerFocus) { reportBannerFocus = false; styleReportBanner() }
                else closeVod()
            }
            KeyEvent.KEYCODE_GUIDE -> if (first) { closeVod(); odView.visibility = View.GONE; archiveView.visibility = View.GONE; openGuideFromVod() }
            else -> return false
        }
        return true
    }

    private fun openGuideFromVod() {
        if (channels.isNotEmpty()) tune(index)
        openGuide()
    }

    // ------------------------------------------------------------------ overlays

    private fun fmt(t: Long): String {
        timeFmt.timeZone = TimeZone.getDefault()
        return timeFmt.format(Date(t))
    }

    private fun showStatus(text: String, autoHideMs: Long = 0) {
        status.text = text
        status.visibility = View.VISIBLE
        main.removeCallbacks(hideStatusRunnable)
        if (autoHideMs > 0) main.postDelayed(hideStatusRunnable, autoHideMs)
    }

    private fun hideStatus() {
        main.removeCallbacks(hideStatusRunnable)
        status.visibility = View.GONE
    }

    private fun showNoSignal(title: String, subtitle: String) {
        noSignal.title = title
        noSignal.subtitle = subtitle
        noSignal.visibility = View.VISIBLE
    }

    private fun showBanner(ch: Channel, slot: Slot?, fill: Boolean) {
        bannerHint.text = liveHint()
        bannerNum.text = ch.number.toString()
        bannerChannel.text = "${ch.callsign}  ·  ${ch.displayName()}".uppercase(Locale.US)
        if (slot != null) {
            bannerTitle.text = slot.program.title
            bannerEpisode.text = listOfNotNull(slot.program.episode, slot.block, slot.program.year)
                .filter { it.isNotBlank() }.joinToString("  ·  ").ifBlank { ch.tagline }
        } else {
            bannerTitle.text = ch.displayName()
            bannerEpisode.text = ch.tagline
        }
        bannerSlot = slot
        bannerFill = fill
        updateBannerTimes()
        val canReport = slot != null && slot.program.id.isNotBlank()
        bannerReport.visibility = if (canReport) android.view.View.VISIBLE else android.view.View.GONE
        reportBannerFocus = false
        styleReportBanner()
        banner.visibility = View.VISIBLE
        main.removeCallbacks(hideBannerRunnable)
        main.postDelayed(hideBannerRunnable, BANNER_MS)
        main.removeCallbacks(bannerTicker)
        main.postDelayed(bannerTicker, 1000)
    }

    private fun updateBannerTimes() {
        val now = ServerClock.now()
        bannerClock.text = fmt(now)
        val vt = vodTape
        if (vt != null) {
            val e = vodElapsedSec() ?: 0.0
            bannerTime.text = "${OnDemandView.hms(e)} / ${OnDemandView.hms(vt.durationSec)}"
            bannerLeft.text = if (vt.durationSec > 0) TimeUtil.remaining(((vt.durationSec - e) * 1000).toLong()) else ""
            bannerProgress.progress = if (vt.durationSec > 0) ((e / vt.durationSec) * 1000).toInt().coerceIn(0, 1000) else 0
            return
        }
        val s = bannerSlot
        when {
            s == null -> {
                bannerTime.text = ""; bannerLeft.text = ""; bannerProgress.progress = 0
            }
            bannerFill -> {
                bannerTime.text = "PLAYING FROM THE TOP"; bannerLeft.text = ""; bannerProgress.progress = 0
            }
            else -> {
                bannerTime.text = "ENDS ${fmt(s.endMs)}".uppercase(Locale.US)
                bannerLeft.text = TimeUtil.remaining(s.endMs - now)
                val span = (s.endMs - s.startMs).coerceAtLeast(1)
                bannerProgress.progress = (((now - s.startMs).toDouble() / span) * 1000).toInt().coerceIn(0, 1000)
            }
        }
    }

    private fun showCurrentBanner() {
        if (channels.isEmpty()) return
        val ch = channels[index]
        if (index == tunedIndex) showBanner(ch, playing, playingIsFill) else showBanner(ch, guideSlotFor(ch.id), false)
    }

    // ------------------------------------------------------------------ remote control

    private fun flip(delta: Int) {
        if (channels.isEmpty()) return
        index = (index + delta).mod(channels.size)
        val ch = channels[index]
        showBanner(ch, guideSlotFor(ch.id), false)
        main.removeCallbacks(tuneRunnable)
        main.postDelayed(tuneRunnable, FLIP_DEBOUNCE_MS)
    }

    private fun onDigit(d: Int) {
        if (channels.isEmpty()) return
        val maxDigits = channels.maxOf { it.number }.toString().length
        digitBuffer = (digitBuffer + d).takeLast(maxDigits)
        digits.text = digitBuffer.padEnd(maxDigits, '_')
        digits.visibility = View.VISIBLE
        main.removeCallbacks(digitsRunnable)
        if (digitBuffer.length >= maxDigits) main.postDelayed(digitsRunnable, 250) else main.postDelayed(digitsRunnable, DIGIT_TIMEOUT_MS)
    }

    private fun commitDigits() {
        val n = digitBuffer.toIntOrNull()
        digitBuffer = ""
        digits.visibility = View.GONE
        if (n == null) return
        val idx = channels.indexOfFirst { it.number == n }
        if (idx >= 0) tune(idx) else showStatus("NO CHANNEL $n", 2_000)
    }

    private fun togglePause(keyCode: Int) {
        val p = player ?: return
        val wantPause = keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE || (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && p.isPlaying)
        if (wantPause) {
            p.pause()
            showStatus("❚❚  PAUSED · PRESS PLAY TO REJOIN LIVE")
        } else {
            hideStatus()
            tune(tunedIndex.takeIf { it >= 0 } ?: index) // rejoin the live schedule
        }
    }

    private fun styleReportBanner() {
        val on = reportBannerFocus && bannerReport.visibility == View.VISIBLE
        bannerReport.setBackgroundResource(if (on) R.drawable.chip_bg_focus else R.drawable.chip_bg)
        bannerReport.setTextColor(if (on) 0xFF001144.toInt() else 0xFFFACC15.toInt())
    }

    private fun reportButtonShowing() = banner.visibility == View.VISIBLE && bannerReport.visibility == View.VISIBLE

    private fun handleLiveKey(keyCode: Int, event: KeyEvent): Boolean {
        val first = event.repeatCount == 0
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (reportButtonShowing() && !reportBannerFocus) {
                    reportBannerFocus = true; styleReportBanner()
                    main.removeCallbacks(hideBannerRunnable)
                    main.postDelayed(hideBannerRunnable, BANNER_MS)
                } else if (!reportBannerFocus) flip(-1)
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> flip(-1)
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (reportBannerFocus) { reportBannerFocus = false; styleReportBanner() }
                else flip(1)
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> flip(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                if (first) {
                    if (reportBannerFocus) openWrongChannelConfirm()
                    else if (halted) retryFromHalt() else openGuide()
                }
            KeyEvent.KEYCODE_GUIDE -> if (first) openGuide()
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_BUTTON_Y -> if (first) openOnDemand()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_INFO -> {
                if (reportBannerFocus) { reportBannerFocus = false; styleReportBanner() }
                showCurrentBanner()
            }
            KeyEvent.KEYCODE_LAST_CHANNEL -> if (first && previousIndex in channels.indices) tune(previousIndex)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY -> if (first) togglePause(keyCode)
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> if (first) {
                if (reportBannerFocus) { reportBannerFocus = false; styleReportBanner() }
                else if (digitBuffer.isNotEmpty()) { digitBuffer = ""; digits.visibility = View.GONE; main.removeCallbacks(digitsRunnable) }
                else openExitMenu()
            }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (first) onDigit(keyCode - KeyEvent.KEYCODE_0)
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> if (first) onDigit(keyCode - KeyEvent.KEYCODE_NUMPAD_0)
            else -> return false
        }
        return true
    }

    private fun isOkKey(code: Int) = code == KeyEvent.KEYCODE_DPAD_CENTER ||
        code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER ||
        code == KeyEvent.KEYCODE_BUTTON_A

    private fun routeKey(code: Int, event: KeyEvent): Boolean = when {
        archiveVisible() -> archiveView.handleKey(code, event)
        odView.visibility == View.VISIBLE -> odView.handleKey(code)
        guideView.visibility == View.VISIBLE -> guideView.handleKey(code)
        vodTape != null -> handleVodKey(code, event)
        else -> handleLiveKey(code, event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (confirmView.visibility == View.VISIBLE) {
            if (dialogKeys.accept(event)) confirmView.handleKey(code)
            return true
        }
        if (exitMenu.visibility == View.VISIBLE) {
            // Acts on key-up of a press that started while the menu was open, so the BACK that opened it can't pick.
            if (dialogKeys.accept(event)) exitMenu.handleKey(code)
            return true
        }
        if (supportNoteView.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (supportNoteView.handleKey(code)) { consumedDown.add(code); return true }
            } else if (event.action == KeyEvent.ACTION_UP && consumedDown.remove(code)) return true
            return true
        }
        if (supportView.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (supportView.handleKey(code)) { consumedDown.add(code); return true }
            } else if (event.action == KeyEvent.ACTION_UP && consumedDown.remove(code)) return true
            return true
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val handled = try { routeKey(code, event) } catch (t: Throwable) {
                    Log.e(TAG, "key handling failed", t); true
                }
                if (handled) { consumedDown.add(code); return true }
            }
            KeyEvent.ACTION_UP -> if (consumedDown.remove(code)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ------------------------------------------------------------------ touch (phones / tablets)

    private fun setupTouch() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                when {
                    vodTape != null -> if (banner.visibility == View.VISIBLE) toggleVodPause() else showVodBanner()
                    halted -> retryFromHalt()
                    else -> openGuide()
                }
                return true
            }
            override fun onLongPress(e: MotionEvent) { if (vodTape != null) closeVod() else showCurrentBanner() }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vodTape != null) {
                    if (abs(vx) > abs(vy) && abs(vx) > 600) { vodSeekBy(if (vx < 0) SKIP_MS else -SKIP_MS); return true }
                    return false
                }
                if (abs(vy) > abs(vx) && abs(vy) > 600) { flip(if (vy < 0) 1 else -1); return true }
                return false
            }
        })
        playerView.setOnTouchListener { v, e ->
            detector.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    // ------------------------------------------------------------------ optional update check

    private fun checkForUpdate() {
        val url = BuildConfig.UPDATE_CHECK_URL
        if (url.isBlank()) return // update check is off
        io.execute {
            val info = runCatching { Api.update(url) }.getOrNull() ?: return@execute
            if (info.versionCode <= BuildConfig.VERSION_CODE) return@execute
            if (prefs.getInt(KEY_SKIP_UPDATE, 0) == info.versionCode) return@execute
            main.post { if (!isFinishing && visible) showUpdateDialog(info) }
        }
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        val how = when {
            info.downloaderCode.isNotBlank() -> "To update, open the Downloader app and enter code ${info.downloaderCode}."
            info.url.isNotBlank() -> "Download the new version from:\n${info.url}"
            else -> ""
        }
        val msg = listOf(info.message, how).filter { it.isNotBlank() }.joinToString("\n\n")
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("SlamVision ${info.versionName} is available")
            .setMessage(msg.ifBlank { "A new version is available." })
            .setPositiveButton("OK", null)
            .setNegativeButton("Don't remind me") { _, _ -> prefs.edit().putInt(KEY_SKIP_UPDATE, info.versionCode).apply() }
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }
}
