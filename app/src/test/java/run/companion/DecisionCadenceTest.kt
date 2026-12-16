package run.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class DecisionCadenceTest {
    @Test fun outageAndRecovery(){
        val cadence=DecisionCadence()
        for(expected in listOf(3000L,6000L,12000L,24000L,48000L,60000L,60000L)){
            assertEquals(expected,cadence.delayMillis(3))
            cadence.failed()
        }
        repeat(100){cadence.failed()}
        assertEquals(60000L,cadence.delayMillis(1))
        cadence.succeeded()
        assertEquals(3000L,cadence.delayMillis(3))
        assertEquals(7000L,cadence.delayMillis(7))
    }
}
