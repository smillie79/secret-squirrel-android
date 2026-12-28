package au.com.whiterabbit.secretsquirrels.transport.secure.carry

/**
 * A way for two nearby phones to reach each other. Any link that can find another phone and
 * give it a stream each way fits here: it calls [CarrySession.run] once per connection.
 */
interface CarryLink {
    val name: String
    fun start()

    /** Called now and then so a link can renew anything the system lets lapse. */
    fun refresh()
    fun stop()
}
