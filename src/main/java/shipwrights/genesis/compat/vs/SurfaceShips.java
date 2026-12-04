package shipwrights.genesis.compat.vs;

import java.util.HashSet;
import java.util.Set;
import java.util.function.LongPredicate;

final class SurfaceShips {
    private final Set<Long> ids = new HashSet<>();

    void launched(long id) { ids.remove(id); }
    void landed(long id) { ids.add(id); }
    boolean contains(long id) { return ids.contains(id); }
    void reconcile(LongPredicate exists) { ids.removeIf(id -> !exists.test(id)); }
}
