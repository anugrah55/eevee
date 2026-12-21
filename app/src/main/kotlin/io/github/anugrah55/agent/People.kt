package io.github.anugrah55.agent

import android.Manifest
import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import org.json.JSONObject

data class Person(val name: String, val number: String, val kind: String = "")

sealed interface Lookup {
    data class Found(val person: Person) : Lookup
    data class Several(val people: List<Person>) : Lookup
    data object NotFound : Lookup
    data object NoPermission : Lookup
}

/** Finds a contact on the phone. Contacts are never sent to a provider. */
class People(private val context: Context) {
    private val picks get() = runCatching { JSONObject(context.store.secret(PICKS)) }.getOrDefault(JSONObject())

    /** Remembers which person the owner means by [who]. */
    fun remember(who: String, person: Person) = context.store.putSecret(PICKS, picks.put(who.lowercase().trim(), international(person.number)).toString())

    /** Numbers WhatsApp has said it does not know. */
    fun notOnWhatsApp(): Set<String> = context.store.secret(NO_WHATSAPP).split(' ').filter { it.isNotBlank() }.toSet()

    fun addNotOnWhatsApp(person: Person) = context.store.putSecret(NO_WHATSAPP, (notOnWhatsApp() + international(person.number)).joinToString(" "))

    /** [without] holds numbers that will not do. */
    fun find(wanted: String, without: Set<String> = emptySet()): Lookup {
        val typed = wanted.filter { it.isDigit() || it == '+' }
        if (typed.count(Char::isDigit) >= 7 && wanted.none(Char::isLetter)) return Lookup.Found(Person(wanted, typed))
        if (!context.has(Manifest.permission.READ_CONTACTS)) return Lookup.NoPermission
        val all = ArrayList<Pair<Int, Person>>()
        context.contentResolver.query(
            Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NORMALIZED_NUMBER, Phone.NUMBER, Phone.IS_SUPER_PRIMARY, Phone.TYPE, Phone.LABEL), null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val score = Match.score(wanted, name)
                val number = c.getString(1) ?: c.getString(2) ?: continue
                if (score > 0 && (without.isEmpty() || international(number) !in without)) all += (score * 10 + c.getInt(3)) to Person(name, number, Phone.getTypeLabel(context.resources, c.getInt(4), c.getString(5)).toString().lowercase())
            }
        }
        val found = pick(all, ::international)
        val before = picks.optString(wanted.lowercase().trim())
        return (found as? Lookup.Several)?.people?.firstOrNull { international(it.number) == before }?.let(Lookup::Found) ?: found
    }

    /** The number with its country code, as WhatsApp links need. */
    fun international(number: String): String {
        val phone = context.getSystemService(TelephonyManager::class.java)
        val country = phone.simCountryIso.ifBlank { phone.networkCountryIso }.uppercase()
        return PhoneNumberUtils.formatNumberToE164(number, country) ?: number.filter { it.isDigit() || it == '+' }
    }

    companion object {
        const val PICKS = "people"
        const val NO_WHATSAPP = "noWhatsApp"

        /** Only a clear winner counts. Anything close is left for the owner to choose. */
        fun pick(scored: List<Pair<Int, Person>>, key: (String) -> String): Lookup {
            val unique = scored.sortedByDescending { it.first }.distinctBy { it.second.name to key(it.second.number) }
            val best = unique.firstOrNull() ?: return Lookup.NotFound
            val close = unique.filter { best.first - it.first < 30 }.distinctBy { key(it.second.number) }
            return if (close.size == 1) Lookup.Found(best.second) else Lookup.Several(close.map { it.second }.take(5))
        }
    }
}
