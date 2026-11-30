package com.ecommerce.exception;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pins the mapped status and message of the two mappings that used to lie: every
 * data-integrity failure claimed a product was referenced by orders, and a missing
 * inventory row was reported as a 409 conflict.
 */
class GlobalExceptionHandlerTest {

    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new ThrowingController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void shouldNameTheProductConstraintWhenOrdersStillReferenceIt() throws Exception {
        mockMvc.perform(get("/test/integrity/product-reference"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Data Integrity Conflict"))
                .andExpect(jsonPath("$.detail").value(
                        "This product is referenced by existing orders and cannot be removed. Deactivate it instead."));
    }

    @Test
    void shouldReturnANeutralMessageForAnUnrelatedConstraint() throws Exception {
        mockMvc.perform(get("/test/integrity/unknown"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Data Integrity Conflict"))
                .andExpect(jsonPath("$.detail").value(
                        "The request conflicts with data that already exists: a uniqueness or reference"
                                + " constraint was violated. Check for duplicate values or records that are still referenced."));
    }

    @Test
    void shouldReportMissingInventoryAsAServerErrorNotAConflict() throws Exception {
        // A missing inventory row is data corruption on our side, so it must be a 500
        // naming the server-side data error, not a 409 telling the client to fix their request.
        mockMvc.perform(get("/test/inventory-missing"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.title").value("Internal Server Error"))
                .andExpect(jsonPath("$.detail").value(
                        "The requested product is missing its inventory record. This is a server-side data error."));
    }

    @RestController
    static class ThrowingController {

        @GetMapping("/test/integrity/product-reference")
        void productReference() {
            throw new DataIntegrityViolationException(
                    "could not execute statement",
                    new SQLException(
                            "ERROR: update or delete on table \"product\" violates foreign key constraint "
                                    + "\"fk_order_items_product\" on table \"order_items\"",
                            "23503"
                    )
            );
        }

        @GetMapping("/test/integrity/unknown")
        void unrelatedConstraint() {
            throw new DataIntegrityViolationException(
                    "could not execute statement",
                    new SQLException(
                            "ERROR: new row violates check constraint \"chk_some_other_rule\"",
                            "23514"
                    )
            );
        }

        @GetMapping("/test/inventory-missing")
        void missingInventory() {
            throw new InventoryNotFoundException("Inventory not found for product ID: 99");
        }
    }
}
