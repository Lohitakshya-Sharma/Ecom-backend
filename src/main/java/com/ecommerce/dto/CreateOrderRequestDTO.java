package com.ecommerce.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

public record CreateOrderRequestDTO(
        @Schema(description = "Customer delivery/shipping address", example = "123 Market St, San Francisco, CA")
        String shippingAddress,

        @NotEmpty(message = "Order must contain at least one item")
        @Valid
        List<OrderItemRequestDTO> items
) {
    public String getShippingAddress() { return shippingAddress(); }
    public List<OrderItemRequestDTO> getItems() { return items(); }
}
