package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {
    @Test
    fun australianInternationalAndNationalFormsMatch() {
        val international = "+61 400 000 001"
        val national = "0400 000 001"
        assertEquals(listOf("+61400000001", "0400000001"), PhoneNumbers.lookupVariants(international))
        assertEquals(listOf("0400000001", "+61400000001"), PhoneNumbers.lookupVariants(national))
        assertTrue(PhoneNumbers.sameNumber(international, national))
        assertTrue(PhoneNumbers.matchesSaved(international, national))
        assertTrue(PhoneNumbers.matchesSaved(national, international))
    }

    @Test
    fun savedContactSearchKeepsUsefulPartialDigits() {
        assertTrue(PhoneNumbers.matchesSaved("+61 400 000 001", "400 000"))
        assertTrue(PhoneNumbers.matchesSaved("0400 000 001", "400 000"))
        assertFalse(PhoneNumbers.matchesSaved("+61 400 000 001", "400 000 002"))
    }

    @Test
    fun invalidPhonesAreNotNormalised() {
        assertNull(PhoneNumbers.normalise("123"))
        assertNull(PhoneNumbers.normalise("not a phone"))
        assertTrue(PhoneNumbers.lookupVariants("123").isEmpty())
    }
}
