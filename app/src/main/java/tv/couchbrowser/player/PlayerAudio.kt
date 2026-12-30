package tv.couchbrowser.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

internal enum class AudioMode { SURROUND, STEREO }

private const val MINUS_3_DB = 0.70710677f
private const val STEREO_CHANNELS = 2
private const val MAX_DOWNMIX_CHANNELS = 8

/**
 * Gains for mixing [inputChannels] down to stereo, as (left, right) pairs in Android's channel
 * order, or null if there is no mapping. Each output's gains add up to 1, so it cannot clip.
 */
internal fun stereoDownmixGains(inputChannels: Int): FloatArray? {
    val left = 1f to 0f
    val right = 0f to 1f
    val centre = MINUS_3_DB to MINUS_3_DB
    val lfe = 0f to 0f
    val surroundLeft = MINUS_3_DB to 0f
    val surroundRight = 0f to MINUS_3_DB
    // One surround channel shared by both sides, so another 3 dB down on each.
    val backCentre = 0.5f to 0.5f

    val channels = when (inputChannels) {
        1 -> listOf(1f to 1f)
        2 -> listOf(left, right)
        3 -> listOf(left, right, centre)
        4 -> listOf(left, right, surroundLeft, surroundRight)
        5 -> listOf(left, right, centre, surroundLeft, surroundRight)
        6 -> listOf(left, right, centre, lfe, surroundLeft, surroundRight)
        7 -> listOf(left, right, centre, lfe, surroundLeft, surroundRight, backCentre)
        8 -> listOf(
            left, right, centre, lfe, surroundLeft, surroundRight, surroundLeft, surroundRight,
        )
        else -> return null
    }
    val total = channels.fold(0f) { sum, gains -> sum + gains.first }
    return channels.flatMap { listOf(it.first / total, it.second / total) }.toFloatArray()
}

@OptIn(UnstableApi::class)
internal object PlayerAudio {

    private const val PREFS = "player"
    private const val KEY_MODE = "audio_mode"

    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    fun savedMode(context: Context): AudioMode {
        val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODE, null)
        return AudioMode.entries.firstOrNull { it.name == name } ?: AudioMode.SURROUND
    }

    fun saveMode(context: Context, mode: AudioMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_MODE, mode.name) }
    }

    fun renderersFactory(context: Context, mode: AudioMode): DefaultRenderersFactory {
        val factory = when (mode) {
            AudioMode.SURROUND -> DefaultRenderersFactory(context)
            AudioMode.STEREO -> StereoRenderersFactory(context)
        }
        return factory.setEnableDecoderFallback(true)
    }

    /** Applies [mode] on top of [base], which keeps the viewer's subtitle and quality choices. */
    fun trackParameters(
        base: DefaultTrackSelector.Parameters,
        mode: AudioMode,
    ): DefaultTrackSelector.Parameters {
        val builder = base.buildUpon()
        builder.setConstrainAudioChannelCountToDeviceCapabilities(false)
        // Many 4K TVs draw their menus in 1080p and report that as the screen size, which would cap the picture too.
        builder.clearViewportSizeConstraints()
        when (mode) {
            AudioMode.SURROUND -> {
                builder.setMaxAudioChannelCount(Int.MAX_VALUE)
                builder.setPreferredAudioMimeTypes(
                    MimeTypes.AUDIO_E_AC3_JOC,
                    MimeTypes.AUDIO_E_AC3,
                    MimeTypes.AUDIO_AC3,
                    MimeTypes.AUDIO_AAC,
                )
            }
            AudioMode.STEREO -> {
                // A preference, not a hard limit: a stream with only 5.1 is still selected and mixed.
                builder.setMaxAudioChannelCount(STEREO_CHANNELS)
                builder.setPreferredAudioMimeTypes()
            }
        }
        return builder.build()
    }
}

@OptIn(UnstableApi::class)
private class StereoRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink {
        val mixer = ChannelMixingAudioProcessor()
        for (channels in 1..MAX_DOWNMIX_CHANNELS) {
            val gains = stereoDownmixGains(channels) ?: continue
            mixer.putChannelMixingMatrix(ChannelMixingMatrix(channels, STEREO_CHANNELS, gains))
        }
        return DecodedOnlySink(
            DefaultAudioSink.Builder(context)
                // Float output skips the audio processors, and the downmix with them.
                .setEnableFloatOutput(false)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .setAudioProcessors(arrayOf<AudioProcessor>(mixer))
                .build(),
        )
    }
}

/** Refuses compressed audio, so the renderer has to decode it and the downmix always runs. */
@OptIn(UnstableApi::class)
private class DecodedOnlySink(sink: AudioSink) : ForwardingAudioSink(sink) {

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) {
            super.getFormatSupport(format)
        } else {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        AudioOffloadSupport.DEFAULT_UNSUPPORTED
}
