package com.aure.clustertune.root.host

import android.os.Parcel
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aure.clustertune.root.PrivilegedExecutionResolver
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise both production sides of the wire without launching a root host or touching sysfs. */
@RunWith(AndroidJUnit4::class)
class HostProfileControlsWireTest {
    private val caps = HostCapabilities(listOf(CpuDomain("policy7", "/cpu/min", "/cpu/max", "/cpu/current",
        listOf(300), listOf(300,600,900),900,900,300, governorPath = "/cpu/governor",
        availableGovernors = listOf("walt","performance"))), GpuDomain("gpu", "/gpu/min", "/gpu/max", "/gpu/current",
        listOf(300,600,900),900,900,300, governorPath = "/gpu/governor", availableGovernors = listOf("simple_ondemand","performance")))

    private fun <T> fixture(block: (ClusterTuneHostClient, Any) -> T): T {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = ClusterTuneHostClient(context, PrivilegedExecutionResolver.default(context))
        val type = Class.forName("com.aure.clustertune.root.host.ClusterTuneHostEntry\$HostBinder")
        val binder = type.getDeclaredConstructor(String::class.java, Int::class.javaPrimitiveType,
            Long::class.javaPrimitiveType, String::class.java).apply { isAccessible = true }
            .newInstance("wire-test", Process.myUid(), 1L, "test")
        try { return block(client, binder) } finally {
            (type.getDeclaredField("maintenance").apply { isAccessible = true }.get(binder) as HostDeadlineTask).close()
        }
    }

    private fun invoke(target: Any, method: String, types: Array<Class<*>>, vararg args: Any?): Any? =
        target.javaClass.getDeclaredMethod(method, *types).apply { isAccessible = true }.invoke(target, *args)

    @Test fun optionalCapabilitiesRoundTrip() = fixture { client, binder ->
        val p = Parcel.obtain()
        try {
            invoke(binder,"writeCapabilitiesPayload",arrayOf(Parcel::class.java, HostCapabilities::class.java),p,caps)
            p.setDataPosition(0)
            val decoded = invoke(client,"readCapabilitiesPayload",arrayOf(Parcel::class.java),p) as HostCapabilities
            assertEquals(caps.cpus.single().governorPath, decoded.cpus.single().governorPath)
            assertEquals(caps.cpus.single().availableGovernors, decoded.cpus.single().availableGovernors)
            assertEquals(caps.gpu, decoded.gpu)
            assertEquals(0,p.dataAvail())
        } finally { p.recycle() }
    }

    @Test fun customMinimumsAndGovernorsRoundTrip() = fixture { client, binder ->
        val request = ApplyRequest(listOf(900),600,false,listOf("policy7"),"gpu","/gpu/max",
            cpuMin = listOf(600),cpuGovernors = listOf("performance"),gpuGovernor = "simple_ondemand")
        val p = Parcel.obtain()
        try {
            invoke(client,"writeApplyRequest",arrayOf(Parcel::class.java,ApplyRequest::class.java),p,request)
            p.setDataPosition(0)
            val decoded = invoke(binder,"readApplyRequest",arrayOf(Parcel::class.java,HostCapabilities::class.java),p,caps) as ApplyRequest
            assertEquals(request,decoded)
            assertEquals(0,p.dataAvail())
        } finally { p.recycle() }
    }

    @Test fun legacyRequestsRetainUnspecifiedControls() = fixture { client, binder ->
        val request = ApplyRequest(listOf(600),null,false,listOf("policy7"))
        val p = Parcel.obtain()
        try {
            invoke(client,"writeApplyRequest",arrayOf(Parcel::class.java,ApplyRequest::class.java),p,request)
            p.setDataPosition(0)
            val decoded = invoke(binder,"readApplyRequest",arrayOf(Parcel::class.java,HostCapabilities::class.java),p,caps) as ApplyRequest
            assertTrue(decoded.cpuMin.all { it == null })
            assertTrue(decoded.cpuGovernors.all { it == null })
            assertNull(decoded.gpuGovernor)
            assertEquals(0,p.dataAvail())
        } finally { p.recycle() }
    }

    @Test fun hardwareSnapshotIncludesLiveGovernors() = fixture { client, binder ->
        val state = HostState(listOf(900),listOf(600),listOf(700),600,300,400,listOf("performance"),"simple_ondemand")
        val p = Parcel.obtain()
        try {
            invoke(binder,"writeHostStateValue",arrayOf(Parcel::class.java,HostState::class.java),p,state)
            p.setDataPosition(0)
            assertEquals(state,invoke(client,"readStatePayload",arrayOf(Parcel::class.java),p))
            assertEquals(0,p.dataAvail())
        } finally { p.recycle() }
    }
}
