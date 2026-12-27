package com.wutinspector.app

import org.junit.Assert.*
import org.junit.Test

class UsageObservationEvidenceTest {
    @Test fun lifecycleSelectionUsesExactTargetAndWindowWithoutExtraFields(){
        val selected=LifecycleSelection("com.example.owned",1000,2000)
        selected.accept("com.example.owned.other",ObservedLifecycleType.ACTIVITY_RESUMED,1300)
        selected.accept("com.example.owned",ObservedLifecycleType.ACTIVITY_RESUMED,999)
        selected.accept("com.example.owned",ObservedLifecycleType.ACTIVITY_PAUSED,2000)
        selected.accept("com.example.owned",null,1450)
        selected.accept("com.example.owned",ObservedLifecycleType.ACTIVITY_RESUMED,1100)
        selected.accept("com.example.owned",ObservedLifecycleType.ACTIVITY_PAUSED,1900)
        assertEquals(2,selected.events.size)
        val j=LifecycleObservation("com.example.owned",1000,2000,"observed","matching_os_events_returned",selected.events).toJson()
        val events=j.getJSONArray("events")
        assertEquals("activity_resumed",events.getJSONObject(0).getString("type"))
        assertEquals("activity_paused",events.getJSONObject(1).getString("type"))
        assertEquals(3,events.getJSONObject(0).length())
        assertFalse(j.toString().contains("com.example.owned.other"))
        assertFalse(events.toString().contains("class"))
    }

    @Test fun lifecycleSelectionCannotExceedCap(){
        val selected=LifecycleSelection("com.example.owned",1000,2000)
        repeat(UsageObservationBounds.MAX_LIFECYCLE_EVENTS+1){
            selected.accept("com.example.owned",ObservedLifecycleType.ACTIVITY_PAUSED,1000L+it)
        }
        assertEquals(UsageObservationBounds.MAX_LIFECYCLE_EVENTS,selected.events.size)
        assertTrue(selected.truncated)
    }

    @Test fun emptyNetworkBucketsStayUnknownNotZero(){
        val blank=UidBucketAccumulator(1000,2000).observation("wifi").toJson()
        assertEquals("unavailable",blank.getString("status"))
        assertTrue(blank.isNull("rxBytes"))
        assertTrue(blank.isNull("txBytes"))
        assertEquals(0,blank.getInt("bucketCount"))
    }

    @Test fun completeObservedBucketsHaveExactArithmeticNotExtrapolated(){
        val sum=UidBucketAccumulator(1000,2000)
        sum.add(1200,1300,22,9)
        sum.add(1300,1500,11,6)
        val j=sum.observation("wifi").toJson()
        assertEquals("observed",j.getString("status"))
        assertEquals(33L,j.getLong("rxBytes"))
        assertEquals(15L,j.getLong("txBytes"))
        assertEquals(1200L,j.getLong("firstBucketStartWallMs"))
        assertEquals(1500L,j.getLong("lastBucketEndWallMs"))
        val network=UidNetworkObservation("com.example.owned",1000,2000,"partial","uid_buckets_are_not_exact_session_traffic",
            listOf(sum.observation("wifi"),UidBucketAccumulator(1000,2000).observation("mobile"))).toJson()
        assertEquals("unknown_shared_uid_or_uid_reuse",network.getString("targetAttribution"))
        assertTrue(network.getJSONArray("transports").getJSONObject(1).isNull("rxBytes"))
    }

    @Test fun outOfWindowAndOverlapDoNotClaimBytes(){
        val out=UidBucketAccumulator(1000,2000)
        out.add(999,1300,40,40)
        assertTrue(out.observation("wifi").toJson().isNull("rxBytes"))
        val overlap=UidBucketAccumulator(1000,2000)
        overlap.add(1100,1500,20,30)
        overlap.add(1499,1600,1,1)
        assertTrue(overlap.observation("wifi").toJson().isNull("txBytes"))
    }

    @Test fun boundedWindowAndTargetValidated(){
        assertTrue(UsageObservationBounds.validTarget("com.example.owned"))
        assertFalse(UsageObservationBounds.validTarget("com.example.owned;bad"))
        assertFalse(UsageObservationBounds.validTarget("com.example.owned\n"))
        assertTrue(UsageObservationBounds.validWindow(1000,1000+UsageObservationBounds.MAX_WINDOW_MS))
        assertFalse(UsageObservationBounds.validWindow(1000,1001+UsageObservationBounds.MAX_WINDOW_MS))
        assertFalse(UsageObservationBounds.validWindow(1000,1000))
    }
}
