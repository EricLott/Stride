package run.companion

import org.junit.Assert.*
import org.junit.Test

class SplitsTest{
    @Test fun eachCrossingUsesItsOwnActiveInterval(){
        val splits=Splits()
        assertNull(splits.crossing(980.0,990.0,315000,319000))
        assertEquals("Kilometer 1. Split time 5 minutes 21 seconds.",splits.crossing(990.0,1010.0,319000,323000))
        assertNull(splits.crossing(1010.0,1020.0,323000,325000))
        assertEquals("Kilometer 2. Split time 5 minutes 1 second.",splits.crossing(1990.0,2010.0,620000,624000))
    }
}
