package com.wutinspector.app
import org.junit.Test
import org.junit.Assert.*
class RootCapabilityTest{
    @Test fun selinuxClassificationDoesNotExportRawOutput(){
        assertEquals(RootCapability.Selinux.ENFORCING,RootCapability.selinux("Enforcing\n"))
        assertEquals(RootCapability.Selinux.UNKNOWN,RootCapability.selinux("unexpected data"))
        val value=RootCapability.Observation(RootCapability.Result.DENIED_OR_UNAVAILABLE,RootCapability.Selinux.UNKNOWN)
        assertEquals("denied_or_unavailable",value.json().getString("status"))
        assertEquals("unknown",value.json().getString("selinuxMode"))
    }
    @Test fun recognizesOnlyExactUid(){
        assertEquals(RootCapability.Result.GRANTED,RootCapability.classify(0,"0\n"))
        assertEquals(RootCapability.Result.NOT_ROOT,RootCapability.classify(0,"10000"))
        assertEquals(RootCapability.Result.DENIED_OR_UNAVAILABLE,RootCapability.classify(1,"0"))
        assertEquals(RootCapability.Result.DENIED_OR_UNAVAILABLE,RootCapability.classify(0,"uid=0 other output"))
    }
}
