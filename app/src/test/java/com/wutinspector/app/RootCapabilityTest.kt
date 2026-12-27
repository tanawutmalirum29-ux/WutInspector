package com.wutinspector.app
import org.junit.Test
import org.junit.Assert.*
class RootCapabilityTest{
    @Test fun recognizesOnlyExactUid(){
        assertEquals(RootCapability.Result.GRANTED,RootCapability.classify(0,"0\n"))
        assertEquals(RootCapability.Result.NOT_ROOT,RootCapability.classify(0,"10000"))
        assertEquals(RootCapability.Result.DENIED_OR_UNAVAILABLE,RootCapability.classify(1,"0"))
        assertEquals(RootCapability.Result.DENIED_OR_UNAVAILABLE,RootCapability.classify(0,"uid=0 other output"))
    }
}
