package com.packvium.algorithm;

/**
 * A billed objective's inventory cannot carry, at any price it lists, a packing that attains
 * the unpacked-count bound.
 *
 * <p>Not an invalid request: no answer can be compared against a bound then, so none is stated
 * and the pack is still answered.
 */
public final class BoundWithheldException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public BoundWithheldException(String message) {
        super(message);
    }
}
