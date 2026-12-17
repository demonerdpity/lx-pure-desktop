package com.lxpure.desktop

import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.domain.model.RepeatMode

/** Match Android v1.1.19's last-20-second window and nondestructive shuffle lookup. */
internal data class DesktopGaplessPlan(val activeId:String,val activeIndex:Int,val nextId:String,val nextIndex:Int) {
    fun stillNext(state:PlayerState,navigator:QueueNavigator):Boolean =
        state.isPlaying && !state.isBuffering && state.currentTrack?.id==activeId && state.currentIndex==activeIndex &&
        state.queue.getOrNull(nextIndex)?.id==nextId && state.repeatMode!=RepeatMode.SINGLE_LOOP &&
        navigator.peekNextIndexForAutoAdvance(state.queue.size,state.currentIndex,state.repeatMode)==nextIndex

    companion object {
        fun plan(state:PlayerState,progress:PlaybackProgress,navigator:QueueNavigator):DesktopGaplessPlan? {
            val active=state.currentTrack?:return null
            if(!state.isPlaying || state.isBuffering || state.repeatMode==RepeatMode.SINGLE_LOOP ||
                state.queue.size<2 || progress.durationMs<25_000L ||
                progress.durationMs-progress.positionMs !in 1_000L..20_000L)return null
            val next=navigator.peekNextIndexForAutoAdvance(state.queue.size,state.currentIndex,state.repeatMode)
                ?.takeIf{it!=state.currentIndex}?:return null
            return DesktopGaplessPlan(active.id,state.currentIndex,state.queue.getOrNull(next)?.id?:return null,next)
        }
    }
}
