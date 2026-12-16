package run.companion

import kotlin.math.*

private const val EARTH_METERS = 6_371_008.8
private fun radians(degrees:Double) = degrees * PI / 180
private fun longitudeDelta(lon:Double, origin:Double) = (lon - origin + 540) % 360 - 180

internal data class MapPoint(val east:Double, val north:Double)

internal data class SegmentChase(val startedAt:Long=-1,val lastAt:Long=0,val index:Int=0,val finished:Boolean=false) {
    fun advance(track:List<LocalTrackPoint>,lat:Double,lon:Double,ms:Long):SegmentChase{
        if(track.size<2 || finished)return this
        fun distance(point:LocalTrackPoint):Double{
            val delta=projectPoint(lat,lon,point)
            return hypot(delta.east,delta.north)
        }
        if(startedAt<0)return if(distance(track.first())<=20.0)SegmentChase(ms,ms) else this
        if(ms<lastAt || ms-lastAt>20_000L)return SegmentChase()
        val reach=25.0+(ms-lastAt)*.012
        var traveled=0.0
        var best=index
        var nearest=distance(track[index])
        for(next in index+1..track.lastIndex){
            val previous=track[next-1]
            val p=track[next]
            val delta=projectPoint(p.latitude,p.longitude,previous)
            traveled+=hypot(delta.east,delta.north)
            if(traveled>reach || p.segment!=previous.segment)break
            val candidate=distance(p)
            if(candidate<nearest){nearest=candidate;best=next}
        }
        if(nearest>45.0)return SegmentChase()
        return copy(lastAt=ms,index=best,finished=best==track.lastIndex && nearest<=15.0)
    }
}
internal fun projectPoint(latitude:Double, longitude:Double, origin:LocalTrackPoint):MapPoint {
    val east=EARTH_METERS*radians(longitudeDelta(longitude,origin.longitude))*cos(radians(origin.latitude))
    return MapPoint(east, EARTH_METERS*radians(latitude-origin.latitude))
}

/** Distance to a measured line segment in the local tangent plane. Missing track sections stay separate. */
internal fun routeDistanceMeters(track:List<LocalTrackPoint>, latitude:Double, longitude:Double):Double? {
    if(track.isEmpty())return null
    val origin=track.first()
    val here=projectPoint(latitude,longitude,origin)
    var closest=Double.POSITIVE_INFINITY
    var previous:MapPoint?=null
    var lastSection:Int?=null
    for(fix in track){
        val next=projectPoint(fix.latitude,fix.longitude,origin)
        val start=previous
        var dx=here.east-next.east
        var dy=here.north-next.north
        if(start!=null && lastSection==fix.segment){
            val x=next.east-start.east
            val y=next.north-start.north
            val length2=x*x+y*y
            if(length2>0){
                val along=(((here.east-start.east)*x+(here.north-start.north)*y)/length2).coerceIn(0.0,1.0)
                dx=here.east-start.east-along*x
                dy=here.north-start.north-along*y
            }
        }
        closest=min(closest,dx*dx+dy*dy)
        previous=next
        lastSection=fix.segment
    }
    return sqrt(closest)
}

/** Ordered samples keep out-and-back runs distinct from a one-way or reversed course. */
internal fun similarRoute(a:List<LocalTrackPoint>, b:List<LocalTrackPoint>):Boolean {
    if(a.size<3 || b.size<3)return false
    fun samples(track:List<LocalTrackPoint>):List<MapPoint>{
        val anchor=a.first()
        val points=track.map{projectPoint(it.latitude,it.longitude,anchor)}
        val distances=DoubleArray(points.size)
        for(i in 1 until points.size){
            if(track[i].segment!=track[i-1].segment)return emptyList()
            distances[i]=distances[i-1]+hypot(points[i].east-points[i-1].east,points[i].north-points[i-1].north)
        }
        if(distances.last()<200)return emptyList()
        var index=1
        return (0..20).map{part->
            val target=distances.last()*part/20.0
            while(index<points.lastIndex && distances[index]<target)index++
            val unit=(target-distances[index-1])/(distances[index]-distances[index-1]).coerceAtLeast(.0001)
            MapPoint(points[index-1].east+unit*(points[index].east-points[index-1].east),
                points[index-1].north+unit*(points[index].north-points[index-1].north))
        }
    }
    val first=samples(a)
    val second=samples(b)
    if(first.isEmpty() || second.isEmpty())return false
    return first.zip(second).all{(x,y)->hypot(x.east-y.east,x.north-y.north)<=45.0}
}

internal fun elevationGainMeters(track:List<LocalTrackPoint>):Int? {
    var baseline:Double?=null
    var segment:Int?=null
    var total=0.0
    var validPairs=0
    for(point in track){
        val alt=point.altitude
        val from=baseline
        if(segment!=point.segment || alt==null || from==null)baseline=alt
        else {
            validPairs++
            if(abs(alt-from)>=5.0){
                total+=max(0.0,alt-from)
                baseline=alt
            }
        }
        segment=point.segment
    }
    return if(validPairs==0)null else total.roundToInt()
}

internal data class GradePace(val ms:Long,val equivalentMeters:Double,val measuredMeters:Double)

/** Minetti et al., J Appl Physiol 93 (2002), running energy cost relative to level ground.
 * Use altitude only across continuous blocks of at least 200 m to reduce GPS noise. */
internal fun flatEquivalentPace(track:List<LocalTrackPoint>):GradePace?{
    var first:LocalTrackPoint?=null
    var previous:LocalTrackPoint?=null
    var distance=0.0
    var equivalent=0.0
    var measured=0.0
    var elapsed=0L
    for(point in track){
        val last=previous
        previous=point
        val height=point.altitude
        if(height==null || last==null || last.altitude==null || last.segment!=point.segment ||
            point.activeMs-last.activeMs !in 1L..20_000L){
            first=point.takeIf{height!=null}
            distance=0.0
            continue
        }
        val start=first ?: last
        val delta=projectPoint(point.latitude,point.longitude,last)
        distance+=hypot(delta.east,delta.north)
        if(distance<200)continue
        val grade=(height-(start.altitude ?: height))/distance
        if(abs(grade)<=.30){
            val cost=(((((155.4*grade-30.4)*grade-43.3)*grade+46.3)*grade+19.5)*grade+3.6)
            equivalent+=distance*cost/3.6
            measured+=distance
            elapsed+=point.activeMs-start.activeMs
        }
        first=point
        distance=0.0
    }
    return if(measured>0 && elapsed>0)GradePace(elapsed,equivalent,measured) else null
}
