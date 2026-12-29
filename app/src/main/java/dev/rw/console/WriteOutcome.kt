package dev.rw.console

/**
 * Only a conservative pending flag is persisted, never a request, identity, or credential.
 * Commit before dispatch; a new process treats any surviving flag as an unknown outcome.
 * A ticket prevents late cancellation of an obsolete turn from clearing another operation.
 */
internal class WriteOutcome(initialUnknown:Boolean,private val persist:(Boolean)->Boolean) {
    var unknown=initialUnknown
        private set
    private var active:Any?=null

    private fun store(value:Boolean)=runCatching {persist(value)}.getOrDefault(false)

    fun begin():Any {
        if(unknown)throw Problem(Fault.UNKNOWN_WRITE)
        check(active==null)
        if(!store(true))throw Problem(Fault.STORAGE)
        return Any().also {active=it}
    }
    fun finish(ticket:Any,known:Boolean) {
        if(active!==ticket)return
        active=null
        // A failed clear is conservative: never claim that a durable pending
        // flag was removed when storage did not confirm the change.
        unknown=!known || !store(false)
    }
    fun interrupt() {active?.let {finish(it,false)}}
    fun acknowledge():Boolean {
        if(active!=null)return false
        if(!unknown)return true
        if(!store(false))return false
        unknown=false
        return true
    }
}

/** Explicit server refusal (or TLS/session preflight refusal) means no accepted request. */
internal fun knownWriteFailure(fault:Fault)=fault in setOf(Fault.UNAUTHORIZED,Fault.ADMIN_RESTRICTED,
    Fault.SESSION_EXPIRED,Fault.FORBIDDEN,Fault.VALIDATION,Fault.RATE_LIMIT,Fault.MISSING,Fault.CERTIFICATE)
