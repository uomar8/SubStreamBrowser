package com.substream.browser.browser

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import java.lang.ref.WeakReference
import java.util.Calendar
import java.util.Locale

/**
 * Modular GeckoView PromptDelegate & PermissionDelegate for:
 * - Native HTML <select> (single/multiple/optgroup), <input type="date/time/datetime-local/month/week">,
 *   <input type="color">, <input type="file">, HTTP Auth, and JS alert/confirm/prompt dialogs
 * - Blocking spammy JS alert/confirm/prompt dialogs when enabled
 * - Blocking silent/audible autoplay until user touch
 */
object GeckoPromptShield {

    private var activityRef: WeakReference<ComponentActivity>? = null
    private var fileLauncher: ActivityResultLauncher<Intent>? = null
    private var pendingFilePrompt: Pair<PromptDelegate.FilePrompt, GeckoResult<PromptDelegate.PromptResponse>>? = null
    private val activeTokens = java.util.concurrent.ConcurrentHashMap.newKeySet<PendingPromptToken<PromptDelegate.PromptResponse>>()

    private fun trackToken(
        result: GeckoResult<PromptDelegate.PromptResponse>,
        dismissFactory: () -> PromptDelegate.PromptResponse,
    ): PendingPromptToken<PromptDelegate.PromptResponse> =
        PendingPromptToken(
            completeFn = { result.complete(it) },
            dismissFactory = dismissFactory,
            onFinished = { activeTokens.remove(it) },
        ).also { activeTokens.add(it) }

    fun dismissAllPending() {
        activeTokens.toList().forEach { it.dismiss() }
        pendingFilePrompt?.let { (p, r) ->
            pendingFilePrompt = null
            runCatching { r.complete(p.dismiss()) }
        }
    }

    private fun ComponentActivity.runPrompt(tok: PendingPromptToken<PromptDelegate.PromptResponse>, block: () -> Unit) {
        runOnUiThread {
            if (isFinishing || isDestroyed) tok.dismiss()
            else runCatching(block).onFailure { tok.dismiss() }
        }
    }

