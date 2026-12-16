package run.companion

import org.junit.Assert.*
import org.junit.Test

class ConnectionTest {
    private val token="k".repeat(32)
    @Test fun validBaseAddressAndOfflineMode(){
        assertNull(connectionError(" https://example.org:8443/stride/ ",token," 3 "))
        assertNull(connectionError("","","60"))
    }
    @Test fun malformedSettingsAreRejected(){
        for(address in listOf("https://","http://example.org","https://u@example.org","https://example.org?q=1","https://example.org:99999"))
            assertNotNull(connectionError(address,token,"3"))
        for(interval in listOf("","0","61","2.5"))assertNotNull(connectionError("","",interval))
        assertNotNull(connectionError("https://example.org",token+"\ninjected","3"))
    }
}
