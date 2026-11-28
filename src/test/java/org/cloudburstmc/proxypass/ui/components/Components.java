package org.cloudburstmc.proxypass.ui.components;

import java.awt.*;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Finds the parts of a component the UI tests look at.
 */
public final class Components {

    private Components() {
    }

    /**
     * The first component of the type, failing the test if there is none.
     */
    public static <T> T find(Container root, Class<T> type) {
        T found = search(root, type);
        assertNotNull(found, "No " + type.getSimpleName() + " in " + root.getClass().getSimpleName());
        return found;
    }

    private static <T> T search(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) {
                return type.cast(child);
            }

            if (child instanceof Container container) {
                T found = search(container, type);
                if (found != null) {
                    return found;
                }
            }
        }

        return null;
    }
}
