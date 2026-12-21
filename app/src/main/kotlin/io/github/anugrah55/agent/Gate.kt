package io.github.anugrah55.agent

/** An action that needs the owner's yes, and the exact words to show them. */
data class Gated(val title: String, val details: List<String>, val button: String)

/**
 * Decides in code which actions need permission. The model is told about this too, but nothing it
 * says, and nothing written on the screen, can switch it off.
 */
object Gate {
    private class Risk(val button: String, pattern: String) {
        val regex = Regex("""(?<![\p{L}\p{N}])(?:$pattern)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
    }

    private val risks = listOf(
        Risk("Send", "send|send now|reply|reply all|forward|भेजें|भेजो"),
        Risk("Post", "post|publish|tweet|repost|comment|add to story|your story|go live|submit|पोस्ट"),
        Risk("Pay", "pay|pay now|payment|proceed to pay|transfer|send money|donate|top up|recharge|withdraw|भुगतान"),
        Risk("Buy", "buy|buy now|purchase|place (?:your )?order|order now|checkout|check out|proceed to checkout|book now|confirm booking|subscribe|start (?:free )?trial|claim|redeem|claim .{1,20} offer|upgrade|swipe to pay|1-tap buy|खरीदें"),
        Risk("Delete", "delete|delete all|remove|erase|discard|clear|clear all|clear data|empty (?:trash|bin)|move to (?:trash|bin)|unsend|reset|factory reset|format|हटाएं|मिटाएं"),
        Risk("Call", "call|voice call|video call|start call|place call|join call|कॉल"),
        Risk("Install", "install|update all|get app|इंस्टॉल"),
        Risk("Uninstall", "uninstall|disable app|force stop|अनइंस्टॉल"),
        Risk("Share", "share|share now|upload|export|invite|grant access|make public|शेयर"),
        Risk("Change", "log ?out|sign ?out|deactivate|delete account|change password|block|unblock|report|leave group|exit group|revoke|unpair|forget(?: network)?"),
        Risk("Allow", "allow|allow all|while using the app|only this time|grant|accept|agree|i agree|authori[sz]e|trust|अनुमति दें"),
        Risk("Confirm", "confirm|yes,? .{1,20}|place|proceed"),
    )

    /** Apps where typing and pressing enter reaches another person. */
    private val messaging = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.instagram.android", "com.instagram.barcelona", "com.facebook.orca", "com.facebook.katana", "com.snapchat.android", "com.discord",
        "com.twitter.android", "com.linkedin.android", "com.reddit.frontpage", "com.google.android.gm", "com.microsoft.office.outlook",
        "com.microsoft.teams", "com.Slack", "org.thoughtcrime.securesms", "com.google.android.apps.dynamite", "in.mohalla.sharechat",
    )

    /** Apps that can move money, or grant powers, on almost any tap. */
    private val sensitive = Regex(
        """bank|wallet|upi|paisa|phonepe|paytm|paypal|gpay|bhim|cred\b|venmo|revolut|coinbase|binance|zerodha|groww|authenticator|packageinstaller|permissioncontroller|\bpay\b""",
        RegexOption.IGNORE_CASE,
    )

    private val searchy = Regex("""search|find|url|address bar|web address|query|look up|खोजें""", RegexOption.IGNORE_CASE)

    private val securityPage = Regex(
        """security|privacy|lock screen|biometric|fingerprint|face recognition|password|passkey|account|encryption|device admin|unknown apps|developer options|permission|accessibility|reset|find my|sim (?:lock|manager)|vpn|certificate|backup""",
        RegexOption.IGNORE_CASE,
    )

    fun check(act: Act, screen: Screen): Gated? {
        val target = when (act) {
            is Act.Tap -> screen.find(act.id)
            is Act.LongPress -> screen.find(act.id)
            is Act.Submit -> screen.find(act.id)
            is Act.SetValue -> screen.find(act.id)
            is Act.TapXY -> at(screen, act.x, act.y)
            is Act.Swipe -> at(screen, act.x1, act.y1)
            is Act.TypeText -> return if (isSensitiveApp(screen.pkg)) gated("Type “${act.text.take(80)}”", screen, "Type it") else null
            else -> return null
        }
        val pkg = target?.pkg?.ifBlank { null } ?: screen.pkg
        if (act is Act.Submit) return submit(target, pkg, screen)

        val risk = target?.let(::riskOf)
        if (risk != null) return gated("${risk.button}: tap “${shown(target)}”", screen, risk.button)
        if (isSensitiveApp(pkg)) return gated("Tap “${target?.let(::shown) ?: "this spot"}”", screen, "Tap it")
        if (act is Act.TapXY && target == null && pkg in messaging) return gated("Tap a spot I cannot name", screen, "Tap it")
        // Reading settings is free. Changing one on a security page is not.
        if (pkg.endsWith(".settings") && target != null && (target.checkable || target.role == "button") && target.viewId != "home" && !isNavigation(target)) {
            val page = titleOf(screen)
            if (securityPage.containsMatchIn(page) || securityPage.containsMatchIn(target.label)) {
                return gated("Change “${shown(target)}”", screen, "Change it")
            }
        }
        return null
    }

    /** Fields only the owner may fill. Returns what to say when handing over, or null. */
    fun handOver(act: Act, screen: Screen): String? {
        // A PIN pad is a private field too, whichever way its digits are entered.
        val digits = act is Act.Keys || act is Act.Tap && screen.find(act.id)?.label?.substringBefore(" · ")?.let { it.length == 1 && it[0].isDigit() } == true
        if (digits && screen.elements.any { it.password || it.role in setOf("text", "field") && secretField.containsMatchIn(it.label) }) return "This screen wants a private code. Please enter it yourself, then tell me to carry on."
        if (act !is Act.TypeText) return null
        val field = screen.find(act.id) ?: return null
        val secret = field.password || secretField.containsMatchIn("${field.label} ${field.viewId.replace('_', ' ')}")
        return if (secret) "“${shown(field)}” is private, so please fill it in yourself. Reply “done” when you have." else null
    }

    private val secretField = Regex("""\b(password|passcode|pass ?code|pin|otp|one[- ]time|verification code|security code|cvv|cvc|card number|expiry)\b""", RegexOption.IGNORE_CASE)

    private fun submit(field: Element?, pkg: String, screen: Screen): Gated? {
        val about = field?.let { "${it.label} ${it.viewId}" }.orEmpty()
        if (searchy.containsMatchIn(about) && !isSensitiveApp(pkg)) return null
        // A field we cannot recognise as a search box might send something.
        return gated("Press enter on “${field?.label?.ifBlank { "the text field" } ?: "the text field"}”", screen, if (pkg in messaging) "Send" else "Press enter")
    }

    /** Checks the visible name and the internal id, because icon buttons often have only an id. */
    private fun riskOf(e: Element): Risk? {
        if (isNavigation(e)) return null
        val id = e.viewId.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ')
        risks.firstOrNull { e.role != "text" && e.role != "field" && e.role != "list" && it.regex.containsMatchIn(id) && !searchy.containsMatchIn(id) && looksLikeButton(e) }?.let { return it }
        val name = e.label.substringBefore(" · ").trim()
        // A long label is content, such as a chat preview that happens to say "call me".
        if (name.length > 34 || name.split(' ').size > 5) return null
        // Rows open things. They only count when the row is nothing but the risky word.
        if (e.role == "item" && e.label.contains(" · ") && !looksLikeButton(e)) return risks.firstOrNull { it.regex.matches(name) }
        return risks.firstOrNull { it.regex.containsMatchIn(name) }
    }

    private fun looksLikeButton(e: Element) = e.role == "button" || e.label.isBlank() || e.label.length <= 24

    private fun isNavigation(e: Element) = e.label.lowercase() in setOf("navigate up", "back", "close", "cancel", "more options", "menu", "backspace", "not now", "deny", "don't allow", "don’t allow")

    fun isSensitiveApp(pkg: String) = sensitive.containsMatchIn(pkg)

    private fun shown(e: Element) = e.label.ifBlank { e.viewId.replace('_', ' ') }.ifBlank { "a button with no name" }.take(60)

    private fun titleOf(screen: Screen) = screen.elements.filter { it.role == "text" && it.box.top < screen.size.height / 3 }.take(3).joinToString(" ") { it.label } + " " + screen.activity

    private fun at(screen: Screen, x: Int, y: Int): Element? {
        val px = screen.size.width * x / 1000
        val py = screen.size.height * y / 1000
        return screen.elements.filter { px in it.box.left..it.box.right && py in it.box.top..it.box.bottom && it.role != "list" }.minByOrNull { it.box.area }
    }

    private val titleId = Regex("""title|subject|header|toolbar|action_bar|contact_name|conversation_contact|chat_name|recipient""", RegexOption.IGNORE_CASE)

    /** The name in the title bar. It must lie wholly inside the bar, so that a message scrolled under it is never taken for a name. */
    private fun heading(screen: Screen): String? {
        val bar = screen.elements.filter { it.label.isNotBlank() && it.role != "field" && it.role != "list" && !isNavigation(it) && it.box.bottom <= screen.size.top + screen.size.height * 13 / 100 }
        val named = bar.filter { titleId.containsMatchIn(it.viewId) }
        return (named.ifEmpty { bar.filter { it.role == "text" || it.role == "item" } }).minByOrNull { it.box.top * 10 + it.box.left }?.label?.substringBefore(" · ")
    }

    /** Spells out what is about to leave the phone: the app, who it is for, and any text typed. */
    private fun gated(title: String, screen: Screen, button: String): Gated {
        val typed = screen.elements.filter { it.editable && it.value.isNotBlank() && it.value != it.label }.take(3)
        val heading = heading(screen)
        val message = button == "Send" && screen.pkg in messaging
        return Gated(
            title = if (message) "Send this message?" else title,
            details = buildList {
                add("App: ${screen.appName.ifBlank { screen.pkg }}")
                if (heading != null) add("${if (message) "To" else "Screen"}: ${heading.take(80)}") else if (message) add("To: I cannot tell, so check the screen")
                typed.forEach { add("Text: ${it.value}") }
            },
            button = button,
        )
    }
}
