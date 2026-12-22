package au.com.whiterabbit.secretsquirrels.contacts

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
/** Phone normalisation and lookup variants matching the directory server policy. */
object PhoneNumbers {
    private val ALLOWED = Regex("^[0-9+\\s().-]+$")

    /** Directory-server normalisation: optional leading plus plus up to 15 digits. */
    fun normalise(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || !ALLOWED.matches(value)) return null
        val digits = value.filter { it.isDigit() }
        if (digits.length !in 7..15) return null
        return (if (value.startsWith("+")) "+" else "") + digits
    }

    /**
     * Equivalent lookup forms for a phone number. Australian international and national
     * forms (+61 400 000 001 and 0400 000 001) map to the same candidate set so either
     * form finds a profile registered with the other.
     */
    fun lookupVariants(raw: String): List<String> {
        val base = normalise(raw) ?: return emptyList()
        val out = LinkedHashSet<String>()
        out.add(base)
        val digits = base.filter { it.isDigit() }
        if (base.startsWith("+61") && digits.length == 11) {
            out.add("0" + digits.substring(2))
        } else if (base.startsWith("0") && digits.length == 10) {
            out.add("+61" + digits.substring(1))
        }
        return out.toList()
    }

    fun sameNumber(first: String, second: String): Boolean {
        val a = lookupVariants(first)
        val b = lookupVariants(second)
        if (a.isEmpty() || b.isEmpty()) return false
        return a.any { it in b }
    }

    /** Saved-contact search: exact equivalent number or a digit substring of a variant. */
    fun matchesSaved(phone: String, query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false
        if (sameNumber(phone, trimmed)) return true
        val qDigits = trimmed.filter { it.isDigit() }
        if (qDigits.length < 3) return false
        val variants = lookupVariants(phone).ifEmpty { listOf(phone) }
        return variants.any { variant ->
            variant.filter { it.isDigit() }.contains(qDigits)
        }
    }

    /** Normalised digits for display-independent comparisons. */
    fun digits(raw: String): String = raw.filter { it.isDigit() }
}
