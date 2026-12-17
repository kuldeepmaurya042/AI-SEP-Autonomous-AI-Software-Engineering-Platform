package com.aisep.ai.api;

import com.aisep.shared.AisepException;
import java.util.function.BooleanSupplier;
import org.springframework.http.HttpStatus;

/** The single entry point for model calls from business modules (SDD 6.3 steps 2 to 5). */
public interface AiGateway {

    /**
     * Runs one turn for the call's agent. Throws {@link Refused} when a precondition fails before
     * any provider call (no model, no price, no opt-in, budget exhausted), and {@link
     * AiProviderException} when the provider fails after the retries.
     */
    AiTurnResult converse(AiCall call, AiEventListener listener, BooleanSupplier cancelled);

    /** Why the gateway did not call the provider. */
    final class Refused extends AisepException {
        private static final long serialVersionUID = 1L;

        public Refused(String code, String message) {
            super(code, HttpStatus.UNPROCESSABLE_CONTENT, message);
        }
    }
}
