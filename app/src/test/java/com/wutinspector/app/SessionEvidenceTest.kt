package com.wutinspector.app
import org.junit.Test
import org.junit.Assert.*
class SessionEvidenceTest {
    private fun timeline(target:String,count:Int):String{
        var t=1000L;val rows=mutableListOf<SessionEvent>()
        val engine=SessionEngine(target,{t},{t},rows::add)
        repeat(count){t+=100;engine.mark(SessionMarker.ACTION)}
        t+=100;engine.memory(1000,500,false);t+=100;engine.stop()
        return rows.joinToString("\n"){it.json().toString()}
    }
    @Test fun comparisonCountsObservedEventsAndDoesNotClaimCausality(){
        val target="com.fixture.app"
        val a=SessionEvidence.parse(timeline(target,1),target)
        val b=SessionEvidence.parse(timeline(target,3),target)
        val result=SessionEvidence.compare(a,b)
        assertEquals(2,result.getInt("markerCountDelta"))
        assertTrue(result.getString("limitation").contains("do not establish causality"))
        assertThrows(IllegalArgumentException::class.java){SessionEvidence.compare(a,a)}
        assertThrows(IllegalArgumentException::class.java){SessionEvidence.parse(timeline("com.other.app",1),target)}
    }
}
