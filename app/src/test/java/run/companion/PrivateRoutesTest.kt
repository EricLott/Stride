package run.companion

import org.junit.Assert.*
import org.junit.Test

class PrivateRoutesTest {
    private fun p(lon:Double, lat:Double=0.0, section:Int=1, alt:Double?=null)=
        LocalTrackPoint(1,0,section,lat,lon,alt)

    @Test fun distanceFollowsLineButNeverJumpsAcrossPause() {
        val start=p(0.0)
        val end=p(.01)
        assertEquals(0.0, routeDistanceMeters(listOf(start,end),0.0,.005)!!,.1)
        assertTrue(routeDistanceMeters(listOf(start,end.copy(segment=2)),0.0,.005)!!>550)
        assertNull(routeDistanceMeters(emptyList(),0.0,0.0))
    }

    @Test fun suggestsCompletedRoutesThatFitTheBudgetFirst(){
        val route=Workout(1,29*60_000,5000.0,"Finished")
        val history=listOf(route,route.copy(id=2,ms=31*60_000),route.copy(id=3,manual=true),route.copy(id=4,ms=20*60_000))
        assertEquals(listOf(1L,4L,2L),suggestedRoutes(history,30).map{it.id})
    }

    @Test fun localProjectionWrapsDateline() {
        val xy=projectPoint(0.0,-179.999,p(179.999))
        assertEquals(222.4,xy.east,1.0)
    }

    @Test fun liveComparisonNeedsTheStartAndOrderedProgress(){
        val track=(0..10).map{p(it*.0001).copy(activeMs=it*3000L)}
        assertEquals(-1L,SegmentChase().advance(track,0.0,.001,1000).startedAt)
        var chase=SegmentChase().advance(track,0.0,0.0,1000)
        assertFalse(chase.finished)
        assertEquals(-1L,chase.advance(track,0.0,.001,2000).startedAt)
        for(i in 1..10)chase=chase.advance(track,0.0,i*.0001,1000+i*3000L)
        assertTrue(chase.finished)
        assertEquals(30_000L,chase.lastAt-chase.startedAt)
    }

    @Test fun matchesGeometryAcrossSamplingRatesButRejectsReversalAndGaps() {
        val route=listOf(p(0.0),p(.002),p(.005))
        assertTrue(similarRoute(route,listOf(p(0.0),p(.001),p(.003),p(.005))))
        assertFalse(similarRoute(route, route.reversed()))
        assertFalse(similarRoute(route,listOf(p(0.0),p(.002,.002),p(.005))))
        assertFalse(similarRoute(route,listOf(p(0.0),p(.002,section=2),p(.005,section=2))))
    }

    @Test fun ascentIgnoresNoiseAndStopsAcrossMissingHeightsAndPauses() {
        val track=listOf(p(0.0,alt=100.0),p(.001,alt=103.0),p(.002,alt=107.0),
            p(.003,alt=null),p(.004,alt=160.0),p(.005,section=2,alt=210.0))
        assertEquals(7,elevationGainMeters(track))
        assertNull(elevationGainMeters(listOf(p(0.0),p(.001))))
    }

    @Test fun gradeAdjustmentUsesOnlyMeasuredElevationBlocks(){
        val flat=(0..50).map{i->p(i*.0001,alt=12.0).copy(activeMs=i*5000L)}
        val level=flatEquivalentPace(flat)!!
        assertEquals(level.measuredMeters,level.equivalentMeters,.01)
        val uphill=flatEquivalentPace(flat.mapIndexed{i,point->point.copy(altitude=12.0+i)})!!
        assertTrue(uphill.equivalentMeters>level.equivalentMeters)
        assertNull(flatEquivalentPace(flat.map{it.copy(altitude=null)}))
    }
}
