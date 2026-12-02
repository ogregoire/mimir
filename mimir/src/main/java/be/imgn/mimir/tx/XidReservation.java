package be.imgn.mimir.tx;

/** Records durably that transaction ids up to a limit may be in use, so that a reopened database starts above them. */
@FunctionalInterface
public interface XidReservation {

    /**
     * Reserves transaction ids.
     *
     * @param limit the id the database must start from when it is next opened
     */
    void reserve(long limit);
}
