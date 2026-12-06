package expo.modules.pinpopandroidsharesetup

import android.app.Activity
import android.content.Intent
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PinPopAndroidShareSetupModule : Module() {
  private class Request(val activity: Activity) {
    val finished = CompletableDeferred<Unit>()
    var paused = false
  }

  private var pending: Request? = null

  private fun abandonRequest() {
    pending?.finished?.completeExceptionally(IllegalStateException("Share setup activity closed"))
  }

  override fun definition() = ModuleDefinition {
    Name("PinPopAndroidShareSetup")

    OnActivityEntersBackground {
      pending?.paused = true
    }

    OnActivityEntersForeground {
      // Choosing our singleTask activity can clear the chooser without delivering a result.
      val request = pending
      if (request?.paused == true && request.activity === appContext.currentActivity) {
        request.finished.complete(Unit)
      }
    }

    OnActivityDestroys { abandonRequest() }
    OnDestroy { abandonRequest() }

    AsyncFunction("present") Coroutine { practiceText: String ->
      withContext(Dispatchers.Main.immediate) {
        check(pending == null) { "Share setup already open" }
        val request = Request(checkNotNull(appContext.currentActivity))
        pending = request
        try {
          val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, practiceText)
          }
          request.activity.startActivity(Intent.createChooser(send, null))
          request.finished.await()
        } finally {
          pending = null
        }
      }
    }
  }
}
