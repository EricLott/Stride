package run.companion

import androidx.room.withTransaction

internal data class TrackerBatch(val segments:List<RunSegment>,val points:List<LocalTrackPoint>)

/** At one fix per second the service can buffer 30 minutes of a storage outage. */
internal class PendingRunDetails(private val limit:Int=1800) {
    private val segments=mutableListOf<RunSegment>()
    private val points=mutableListOf<LocalTrackPoint>()
    private var missing=false
    private var gap=0

    fun add(segment:RunSegment?,point:LocalTrackPoint?):Boolean {
        if(segment==null && point==null)return true
        if((segment!=null && segments.size>=limit) || (point!=null && points.size>=limit)){
            if(!missing){gap++;missing=true}
            return false
        }
        missing=false
        if(segment!=null)segments.add(segment.copy(section=segment.section+gap,coverage=segment.coverage+gap))
        if(point!=null)points.add(point.copy(segment=point.segment+gap))
        return true
    }
    fun batch(throughMs:Long)=TrackerBatch(segments.takeWhile{it.endMs<=throughMs},points.takeWhile{it.activeMs<=throughMs})
    fun committed(batch:TrackerBatch){
        segments.removeAll(batch.segments.toSet())
        points.removeAll(batch.points.toSet())
    }
    fun discardLocations(){points.clear()}
}

private class TrackRevoked:RuntimeException()

internal suspend fun Data.writeTrackerBatch(workout:Workout,finished:Boolean,batch:TrackerBatch,trackAllowed:()->Boolean){
    val store=store()
    suspend fun write(includeTrack:Boolean):Unit=withTransaction {
        if(finished)store.save(workout) else store.checkpoint(workout)
        if(batch.segments.isNotEmpty())store.saveSegments(batch.segments)
        if(includeTrack){
            for(point in batch.points){
                if(!trackAllowed())throw TrackRevoked()
                store.saveTrackPoint(point)
            }
            if(!trackAllowed())throw TrackRevoked()
        }
    }
    try{write(batch.points.isNotEmpty() && trackAllowed())}
    catch(_:TrackRevoked){write(false)}
}
