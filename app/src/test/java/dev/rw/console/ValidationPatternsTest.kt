package dev.rw.console

import org.junit.Assert.*
import org.junit.Test

class ValidationPatternsTest {
    @Test fun preservesUuidShapeAndAsciiHexCase() {
        for(value in listOf("00000000-0000-4000-8000-000000000001","ABCDEF01-aBcD-ffff-0000-ABCDEF012345"))
            assertTrue(uuidPattern.matches(value))
        for(value in listOf("abcdef01-abcd-ffff-0000-abcdef01234","abcdef01-abcd-ffff-0000-abcdef01234g",
            "xabcdef01-abcd-ffff-0000-abcdef012345","abcdef01-abcd-ffff-0000-abcdef012345\n",
            "abcdef01-abcd-ffff-0000-abcdef０12345","abcdef01abcdffff0000abcdef012345"))
            assertFalse(uuidPattern.matches(value))
    }
    @Test fun preservesJobIdAndColorBounds() {
        for(value in listOf("A","0_-a","z".repeat(128)))assertTrue(jobIdPattern.matches(value))
        for(value in listOf("","z".repeat(129),"../job","a/b","a b","a.b","abc\n","Ａ"))assertFalse(jobIdPattern.matches(value))
        // Preserve the existing inclusive 3..8 hexadecimal digits contract.
        for(length in 3..8)assertTrue(hexColorPattern.matches("#"+"aF".repeat(4).take(length)))
        for(value in listOf("#ab","#ABCDEFABC","#12g","abc","#abc\n"))assertFalse(hexColorPattern.matches(value))
    }
}
