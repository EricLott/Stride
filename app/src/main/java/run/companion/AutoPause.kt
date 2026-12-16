package run.companion

import android.location.Location

/** Only fresh, closely spaced fixes count toward either transition. All coordinates are ephemeral. */
internal class AutoPause {
    private var anchor:Location?=null
    private var previous:Location?=null
    private var movingSince:Location?=null

    fun reset(){
        anchor=null;previous=null;movingSince=null
    }
    private fun anchorAt(fix:Location){
        anchor=Location(fix)
        previous=anchor
        movingSince=null
    }

    fun shouldChange(fix:Location,isAutoPaused:Boolean):Boolean {
        if(!fix.hasAccuracy() || fix.accuracy !in 0f..10f){reset();return false}
        val last=previous
        val origin=anchor
        if(last==null || origin==null){anchorAt(fix);return false}
        val interval=(fix.elapsedRealtimeNanos-last.elapsedRealtimeNanos)/1e9
        if(interval<=0)return false
        if(interval>6 || last.distanceTo(fix)>12*interval){anchorAt(fix);return false}
        previous=Location(fix)
        val distance=origin.distanceTo(fix)
        val goodSpeed=fix.speed.takeIf{fix.hasSpeed() && fix.hasSpeedAccuracy() &&
            fix.speedAccuracyMetersPerSecond in 0f..0.5f && it.isFinite() && it>=0}
        if(!isAutoPaused){
            if(distance>3f || (goodSpeed!=null && goodSpeed>0.35f)){anchorAt(fix);return false}
            if(fix.elapsedRealtimeNanos-origin.elapsedRealtimeNanos<30_000_000_000L)return false
            anchorAt(fix)
            return true
        }
        // The second fix must confirm travel away from the stopped position. A single offset
        // followed by static fixes (typical GPS jitter) must not resume the clock.
        if(distance<maxOf(5f,fix.accuracy)){movingSince=null;return false}
        val candidate=movingSince
        if(candidate==null){movingSince=Location(fix);return false}
        if(fix.elapsedRealtimeNanos-candidate.elapsedRealtimeNanos<2_000_000_000L ||
            distance<origin.distanceTo(candidate)+1f)return false
        anchorAt(fix)
        return true
    }
}
