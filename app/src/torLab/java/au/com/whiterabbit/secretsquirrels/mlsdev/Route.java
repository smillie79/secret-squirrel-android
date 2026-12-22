package au.com.whiterabbit.secretsquirrels.mlsdev;

/** One instance per foreground session. No persisted direct grants. */
public final class Route {
    public enum Mode { TOR, DIRECT }
    private Mode mode = Mode.TOR;
    private long version;
    public synchronized void selectTor() { mode=Mode.TOR; version++; }
    public synchronized void confirmDirect() { mode=Mode.DIRECT; version++; }
    public synchronized Ticket ticket() { return new Ticket(mode,version); }
    public final class Ticket {
        public final Mode mode;
        private final long epoch;
        private Ticket(Mode m,long e) { mode=m; epoch=e; }
        public void check(String original) {
            synchronized(Route.this) {
                if (epoch!=version || mode!=Route.this.mode || !mode.name().equals(original))
                    throw new IllegalStateException("Route changed");
            }
        }
    }
}
