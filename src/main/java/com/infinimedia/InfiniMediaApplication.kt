package com.infinimedia

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import com.infinifolder.viewer.AudioPlayerActivity
import com.infinifolder.viewer.VideoCastHost
import com.infinifolder.viewer.VideoPlayerActivity
import io.github.gretchycat.infiniselect.FileSelectionContract
import com.infinifolder.theme.ThemeManager

class InfiniMediaApplication : Application(), VideoCastHost {
    override fun onCreate() {
        super.onCreate()
        ThemeManager.defaultAudioPlayerSkin = "skins/Infini.wsz"
    }

    override fun castVideo(activity: VideoPlayerActivity, uri: Uri, name: String, mime: String?,
        reference: String?, positionMs: Long, playing: Boolean) {
        activity.startActivity(Intent(activity, AudioPlayerActivity::class.java).apply {
            action = AudioPlayerActivity.ACTION_CAST_VIDEO
            setDataAndType(uri, mime ?: "video/*")
            clipData = ClipData.newRawUri(name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra("displayName", name)
            putExtra(FileSelectionContract.EXTRA_RESULT_AUTHORITATIVE_URI, reference)
            putExtra(AudioPlayerActivity.EXTRA_CAST_VIDEO_POSITION, positionMs)
            putExtra(AudioPlayerActivity.EXTRA_CAST_VIDEO_PLAYING, playing)
        })
    }
}
