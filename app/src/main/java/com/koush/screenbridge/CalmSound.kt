package com.koush.screenbridge

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

object CalmSound {
    @Volatile
    private var activePlayer: MediaPlayer? = null

    fun play(context: Context) {
        try {
            activePlayer?.release()
            activePlayer = null
            val afd = context.resources.openRawResourceFd(R.raw.calm_chime) ?: return
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                setVolume(0.55f, 0.55f)
                setOnCompletionListener {
                    it.release()
                    if (activePlayer === it) activePlayer = null
                }
                prepare()
                start()
            }
            activePlayer = player
        } catch (_: Exception) {
        }
    }
}
