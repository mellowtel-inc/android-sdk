package com.mellowtel.sdk.consent

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import com.mellowtel.sdk.R
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import com.mellowtel.sdk.util.Logger

/**
 * Opt-in state and the consent dialog.
 *
 * Nothing in the SDK runs without an explicit opt-in: the service refuses to start and the socket
 * is never opened.
 */
object ConsentManager {

    /**
     * Copy and links shown in the consent dialog. Defaults match the desktop app's dialog; a host
     * app overrides [benefit] to say what the user gets in return.
     */
    data class ConsentConfig(
        /** Completes "In return, you get ___." Empty drops that sentence entirely. */
        val benefit: String = "",
        val title: String? = null,
        val subtitle: String? = null,
        val acceptLabel: String? = null,
        val declineLabel: String? = null,
        val termsUrl: String = Constants.TERMS_URL,
        val privacyUrl: String = Constants.PRIVACY_URL
    )

    @JvmStatic
    fun isOptedIn(context: Context): Boolean =
        StorageHelper(context).getBoolean(Constants.PREF_OPT_IN, false)

    @JvmStatic
    fun setOptIn(context: Context, value: Boolean) {
        StorageHelper(context).putBoolean(Constants.PREF_OPT_IN, value)
        Logger.log("Opt-in set to $value")
    }

    @JvmStatic
    fun showConsentDialog(activity: Activity, incentiveText: String, callback: (Boolean) -> Unit) {
        showConsentDialog(activity, ConsentConfig(benefit = incentiveText), callback)
    }

    @JvmStatic
    fun showConsentDialog(
        activity: Activity,
        config: ConsentConfig,
        callback: (Boolean) -> Unit
    ) {
        try {
            if (activity.isFinishing || activity.isDestroyed) {
                Logger.warn("Activity is gone; cannot show consent dialog")
                callback(false)
                return
            }

            val view = LayoutInflater.from(activity)
                .inflate(R.layout.mellowtel_consent_dialog, null, false)

            val dialog = Dialog(activity).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                setContentView(view)
                setCancelable(false)
                window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                // Float as a card: 88% of the screen, capped so it does not sprawl on tablets.
                val metrics = activity.resources.displayMetrics
                val maxWidthPx = (400 * metrics.density).toInt()
                window?.setLayout(
                    minOf((metrics.widthPixels * 0.88f).toInt(), maxWidthPx),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            config.title?.let { view.findViewById<TextView>(R.id.mellowtelConsentTitle).text = it }
            config.subtitle?.let {
                view.findViewById<TextView>(R.id.mellowtelConsentSubtitle).text = it
            }
            config.acceptLabel?.let {
                view.findViewById<TextView>(R.id.mellowtelConsentAccept).text = it
            }
            config.declineLabel?.let {
                view.findViewById<TextView>(R.id.mellowtelConsentDecline).text = it
            }

            view.findViewById<TextView>(R.id.mellowtelConsentMessage).text =
                if (config.benefit.isBlank()) {
                    activity.getString(R.string.mellowtel_consent_message_no_benefit)
                } else {
                    activity.getString(R.string.mellowtel_consent_message, config.benefit)
                }

            view.findViewById<TextView>(R.id.mellowtelConsentAccept).setOnClickListener {
                setOptIn(activity, true)
                dialog.dismiss()
                callback(true)
            }
            view.findViewById<TextView>(R.id.mellowtelConsentDecline).setOnClickListener {
                setOptIn(activity, false)
                dialog.dismiss()
                callback(false)
            }
            view.findViewById<TextView>(R.id.mellowtelConsentTerms).setOnClickListener {
                openLink(activity, config.termsUrl)
            }
            view.findViewById<TextView>(R.id.mellowtelConsentPrivacy).setOnClickListener {
                openLink(activity, config.privacyUrl)
            }

            dialog.show()
        } catch (e: Exception) {
            // A dialog failure (finishing activity, bad theme) must not crash the host app.
            Logger.error("Consent dialog failed: ${e.message}", e)
            callback(false)
        }
    }

    /** Opens a legal page in the browser. Never lets a missing browser crash the host app. */
    private fun openLink(context: Context, url: String) {
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Logger.warn("Could not open $url: ${e.message}")
        }
    }
}
