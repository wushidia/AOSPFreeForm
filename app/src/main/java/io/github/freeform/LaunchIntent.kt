package io.github.freeform

import android.content.Intent
import android.content.pm.ActivityInfo

// Match the requested operation, not the identity of the app that provides it.
private val loginEntry =
    Regex(
        """(?:^|[._$-]|(?-i:(?<=[a-z])(?=[A-Z])))(?:oauth2?|sso|sign[_-]?in|log[_-]?in|authorize|authorization|authenticate|authentication|auth)(?:activity|agent|entry|request|launcher|proxy|ui|web|page|redirect|dialog|handler|service|sdk|[_.$-])*$""",
        RegexOption.IGNORE_CASE,
    )

// Only the task's metadata copy carries this identifier. The receiving
// Activity keeps the original Intent, including any caller-defined identifier.
const val PANEL_ID = "$PACKAGE.panel"
const val SHARE_RELAY_ID = "$PACKAGE.shareRelay"

val Intent.temporaryWindow: Boolean
    get() = identifier == PANEL_ID || identifier == SHARE_RELAY_ID

val Intent.shareRequest: Boolean
    get() = action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE

private fun Set<String>.oauthRequest() =
    "client_id" in this &&
        "redirect_uri" in this &&
        ("response_type" in this || "code_challenge" in this)

fun Intent.isLoginRequest(info: ActivityInfo, needsResult: Boolean): Boolean {
    if (action == Intent.ACTION_MAIN) return false
    val uri = data
    if (uri != null && uri.isHierarchical && uri.queryParameterNames.oauthRequest()) return true
    if (action == Intent.ACTION_VIEW && (scheme == "https" || scheme == "http")) return false

    // These are request fields shared by all callers of the respective SDKs.
    // Responses, sharing and payments can use the very same entry activity.
    if (hasExtra("_wxapi_command_type")) {
        return getIntExtra("_wxapi_command_type", 0) == 1 && hasExtra("_wxapi_sendauth_req_scope")
    }
    val operation = getStringExtra("key_action")
    if (operation != null) return needsResult && loginEntry.containsMatchIn(operation)
    if (
        hasExtra("client_id") &&
            hasExtra("redirect_uri") &&
            (hasExtra("response_type") || hasExtra("code_challenge"))
    )
        return true

    if (loginEntry.containsMatchIn(action.orEmpty())) return true
    if (!needsResult) return false
    return loginEntry.containsMatchIn(info.name.substringAfterLast('.')) ||
        loginEntry.containsMatchIn(info.targetActivity.orEmpty().substringAfterLast('.'))
}