    fun attachActivity(activity: ComponentActivity) {
        activityRef = WeakReference(activity)
        dismissAllPending()
        runCatching { fileLauncher?.unregister() }
        val weakAct = WeakReference(activity)
        fileLauncher = activity.activityResultRegistry.register(
            "gecko_file_prompt",
            ActivityResultContracts.StartActivityForResult(),
        ) { res ->
            val pending = pendingFilePrompt ?: return@register
            pendingFilePrompt = null
            val (prompt, result) = pending
            val token = trackToken(result) { prompt.dismiss() }
            val ctx = weakAct.get()
            if (ctx == null) { token.dismiss(); return@register }
            val data = res.data
            if (res.resultCode != android.app.Activity.RESULT_OK || data == null) {
                token.dismiss()
                return@register
            }
            val uris = buildList<Uri> {
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let(::add)
                }
                if (isEmpty()) data.data?.let(::add)
            }
            if (uris.isEmpty()) {
                token.dismiss()
            } else if (prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE) {
                token.confirm(prompt.confirm(ctx, uris.toTypedArray()))
            } else {
                token.confirm(prompt.confirm(ctx, uris.first()))
            }
        }
    }

    private fun activeActivity(): ComponentActivity? =
        activityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    private fun flattenChoices(
        choices: Array<PromptDelegate.ChoicePrompt.Choice>?,
        prefix: String = "",
    ): List<PromptDelegate.ChoicePrompt.Choice> {
        if (choices == null) return emptyList()
        val out = mutableListOf<PromptDelegate.ChoicePrompt.Choice>()
        for (c in choices) {
            if (c.separator) continue
            val subItems = c.items
            if (subItems != null && subItems.isNotEmpty()) {
                val nextPrefix = if (prefix.isBlank()) c.label.orEmpty() else "$prefix › ${c.label.orEmpty()}"
                out += flattenChoices(subItems, nextPrefix)
            } else {
                out += c
            }
        }
        return out
    }

    fun createPromptDelegate(shouldBlockJsDialogs: () -> Boolean): PromptDelegate =
        object : PromptDelegate {
            override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt): GeckoResult<PromptDelegate.PromptResponse> {
                if (shouldBlockJsDialogs()) return GeckoResult.fromValue(prompt.dismiss())
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    AlertDialog.Builder(act)
                        .setTitle(prompt.title ?: "Page Alert")
                        .setMessage(prompt.message.orEmpty())
                        .setPositiveButton("OK") { _, _ -> tok.confirm(prompt.dismiss()) }
                        .setOnCancelListener { tok.confirm(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt): GeckoResult<PromptDelegate.PromptResponse> {
                if (shouldBlockJsDialogs()) return GeckoResult.fromValue(prompt.dismiss())
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    AlertDialog.Builder(act)
                        .setTitle(prompt.title ?: "Confirm")
                        .setMessage(prompt.message.orEmpty())
                        .setPositiveButton("OK") { _, _ -> tok.confirm(prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE)) }
                        .setNegativeButton("Cancel") { _, _ -> tok.confirm(prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE)) }
                        .setOnCancelListener { tok.confirm(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt): GeckoResult<PromptDelegate.PromptResponse> {
                if (shouldBlockJsDialogs()) return GeckoResult.fromValue(prompt.dismiss())
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    val input = EditText(act).apply { setText(prompt.defaultValue.orEmpty()) }
                    AlertDialog.Builder(act)
                        .setTitle(prompt.title ?: "Input")
                        .setMessage(prompt.message.orEmpty())
                        .setView(input)
                        .setPositiveButton("OK") { _, _ -> tok.confirm(prompt.confirm(input.text.toString())) }
                        .setNegativeButton("Cancel") { _, _ -> tok.confirm(prompt.dismiss()) }
                        .setOnCancelListener { tok.confirm(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt): GeckoResult<PromptDelegate.PromptResponse> {
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val flat = flattenChoices(prompt.choices)
                if (flat.isEmpty()) return GeckoResult.fromValue(prompt.dismiss())
                val labels = flat.map { it.label.ifBlank { it.id.orEmpty() } }.toTypedArray()
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    val builder = AlertDialog.Builder(act).setTitle(prompt.title ?: prompt.message ?: "Select")
                    if (prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE) {
                        val checked = BooleanArray(flat.size) { flat[it].selected }
                        builder.setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                            if (!flat[which].disabled) checked[which] = isChecked
                        }
                        builder.setPositiveButton("OK") { _, _ ->
                            val chosen = flat.indices.filter { checked[it] && !flat[it].disabled }.map { flat[it] }.toTypedArray()
                            tok.confirm(prompt.confirm(chosen))
                        }
                        builder.setNegativeButton("Cancel") { _, _ -> tok.confirm(prompt.dismiss()) }
                    } else {
                        val selectedIdx = flat.indexOfFirst { it.selected }.coerceAtLeast(-1)
                        builder.setSingleChoiceItems(labels, selectedIdx) { dialog, which ->
                            val item = flat[which]
                            if (!item.disabled) {
                                dialog.dismiss()
                                tok.confirm(prompt.confirm(item))
                            }
                        }
                        builder.setNegativeButton("Cancel") { _, _ -> tok.confirm(prompt.dismiss()) }
                    }
                    builder.setOnCancelListener { tok.confirm(prompt.dismiss()) }
                    builder.show()
                }
                return res
            }

            override fun onDateTimePrompt(session: GeckoSession, prompt: PromptDelegate.DateTimePrompt): GeckoResult<PromptDelegate.PromptResponse> {
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    val cal = Calendar.getInstance()
                    val def = prompt.defaultValue.orEmpty()
                    val datePart = def.substringBefore('T')
                    val dateSegs = datePart.split('-')
                    if (dateSegs.size >= 2) {
                        dateSegs[0].toIntOrNull()?.let { cal.set(Calendar.YEAR, it) }
                        dateSegs[1].toIntOrNull()?.let { cal.set(Calendar.MONTH, (it - 1).coerceIn(0, 11)) }
                        if (dateSegs.size >= 3) dateSegs[2].toIntOrNull()?.let { cal.set(Calendar.DAY_OF_MONTH, it.coerceIn(1, 31)) }
                    }
                    val timePart = if ('T' in def) def.substringAfter('T') else def
                    val timeSegs = timePart.split(':')
                    if (timeSegs.size >= 2 && (prompt.type == PromptDelegate.DateTimePrompt.Type.TIME || prompt.type == PromptDelegate.DateTimePrompt.Type.DATETIME_LOCAL)) {
                        timeSegs[0].toIntOrNull()?.let { cal.set(Calendar.HOUR_OF_DAY, it.coerceIn(0, 23)) }
                        timeSegs[1].toIntOrNull()?.let { cal.set(Calendar.MINUTE, it.coerceIn(0, 59)) }
                    }
                    when (prompt.type) {
                        PromptDelegate.DateTimePrompt.Type.TIME -> {
                            TimePickerDialog(act, { _, h, m ->
                                tok.confirm(prompt.confirm("%02d:%02d".format(Locale.US, h, m)))
                            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).apply {
                                setOnCancelListener { tok.confirm(prompt.dismiss()) }
                                show()
                            }
                        }
                        PromptDelegate.DateTimePrompt.Type.DATETIME_LOCAL -> {
                            DatePickerDialog(act, { _, y, m, d ->
                                TimePickerDialog(act, { _, h, min ->
                                    tok.confirm(prompt.confirm("%04d-%02d-%02dT%02d:%02d".format(Locale.US, y, m + 1, d, h, min)))
                                }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).apply {
                                    setOnCancelListener { tok.confirm(prompt.dismiss()) }
                                    show()
                                }
                            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply {
                                setOnCancelListener { tok.confirm(prompt.dismiss()) }
                                show()
                            }
                        }
                        PromptDelegate.DateTimePrompt.Type.MONTH -> {
                            DatePickerDialog(act, { _, y, m, _ ->
                                tok.confirm(prompt.confirm("%04d-%02d".format(Locale.US, y, m + 1)))
                            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), 1).apply {
                                setOnCancelListener { tok.confirm(prompt.dismiss()) }
                                show()
                            }
                        }
                        PromptDelegate.DateTimePrompt.Type.WEEK -> {
                            DatePickerDialog(act, { _, y, m, d ->
                                val picked = Calendar.getInstance().apply { set(y, m, d) }
                                val wk = picked.get(Calendar.WEEK_OF_YEAR)
                                tok.confirm(prompt.confirm("%04d-W%02d".format(Locale.US, y, wk)))
                            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply {
                                setOnCancelListener { tok.confirm(prompt.dismiss()) }
                                show()
                            }
                        }
                        else -> {
                            DatePickerDialog(act, { _, y, m, d ->
                                tok.confirm(prompt.confirm("%04d-%02d-%02d".format(Locale.US, y, m + 1, d)))
                            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply {
                                setOnCancelListener { tok.confirm(prompt.dismiss()) }
                                show()
                            }
                        }
                    }
                }
                return res
            }

            override fun onColorPrompt(session: GeckoSession, prompt: PromptDelegate.ColorPrompt): GeckoResult<PromptDelegate.PromptResponse> {
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    val palette = listOf("#FFFFFF", "#000000", "#EF4444", "#F59E0B", "#10B981", "#3B82F6", "#8B5CF6", "#EC4899")
                    val input = EditText(act).apply { setText(prompt.defaultValue ?: "#3B82F6") }
                    val row = LinearLayout(act).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(16, 16, 16, 16)
                        palette.forEach { hex ->
                            addView(TextView(act).apply {
                                text = "  "
                                setBackgroundColor(Color.parseColor(hex))
                                setPadding(20, 20, 20, 20)
                                setOnClickListener { input.setText(hex) }
                            })
                        }
                    }
                    val box = LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(32, 16, 32, 8)
                        addView(row)
                        addView(input)
                    }
                    AlertDialog.Builder(act)
                        .setTitle(prompt.title ?: "Pick Color")
                        .setView(box)
                        .setPositiveButton("OK") { _, _ -> tok.confirm(prompt.confirm(input.text.toString().trim())) }
                        .setNegativeButton("Cancel") { _, _ -> tok.confirm(prompt.dismiss()) }
                        .setOnCancelListener { tok.confirm(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptDelegate.PromptResponse> {
                val launcher = fileLauncher ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>()
                pendingFilePrompt?.let { (p, r) -> pendingFilePrompt = null; runCatching { r.complete(p.dismiss()) } }
                pendingFilePrompt = prompt to res
                val mimes = prompt.mimeTypes?.filter { it.contains('/') }?.toTypedArray()
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = mimes?.singleOrNull() ?: "*/*"
                    if (mimes != null && mimes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimes)
                    if (prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                runCatching { launcher.launch(Intent.createChooser(intent, prompt.title ?: "Select File")) }.onFailure {
                    pendingFilePrompt = null
                    runCatching { res.complete(prompt.dismiss()) }
                }
                return res
            }

            override fun onAuthPrompt(session: GeckoSession, prompt: PromptDelegate.AuthPrompt): GeckoResult<PromptDelegate.PromptResponse> {
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    val user = EditText(act).apply { hint = "Username" }
                    val pass = EditText(act).apply {
                        hint = "Password"
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    }
                    val box = LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(32, 16, 32, 8)
                        addView(user)
                        addView(pass)
                    }
                    AlertDialog.Builder(act)
                        .setTitle(prompt.title ?: "Authentication Required")
                        .setMessage(prompt.message.orEmpty())
                        .setView(box)
                        .setPositiveButton("Sign In") { _, _ -> tok.confirm(prompt.confirm(user.text.toString(), pass.text.toString())) }
                        .setNegativeButton("Cancel") { _, _ -> tok.confirm(prompt.dismiss()) }
                        .setOnCancelListener { tok.confirm(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt): GeckoResult<PromptDelegate.PromptResponse> {
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    AlertDialog.Builder(act)
                        .setTitle("Confirm Form Resubmission")
                        .setMessage("Resend form data to reload this page?")
                        .setPositiveButton("Resend") { _, _ -> tok.confirm(prompt.confirm(org.mozilla.geckoview.AllowOrDeny.ALLOW)) }
                        .setNegativeButton("Cancel") { _, _ -> tok.confirm(prompt.confirm(org.mozilla.geckoview.AllowOrDeny.DENY)) }
                        .setOnCancelListener { tok.confirm(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptDelegate.PromptResponse> {
                val act = activeActivity() ?: return GeckoResult.fromValue(prompt.dismiss())
                val res = GeckoResult<PromptDelegate.PromptResponse>(); val tok = trackToken(res) { prompt.dismiss() }
                act.runPrompt(tok) {
                    AlertDialog.Builder(act)
                        .setTitle("Leave Page?")
                        .setMessage("Changes you made may not be saved.")
                        .setPositiveButton("Leave") { _, _ -> tok.confirm(prompt.confirm(org.mozilla.geckoview.AllowOrDeny.ALLOW)) }
                        .setNegativeButton("Stay") { _, _ -> tok.confirm(prompt.confirm(org.mozilla.geckoview.AllowOrDeny.DENY)) }
                        .setOnCancelListener { tok.confirm(prompt.dismiss()) }
                        .show()
                }
                return res
            }
        }

    fun createPermissionDelegate(requireTouchToPlay: () -> Boolean): GeckoSession.PermissionDelegate =
        object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> {
                val p = perm.permission
                val isAutoplay = p == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ||
                    p == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE
                val value = if (isAutoplay && requireTouchToPlay()) {
                    GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                } else if (isAutoplay) {
                    GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                } else {
                    GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
                }
                return GeckoResult.fromValue(value)
            }
        }

    fun createExtensionPromptDelegate(
        getRequestedAddonHints: () -> List<String>,
        isAdguardRequested: () -> Boolean,
        adguardIdHint: String,
        curatedAddons: List<FirefoxAddonState>,
    ): org.mozilla.geckoview.WebExtensionController.PromptDelegate =
        object : org.mozilla.geckoview.WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: org.mozilla.geckoview.WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>,
            ): GeckoResult<org.mozilla.geckoview.WebExtension.PermissionPromptResponse> {
                val matchesRequested = getRequestedAddonHints().any { hint ->
                    extension.id.contains(hint, ignoreCase = true) ||
                        (extension.metaData.name?.contains(hint, ignoreCase = true) == true)
                }
                val matchesAdGuard = isAdguardRequested() && (
                    extension.id.contains(adguardIdHint, ignoreCase = true) ||
                        (extension.metaData.name?.contains(adguardIdHint, ignoreCase = true) == true)
                    )
                val allow = matchesRequested || matchesAdGuard
                return GeckoResult.fromValue(
                    org.mozilla.geckoview.WebExtension.PermissionPromptResponse(allow, allow, false),
                )
            }

            override fun onUpdatePrompt(
                extension: org.mozilla.geckoview.WebExtension,
                newPermissions: Array<String>,
                newOrigins: Array<String>,
                newDataCollectionPermissions: Array<String>,
            ): GeckoResult<org.mozilla.geckoview.AllowOrDeny> {
                val knownInstalled = curatedAddons.any { it.isInstalled && extension.id.contains(it.idHint, ignoreCase = true) }
                return GeckoResult.fromValue(
                    if (knownInstalled) org.mozilla.geckoview.AllowOrDeny.ALLOW else org.mozilla.geckoview.AllowOrDeny.DENY,
                )
            }
        }
}
