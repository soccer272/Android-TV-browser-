package tv.couchbrowser.player

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TrackSelectionDialogBuilder
import java.util.UUID
import tv.couchbrowser.R
import tv.couchbrowser.sniff.DetectedStream
import tv.couchbrowser.sniff.StreamKind

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private lateinit var stream: DetectedStream
    private var title: String? = null

    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var liveBadge: View
    private lateinit var infoText: TextView
    private lateinit var qualityButton: Button
    private lateinit var audioModeButton: Button
    private lateinit var noticeText: TextView
    private lateinit var errorPanel: View
    private lateinit var errorText: TextView
    private lateinit var retryButton: Button
    private lateinit var backButton: Button

    private var player: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var session: MediaSession? = null
    private var qualityDialog: Dialog? = null

    private val handler = Handler(Looper.getMainLooper())
    private val hideNotice = Runnable { noticeText.isVisible = false }
    private val reconnect = Runnable { player?.prepare() }

    private var audioMode = AudioMode.SURROUND
    private var trackParameters = DefaultTrackSelector.Parameters.DEFAULT
    private var resumePlaying = true
    private var retryCount = 0

    /** Null means the default position, which is the live edge for live streams. */
    private var resumePosition: Long? = null

    // A new track can be opened before the old one reports its release, so both are counted.
    private var openAudioTracks = 0
    private var audioTrack: AudioSink.AudioTrackConfig? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requested = readStream(intent)
        if (requested == null) {
            finish()
            return
        }
        stream = requested
        title = intent.getStringExtra(EXTRA_TITLE)
        audioMode = PlayerAudio.savedMode(this)
        if (savedInstanceState != null) {
            resumePlaying = savedInstanceState.getBoolean(STATE_PLAYING, true)
            resumePosition = savedInstanceState.getLong(STATE_POSITION, C.TIME_UNSET)
                .takeIf { it != C.TIME_UNSET }
        }

        setContentView(R.layout.activity_player)
        bindViews()
        onBackPressedDispatcher.addCallback(this) {
            if (!errorPanel.isVisible && playerView.isControllerFullyVisible) {
                playerView.hideController()
            } else {
                finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing) startPlayer()
    }

    override fun onStop() {
        releasePlayer()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PLAYING, resumePlaying)
        outState.putLong(STATE_POSITION, resumePosition ?: C.TIME_UNSET)
    }

    // The core library marks its dispatchKeyEvent override as internal, but this is the public
    // Activity method.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || errorPanel.isVisible || playerView.hasFocus()) {
            return super.dispatchKeyEvent(event)
        }
        // PlayerView only sees keys while it has focus. The top bar sits outside it.
        if (topBar.hasFocus()) {
            val handled = playerView.dispatchMediaKeyEvent(event)
            playerView.showController()
            return handled || super.dispatchKeyEvent(event)
        }
        return playerView.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    private fun bindViews() {
        playerView = findViewById(R.id.player_view)
        topBar = findViewById(R.id.player_top_bar)
        liveBadge = findViewById(R.id.player_live_badge)
        infoText = findViewById(R.id.player_info)
        qualityButton = findViewById(R.id.player_quality_button)
        audioModeButton = findViewById(R.id.player_audio_mode_button)
        noticeText = findViewById(R.id.player_notice)
        errorPanel = findViewById(R.id.player_error_panel)
        errorText = findViewById(R.id.player_error_message)
        retryButton = findViewById(R.id.player_retry_button)
        backButton = findViewById(R.id.player_back_button)
        findViewById<TextView>(R.id.player_title).text = title

        listOf(qualityButton, audioModeButton, retryButton, backButton).forEach(::styleForRemote)
        qualityButton.nextFocusDownId = androidx.media3.ui.R.id.exo_play_pause
        audioModeButton.nextFocusDownId = androidx.media3.ui.R.id.exo_play_pause

        playerView.setShowPreviousButton(false)
        playerView.setShowNextButton(false)
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                topBar.isVisible = visibility == View.VISIBLE
                if (!topBar.isVisible && !errorPanel.isVisible) playerView.requestFocus()
            },
        )
        topBar.isVisible = playerView.isControllerFullyVisible

        qualityButton.setOnClickListener { showQualityDialog() }
        audioModeButton.setOnClickListener {
            val next = if (audioMode == AudioMode.SURROUND) AudioMode.STEREO else AudioMode.SURROUND
            PlayerAudio.saveMode(this, next)
            changeAudioMode(next)
        }
        retryButton.setOnClickListener { retryFromPanel() }
        backButton.setOnClickListener { finish() }
        showAudioMode()
    }

    private fun startPlayer() {
        if (player != null) return
        hideError()
        retryCount = 0

        val selector = DefaultTrackSelector(
            this,
            PlayerAudio.trackParameters(trackParameters, audioMode),
            // The usual ten seconds of waiting before a sharper picture show badly on a big screen.
            AdaptiveTrackSelection.Factory(
                SHARPER_AFTER_MS,
                AdaptiveTrackSelection.DEFAULT_MAX_DURATION_FOR_QUALITY_DECREASE_MS,
                AdaptiveTrackSelection.DEFAULT_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS,
                AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION,
            ),
        )
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, START_BUFFER_MS, REBUFFER_MS)
            .build()
        val newPlayer = ExoPlayer.Builder(this, PlayerAudio.renderersFactory(this, audioMode))
            .setMediaSourceFactory(DefaultMediaSourceFactory(StreamHttp.dataSourceFactory(stream)))
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .setBandwidthMeter(DefaultBandwidthMeter.Builder(this).setInitialBitrateEstimate(FIRST_GUESS_BITS).build())
            .setAudioAttributes(PlayerAudio.attributes, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        newPlayer.addListener(playerListener)
        newPlayer.addAnalyticsListener(formatListener)

        trackSelector = selector
        player = newPlayer
        playerView.player = newPlayer
        session = MediaSession.Builder(this, newPlayer).setId(UUID.randomUUID().toString()).build()

        newPlayer.setMediaItem(mediaItem(), resumePosition ?: C.TIME_UNSET)
        newPlayer.playWhenReady = resumePlaying
        newPlayer.prepare()
    }

    private fun releasePlayer() {
        handler.removeCallbacksAndMessages(null)
        qualityDialog?.dismiss()
        qualityDialog = null
        val oldPlayer = player ?: return
        rememberPosition(oldPlayer)
        trackSelector?.let { trackParameters = it.parameters }

        session?.release()
        session = null
        playerView.player = null
        playerView.keepScreenOn = false
        noticeText.isVisible = false
        oldPlayer.removeListener(playerListener)
        oldPlayer.removeAnalyticsListener(formatListener)
        oldPlayer.release()
        player = null
        trackSelector = null
        openAudioTracks = 0
        audioTrack = null
    }

    private fun rememberPosition(player: Player) {
        resumePlaying = player.playWhenReady
        val timeline = player.currentTimeline
        // Before the manifest has loaded nothing says whether this is live, so keep the last value.
        if (timeline.isEmpty) return
        val window = timeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
        if (window.isPlaceholder) return
        resumePosition = if (window.isLive) null else player.currentPosition
    }

    private fun mediaItem(): MediaItem {
        val mimeType = when (stream.kind) {
            StreamKind.HLS -> MimeTypes.APPLICATION_M3U8
            StreamKind.DASH -> MimeTypes.APPLICATION_MPD
            StreamKind.PROGRESSIVE -> null
        }
        return MediaItem.Builder()
            .setUri(stream.url)
            .setMimeType(mimeType)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .build()
    }

    private fun changeAudioMode(mode: AudioMode) {
        releasePlayer()
        audioMode = mode
        showAudioMode()
        startPlayer()
    }

    private fun fallBackToSurround() {
        // Posted because the player must not be released from inside its own callback.
        handler.post {
            if (audioMode != AudioMode.STEREO) return@post
            changeAudioMode(AudioMode.SURROUND)
            showNotice(R.string.player_notice_stereo_unavailable)
        }
    }

    private fun showAudioMode() {
        audioModeButton.setText(
            when (audioMode) {
                AudioMode.SURROUND -> R.string.player_audio_mode_surround
                AudioMode.STEREO -> R.string.player_audio_mode_stereo
            },
        )
    }

    private fun showQualityDialog() {
        val currentPlayer = player ?: return
        qualityDialog?.dismiss()
        qualityDialog = TrackSelectionDialogBuilder(
            this,
            getString(R.string.player_quality),
            currentPlayer,
            C.TRACK_TYPE_VIDEO,
        )
            .setTheme(android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .build()
            .also { it.show() }
    }

    private val playerListener = object : Player.Listener {

        override fun onPlaybackStateChanged(playbackState: Int) {
            // The live value, because an error panel shown earlier in the same batch of callbacks
            // has already stopped the player.
            if (playbackState == Player.STATE_READY && player?.playbackState == Player.STATE_READY) {
                retryCount = 0
                hideError()
            }
        }

        override fun onTracksChanged(tracks: Tracks) = checkTracks(tracks)

        override fun onPlayerError(error: PlaybackException) = handleError(error)

        override fun onEvents(player: Player, events: Player.Events) = refreshStatus()
    }

    private val formatListener = object : AnalyticsListener {

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) {
            openAudioTracks++
            audioTrack = audioTrackConfig
            refreshStatus()
        }

        override fun onAudioTrackReleased(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) {
            openAudioTracks--
            if (openAudioTracks <= 0) {
                openAudioTracks = 0
                audioTrack = null
            }
            refreshStatus()
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = refreshStatus()

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = refreshStatus()
    }

    // Unsupported tracks raise no error: the player just runs without picture or sound.
    private fun checkTracks(tracks: Tracks) {
        val videoMissing = isUnplayable(tracks, C.TRACK_TYPE_VIDEO)
        val audioMissing = isUnplayable(tracks, C.TRACK_TYPE_AUDIO)
        if (!videoMissing && !audioMissing) return

        val protectedStream = tracks.groups.any { group ->
            (group.type == C.TRACK_TYPE_VIDEO || group.type == C.TRACK_TYPE_AUDIO) &&
                !group.isSupported(/* allowExceedsCapabilities= */ true) &&
                (0 until group.length).any { index ->
                    group.getTrackSupport(index) == C.FORMAT_UNSUPPORTED_DRM ||
                        group.getTrackFormat(index).drmInitData != null
                }
        }
        val videoPlayable = tracks.containsType(C.TRACK_TYPE_VIDEO) && !videoMissing
        val audioPlayable = tracks.containsType(C.TRACK_TYPE_AUDIO) && !audioMissing
        when {
            protectedStream -> stopWithError(getString(R.string.player_error_drm), canRetry = false)
            audioMissing && audioMode == AudioMode.STEREO -> fallBackToSurround()
            !videoPlayable && !audioPlayable ->
                stopWithError(getString(R.string.player_error_decoder), canRetry = true)
            videoMissing -> showNotice(R.string.player_notice_no_video)
            else -> showNotice(R.string.player_notice_no_audio)
        }
    }

    private fun isUnplayable(tracks: Tracks, type: Int): Boolean =
        tracks.containsType(type) && !tracks.isTypeSupported(type, /* allowExceedsCapabilities= */ true)

    private fun handleError(error: PlaybackException) {
        val currentPlayer = player ?: return
        when {
            error.errorCode in DRM_ERRORS ->
                stopWithError(getString(R.string.player_error_drm), canRetry = false)
            audioMode == AudioMode.STEREO && isAudioFormatError(error) -> fallBackToSurround()
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                retryCount < MAX_RETRIES -> {
                retryCount++
                currentPlayer.seekToDefaultPosition()
                currentPlayer.prepare()
            }
            isWorthRetrying(error) && retryCount < MAX_RETRIES -> {
                val delay = FIRST_RETRY_DELAY_MS shl retryCount
                retryCount++
                showNotice(R.string.player_notice_retrying)
                handler.removeCallbacks(reconnect)
                handler.postDelayed(reconnect, delay)
            }
            else -> stopWithError(describe(error), canRetry = true)
        }
    }

    private fun isAudioFormatError(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) return true
        return error is ExoPlaybackException &&
            error.type == ExoPlaybackException.TYPE_RENDERER &&
            error.errorCode in DECODER_ERRORS &&
            MimeTypes.isAudio(error.rendererFormat?.sampleMimeType)
    }

    // Media3 reports a stream that has stalled without failing as a timeout.
    private fun isWorthRetrying(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
            (error.errorCode in IO_ERRORS &&
                error.errorCode != PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED)

    private fun describe(error: PlaybackException): String {
        val status = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode
        return when {
            status == 401 || status == 403 -> getString(R.string.player_error_refused, status)
            status == 404 || status == 410 -> getString(R.string.player_error_gone, status)
            status != null -> getString(R.string.player_error_server, status)
            error.errorCode == PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
                getString(R.string.player_error_cleartext)
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ->
                getString(R.string.player_error_connection)
            error.errorCode in IO_ERRORS -> getString(R.string.player_error_network)
            error.errorCode in PARSING_ERRORS -> getString(R.string.player_error_format)
            error.errorCode in DECODER_ERRORS -> getString(R.string.player_error_decoder)
            error.errorCode in AUDIO_OUTPUT_ERRORS -> getString(R.string.player_error_audio_output)
            else -> getString(R.string.player_error_unknown, error.errorCodeName)
        }
    }

    private fun stopWithError(message: String, canRetry: Boolean) {
        handler.removeCallbacks(reconnect)
        noticeText.isVisible = false
        errorText.text = message
        retryButton.isVisible = canRetry
        errorPanel.isVisible = true
        // Without this the controller comes back over the panel and takes the focus.
        playerView.useController = false
        player?.stop()
        val firstButton = if (canRetry) retryButton else backButton
        firstButton.requestFocus()
        refreshStatus()
    }

    private fun hideError() {
        if (!errorPanel.isVisible) return
        errorPanel.isVisible = false
        playerView.useController = true
        playerView.requestFocus()
    }

    private fun retryFromPanel() {
        val currentPlayer = player ?: return
        hideError()
        retryCount = 0
        if (currentPlayer.isCurrentMediaItemLive) currentPlayer.seekToDefaultPosition()
        currentPlayer.prepare()
        currentPlayer.play()
    }

    private fun showNotice(@StringRes message: Int) {
        noticeText.setText(message)
        noticeText.isVisible = true
        handler.removeCallbacks(hideNotice)
        handler.postDelayed(hideNotice, NOTICE_MS)
    }

    private fun refreshStatus() {
        val currentPlayer = player ?: return
        playerView.keepScreenOn = currentPlayer.playWhenReady &&
            currentPlayer.playbackState != Player.STATE_ENDED &&
            !errorPanel.isVisible
        liveBadge.isVisible = currentPlayer.isCurrentMediaItemLive
        qualityButton.isVisible = currentPlayer.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_VIDEO }
            .sumOf { it.length } > 1
        infoText.text = (describeVideo(currentPlayer) + describeAudio(currentPlayer))
            .joinToString(getString(R.string.player_info_separator))
    }

    private fun describeVideo(player: ExoPlayer): List<String> {
        val format = player.videoFormat ?: return emptyList()
        val size = player.videoSize
        val width = if (size.width > 0) size.width else format.width
        val height = if (size.height > 0) size.height else format.height
        return listOfNotNull(
            if (width > 0 && height > 0) getString(R.string.player_info_resolution, width, height) else null,
            codecName(format.sampleMimeType),
        )
    }

    private fun describeAudio(player: ExoPlayer): List<String> {
        val format = player.audioFormat ?: return emptyList()
        val parts = mutableListOf(codecName(format.sampleMimeType))
        if (format.channelCount > 0) parts += channelName(format.channelCount)
        audioTrack?.let { track ->
            parts += when {
                track.offload -> getString(R.string.player_info_offload)
                Util.isEncodingLinearPcm(track.encoding) ->
                    getString(R.string.player_info_decoded, channelName(Integer.bitCount(track.channelConfig)))
                else -> getString(R.string.player_info_passthrough, encodingName(track.encoding))
            }
        }
        return parts
    }

    private fun channelName(count: Int): String = when (count) {
        1 -> getString(R.string.player_channels_mono)
        2 -> getString(R.string.player_channels_stereo)
        6 -> getString(R.string.player_channels_5_1)
        8 -> getString(R.string.player_channels_7_1)
        else -> getString(R.string.player_channels_other, count)
    }

    private fun encodingName(encoding: Int): String = getString(
        when (encoding) {
            C.ENCODING_AC3 -> R.string.player_codec_ac3
            C.ENCODING_E_AC3 -> R.string.player_codec_eac3
            C.ENCODING_E_AC3_JOC -> R.string.player_codec_eac3_joc
            C.ENCODING_AC4 -> R.string.player_codec_ac4
            C.ENCODING_DTS -> R.string.player_codec_dts
            C.ENCODING_DTS_HD -> R.string.player_codec_dts_hd
            C.ENCODING_DOLBY_TRUEHD -> R.string.player_codec_truehd
            else -> R.string.player_codec_unknown
        },
    )

    private fun codecName(mimeType: String?): String {
        val name = when (mimeType) {
            MimeTypes.VIDEO_H264 -> R.string.player_codec_h264
            MimeTypes.VIDEO_H265 -> R.string.player_codec_hevc
            MimeTypes.VIDEO_VP9 -> R.string.player_codec_vp9
            MimeTypes.VIDEO_AV1 -> R.string.player_codec_av1
            MimeTypes.VIDEO_MPEG2 -> R.string.player_codec_mpeg2
            MimeTypes.VIDEO_DOLBY_VISION -> R.string.player_codec_dolby_vision
            MimeTypes.AUDIO_AAC -> R.string.player_codec_aac
            MimeTypes.AUDIO_MPEG -> R.string.player_codec_mp3
            MimeTypes.AUDIO_AC3 -> R.string.player_codec_ac3
            MimeTypes.AUDIO_E_AC3 -> R.string.player_codec_eac3
            MimeTypes.AUDIO_E_AC3_JOC -> R.string.player_codec_eac3_joc
            MimeTypes.AUDIO_AC4 -> R.string.player_codec_ac4
            MimeTypes.AUDIO_TRUEHD -> R.string.player_codec_truehd
            MimeTypes.AUDIO_DTS -> R.string.player_codec_dts
            MimeTypes.AUDIO_DTS_HD -> R.string.player_codec_dts_hd
            MimeTypes.AUDIO_OPUS -> R.string.player_codec_opus
            MimeTypes.AUDIO_FLAC -> R.string.player_codec_flac
            else -> null
        }
        return when {
            name != null -> getString(name)
            mimeType != null -> mimeType.substringAfter('/')
            else -> getString(R.string.player_codec_unknown)
        }
    }

    // The platform button's focus tint is too faint to follow from across a room.
    private fun styleForRemote(button: Button) {
        val density = resources.displayMetrics.density
        fun background(color: Int) = GradientDrawable().apply {
            cornerRadius = 8 * density
            setColor(color)
        }
        val focused = intArrayOf(android.R.attr.state_focused)
        button.background = StateListDrawable().apply {
            addState(focused, background(Color.WHITE))
            addState(intArrayOf(), background(Color.argb(0x33, 0xFF, 0xFF, 0xFF)))
        }
        button.setTextColor(ColorStateList(arrayOf(focused, intArrayOf()), intArrayOf(Color.BLACK, Color.WHITE)))
        val horizontal = (20 * density).toInt()
        button.setPadding(horizontal, button.paddingTop, horizontal, button.paddingBottom)
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_HEADERS = "headers"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PAGE = "page"
        private const val STATE_POSITION = "position"
        private const val STATE_PLAYING = "playing"

        private const val MIN_BUFFER_MS = 30_000
        private const val MAX_BUFFER_MS = 90_000
        private const val START_BUFFER_MS = 2_500
        private const val REBUFFER_MS = 5_000
        private const val SHARPER_AFTER_MS = 3_000

        /** Until the connection has been measured. Enough for 1080p, and a slower line is noticed after one piece. */
        private const val FIRST_GUESS_BITS = 10_000_000L

        private const val MAX_RETRIES = 3
        private const val FIRST_RETRY_DELAY_MS = 1_000L
        private const val NOTICE_MS = 6_000L

        // PlaybackException groups its codes by thousands.
        private val IO_ERRORS = 2000..2999
        private val PARSING_ERRORS = 3000..3999
        private val DECODER_ERRORS = 4000..4999
        private val AUDIO_OUTPUT_ERRORS = 5000..5999
        private val DRM_ERRORS = 6000..6999

        fun intent(context: Context, stream: DetectedStream, title: String?): Intent {
            val headers = Bundle()
            stream.headers.forEach { (name, value) -> headers.putString(name, value) }
            return Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_URL, stream.url)
                .putExtra(EXTRA_KIND, stream.kind.name)
                .putExtra(EXTRA_HEADERS, headers)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_PAGE, stream.pageUrl)
        }

        private fun readStream(intent: Intent): DetectedStream? {
            val url = intent.getStringExtra(EXTRA_URL) ?: return null
            val kind = StreamKind.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_KIND) }
                ?: return null
            val bundle = intent.getBundleExtra(EXTRA_HEADERS) ?: Bundle.EMPTY
            val headers = bundle.keySet().mapNotNull { name ->
                bundle.getString(name)?.let { name to it }
            }.toMap()
            return DetectedStream(url, kind, headers, intent.getStringExtra(EXTRA_PAGE))
        }
    }
}
