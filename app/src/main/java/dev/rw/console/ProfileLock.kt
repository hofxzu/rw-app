package dev.rw.console

/** Local identity only. No server session or credential is stored in this state. */
class ProfileLock {
    private var auto=true
    private var action:(()->Unit)?=null
    private var granted=false
    private var leftAt:Long?=null
    val awaiting get()=action!=null
    val mayPrompt get()=auto && !awaiting && !granted
    val away get()=leftAt!=null

    fun begin(after:()->Unit):Boolean {
        if(awaiting || granted)return false
        auto=false
        action=after
        return true
    }
    fun cancel() { action=null }
    fun approve() {
        val after=action ?: return
        action=null
        granted=true
        after()
    }
    fun reset(promptOnReturn:Boolean=false) {
        action=null
        leftAt=null
        granted=false
        auto=promptOnReturn
    }
    fun background(now:Long) {
        if(granted && leftAt==null)leftAt=now
    }
    fun expired(now:Long):Boolean {
        val since=leftAt ?: return false
        return now-since !in 0L until GRACE
    }
    // A read must not resume a session or extend its original deadline.
    internal fun allowsBackgroundRead(now:Long,sameEnrollment:Boolean)=
        granted && away && sameEnrollment && !expired(now)
    fun resume(now:Long,sameEnrollment:Boolean):Boolean {
        if(!granted || !sameEnrollment || expired(now)) {
            reset(true)
            return false
        }
        leftAt=null
        return true
    }
    companion object { const val GRACE=300_000L }
}
