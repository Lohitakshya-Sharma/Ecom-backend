package com.ecommerce.exception;

/**
 * A product is reachable but its inventory row is missing. That means the database
 * broke an invariant the application relies on (every product has exactly one
 * inventory row), so this is a server fault and maps to 500 - not a 409 telling the
 * client their request conflicted with something.
 */
public class InventoryNotFoundException extends RuntimeException {

    public InventoryNotFoundException(String message) {
        super(message);
    }
}
