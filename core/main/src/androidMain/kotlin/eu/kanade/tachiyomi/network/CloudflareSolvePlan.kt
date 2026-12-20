package eu.kanade.tachiyomi.network

/** What the interceptor must do next for a host that returned a Cloudflare challenge. */
enum class CloudflareSolveStep {
    /** Try the hidden WebView first. The user sees nothing. */
    HIDDEN,

    /** Open the manual dialog. Only used after the hidden attempt failed. */
    MANUAL_DIALOG,

    /** Post one notification and let the request fail. */
    BACKGROUND_NOTIFICATION,

    /** Do nothing extra and let the request fail. */
    FAIL,
}

/**
 * Pure decision logic for the Cloudflare solver order.
 *
 * The hidden attempt runs first in every case except when the user disabled automatic
 * solving for the source. The manual dialog is only allowed for page requests in the
 * foreground, so the user never sees a window for an image or a background job.
 */
object CloudflareSolvePlan {

    fun firstStep(
        foreground: Boolean,
        isImage: Boolean,
        autoSolveDisabled: Boolean,
        hasUi: Boolean,
    ): CloudflareSolveStep = when {
        !autoSolveDisabled -> CloudflareSolveStep.HIDDEN
        foreground && !isImage && hasUi -> CloudflareSolveStep.MANUAL_DIALOG
        !foreground && hasUi -> CloudflareSolveStep.BACKGROUND_NOTIFICATION
        else -> CloudflareSolveStep.FAIL
    }

    fun afterHiddenFailure(
        foreground: Boolean,
        isImage: Boolean,
        hasUi: Boolean,
        blocked: Boolean,
    ): CloudflareSolveStep = when {
        blocked -> CloudflareSolveStep.FAIL
        foreground && !isImage && hasUi -> CloudflareSolveStep.MANUAL_DIALOG
        !foreground && hasUi -> CloudflareSolveStep.BACKGROUND_NOTIFICATION
        else -> CloudflareSolveStep.FAIL
    }
}
