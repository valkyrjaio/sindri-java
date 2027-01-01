package vendor;

import java.util.List;

/** A framework provider that names itself. */
public final class FrameworkCycleComponentProvider {
    public List<Object> getComponentProviders(Object app) {
        return List.of(new FrameworkCycleComponentProvider());
    }
}
