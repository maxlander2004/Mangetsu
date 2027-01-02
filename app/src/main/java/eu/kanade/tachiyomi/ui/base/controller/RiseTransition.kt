package eu.kanade.tachiyomi.ui.base.controller

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator

/** Lets an incoming screen float up into place while it fades in. */
internal fun AnimatorSet.playRise(view: View) {
    val offset = 24f * view.resources.displayMetrics.density
    val rise = ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, offset, 0f)
    rise.interpolator = DecelerateInterpolator(1.6f)
    rise.addListener(
        object : AnimatorListenerAdapter() {
            // A cancelled transition must not leave the screen shifted down.
            override fun onAnimationEnd(animation: Animator) {
                view.translationY = 0f
            }
        },
    )
    play(rise)
}
