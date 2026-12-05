package chunkgroups.execution.minecraft;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfferRegistryTest {

    @Test
    void completedOfferIsNotReopened() {
        OfferRegistry registry = new OfferRegistry();
        long id = registry.create();
        registry.inserted(id);
        registry.executed(id);

        assertTrue(registry.isCompleted(id));
        registry.failed(id);
        assertEquals(OfferRegistry.State.EXECUTED, registry.state(id));
    }

    @Test
    void cancelledOfferIsTerminal() {
        OfferRegistry registry = new OfferRegistry();
        long id = registry.create();
        registry.cancelled(id);

        assertTrue(registry.isCompleted(id));
        registry.inserted(id);
        assertEquals(OfferRegistry.State.CANCELLED, registry.state(id));
    }

    @Test
    void uncertainIsNotCompleted() {
        OfferRegistry registry = new OfferRegistry();
        long id = registry.create();
        registry.uncertain(id);

        assertFalse(registry.isCompleted(id));
        assertEquals(OfferRegistry.State.UNCERTAIN, registry.state(id));
    }
}
