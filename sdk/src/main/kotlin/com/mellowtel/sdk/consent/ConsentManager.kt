package com.mellowtel.sdk.consent

import android.app.Activity
import android.app.AlertDialog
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
import com.mellowtel.sdk.Mellowtel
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

    /** True or false once the user has answered, null if they were never asked. */
    @JvmStatic
    fun getOptInStatus(context: Context): Boolean? =
        if (StorageHelper(context).contains(Constants.PREF_OPT_IN)) isOptedIn(context) else null

    /** Records the user's answer. A "no" also stops a running node, whichever UI it came from. */
    @JvmStatic
    fun setOptIn(context: Context, value: Boolean) {
        StorageHelper(context).putBoolean(Constants.PREF_OPT_IN, value)
        Logger.log("Opt-in set to $value")
        if (!value) Mellowtel.stop(context)
    }

    /** Asks once: shows the dialog only if the user has not answered, else reports their answer. */
    @JvmStatic
    fun requestConsent(activity: Activity, config: ConsentConfig, callback: (Boolean) -> Unit) {
        val answer = getOptInStatus(activity)
        if (answer != null) {
            Logger.log("Consent already answered: $answer")
            callback(answer)
            return
        }
        showConsentDialog(activity, config, callback)
    }

    /**
     * Lets the user change their mind. Opted in: says sharing is on and offers to turn it off.
     * Otherwise: shows the full consent dialog, so opting in always comes with the same explanation.
     */
    @JvmStatic
    fun showConsentSettings(activity: Activity, config: ConsentConfig, callback: (Boolean) -> Unit) {
        if (!isOptedIn(activity)) {
            showConsentDialog(activity, config, callback)
            return
        }
        try {
            if (activity.isFinishing || activity.isDestroyed) {
                Logger.warn("Activity is gone; cannot show consent settings")
                callback(true)
                return
            }
            AlertDialog.Builder(activity)
                .setTitle(R.string.mellowtel_settings_title)
                .setMessage(R.string.mellowtel_consent_disclosure)
                .setPositiveButton(R.string.mellowtel_settings_keep) { _, _ -> callback(true) }
                .setNegativeButton(R.string.mellowtel_settings_turn_off) { _, _ ->
                    setOptIn(activity, false)
                    callback(false)
                }
                .setNeutralButton(R.string.mellowtel_consent_privacy) { _, _ ->
                    openLink(activity, config.privacyUrl)
                    callback(true)
                }
                .setOnCancelListener { callback(true) }
                .show()
        } catch (e: Exception) {
            Logger.error("Consent settings failed: ${e.message}", e)
            callback(isOptedIn(activity))
        }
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

            val disclosure = activity.getString(R.string.mellowtel_consent_disclosure)
            view.findViewById<TextView>(R.id.mellowtelConsentMessage).text =
                if (config.benefit.isBlank()) {
                    activity.getString(R.string.mellowtel_consent_message_no_benefit, disclosure)
                } else {
                    activity.getString(R.string.mellowtel_consent_message, disclosure, config.benefit)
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
